package com.example.subtitles

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import com.example.audio.AudioDspUtils
import com.example.data.entity.DubSegmentEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Step 1 interface: offline speech-to-text engine backed by a downloadable external pack.
 * Implementations MUST release ONNX sessions and buffers inside [release].
 */
interface LocalSttEngine {
    val engineName: String
    val isLoaded: Boolean
    fun isReady(): Boolean
    suspend fun load()
    suspend fun transcribe(
        audioWavFile: File,
        trackId: Long,
        sourceLang: SubtitleSourceLang = SubtitleSourceLang.AUTO,
        onLangDetected: (SubtitleSourceLang) -> Unit = {},
        onProgress: (Float) -> Unit
    ): List<SubtitleCue>
    suspend fun release()
}

/**
 * Step 2 interface: offline batch translation engine backed by a downloadable external pack.
 * Implementations MUST return a list of the exact same size and order as [lines]
 * and MUST release ONNX sessions and tokenizer memory inside [release].
 */
interface LocalTranslationEngine {
    val engineName: String
    val isLoaded: Boolean
    fun isReady(): Boolean
    suspend fun load()
    suspend fun translateBatch(
        lines: List<String>,
        sourceLang: SubtitleSourceLang = SubtitleSourceLang.EN,
        targetLang: String = "ru"
    ): List<String>
    suspend fun release()
}

/**
 * Fast script-based source language fallback used when translating imported SRT files
 * with [SubtitleSourceLang.AUTO] selected and no prior STT detection available.
 */
object SubtitleLangDetector {
    fun detectFromLines(lines: List<String>): SubtitleSourceLang {
        val sample = lines.joinToString(" ").take(2000)
        if (sample.isBlank()) return SubtitleSourceLang.EN

        var hiraganaKatakana = 0
        var hangul = 0
        var cjk = 0
        var cyrillic = 0
        var germanHints = 0
        var frenchHints = 0
        var spanishHints = 0

        for (ch in sample) {
            when (ch) {
                in '\u3040'..'\u30FF', in '\u31F0'..'\u31FF' -> hiraganaKatakana++
                in '\uAC00'..'\uD7AF', in '\u1100'..'\u11FF', in '\u3130'..'\u318F' -> hangul++
                in '\u4E00'..'\u9FFF', in '\u3400'..'\u4DBF' -> cjk++
                in '\u0400'..'\u04FF' -> cyrillic++
                'ä', 'ö', 'ü', 'ß', 'Ä', 'Ö', 'Ü' -> germanHints++
                'è', 'ê', 'ë', 'à', 'â', 'ç', 'ù', 'û', 'î', 'ï', 'œ', 'É', 'È', 'À', 'Ç' -> frenchHints++
                'ñ', '¿', '¡', 'Ñ' -> spanishHints++
            }
        }

        return when {
            hiraganaKatakana >= 2 -> SubtitleSourceLang.JA
            hangul >= 2 -> SubtitleSourceLang.KO
            cjk >= 2 -> SubtitleSourceLang.ZH
            cyrillic >= 3 -> SubtitleSourceLang.RU
            spanishHints >= 1 -> SubtitleSourceLang.ES
            germanHints >= 2 -> SubtitleSourceLang.DE
            frenchHints >= 2 -> SubtitleSourceLang.FR
            else -> SubtitleSourceLang.EN
        }
    }
}

/**
 * Offline multilingual Whisper Base speech-to-text engine loaded strictly from
 * `filesDir/subs_pack_stt`. Supports EN, JA, KO, DE, ZH, FR, ES, RU + AUTO language detection.
 *
 * Uses FP32 encoder (`Conv`, zero `ConvInteger`) + INT8 merged KV-cache decoder (`MatMulInteger`,
 * zero `ConvInteger`) with explicit output filtering to skip huge unused attention tensors.
 */
