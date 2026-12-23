package com.example.audio

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 100% Offline RVC v2 (ONNX) Speech-to-Speech Voice Conversion engine for DubMix.
 *
 * Reuses the app's existing ONNX Runtime Android singleton (`OrtEnvironment.getEnvironment()`)
 * and processes audio strictly locally from internal/app-specific storage with zero network access.
 *
 * Pipeline per chunk (memory-safe for 4–6 GB RAM phones):
 * 1. Resample clip mono PCM -> 16 kHz Float32.
 * 2. Slice into 3–5s chunks (default 4.0s) with 150–250 ms overlap (default 200 ms).
 * 3. `contentvec.onnx` / `hubert_base.onnx`:
 *      - Input : `[1, samples]` (or `[1, 1, samples]`) Float32 @ 16 kHz
 *      - Output: `[1, T_hubert, D]` Float32 (D = 768 for RVC v2, 256 for v1) at 50 Hz
 *      - Upsampled 2x -> `[1, T_hubert * 2, D]` to match RVC's 100 Hz hop size (160 samples).
 * 4. `rmvpe.onnx` (optional; falls back cleanly to built-in pure-Kotlin YIN F0):
 *      - Outputs continuous F0 curve (Hz) at 100 Hz preserving emotions, pauses, whispers & shouts.
 *      - Applies semitone transpose (`-12..+12`) directly to voiced F0 values (`f0 > 0`).
 *      - Quantizes coarse pitch bins `1..255` (Int64) on the mel scale.
 * 5. `<voice_name>.onnx` (RVC v2 Synth, FP16/INT8 recommended):
 *      - `phone`         : `[1, T, D]` Float32 (interpolated ContentVec/HuBERT features)
 *      - `phone_lengths` : `[1]` Int64 = `T`
 *      - `pitch`         : `[1, T]` Int64 (coarse mel-scale F0 bins `1..255`)
 *      - `pitchf`        : `[1, T]` Float32 (shifted continuous F0 in Hz)
 *      - `ds`            : `[1]` Int64 (speaker ID, usually `0`)
 *      - `rnd`           : `[1, 192, T]` Float32 (Gaussian noise for natural vocal texture)
 *      - Output          : `[1, 1, outSamples]` or `[1, outSamples]` Float32 @ 32/40/48 kHz
 * 6. Overlap-add stitch with raised-cosine (Hann) crossfade, resample back to EXACT original
 *    sample rate and sample count (0.0 ms drift vs. video timeline), optional RMS loudness match
 *    + soft limiter, and write non-destructively beside the untouched original WAV.
 */
class RvcVoiceConverter(private val context: Context) : RvcConverterBridge {

    companion object {
        private const val TAG = "RvcVoiceConverter"
        const val MODEL_SAMPLE_RATE = 16_000
        private const val RVC_NOISE_DIM = 192
        private const val RVC_HOP_SAMPLES = 160 // 100 Hz @ 16 kHz
    }

    override fun scanModels(): RvcModelInventory = RvcModelStore.scanModels(context)