class WhisperBasePackSttEngine(
    private val context: Context
) : LocalSttEngine {
    companion object {
        private const val TAG = "WhisperBasePackStt"
        const val SAMPLE_RATE = 16_000
        private const val BOS_TOKEN_ID = 50258L
        private const val EOS_TOKEN_ID = 50257
        private const val TRANSCRIBE_TOKEN_ID = 50359L
        private const val NO_TIMESTAMPS_TOKEN_ID = 50363L
        private const val NUM_LAYERS = 6
        private const val NUM_HEADS = 8
        private const val HEAD_DIM = 64
        private const val MAX_DECODE_TOKENS = 128
        private val HALLUCINATION_REGEX = Regex("^\\s*(\\[.*?]|\\(.*?\\)|♪+)\\s*$")
        private val BEGIN_SUPPRESS_IDS = setOf(220, EOS_TOKEN_ID)
        private val SUPPORTED_LANG_TOKEN_IDS = intArrayOf(
            50259, // en
            50260, // zh
            50261, // de
            50262, // es
            50263, // ru
            50264, // ko
            50265, // fr
            50266  // ja
        )
        private val DECODER_REQUESTED_OUTPUTS: Set<String> = buildSet {
            add("logits")
            for (layer in 0 until NUM_LAYERS) {
                add("present.$layer.decoder.key")
                add("present.$layer.decoder.value")
                add("present.$layer.encoder.key")
                add("present.$layer.encoder.value")
            }
        }
    }

    override val engineName: String = "Whisper Base (Multilingual Offline Pack)"
    private var env: OrtEnvironment? = null
    private var encoderSession: OrtSession? = null
    private var decoderSession: OrtSession? = null
    private var tokenizer: WhisperTokenizer? = null
    private var melExtractor: WhisperMelExtractor? = null

    override val isLoaded: Boolean
        get() = encoderSession != null && decoderSession != null && tokenizer != null

    override fun isReady(): Boolean = SubtitlePackManager.getPackStatus(context).sttReady

    override suspend fun load(): Unit = withContext(Dispatchers.IO) {
        releaseInternal()
        if (!isReady()) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_NOT_INSTALLED,
                "Пакет распознавания Whisper Base не установлен. Скачайте его (~132 МБ)."
            )
        }

        val encFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.STT_WHISPER_BASE, "encoder_model.onnx")
        val decFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.STT_WHISPER_BASE, "decoder_model_merged_int8.onnx")
        val tokFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.STT_WHISPER_BASE, "tokenizer.json")
        if (!encFile.exists() || !decFile.exists() || !tokFile.exists()) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_NOT_INSTALLED,
                "Файлы распознавания Whisper Base не найдены. Скачайте пакет заново."
            )
        }

        try {
            val loadedTokenizer = WhisperTokenizer.fromTokenizerJson(tokFile, EOS_TOKEN_ID)
            val extractor = WhisperMelExtractor()

            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
                setIntraOpNumThreads(threads)
            }
            val enc = ortEnv.createSession(encFile.absolutePath, opts)
            val dec = ortEnv.createSession(decFile.absolutePath, opts)
            opts.close()

            env = ortEnv
            encoderSession = enc
            decoderSession = dec
            tokenizer = loadedTokenizer
            melExtractor = extractor
            Log.i(TAG, "Loaded Whisper Base (layers=$NUM_LAYERS, heads=$NUM_HEADS, decInputs=${dec.inputNames.size})")
        } catch (e: SubtitleEngineException) {
            releaseInternal()
            throw e
        } catch (e: Exception) {
            releaseInternal()
            throw SubtitleEngineException(
                SubtitleErrorCode.ENGINE_FAILED,
                "Не удалось загрузить Whisper Base: ${e.message ?: "неизвестная ошибка"}",
                e
            )
        }
    }

    override suspend fun transcribe(
        audioWavFile: File,
        trackId: Long,
        sourceLang: SubtitleSourceLang,
        onLangDetected: (SubtitleSourceLang) -> Unit,
        onProgress: (Float) -> Unit
    ): List<SubtitleCue> = withContext(Dispatchers.Default) {
        val ortEnv = env
        val enc = encoderSession
        val dec = decoderSession
        val tok = tokenizer
        val extractor = melExtractor
        if (ortEnv == null || enc == null || dec == null || tok == null || extractor == null) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_NOT_INSTALLED,
                "STT-движок Whisper Base не загружен."
            )
        }
        if (!audioWavFile.exists() || audioWavFile.length() <= 44L) {
            throw SubtitleEngineException(
                SubtitleErrorCode.AUDIO_EXTRACT_FAILED,
                "Аудиофайл для распознавания пуст или отсутствует."
            )
        }

        val wav = AudioDspUtils.readWavMono(audioWavFile)
        val audio16k = AudioDspUtils.resampleMono(wav.samples, wav.sampleRate, SAMPLE_RATE)
        val ranges = detectSpeechSegments(audio16k, SAMPLE_RATE)
        if (audio16k.size < SAMPLE_RATE / 4 || ranges.isEmpty()) {
            return@withContext emptyList()
        }

        val cues = ArrayList<SubtitleCue>(ranges.size)
        var nextId = 1L
        var resolvedLang: SubtitleSourceLang? = if (sourceLang == SubtitleSourceLang.AUTO) null else sourceLang
        if (resolvedLang != null) {
            onLangDetected(resolvedLang)
        }

        for ((idx, range) in ranges.withIndex()) {
            currentCoroutineContext().ensureActive()
            val startSample = range.first.coerceIn(0, audio16k.lastIndex)
            val endSample = range.second.coerceIn(startSample + 1, audio16k.size)
            val chunkLen = endSample - startSample
            if (chunkLen < 2400) {
                onProgress((idx + 1).toFloat() / ranges.size.toFloat())
                continue
            }

            val mel = extractor.extract(audio16k, startSample, endSample)
            val (text, chunkLang) = transcribeSingleChunk(
                ortEnv = ortEnv,
                enc = enc,
                dec = dec,
                tok = tok,
                melFeatures = mel,
                fixedLang = resolvedLang
            )
            if (resolvedLang == null && chunkLang != null) {
                resolvedLang = chunkLang
                onLangDetected(chunkLang)
            }

            val cleaned = text.replace(Regex("\\s+"), " ").trim()
            if (cleaned.isNotEmpty() && !HALLUCINATION_REGEX.matches(cleaned)) {
                cues.add(
                    SubtitleCue(
                        id = nextId++,
                        trackId = trackId,
                        startMs = (startSample.toLong() * 1000L) / SAMPLE_RATE,
                        endMs = (endSample.toLong() * 1000L) / SAMPLE_RATE,
                        sourceText = cleaned,
                        translatedRu = ""
                    )
                )
            }
            onProgress((idx + 1).toFloat() / ranges.size.toFloat())
        }
        cues
    }

    private fun transcribeSingleChunk(
        ortEnv: OrtEnvironment,
        enc: OrtSession,
        dec: OrtSession,
        tok: WhisperTokenizer,
        melFeatures: FloatArray,
        fixedLang: SubtitleSourceLang?
    ): Pair<String, SubtitleSourceLang?> {
        val melShape = longArrayOf(1L, WhisperMelExtractor.N_MELS.toLong(), WhisperMelExtractor.N_FRAMES.toLong())
        var melTensor: OnnxTensor? = null
        var encResult: OrtSession.Result? = null
        var encHiddenTensor: OnnxTensor? = null
        var useCacheFalse: OnnxTensor? = null
        var useCacheTrue: OnnxTensor? = null

        val cachedEncoderKV = arrayOfNulls<FloatArray>(NUM_LAYERS * 2)
        val cachedEncoderShapes = arrayOfNulls<LongArray>(NUM_LAYERS * 2)
        val cachedDecoderKV = arrayOfNulls<FloatArray>(NUM_LAYERS * 2)
        val cachedDecoderShapes = arrayOfNulls<LongArray>(NUM_LAYERS * 2)

        try {
            // Step 1: Run encoder once, requesting ONLY last_hidden_state (skips 6x 1500x1500 attention maps)
            melTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(melFeatures), melShape)
            encResult = enc.run(mapOf("input_features" to melTensor), setOf("last_hidden_state"))
            val hiddenVal = encResult.get("last_hidden_state").orElse(null) as? OnnxTensor
                ?: throw SubtitleEngineException(
                    SubtitleErrorCode.ENGINE_FAILED,
                    "Энкодер Whisper Base не вернул last_hidden_state."
                )
            val hiddenShape = hiddenVal.info.shape
            val hiddenBuf = hiddenVal.floatBuffer ?: return "" to fixedLang
            val hiddenCopy = FloatArray(hiddenBuf.remaining())
            hiddenBuf.get(hiddenCopy)
            encResult.close()
            encResult = null
            melTensor.close()
            melTensor = null

            encHiddenTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(hiddenCopy), hiddenShape)
            useCacheFalse = OnnxTensor.createTensor(ortEnv, booleanArrayOf(false))
            useCacheTrue = OnnxTensor.createTensor(ortEnv, booleanArrayOf(true))

            val decInputNames = dec.inputNames
            val emptyKvShape = longArrayOf(1L, NUM_HEADS.toLong(), 0L, HEAD_DIM.toLong())
            val emptyKvArr = FloatArray(0)

            // Step 1b: Auto-detect language on the first chunk reusing encHiddenTensor (zero extra encoder pass)
            val activeLang: SubtitleSourceLang = fixedLang ?: detectLanguageFromEncoder(
                ortEnv = ortEnv,
                dec = dec,
                decInputNames = decInputNames,
                encHiddenTensor = encHiddenTensor,
                useCacheFalse = useCacheFalse,
                emptyKvArr = emptyKvArr,
                emptyKvShape = emptyKvShape
            )
            val langTokenId = activeLang.whisperTokenId ?: 50259L

            val prompt = longArrayOf(BOS_TOKEN_ID, langTokenId, TRANSCRIBE_TOKEN_ID, NO_TIMESTAMPS_TOKEN_ID)
            var currentTokens = prompt
            val generatedIds = ArrayList<Int>(MAX_DECODE_TOKENS)
            var repeatRun = 0
            var prevGenerated = -1

            val maxAllowedVocab = EOS_TOKEN_ID + 1 // Include EOS=50257, exclude timestamp/control tokens

            for (step in 0 until MAX_DECODE_TOKENS) {
                val stepTensors = ArrayList<OnnxTensor>(NUM_LAYERS * 4 + 2)
                var stepResult: OrtSession.Result? = null
                try {
                    val decIdsTensor = OnnxTensor.createTensor(
                        ortEnv,
                        LongBuffer.wrap(currentTokens),
                        longArrayOf(1L, currentTokens.size.toLong())
                    )
                    stepTensors.add(decIdsTensor)

                    val inputs = HashMap<String, OnnxTensor>(NUM_LAYERS * 4 + 4)
                    inputs["input_ids"] = decIdsTensor
                    inputs["encoder_hidden_states"] = encHiddenTensor
                    if (decInputNames.contains("use_cache_branch")) {
                        inputs["use_cache_branch"] = if (step == 0) useCacheFalse else useCacheTrue
                    }

                    for (layer in 0 until NUM_LAYERS) {
                        val dk = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedDecoderKV[layer * 2]!!), cachedDecoderShapes[layer * 2]!!)
                        }
                        val dv = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedDecoderKV[layer * 2 + 1]!!), cachedDecoderShapes[layer * 2 + 1]!!)
                        }
                        val ek = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedEncoderKV[layer * 2]!!), cachedEncoderShapes[layer * 2]!!)
                        }
                        val ev = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedEncoderKV[layer * 2 + 1]!!), cachedEncoderShapes[layer * 2 + 1]!!)
                        }

                        stepTensors.add(dk); stepTensors.add(dv); stepTensors.add(ek); stepTensors.add(ev)
                        inputs["past_key_values.$layer.decoder.key"] = dk
                        inputs["past_key_values.$layer.decoder.value"] = dv
                        inputs["past_key_values.$layer.encoder.key"] = ek
                        inputs["past_key_values.$layer.encoder.value"] = ev
                    }

                    // Request only logits + KV cache outputs (skip 12 unused attention maps)
                    stepResult = dec.run(inputs, DECODER_REQUESTED_OUTPUTS)
                    val logitsTensor = stepResult.get("logits").orElse(null) as? OnnxTensor ?: break
                    val logitsBuf = logitsTensor.floatBuffer ?: break
                    val vocabSize = logitsTensor.info.shape.last().toInt()
                    val lastOffset = logitsBuf.remaining() - vocabSize
                    if (lastOffset < 0 || vocabSize <= 0) break

                    var bestId = EOS_TOKEN_ID
                    var bestScore = Float.NEGATIVE_INFINITY
                    val limit = minOf(vocabSize, maxAllowedVocab)
                    for (v in 0 until limit) {
                        if (step == 0 && v in BEGIN_SUPPRESS_IDS) continue
                        val s = logitsBuf.get(lastOffset + v)
                        if (s > bestScore) {
                            bestScore = s
                            bestId = v
                        }
                    }

                    if (bestId == EOS_TOKEN_ID) break

                    if (bestId == prevGenerated) {
                        repeatRun++
                        if (repeatRun >= 4) break
                    } else {
                        repeatRun = 0
                        prevGenerated = bestId
                    }

                    generatedIds.add(bestId)
                    currentTokens = longArrayOf(bestId.toLong())

                    for (layer in 0 until NUM_LAYERS) {
                        extractTensorFloatCopy(stepResult, "present.$layer.decoder.key")?.let { (arr, shp) ->
                            cachedDecoderKV[layer * 2] = arr
                            cachedDecoderShapes[layer * 2] = shp
                        }
                        extractTensorFloatCopy(stepResult, "present.$layer.decoder.value")?.let { (arr, shp) ->
                            cachedDecoderKV[layer * 2 + 1] = arr
                            cachedDecoderShapes[layer * 2 + 1] = shp
                        }
                        if (step == 0) {
                            extractTensorFloatCopy(stepResult, "present.$layer.encoder.key")?.let { (arr, shp) ->
                                cachedEncoderKV[layer * 2] = arr
                                cachedEncoderShapes[layer * 2] = shp
                            }
                            extractTensorFloatCopy(stepResult, "present.$layer.encoder.value")?.let { (arr, shp) ->
                                cachedEncoderKV[layer * 2 + 1] = arr
                                cachedEncoderShapes[layer * 2 + 1] = shp
                            }
                        }
                    }
                } finally {
                    try { stepResult?.close() } catch (_: Exception) {}
                    for (t in stepTensors) {
                        try { t.close() } catch (_: Exception) {}
                    }
                }
            }

            return tok.decode(generatedIds) to activeLang
        } finally {
            try { encResult?.close() } catch (_: Exception) {}
            try { melTensor?.close() } catch (_: Exception) {}
            try { encHiddenTensor?.close() } catch (_: Exception) {}
            try { useCacheFalse?.close() } catch (_: Exception) {}
            try { useCacheTrue?.close() } catch (_: Exception) {}
        }
    }

    private fun detectLanguageFromEncoder(
        ortEnv: OrtEnvironment,
        dec: OrtSession,
        decInputNames: Set<String>,
        encHiddenTensor: OnnxTensor,
        useCacheFalse: OnnxTensor,
        emptyKvArr: FloatArray,
        emptyKvShape: LongArray
    ): SubtitleSourceLang {
        val stepTensors = ArrayList<OnnxTensor>(NUM_LAYERS * 4 + 2)
        var result: OrtSession.Result? = null
        return try {
            val bosTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(longArrayOf(BOS_TOKEN_ID)), longArrayOf(1L, 1L))
            stepTensors.add(bosTensor)
            val inputs = HashMap<String, OnnxTensor>(NUM_LAYERS * 4 + 4)
            inputs["input_ids"] = bosTensor
            inputs["encoder_hidden_states"] = encHiddenTensor
            if (decInputNames.contains("use_cache_branch")) {
                inputs["use_cache_branch"] = useCacheFalse
            }
            for (layer in 0 until NUM_LAYERS) {
                val dk = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                val dv = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                val ek = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                val ev = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                stepTensors.add(dk); stepTensors.add(dv); stepTensors.add(ek); stepTensors.add(ev)
                inputs["past_key_values.$layer.decoder.key"] = dk
                inputs["past_key_values.$layer.decoder.value"] = dv
                inputs["past_key_values.$layer.encoder.key"] = ek
                inputs["past_key_values.$layer.encoder.value"] = ev
            }
            result = dec.run(inputs, setOf("logits"))
            val logits = result.get("logits").orElse(null) as? OnnxTensor ?: return SubtitleSourceLang.EN
            val buf = logits.floatBuffer ?: return SubtitleSourceLang.EN
            val vocabSize = logits.info.shape.last().toInt()
            val lastOffset = buf.remaining() - vocabSize
            if (lastOffset < 0) return SubtitleSourceLang.EN

            var bestLangId = 50259
            var bestScore = Float.NEGATIVE_INFINITY
            for (langId in SUPPORTED_LANG_TOKEN_IDS) {
                if (langId < vocabSize) {
                    val s = buf.get(lastOffset + langId)
                    if (s > bestScore) {
                        bestScore = s
                        bestLangId = langId
                    }
                }
            }
            val detected = SubtitleSourceLang.fromWhisperTokenId(bestLangId)
            Log.i(TAG, "Auto-detected Whisper language: ${detected.code} (token=$bestLangId)")
            detected
        } catch (e: Exception) {
            Log.w(TAG, "Language detection fallback to EN: ${e.message}")
            SubtitleSourceLang.EN
        } finally {
            try { result?.close() } catch (_: Exception) {}
            for (t in stepTensors) {
                try { t.close() } catch (_: Exception) {}
            }
        }
    }

    private fun extractTensorFloatCopy(result: OrtSession.Result, name: String): Pair<FloatArray, LongArray>? {
        val tensor = result.get(name).orElse(null) as? OnnxTensor ?: return null
        val buf = tensor.floatBuffer ?: return null
        val copy = FloatArray(buf.remaining())
        buf.get(copy)
        return copy to tensor.info.shape
    }

    override suspend fun release(): Unit = withContext(Dispatchers.IO) {
        releaseInternal()
    }

    private fun releaseInternal() {
        try { encoderSession?.close() } catch (e: Exception) { Log.w(TAG, "close enc: ${e.message}") }
        try { decoderSession?.close() } catch (e: Exception) { Log.w(TAG, "close dec: ${e.message}") }
        encoderSession = null
        decoderSession = null
        env = null
        tokenizer = null
        melExtractor = null
    }

    private fun detectSpeechSegments(samples: FloatArray, sampleRate: Int): List<Pair<Int, Int>> {
        val frameSize = sampleRate / 50 // 20 ms
        if (samples.size < frameSize) return emptyList()
        val frameCount = samples.size / frameSize
        val rms = FloatArray(frameCount)
        var maxRms = 0f
        for (f in 0 until frameCount) {
            var sumSq = 0.0
            val base = f * frameSize
            for (i in 0 until frameSize) {
                val v = samples[base + i].toDouble()
                sumSq += v * v
            }
            val r = sqrt(sumSq / frameSize).toFloat()
            rms[f] = r
            if (r > maxRms) maxRms = r
        }
        if (maxRms < 0.005f) return emptyList()

        val threshold = (maxRms * 0.14f).coerceIn(0.008f, 0.06f)
        val minSilenceFrames = 22 // 440 ms pause
        val minSpeechFrames = 14 // 280 ms minimum cue
        val maxCueFrames = 750 // 15 s max chunk (comfortably inside Whisper's 30 s window)

        val segments = mutableListOf<Pair<Int, Int>>()
        var inSpeech = false
        var speechStart = 0
        var lastActive = 0

        for (f in 0 until frameCount) {
            val active = rms[f] >= threshold
            if (active) {
                if (!inSpeech) {
                    inSpeech = true
                    speechStart = (f - 4).coerceAtLeast(0)
                }
                lastActive = f
                if (f - speechStart >= maxCueFrames) {
                    segments.add((speechStart * frameSize) to ((f + 1) * frameSize).coerceAtMost(samples.size))
                    inSpeech = false
                }
            } else if (inSpeech && f - lastActive >= minSilenceFrames) {
                val endFrame = (lastActive + 5).coerceAtMost(frameCount)
                if (endFrame - speechStart >= minSpeechFrames) {
                    segments.add((speechStart * frameSize) to (endFrame * frameSize).coerceAtMost(samples.size))
                }
                inSpeech = false
            }
        }
        if (inSpeech) {
            val endFrame = (lastActive + 5).coerceAtMost(frameCount)
            if (endFrame - speechStart >= minSpeechFrames) {
                segments.add((speechStart * frameSize) to (endFrame * frameSize).coerceAtMost(samples.size))
            }
        }
        return segments
    }
}

/**
 * Pure-Kotlin OpenAI Whisper 80-bin Slaney-normalized Log-Mel Spectrogram extractor.
 * Computes exact n_fft=400, hop_length=160, periodic Hann window with reflect padding,
 * skipping silent tail frames for fast mobile execution.
 */
internal class WhisperMelExtractor {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val N_FFT = 400
        const val HOP_LENGTH = 160
        const val N_MELS = 80
        const val N_FREQS = N_FFT / 2 + 1 // 201
        const val N_FRAMES = 3000 // 30 seconds at 100 fps
        const val N_SAMPLES = N_FRAMES * HOP_LENGTH // 480000
        private const val PAD = N_FFT / 2 // 200
    }

    private val hannWindow = FloatArray(N_FFT) { n ->
        (0.5 * (1.0 - cos(2.0 * PI * n / N_FFT))).toFloat()
    }

    private val cosTable = FloatArray(N_FREQS * N_FFT)
    private val sinTable = FloatArray(N_FREQS * N_FFT)

    private val melStart = IntArray(N_MELS)
    private val melWeights = arrayOfNulls<FloatArray>(N_MELS)

    init {
        for (k in 0 until N_FREQS) {
            val row = k * N_FFT
            val omega = -2.0 * PI * k / N_FFT
            for (n in 0 until N_FFT) {
                val angle = omega * n
                cosTable[row + n] = cos(angle).toFloat()
                sinTable[row + n] = sin(angle).toFloat()
            }
        }
        buildSlaneyMelFilterbank()
    }

    private fun hzToMelSlaney(hz: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (hz < minLogHz) hz / fSp else minLogMel + ln(hz / minLogHz) / logStep
    }

    private fun melToHzSlaney(mel: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (mel < minLogMel) fSp * mel else minLogHz * exp(logStep * (mel - minLogMel))
    }

    private fun buildSlaneyMelFilterbank() {
        val fftFreqs = DoubleArray(N_FREQS) { k -> k.toDouble() * SAMPLE_RATE / N_FFT }
        val minMel = hzToMelSlaney(0.0)
        val maxMel = hzToMelSlaney(SAMPLE_RATE / 2.0)
        val fPts = DoubleArray(N_MELS + 2) { i ->
            val m = minMel + (maxMel - minMel) * i / (N_MELS + 1)
            melToHzSlaney(m)
        }

        for (m in 0 until N_MELS) {
            val fLeft = fPts[m]
            val fCenter = fPts[m + 1]
            val fRight = fPts[m + 2]
            val enorm = 2.0 / (fRight - fLeft)
            val full = FloatArray(N_FREQS)
            var firstNz = -1
            var lastNz = -1
            for (k in 0 until N_FREQS) {
                val f = fftFreqs[k]
                val up = (f - fLeft) / (fCenter - fLeft)
                val down = (fRight - f) / (fRight - fCenter)
                val w = maxOf(0.0, minOf(up, down)) * enorm
                if (w > 1e-12) {
                    full[k] = w.toFloat()
                    if (firstNz < 0) firstNz = k
                    lastNz = k
                }
            }
            if (firstNz >= 0) {
                melStart[m] = firstNz
                melWeights[m] = full.copyOfRange(firstNz, lastNz + 1)
            } else {
                melStart[m] = 0
                melWeights[m] = FloatArray(0)
            }
        }
    }

    fun extract(samples: FloatArray, start: Int, end: Int): FloatArray {
        val activeLen = (end - start).coerceIn(0, N_SAMPLES)
        val activeFrames = minOf(N_FRAMES, ((activeLen + PAD) / HOP_LENGTH) + 2)

        val out = FloatArray(N_MELS * N_FRAMES) { -10.0f }
        val windowed = FloatArray(N_FFT)
        val power = FloatArray(N_FREQS)
        var globalMax = -10.0f

        for (frame in 0 until activeFrames) {
            val center = frame * HOP_LENGTH
            for (n in 0 until N_FFT) {
                var idx = center - PAD + n
                if (idx < 0) idx = -idx
                val s = if (idx < activeLen) samples[start + idx].coerceIn(-1f, 1f) else 0f
                windowed[n] = s * hannWindow[n]
            }

            for (k in 0 until N_FREQS) {
                val row = k * N_FFT
                var re = 0f
                var im = 0f
                for (n in 0 until N_FFT) {
                    val x = windowed[n]
                    if (x != 0f) {
                        re += x * cosTable[row + n]
                        im += x * sinTable[row + n]
                    }
                }
                power[k] = re * re + im * im
            }

            for (m in 0 until N_MELS) {
                val weights = melWeights[m] ?: continue
                val bin0 = melStart[m]
                var energy = 0f
                for (i in weights.indices) {
                    energy += power[bin0 + i] * weights[i]
                }
                val logVal = log10(maxOf(energy, 1e-10f))
                out[m * N_FRAMES + frame] = logVal
                if (logVal > globalMax) globalMax = logVal
            }
        }

        val floor = globalMax - 8.0f
        for (i in out.indices) {
            val clamped = if (out[i] < floor) floor else out[i]
            out[i] = (clamped + 4.0f) / 4.0f
        }
        return out
    }
}