    override suspend fun convertSegmentAudio(
        segmentId: Long,
        sourceOriginalWav: File,
        config: RvcConversionConfig,
        onProgress: (RvcConversionProgress) -> Unit
    ): RvcConversionResult = withContext(Dispatchers.Default) {
        validateFiles(sourceOriginalWav, config)

        val encoderFile = config.encoderModelFile
        val voiceFile = config.voiceModelFile
        val rmvpeFile = config.rmvpeModelFile?.takeIf { it.exists() && it.isFile }
        val chunkSec = config.chunkDurationSec.coerceIn(3.0f, 5.0f)
        val overlapMs = config.overlapMs.coerceIn(150, 250)

        onProgress(
            RvcConversionProgress(
                progress = 0.03f,
                stage = RvcStage.PREPARING,
                usedRmvpe = rmvpeFile != null
            )
        )

        // 1. Read untouched original mono WAV & resample to 16 kHz
        val wav = try {
            AudioDspUtils.readWavMono(sourceOriginalWav)
        } catch (e: Exception) {
            throw RvcConversionException(
                RvcErrorCode.AUDIO_READ_ERROR,
                "Не удалось прочитать исходный дубль: ${e.message ?: sourceOriginalWav.name}",
                e
            )
        }

        val originalSamples = wav.samples
        val originalRate = wav.sampleRate
        val originalCount = originalSamples.size
        if (originalCount < 160) {
            throw RvcConversionException(
                RvcErrorCode.AUDIO_READ_ERROR,
                "Исходный клип слишком короткий для замены голоса"
            )
        }

        val originalActiveRms = measureActiveRms(originalSamples)
        currentCoroutineContext().ensureActive()

        val audio16k = AudioDspUtils.resampleMono(
            input = originalSamples,
            fromRate = originalRate,
            toRate = MODEL_SAMPLE_RATE
        )
        val total16k = audio16k.size

        // 2. Plan overlapping chunks for memory-safe execution on 4–6 GB RAM phones
        val chunkLen = (chunkSec * MODEL_SAMPLE_RATE).toInt().coerceAtLeast(MODEL_SAMPLE_RATE * 2)
        val overlapLen = ((overlapMs / 1000f) * MODEL_SAMPLE_RATE).toInt().coerceIn(2400, chunkLen / 4)
        val hopLen = (chunkLen - overlapLen).coerceAtLeast(1600)
        val chunkStarts = buildChunkStarts(total16k, chunkLen, hopLen)
        val totalChunks = chunkStarts.size

        // 3. Create memory-safe file-backed (mmap/streaming) ONNX Runtime sessions
        val env = OrtEnvironment.getEnvironment()
        val sessionOpts = createOptimizedSessionOptions(config.preferHardwareAccel)

        var encoderSession: OrtSession? = null
        var rmvpeSession: OrtSession? = null
        var synthSession: OrtSession? = null
        var usedRmvpeAnywhere = false

        // Accumulate stitched chunks at project's original sample rate for zero double-resampling
        val stitched = FloatArray(originalCount)
        val weightSum = FloatArray(originalCount)

        try {
            // Passing absolute file path lets ORT native C++ map weights via mmap instead of duplicating them in JVM heap!
            encoderSession = env.createSession(encoderFile.absolutePath, sessionOpts)
            if (rmvpeFile != null) {
                rmvpeSession = try {
                    env.createSession(rmvpeFile.absolutePath, sessionOpts)
                } catch (e: OutOfMemoryError) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed to open rmvpe.onnx, continuing with built-in YIN F0: ${e.message}")
                    null
                }
            }
            synthSession = env.createSession(voiceFile.absolutePath, sessionOpts)

            val rng = Random(seed = segmentId xor voiceFile.name.hashCode().toLong())

            for ((chunkIdx, start16k) in chunkStarts.withIndex()) {
                currentCoroutineContext().ensureActive()

                val end16k = min(total16k, start16k + chunkLen)
                val actual16kLen = (end16k - start16k).coerceAtLeast(RVC_HOP_SAMPLES)
                val chunkAudio16k = FloatArray(actual16kLen)
                System.arraycopy(audio16k, start16k, chunkAudio16k, 0, min(actual16kLen, end16k - start16k))

                val chunkBase = 0.08f + (chunkIdx.toFloat() / totalChunks) * 0.78f
                val chunkSpan = 0.78f / totalChunks

                // --- Stage A: ContentVec / HuBERT speech content encoding ---
                onProgress(
                    RvcConversionProgress(
                        progress = chunkBase,
                        stage = RvcStage.PREPARING,
                        chunkIndex = chunkIdx + 1,
                        totalChunks = totalChunks,
                        usedRmvpe = rmvpeSession != null
                    )
                )
                val (hubert2x, hubertFrames2x, featDim) = runEncoder(env, encoderSession, chunkAudio16k)
                currentCoroutineContext().ensureActive()

                // --- Stage B: Emotion & pitch curve (F0) extraction + semitone shift ---
                onProgress(
                    RvcConversionProgress(
                        progress = chunkBase + chunkSpan * 0.30f,
                        stage = RvcStage.EXTRACTING_F0,
                        chunkIndex = chunkIdx + 1,
                        totalChunks = totalChunks,
                        usedRmvpe = rmvpeSession != null
                    )
                )
                val targetFrames = max(1, actual16kLen / RVC_HOP_SAMPLES)
                val (rawF0, chunkUsedRmvpe) = RvcPitchExtractor.extractF0(
                    env = env,
                    rmvpeSession = rmvpeSession,
                    audio16k = chunkAudio16k,
                    targetFrames = targetFrames
                )
                if (chunkUsedRmvpe) usedRmvpeAnywhere = true
                val shiftedF0 = RvcPitchExtractor.applyPitchShift(rawF0, config.pitchShiftSemitones)
                currentCoroutineContext().ensureActive()

                // Align encoder features and F0 frames cleanly
                val alignedFrames = min(hubertFrames2x, shiftedF0.size).coerceAtLeast(1)
                val phoneAligned = if (alignedFrames == hubertFrames2x) {
                    hubert2x
                } else {
                    hubert2x.copyOfRange(0, alignedFrames * featDim)
                }
                val f0Aligned = if (alignedFrames == shiftedF0.size) {
                    shiftedF0
                } else {
                    shiftedF0.copyOfRange(0, alignedFrames)
                }
                val coarsePitch = RvcPitchExtractor.quantizeF0Coarse(f0Aligned)

                // --- Stage C: RVC v2 Synth voice conversion ---
                onProgress(
                    RvcConversionProgress(
                        progress = chunkBase + chunkSpan * 0.55f,
                        stage = RvcStage.SYNTHESIZING,
                        chunkIndex = chunkIdx + 1,
                        totalChunks = totalChunks,
                        usedRmvpe = usedRmvpeAnywhere
                    )
                )
                val synthOutRaw = runSynth(
                    env = env,
                    session = synthSession,
                    phone = phoneAligned,
                    frames = alignedFrames,
                    featDim = featDim,
                    pitchCoarse = coarsePitch,
                    pitchF0 = f0Aligned,
                    speakerId = config.speakerId,
                    rng = rng
                )
                currentCoroutineContext().ensureActive()

                // Resample converted chunk back to exact project span at originalRate (auto-detects 32/40/48 kHz!)
                val dstStart = ((start16k.toLong() * originalCount.toLong()) / total16k.toLong()).toInt()
                    .coerceIn(0, originalCount - 1)
                val dstEnd = ((end16k.toLong() * originalCount.toLong()) / total16k.toLong()).toInt()
                    .coerceIn(dstStart + 1, originalCount)
                val dstLen = dstEnd - dstStart

                val inferredSynthRate = ((synthOutRaw.size.toDouble() * MODEL_SAMPLE_RATE) / actual16kLen)
                    .toInt().coerceIn(16_000, 96_000)
                val chunkOutProjectRate = AudioDspUtils.resampleMono(
                    input = synthOutRaw,
                    fromRate = inferredSynthRate,
                    toRate = originalRate,
                    targetLengthOverride = dstLen
                )

                // --- Stage D: Raised-cosine (Hann) overlap-add crossfade ---
                val fadeSamples = ((overlapLen.toLong() * originalCount.toLong()) / total16k.toLong()).toInt()
                    .coerceIn(0, dstLen / 2)
                val isFirst = chunkIdx == 0
                val isLast = chunkIdx == totalChunks - 1

                for (i in 0 until dstLen) {
                    var w = 1.0f
                    if (!isFirst && i < fadeSamples && fadeSamples > 0) {
                        val t = i.toFloat() / fadeSamples.toFloat()
                        w *= (0.5f * (1f - cos(PI.toFloat() * t)))
                    }
                    if (!isLast && i >= dstLen - fadeSamples && fadeSamples > 0) {
                        val t = (dstLen - 1 - i).toFloat() / fadeSamples.toFloat()
                        w *= (0.5f * (1f - cos(PI.toFloat() * t)))
                    }
                    val targetIdx = dstStart + i
                    stitched[targetIdx] += chunkOutProjectRate[i] * w
                    weightSum[targetIdx] += w
                }
            }

            // 4. Final normalization & stitching
            onProgress(
                RvcConversionProgress(
                    progress = 0.90f,
                    stage = RvcStage.STITCHING,
                    chunkIndex = totalChunks,
                    totalChunks = totalChunks,
                    usedRmvpe = usedRmvpeAnywhere
                )
            )
            currentCoroutineContext().ensureActive()

            for (i in 0 until originalCount) {
                if (weightSum[i] > 1e-5f) {
                    stitched[i] /= weightSum[i]
                }
            }

            // Optional RMS loudness matching against the original take + soft limiter
            if (config.matchLoudness) {
                val outRms = measureActiveRms(stitched)
                if (originalActiveRms > 0.005f && outRms > 0.002f) {
                    val gain = (originalActiveRms / outRms).coerceIn(0.35f, 3.2f)
                    for (i in stitched.indices) {
                        stitched[i] *= gain
                    }
                }
            }
            AudioDspUtils.applySoftLimiter(stitched, ceilingDb = -0.5f)

            // 5. Save non-destructively beside original (NEVER overwrites sourceOriginalWav!)
            val outDir = File(context.filesDir, "dubs/rvc").apply { mkdirs() }
            val safeVoiceSlug = voiceFile.nameWithoutExtension
                .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                .take(24)
            val outFile = File(outDir, "rvc_seg_${segmentId}_${safeVoiceSlug}_${System.currentTimeMillis()}.wav")
            AudioDspUtils.writeWavMono(outFile, stitched, originalRate)

            val peaks = AudioDspUtils.extractWaveformPeaks(stitched, targetCount = 48)
            val durationMs = ((originalCount.toLong() * 1000L) / originalRate.toLong()).coerceAtLeast(100L)

            onProgress(
                RvcConversionProgress(
                    progress = 1.0f,
                    stage = RvcStage.STITCHING,
                    chunkIndex = totalChunks,
                    totalChunks = totalChunks,
                    usedRmvpe = usedRmvpeAnywhere
                )
            )

            RvcConversionResult(
                outputFile = outFile,
                voiceModelName = voiceFile.nameWithoutExtension,
                pitchShiftSemitones = config.pitchShiftSemitones,
                sampleRate = originalRate,
                durationMs = durationMs,
                waveformPeaks = peaks,
                usedRmvpe = usedRmvpeAnywhere,
                totalChunks = totalChunks
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: RvcConversionException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw RvcConversionException(
                RvcErrorCode.OUT_OF_MEMORY,
                "Недостаточно оперативной памяти для RVC. Используйте INT8/FP16 модель или более короткий фрагмент.",
                e
            )
        } catch (e: Exception) {
            throw RvcConversionException(
                RvcErrorCode.MODEL_INCOMPATIBLE,
                "Ошибка ONNX-модели RVC: ${e.message ?: "несовместимый формат тензоров"}",
                e
            )
        } finally {
            try { synthSession?.close() } catch (_: Exception) {}
            try { rmvpeSession?.close() } catch (_: Exception) {}
            try { encoderSession?.close() } catch (_: Exception) {}
            try { sessionOpts.close() } catch (_: Exception) {}
        }
    }