/**
 * Pure-Kotlin GPT-2 / Whisper byte-level BPE decoder reading HuggingFace `tokenizer.json`.
 * Works natively across Latin, Cyrillic, Japanese, Korean, and Chinese UTF-8 sequences.
 */
internal class WhisperTokenizer(
    private val idToToken: Array<String>,
    private val unicodeToByte: HashMap<Char, Byte>,
    private val eosId: Int
) {
    companion object {
        fun fromTokenizerJson(file: File, eosId: Int): WhisperTokenizer {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val vocabObj = root.getJSONObject("model").getJSONObject("vocab")
            var maxId = eosId
            val keys = vocabObj.keys()
            val temp = HashMap<Int, String>(vocabObj.length())
            while (keys.hasNext()) {
                val token = keys.next()
                val id = vocabObj.getInt(token)
                temp[id] = token
                if (id > maxId) maxId = id
            }
            val arr = Array(maxId + 1) { "" }
            temp.forEach { (id, tok) -> if (id in arr.indices) arr[id] = tok }
            return WhisperTokenizer(arr, buildUnicodeToByteMap(), eosId)
        }

        private fun buildUnicodeToByteMap(): HashMap<Char, Byte> {
            val bs = ArrayList<Int>(256)
            for (c in '!'.code..'~'.code) bs.add(c)
            for (c in 0xA1..0xAC) bs.add(c)
            for (c in 0xAE..0xFF) bs.add(c)
            val cs = ArrayList<Int>(bs)
            var extra = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + extra)
                    extra++
                }
            }
            val map = HashMap<Char, Byte>(256)
            for (i in bs.indices) {
                map[cs[i].toChar()] = bs[i].toByte()
            }
            return map
        }
    }

    fun decode(ids: List<Int>): String {
        val bytes = ArrayList<Byte>(ids.size * 4)
        for (id in ids) {
            if (id < 0 || id >= eosId || id >= idToToken.size) continue
            val tok = idToToken[id]
            for (ch in tok) {
                val b = unicodeToByte[ch]
                if (b != null) bytes.add(b)
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8).trim()
    }
}

/**
 * Offline neural multilingual -> RU translation engine (`Xenova/nllb-200-distilled-600M`) loaded
 * strictly from `filesDir/subs_pack_tr`. Supports 200 languages including EN, JA, KO, DE, ZH, FR, ES.
 *
 * Uses streaming `JsonReader` BPE tokenizer + compact primitive merge table to keep RAM overhead low.
 * Zero `ConvInteger` ops (uses `DynamicQuantizeLinear` + `MatMulInteger`, verified ARM64-safe).
 */
class NllbPackTranslationEngine(
    private val context: Context
) : LocalTranslationEngine {
    companion object {
        private const val TAG = "NllbPackTranslator"
        private const val DEFAULT_BOS_ID = 0
        private const val DEFAULT_PAD_ID = 1
        private const val DEFAULT_DECODER_START_ID = 2
        private const val DEFAULT_EOS_ID = 2
        private const val TARGET_RU_TOKEN_ID = 256147L // rus_Cyrl
        private const val DEFAULT_LAYERS = 12
        private const val DEFAULT_HEADS = 16
        private const val DEFAULT_HEAD_DIM = 64
        private const val MAX_ENCODER_TOKENS = 192
    }

    override val engineName: String = "NLLB-200 (600M → RU Offline Pack)"
    private var env: OrtEnvironment? = null
    private var encoderSession: OrtSession? = null
    private var decoderSession: OrtSession? = null
    private var tokenizer: NllbBpeTokenizer? = null

    private var bosId: Int = DEFAULT_BOS_ID
    private var padId: Int = DEFAULT_PAD_ID
    private var decoderStartId: Int = DEFAULT_DECODER_START_ID
    private var eosId: Int = DEFAULT_EOS_ID
    private var numLayers: Int = DEFAULT_LAYERS
    private var numHeads: Int = DEFAULT_HEADS
    private var headDim: Int = DEFAULT_HEAD_DIM
    private var decoderRequestedOutputs: Set<String> = buildRequestedOutputs(DEFAULT_LAYERS)

    private fun buildRequestedOutputs(layers: Int): Set<String> = buildSet {
        add("logits")
        for (layer in 0 until layers) {
            add("present.$layer.decoder.key")
            add("present.$layer.decoder.value")
            add("present.$layer.encoder.key")
            add("present.$layer.encoder.value")
        }
    }

    override val isLoaded: Boolean
        get() = encoderSession != null && decoderSession != null && tokenizer != null

    override fun isReady(): Boolean = SubtitlePackManager.getPackStatus(context).translatorReady

    override suspend fun load(): Unit = withContext(Dispatchers.IO) {
        releaseInternal()
        if (!isReady()) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_NOT_INSTALLED,
                "Пакет переводчика NLLB-200 не установлен. Скачайте его (~867 МБ)."
            )
        }

        val encFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.TRANSLATOR_NLLB, "encoder_model_int8.onnx")
        val decFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.TRANSLATOR_NLLB, "decoder_model_merged_quantized.onnx")
        val tokFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.TRANSLATOR_NLLB, "tokenizer.json")
        val cfgFile = SubtitlePackManager.resolvePackFile(context, SubtitlePackKind.TRANSLATOR_NLLB, "config.json")

        if (!encFile.exists() || !decFile.exists() || !tokFile.exists()) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_NOT_INSTALLED,
                "Файлы переводчика NLLB-200 не найдены. Скачайте пакет заново."
            )
        }

        try {
            if (cfgFile.exists()) {
                val cfg = JSONObject(cfgFile.readText(Charsets.UTF_8))
                bosId = cfg.optInt("bos_token_id", DEFAULT_BOS_ID)
                padId = cfg.optInt("pad_token_id", DEFAULT_PAD_ID)
                decoderStartId = cfg.optInt("decoder_start_token_id", DEFAULT_DECODER_START_ID)
                eosId = cfg.optInt("eos_token_id", DEFAULT_EOS_ID)
                numLayers = cfg.optInt("decoder_layers", DEFAULT_LAYERS)
                numHeads = cfg.optInt("decoder_attention_heads", DEFAULT_HEADS)
                val dModel = cfg.optInt("d_model", numHeads * DEFAULT_HEAD_DIM)
                headDim = (dModel / numHeads).coerceAtLeast(1)
            }
            decoderRequestedOutputs = buildRequestedOutputs(numLayers)

            val loadedTokenizer = NllbBpeTokenizer.fromTokenizerJson(tokFile, eosId = eosId, unkId = 3, padId = padId)

            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
                setIntraOpNumThreads(threads)
            }
            val enc = ortEnv.createSession(encFile.absolutePath, opts)
            val dec = ortEnv.createSession(decFile.absolutePath, opts)
            opts.close()

            env = ortEnv
            encoderSession = enc
            decoderSession = dec
            tokenizer = loadedTokenizer
            Log.i(TAG, "Loaded NLLB-200 translator (layers=$numLayers, heads=$numHeads, headDim=$headDim)")
        } catch (e: SubtitleEngineException) {
            releaseInternal()
            throw e
        } catch (e: OutOfMemoryError) {
            releaseInternal()
            throw SubtitleEngineException(
                SubtitleErrorCode.ENGINE_FAILED,
                "Недостаточно оперативной памяти (ОЗУ) для NLLB-200 (~867 МБ). Закройте фоновые приложения и попробуйте снова.",
                e
            )
        } catch (e: Exception) {
            releaseInternal()
            throw SubtitleEngineException(
                SubtitleErrorCode.ENGINE_FAILED,
                "Не удалось загрузить переводчик NLLB-200: ${e.message ?: "неизвестная ошибка"}",
                e
            )
        }
    }

    override suspend fun translateBatch(
        lines: List<String>,
        sourceLang: SubtitleSourceLang,
        targetLang: String
    ): List<String> = withContext(Dispatchers.Default) {
        if (lines.isEmpty()) return@withContext emptyList()
        if (sourceLang == SubtitleSourceLang.RU) {
            return@withContext lines.map { it.trim() }
        }
        val ortEnv = env
        val enc = encoderSession
        val dec = decoderSession
        val tok = tokenizer
        if (ortEnv == null || enc == null || dec == null || tok == null) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_NOT_INSTALLED,
                "Переводчик NLLB-200 не загружен."
            )
        }

        val resolvedSrc = if (sourceLang == SubtitleSourceLang.AUTO) {
            SubtitleLangDetector.detectFromLines(lines)
        } else {
            sourceLang
        }
        if (resolvedSrc == SubtitleSourceLang.RU) {
            return@withContext lines.map { it.trim() }
        }

        val results = ArrayList<String>(lines.size)
        for (line in lines) {
            currentCoroutineContext().ensureActive()
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                results.add("")
                continue
            }
            val normalized = normalizeInputCase(trimmed, resolvedSrc)
            val translated = translateSingleLine(ortEnv, enc, dec, tok, normalized, resolvedSrc.nllbTokenId)
            results.add(translated.trim())
        }
        results
    }

    private fun normalizeInputCase(text: String, srcLang: SubtitleSourceLang): String {
        if (srcLang == SubtitleSourceLang.JA || srcLang == SubtitleSourceLang.KO || srcLang == SubtitleSourceLang.ZH) {
            return text
        }
        val letters = text.filter { it.isLetter() }
        if (letters.length >= 3 && letters.all { it.isUpperCase() }) {
            val lower = text.lowercase(Locale.ROOT).let {
                if (srcLang == SubtitleSourceLang.EN) it.replace(Regex("\\bi\\b"), "I") else it
            }
            return lower.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
            }
        }
        return text
    }

    private fun translateSingleLine(
        ortEnv: OrtEnvironment,
        enc: OrtSession,
        dec: OrtSession,
        tok: NllbBpeTokenizer,
        text: String,
        srcLangTokenId: Long
    ): String {
        val encIds = tok.encode(text, srcLangTokenId = srcLangTokenId, maxTokens = MAX_ENCODER_TOKENS)
        val encLen = encIds.size
        val encMask = LongArray(encLen) { 1L }

        var encIdsTensor: OnnxTensor? = null
        var encMaskTensor: OnnxTensor? = null
        var encResult: OrtSession.Result? = null
        var encHiddenTensor: OnnxTensor? = null
        var decMaskTensor: OnnxTensor? = null
        var useCacheFalse: OnnxTensor? = null
        var useCacheTrue: OnnxTensor? = null

        val cachedEncoderKV = arrayOfNulls<FloatArray>(numLayers * 2)
        val cachedEncoderShapes = arrayOfNulls<LongArray>(numLayers * 2)
        val cachedDecoderKV = arrayOfNulls<FloatArray>(numLayers * 2)
        val cachedDecoderShapes = arrayOfNulls<LongArray>(numLayers * 2)

        try {
            // Step 1: Run encoder once per line
            encIdsTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(encIds), longArrayOf(1L, encLen.toLong()))
            encMaskTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(encMask), longArrayOf(1L, encLen.toLong()))
            encResult = enc.run(mapOf("input_ids" to encIdsTensor, "attention_mask" to encMaskTensor), setOf("last_hidden_state"))
            val lastHiddenVal = encResult.get("last_hidden_state").orElse(null) as? OnnxTensor
                ?: throw SubtitleEngineException(
                    SubtitleErrorCode.ENGINE_FAILED,
                    "Энкодер NLLB-200 не вернул last_hidden_state."
                )
            val hiddenShape = lastHiddenVal.info.shape
            val hiddenFloatBuf = lastHiddenVal.floatBuffer ?: return ""
            val hiddenCopy = FloatArray(hiddenFloatBuf.remaining())
            hiddenFloatBuf.get(hiddenCopy)
            encResult.close()
            encResult = null

            encHiddenTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(hiddenCopy), hiddenShape)
            decMaskTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(encMask), longArrayOf(1L, encLen.toLong()))
            useCacheFalse = OnnxTensor.createTensor(ortEnv, booleanArrayOf(false))
            useCacheTrue = OnnxTensor.createTensor(ortEnv, booleanArrayOf(true))

            val maxNewTokens = (encLen * 3 + 20).coerceIn(24, 144)
            val generatedIds = ArrayList<Int>(maxNewTokens)
            // Standard NLLB forced-BOS decoding: start with [decoder_start_token_id (</s>=2), target_lang (rus_Cyrl=256147)]
            var currentTokens = longArrayOf(decoderStartId.toLong(), TARGET_RU_TOKEN_ID)
            var repeatRun = 0
            var prevGenerated = -1

            val decInputNames = dec.inputNames
            val emptyKvShape = longArrayOf(1L, numHeads.toLong(), 0L, headDim.toLong())
            val emptyKvArr = FloatArray(0)

            for (step in 0 until maxNewTokens) {
                val stepTensors = ArrayList<OnnxTensor>(numLayers * 4 + 2)
                var stepResult: OrtSession.Result? = null
                try {
                    val decIdsTensor = OnnxTensor.createTensor(
                        ortEnv,
                        LongBuffer.wrap(currentTokens),
                        longArrayOf(1L, currentTokens.size.toLong())
                    )
                    stepTensors.add(decIdsTensor)

                    val inputs = HashMap<String, OnnxTensor>(numLayers * 4 + 4)
                    inputs["input_ids"] = decIdsTensor
                    inputs["encoder_attention_mask"] = decMaskTensor
                    inputs["encoder_hidden_states"] = encHiddenTensor
                    if (decInputNames.contains("use_cache_branch")) {
                        inputs["use_cache_branch"] = if (step == 0) useCacheFalse else useCacheTrue
                    }

                    for (layer in 0 until numLayers) {
                        val decK = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedDecoderKV[layer * 2]!!), cachedDecoderShapes[layer * 2]!!)
                        }
                        val decV = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedDecoderKV[layer * 2 + 1]!!), cachedDecoderShapes[layer * 2 + 1]!!)
                        }
                        val encK = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedEncoderKV[layer * 2]!!), cachedEncoderShapes[layer * 2]!!)
                        }
                        val encV = if (step == 0) {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(emptyKvArr), emptyKvShape)
                        } else {
                            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(cachedEncoderKV[layer * 2 + 1]!!), cachedEncoderShapes[layer * 2 + 1]!!)
                        }

                        stepTensors.add(decK); stepTensors.add(decV); stepTensors.add(encK); stepTensors.add(encV)
                        inputs["past_key_values.$layer.decoder.key"] = decK
                        inputs["past_key_values.$layer.decoder.value"] = decV
                        inputs["past_key_values.$layer.encoder.key"] = encK
                        inputs["past_key_values.$layer.encoder.value"] = encV
                    }

                    stepResult = dec.run(inputs, decoderRequestedOutputs)
                    val logitsTensor = stepResult.get("logits").orElse(null) as? OnnxTensor ?: break
                    val logitsBuf = logitsTensor.floatBuffer ?: break
                    val vocabSize = logitsTensor.info.shape.last().toInt()
                    val lastTokenOffset = logitsBuf.remaining() - vocabSize
                    if (lastTokenOffset < 0 || vocabSize <= 0) break

                    var bestId = eosId
                    var bestScore = Float.NEGATIVE_INFINITY
                    for (v in 0 until vocabSize) {
                        if (v == padId || v == bosId) continue
                        val s = logitsBuf.get(lastTokenOffset + v)
                        if (s > bestScore) {
                            bestScore = s
                            bestId = v
                        }
                    }

                    if (bestId == eosId) break

                    if (bestId == prevGenerated) {
                        repeatRun++
                        if (repeatRun >= 4) break
                    } else {
                        repeatRun = 0
                        prevGenerated = bestId
                    }

                    generatedIds.add(bestId)
                    currentTokens = longArrayOf(bestId.toLong())

                    for (layer in 0 until numLayers) {
                        extractTensorFloatCopy(stepResult, "present.$layer.decoder.key")?.let { (arr, shp) ->
                            cachedDecoderKV[layer * 2] = arr
                            cachedDecoderShapes[layer * 2] = shp
                        }
                        extractTensorFloatCopy(stepResult, "present.$layer.decoder.value")?.let { (arr, shp) ->
                            cachedDecoderKV[layer * 2 + 1] = arr
                            cachedDecoderShapes[layer * 2 + 1] = shp
                        }
                        if (step == 0) {
                            extractTensorFloatCopy(stepResult, "present.$layer.encoder.key")?.let { (arr, shp) ->
                                cachedEncoderKV[layer * 2] = arr
                                cachedEncoderShapes[layer * 2] = shp
                            }
                            extractTensorFloatCopy(stepResult, "present.$layer.encoder.value")?.let { (arr, shp) ->
                                cachedEncoderKV[layer * 2 + 1] = arr
                                cachedEncoderShapes[layer * 2 + 1] = shp
                            }
                        }
                    }
                } finally {
                    try { stepResult?.close() } catch (_: Exception) {}
                    for (t in stepTensors) {
                        try { t.close() } catch (_: Exception) {}
                    }
                }
            }

            return tok.decode(generatedIds)
        } finally {
            try { encResult?.close() } catch (_: Exception) {}
            try { encIdsTensor?.close() } catch (_: Exception) {}
            try { encMaskTensor?.close() } catch (_: Exception) {}
            try { encHiddenTensor?.close() } catch (_: Exception) {}
            try { decMaskTensor?.close() } catch (_: Exception) {}
            try { useCacheFalse?.close() } catch (_: Exception) {}
            try { useCacheTrue?.close() } catch (_: Exception) {}
        }
    }

    private fun extractTensorFloatCopy(result: OrtSession.Result, name: String): Pair<FloatArray, LongArray>? {
        val tensor = result.get(name).orElse(null) as? OnnxTensor ?: return null
        val buf = tensor.floatBuffer ?: return null
        val copy = FloatArray(buf.remaining())
        buf.get(copy)
        return copy to tensor.info.shape
    }

    override suspend fun release(): Unit = withContext(Dispatchers.IO) {
        releaseInternal()
    }

    private fun releaseInternal() {
        try { encoderSession?.close() } catch (e: Exception) { Log.w(TAG, "close encoder: ${e.message}") }
        try { decoderSession?.close() } catch (e: Exception) { Log.w(TAG, "close decoder: ${e.message}") }
        encoderSession = null
        decoderSession = null
        env = null
        tokenizer = null
    }
}