    /**
     * Runs ContentVec / HuBERT ONNX encoder and applies standard RVC v2 2x temporal upsampling
     * (`50 Hz -> 100 Hz`) so features align 1:1 with the 160-sample F0 frame grid.
     */
    private fun runEncoder(
        env: OrtEnvironment,
        session: OrtSession,
        audio16k: FloatArray
    ): Triple<FloatArray, Int, Int> {
        val inName = session.inputNames.firstOrNull()
            ?: throw RvcConversionException(
                RvcErrorCode.MODEL_INCOMPATIBLE,
                "Энкодер ContentVec/HuBERT не содержит входных тензоров"
            )
        val inInfo = session.inputInfo[inName]?.info as? TensorInfo
        val rank = inInfo?.shape?.size ?: 2
        val inShape = if (rank == 3) {
            longArrayOf(1L, 1L, audio16k.size.toLong())
        } else {
            longArrayOf(1L, audio16k.size.toLong())
        }

        val inputs = mutableMapOf<String, OnnxTensor>()
        val tensorsToClose = mutableListOf<OnnxTensor>()
        return try {
            val wavTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(audio16k), inShape)
            tensorsToClose.add(wavTensor)
            inputs[inName] = wavTensor

            // Some HuBERT exports also accept an optional attention_mask or padding_mask tensor
            for (name in session.inputNames) {
                if (name == inName) continue
                val extraInfo = session.inputInfo[name]?.info as? TensorInfo ?: continue
                if (extraInfo.type == OnnxJavaType.INT64) {
                    val zeros = LongArray(audio16k.size)
                    val t = OnnxTensor.createTensor(env, LongBuffer.wrap(zeros), longArrayOf(1L, audio16k.size.toLong()))
                    tensorsToClose.add(t)
                    inputs[name] = t
                } else if (extraInfo.type == OnnxJavaType.FLOAT) {
                    val ones = FloatArray(audio16k.size) { 1f }
                    val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(ones), longArrayOf(1L, audio16k.size.toLong()))
                    tensorsToClose.add(t)
                    inputs[name] = t
                }
            }