/**
 * Compact open-addressing `Long -> Int` hash map to keep NLLB-200's 256K BPE merge table
 * under ~6 MB on mobile devices instead of boxing hundreds of thousands of HashMap entries.
 */
internal class PrimitiveLongIntMap(initialCapacity: Int) {
    private var capacity: Int
    private var keys: LongArray
    private var values: IntArray
    private var used: BooleanArray
    private var mask: Int
    var size: Int = 0
        private set

    init {
        var cap = 16
        val target = (initialCapacity * 2).coerceAtLeast(16)
        while (cap < target) cap = cap shl 1
        capacity = cap
        mask = cap - 1
        keys = LongArray(cap)
        values = IntArray(cap)
        used = BooleanArray(cap)
    }

    private fun hash(key: Long): Int {
        var x = key xor (key ushr 33)
        x *= -0xae502812aa7333L
        x = x xor (x ushr 33)
        x *= -0x3b314601e57a13adL
        x = x xor (x ushr 33)
        return x.toInt() and mask
    }

    fun putIfAbsent(key: Long, value: Int) {
        if ((size + 1) * 2 >= capacity) rehash(capacity shl 1)
        var idx = hash(key)
        while (used[idx]) {
            if (keys[idx] == key) return
            idx = (idx + 1) and mask
        }
        used[idx] = true
        keys[idx] = key
        values[idx] = value
        size++
    }

    fun getOrDefault(key: Long, defaultValue: Int): Int {
        var idx = hash(key)
        while (used[idx]) {
            if (keys[idx] == key) return values[idx]
            idx = (idx + 1) and mask
        }
        return defaultValue
    }

    private fun rehash(newCap: Int) {
        val oldKeys = keys
        val oldVals = values
        val oldUsed = used
        capacity = newCap
        mask = newCap - 1
        keys = LongArray(newCap)
        values = IntArray(newCap)
        used = BooleanArray(newCap)
        size = 0
        for (i in oldUsed.indices) {
            if (oldUsed[i]) putIfAbsent(oldKeys[i], oldVals[i])
        }
    }
}

/**
 * Low-RAM streaming HuggingFace `tokenizer.json` BPE tokenizer for `Xenova/nllb-200-distilled-600M`.
 * Supports Metaspace (`▁`) normalization, language-tag prefixing, and fast packed-ID BPE merges.
 */
internal class NllbBpeTokenizer(
    private val idToToken: Array<String>,
    private val tokenToId: HashMap<String, Int>,
    private val mergeRanks: PrimitiveLongIntMap,
    private val eosId: Int,
    private val unkId: Int,
    private val padId: Int
) {
    companion object {
        private const val TAG = "NllbBpeTokenizer"
        private const val METASPACE = '▁'

        private fun packPair(a: Int, b: Int): Long =
            (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

        fun fromTokenizerJson(file: File, eosId: Int, unkId: Int, padId: Int): NllbBpeTokenizer {
            val tokenToId = HashMap<String, Int>(262_144)
            var maxId = maxOf(eosId, unkId, padId, 256_205)
            val pendingMerges = ArrayList<Pair<String, String>>(260_000)

            JsonReader(InputStreamReader(BufferedInputStream(FileInputStream(file), 64 * 1024), Charsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "model" -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "vocab" -> {
                                        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                                            reader.beginObject()
                                            while (reader.hasNext()) {
                                                val tok = reader.nextName()
                                                val id = reader.nextInt()
                                                tokenToId[tok] = id
                                                if (id > maxId) maxId = id
                                            }
                                            reader.endObject()
                                        } else {
                                            reader.skipValue()
                                        }
                                    }
                                    "merges" -> {
                                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                                            reader.beginArray()
                                            while (reader.hasNext()) {
                                                if (reader.peek() == JsonToken.STRING) {
                                                    val line = reader.nextString()
                                                    val sp = line.indexOf(' ')
                                                    if (sp > 0 && sp < line.lastIndex) {
                                                        pendingMerges.add(line.substring(0, sp) to line.substring(sp + 1))
                                                    }
                                                } else if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                                                    reader.beginArray()
                                                    val a = if (reader.hasNext()) reader.nextString() else ""
                                                    val b = if (reader.hasNext()) reader.nextString() else ""
                                                    while (reader.hasNext()) reader.skipValue()
                                                    reader.endArray()
                                                    if (a.isNotEmpty() && b.isNotEmpty()) {
                                                        pendingMerges.add(a to b)
                                                    }
                                                } else {
                                                    reader.skipValue()
                                                }
                                            }
                                            reader.endArray()
                                        } else {
                                            reader.skipValue()
                                        }
                                    }
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                        }
                        "added_tokens" -> {
                            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                                reader.beginArray()
                                while (reader.hasNext()) {
                                    reader.beginObject()
                                    var id = -1
                                    var content: String? = null
                                    while (reader.hasNext()) {
                                        when (reader.nextName()) {
                                            "id" -> id = reader.nextInt()
                                            "content" -> content = reader.nextString()
                                            else -> reader.skipValue()
                                        }
                                    }
                                    reader.endObject()
                                    if (id >= 0 && content != null) {
                                        tokenToId[content] = id
                                        if (id > maxId) maxId = id
                                    }
                                }
                                reader.endArray()
                            } else {
                                reader.skipValue()
                            }
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }

            val idToToken = Array(maxId + 1) { "" }
            for ((tok, id) in tokenToId) {
                if (id in idToToken.indices) idToToken[id] = tok
            }

            val mergeRanks = PrimitiveLongIntMap(pendingMerges.size.coerceAtLeast(16))
            for ((rank, pair) in pendingMerges.withIndex()) {
                val idA = tokenToId[pair.first] ?: continue
                val idB = tokenToId[pair.second] ?: continue
                mergeRanks.putIfAbsent(packPair(idA, idB), rank)
            }
            pendingMerges.clear()

            Log.i(TAG, "Loaded NLLB BPE tokenizer (vocab=${tokenToId.size}, merges=${mergeRanks.size})")
            return NllbBpeTokenizer(
                idToToken = idToToken,
                tokenToId = tokenToId,
                mergeRanks = mergeRanks,
                eosId = eosId,
                unkId = unkId,
                padId = padId
            )
        }
    }

    fun encode(text: String, srcLangTokenId: Long, maxTokens: Int): LongArray {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return longArrayOf(srcLangTokenId, eosId.toLong())

        val normalized = METASPACE + cleaned.replace(' ', METASPACE)
        val rawIds = ArrayList<Int>(normalized.length)
        var i = 0
        while (i < normalized.length) {
            val cp = normalized.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            rawIds.add(tokenToId[charStr] ?: unkId)
            i += Character.charCount(cp)
        }

        // Iterative lowest-rank BPE merge using packed ID lookup
        var symbols = rawIds
        while (symbols.size >= 2) {
            var bestRank = Int.MAX_VALUE
            var bestMergedId = -1
            var bestA = -1
            var bestB = -1

            for (k in 0 until symbols.size - 1) {
                val a = symbols[k]
                val b = symbols[k + 1]
                val rank = mergeRanks.getOrDefault(packPair(a, b), Int.MAX_VALUE)
                if (rank < bestRank && a in idToToken.indices && b in idToToken.indices) {
                    val mergedId = tokenToId[idToToken[a] + idToToken[b]]
                    if (mergedId != null) {
                        bestRank = rank
                        bestMergedId = mergedId
                        bestA = a
                        bestB = b
                    }
                }
            }

            if (bestMergedId < 0) break

            val next = ArrayList<Int>(symbols.size)
            var idx = 0
            while (idx < symbols.size) {
                if (idx < symbols.size - 1 && symbols[idx] == bestA && symbols[idx + 1] == bestB) {
                    next.add(bestMergedId)
                    idx += 2
                } else {
                    next.add(symbols[idx])
                    idx++
                }
            }
            symbols = next
        }

        val maxBody = (maxTokens - 2).coerceAtLeast(1)
        val bodyCount = minOf(symbols.size, maxBody)
        return LongArray(bodyCount + 2) { pos ->
            when {
                pos == 0 -> srcLangTokenId
                pos <= bodyCount -> symbols[pos - 1].toLong()
                else -> eosId.toLong()
            }
        }
    }

    fun decode(ids: List<Int>): String {
        val sb = StringBuilder()
        for (id in ids) {
            if (id < 0 || id >= idToToken.size || id == eosId || id == padId || id == 0) continue
            val tok = idToToken[id]
            // Skip NLLB special/language tags (e.g., rus_Cyrl, eng_Latn, <unk>)
            if (tok == "<pad>" || tok == "</s>" || tok == "<s>" || tok == "<unk>") continue
            if (id >= 256_000) continue
            sb.append(tok)
        }
        return sb.toString()
            .replace(METASPACE, ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

/**
 * Low-memory streaming audio extractor producing a temporary 16 kHz mono PCM16 WAV file
 * from either the project's video URI or a selected voice track's recorded segments.
 */
object SubtitleAudioExtractor {
    private const val TARGET_RATE = 16_000

    suspend fun extractToTempWav(
        context: Context,
        projectId: Long,
        videoUriString: String,
        trackId: Long,
        trackSegments: List<DubSegmentEntity>,
        durationMs: Long,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val tmpDir = File(context.cacheDir, "subtitles").apply { mkdirs() }
        val outWav = File(tmpDir, "tmp_stt_${projectId}_${System.currentTimeMillis()}.wav")

        if (trackId != 0L) {
            extractFromVoiceSegments(outWav, trackSegments, durationMs, onProgress)
        } else {
            extractFromVideoUri(context, Uri.parse(videoUriString), outWav, onProgress)
        }
        outWav
    }

    private suspend fun extractFromVoiceSegments(
        outWav: File,
        segments: List<DubSegmentEntity>,
        durationMs: Long,
        onProgress: (Float) -> Unit
    ) {
        val usable = segments.filter { !it.isMuted && File(it.effectiveAudioFilePath()).exists() }
        if (usable.isEmpty()) {
            throw SubtitleEngineException(
                SubtitleErrorCode.AUDIO_EXTRACT_FAILED,
                "На выбранной дорожке нет активных дублей для распознавания."
            )
        }
        val maxEndMs = usable.maxOfOrNull { it.endTimeMs } ?: durationMs
        val clampedDurationMs = maxEndMs.coerceIn(500L, 1_800_000L)
        val totalSamples = ((clampedDurationMs * TARGET_RATE) / 1000L).toInt()
        val mix = FloatArray(totalSamples)

        usable.forEachIndexed { idx, seg ->
            currentCoroutineContext().ensureActive()
            val wav = AudioDspUtils.readWavMono(File(seg.effectiveAudioFilePath()))
            val resampled = AudioDspUtils.resampleMono(wav.samples, wav.sampleRate, TARGET_RATE)
            val startIdx = ((seg.startTimeMs * TARGET_RATE) / 1000L).toInt().coerceIn(0, totalSamples - 1)
            val copyLen = minOf(resampled.size, totalSamples - startIdx)
            for (i in 0 until copyLen) {
                mix[startIdx + i] = (mix[startIdx + i] + resampled[i] * seg.gain).coerceIn(-1f, 1f)
            }
            onProgress((idx + 1).toFloat() / usable.size.toFloat())
        }
        AudioDspUtils.writeWavMono(outWav, mix, TARGET_RATE)
    }

    private suspend fun extractFromVideoUri(
        context: Context,
        uri: Uri,
        outWav: File,
        onProgress: (Float) -> Unit
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var fos: BufferedOutputStream? = null
        var dataBytesWritten = 0L

        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    format = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || format == null) {
                throw SubtitleEngineException(
                    SubtitleErrorCode.AUDIO_EXTRACT_FAILED,
                    "В видео не найдена аудиодорожка."
                )
            }
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            val srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else 1L

            extractor.selectTrack(audioTrackIdx)
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            fos = BufferedOutputStream(FileOutputStream(outWav), 32 * 1024)
            fos.write(ByteArray(44))

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var resampleCursor = 0.0
            val rateStep = srcRate.toDouble() / TARGET_RATE.toDouble()
            val outBuf = ByteArray(2)

            while (!outputDone) {
                currentCoroutineContext().ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                                onProgress((pts.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.98f))
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx >= 0) {
                    val decoded = codec.getOutputBuffer(outIdx)
                    if (decoded != null && info.size > 0) {
                        decoded.position(info.offset)
                        decoded.limit(info.offset + info.size)
                        val shortBuf = decoded.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalFrames = shortBuf.remaining() / srcChannels
                        if (totalFrames > 0) {
                            while (resampleCursor < totalFrames) {
                                val frame = resampleCursor.toInt()
                                var sum = 0
                                val base = frame * srcChannels
                                for (ch in 0 until srcChannels) {
                                    sum += shortBuf.get(base + ch).toInt()
                                }
                                val mono = (sum / srcChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                                outBuf[0] = (mono and 0xFF).toByte()
                                outBuf[1] = ((mono shr 8) and 0xFF).toByte()
                                fos.write(outBuf)
                                dataBytesWritten += 2L
                                resampleCursor += rateStep
                            }
                            resampleCursor -= totalFrames.toDouble()
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
            fos.flush()
            fos.close()
            fos = null

            patchWavHeader(outWav, dataBytesWritten, TARGET_RATE, 1, 16)
            onProgress(1f)
        } catch (e: SubtitleEngineException) {
            throw e
        } catch (e: Exception) {
            throw SubtitleEngineException(
                SubtitleErrorCode.AUDIO_EXTRACT_FAILED,
                "Не удалось извлечь аудио из видео: ${e.message}",
                e
            )
        } finally {
            try { fos?.close() } catch (_: Exception) {}
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun patchWavHeader(file: File, dataLen: Long, sampleRate: Int, channels: Int, bitsPerSample: Int) {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36L + dataLen).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataLen.toInt())
        }.array()
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header)
        }
    }
}