            session.run(inputs).use { res ->
                val outTensor = res[0] as OnnxTensor
                val outShape = (outTensor.info as? TensorInfo)?.shape ?: longArrayOf()
                val buf = outTensor.floatBuffer
                val flat = FloatArray(buf.remaining())
                buf.get(flat)

                // Expected shape: [1, T_50hz, D] (D = 768 for RVC v2, 256 for v1)
                val t50: Int
                val dim: Int
                if (outShape.size == 3 && outShape[2] > 0) {
                    t50 = outShape[1].toInt().coerceAtLeast(1)
                    dim = outShape[2].toInt().coerceAtLeast(1)
                } else {
                    dim = 768
                    t50 = (flat.size / dim).coerceAtLeast(1)
                }

                // 2x repeat interpolation (standard RVC v2: 50 Hz -> 100 Hz)
                val t100 = t50 * 2
                val upsampled = FloatArray(t100 * dim)
                for (frame in 0 until t50) {
                    val srcOff = frame * dim
                    val dstOff0 = (frame * 2) * dim
                    val dstOff1 = (frame * 2 + 1) * dim
                    if (srcOff + dim <= flat.size) {
                        System.arraycopy(flat, srcOff, upsampled, dstOff0, dim)
                        System.arraycopy(flat, srcOff, upsampled, dstOff1, dim)
                    }
                }
                Triple(upsampled, t100, dim)
            }
        } finally {
            tensorsToClose.forEach { t -> try { t.close() } catch (_: Exception) {} }
        }
    }

    /**
     * Runs RVC v2 Synth ONNX model (`<voice_name>.onnx`) with dynamic input name matching.
     */
    private fun runSynth(
        env: OrtEnvironment,
        session: OrtSession,
        phone: FloatArray,
        frames: Int,
        featDim: Int,
        pitchCoarse: LongArray,
        pitchF0: FloatArray,
        speakerId: Long,
        rng: Random
    ): FloatArray {
        val inputs = mutableMapOf<String, OnnxTensor>()
        val tensorsToClose = mutableListOf<OnnxTensor>()

        return try {
            val names = session.inputNames
            for (name in names) {
                val lower = name.lowercase()
                val tensor: OnnxTensor? = when {
                    lower == "phone" || lower.contains("feats") || lower.contains("embed") -> {
                        OnnxTensor.createTensor(
                            env,
                            FloatBuffer.wrap(phone),
                            longArrayOf(1L, frames.toLong(), featDim.toLong())
                        )
                    }
                    lower == "phone_lengths" || lower.contains("length") -> {
                        OnnxTensor.createTensor(
                            env,
                            LongBuffer.wrap(longArrayOf(frames.toLong())),
                            longArrayOf(1L)
                        )
                    }
                    lower == "pitch" || (lower.contains("p_") && !lower.contains("f")) -> {
                        OnnxTensor.createTensor(
                            env,
                            LongBuffer.wrap(pitchCoarse),
                            longArrayOf(1L, frames.toLong())
                        )
                    }
                    lower == "pitchf" || lower == "f0" || lower.contains("pitch_f") -> {
                        OnnxTensor.createTensor(
                            env,
                            FloatBuffer.wrap(pitchF0),
                            longArrayOf(1L, frames.toLong())
                        )
                    }
                    lower == "ds" || lower == "sid" || lower.contains("speaker") -> {
                        OnnxTensor.createTensor(
                            env,
                            LongBuffer.wrap(longArrayOf(speakerId)),
                            longArrayOf(1L)
                        )
                    }
                    lower == "rnd" || lower.contains("noise") -> {
                        val noise = generateGaussianNoise(RVC_NOISE_DIM * frames, rng)
                        OnnxTensor.createTensor(
                            env,
                            FloatBuffer.wrap(noise),
                            longArrayOf(1L, RVC_NOISE_DIM.toLong(), frames.toLong())
                        )
                    }
                    else -> null
                }
                if (tensor != null) {
                    tensorsToClose.add(tensor)
                    inputs[name] = tensor
                }
            }

            if (inputs.isEmpty()) {
                throw RvcConversionException(
                    RvcErrorCode.MODEL_INCOMPATIBLE,
                    "В модели голоса не найдены стандартные входы RVC v2 (phone, pitch, pitchf, ds, rnd)"
                )
            }

            session.run(inputs).use { res ->
                val outTensor = res[0] as OnnxTensor
                val buf = outTensor.floatBuffer
                val audio = FloatArray(buf.remaining())
                buf.get(audio)
                for (i in audio.indices) {
                    val v = audio[i]
                    audio[i] = if (v.isFinite()) v.coerceIn(-1.5f, 1.5f) else 0f
                }
                audio
            }
        } finally {
            tensorsToClose.forEach { t -> try { t.close() } catch (_: Exception) {} }
        }
    }

    private fun createOptimizedSessionOptions(preferNnapi: Boolean): OrtSession.SessionOptions {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val threads = (cores - 1).coerceIn(2, 4)
        return OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            // Keep memory arena lean on 4–6 GB RAM Android devices
            setMemoryPatternOptimization(false)
            setCPUArenaAllocator(false)
            if (preferNnapi) {
                try {
                    addNnapi()
                } catch (e: Throwable) {
                    Log.w(TAG, "NNAPI unavailable on this device, using CPU: ${e.message}")
                }
            }
        }
    }

    private fun validateFiles(sourceOriginalWav: File, config: RvcConversionConfig) {
        if (!sourceOriginalWav.exists() || sourceOriginalWav.length() <= 44L) {
            throw RvcConversionException(
                RvcErrorCode.AUDIO_READ_ERROR,
                "Файл исходного дубля не найден: ${sourceOriginalWav.name}"
            )
        }
        if (!config.encoderModelFile.exists() || !config.encoderModelFile.isFile) {
            throw RvcConversionException(
                RvcErrorCode.MISSING_ENCODER,
                "Не найден базовый энкодер contentvec.onnx / hubert_base.onnx в папке rvc_models/base"
            )
        }
        if (!config.voiceModelFile.exists() || !config.voiceModelFile.isFile) {
            throw RvcConversionException(
                RvcErrorCode.MISSING_VOICE_MODEL,
                "Не найдена модель голоса: ${config.voiceModelFile.name}"
            )
        }
    }

    private fun buildChunkStarts(totalSamples: Int, chunkLen: Int, hopLen: Int): List<Int> {
        if (totalSamples <= chunkLen) return listOf(0)
        val starts = mutableListOf<Int>()
        var pos = 0
        while (pos < totalSamples) {
            starts.add(pos)
            if (pos + chunkLen >= totalSamples) break
            pos += hopLen
        }
        return starts
    }

    private fun generateGaussianNoise(size: Int, rng: Random): FloatArray {
        val out = FloatArray(size)
        var i = 0
        while (i < size) {
            val u1 = max(1e-7, rng.nextDouble())
            val u2 = rng.nextDouble()
            val mag = sqrt(-2.0 * ln(u1))
            val z0 = (mag * cos(2.0 * PI * u2)).toFloat()
            val z1 = (mag * sin(2.0 * PI * u2)).toFloat()
            out[i] = z0
            if (i + 1 < size) out[i + 1] = z1
            i += 2
        }
        return out
    }

    private fun measureActiveRms(samples: FloatArray): Float {
        var sumSq = 0.0
        var count = 0
        for (s in samples) {
            if (abs(s) > 0.008f) {
                sumSq += (s * s).toDouble()
                count++
            }
        }
        if (count < 64) return 0f
        return sqrt(sumSq / count).toFloat()
    }
}
