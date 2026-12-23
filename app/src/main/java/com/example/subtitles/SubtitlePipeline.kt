package com.example.subtitles

import android.content.Context
import android.util.Log
import com.example.data.entity.DubSegmentEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class SubtitlePipelineUpdate(
    val stage: SubtitlePipelineStage,
    val progress: Float,
    val stepIndex: Int,
    val totalSteps: Int,
    val statusMessage: String,
    val warningMessage: String? = null,
    val detectedLang: SubtitleSourceLang? = null,
    val isSttLoaded: Boolean = false,
    val isTranslatorLoaded: Boolean = false,
    val cues: List<SubtitleCue>? = null
)

/**
 * Sequential offline subtitle pipeline with strict RAM management:
 * - Never keeps Whisper Base STT and NLLB-200 translator ONNX sessions loaded simultaneously.
 * - Always releases the active session in `finally` + hints GC before loading the next stage.
 * - Translates in small batches (5–10 lines) preserving order, line count, and existing text on errors.
 */
class SubtitlePipeline(
    private val context: Context,
    private val sttEngine: LocalSttEngine = WhisperBasePackSttEngine(context),
    private val translationEngine: LocalTranslationEngine = NllbPackTranslationEngine(context),
    private val batchSize: Int = 6
) {
    companion object {
        private const val TAG = "SubtitlePipeline"
    }

    private val mutex = Mutex()
    private val safeBatchSize: Int = batchSize.coerceIn(5, 10)

    fun packStatus(): SubtitlePackStatus = SubtitlePackManager.getPackStatus(context)

    suspend fun releaseAll() = mutex.withLock {
        ensureSttUnloaded()
        ensureTranslatorUnloaded()
    }

    suspend fun runSttOnly(
        projectId: Long,
        videoUriString: String,
        trackId: Long,
        trackSegments: List<DubSegmentEntity>,
        durationMs: Long,
        sourceLang: SubtitleSourceLang,
        onUpdate: (SubtitlePipelineUpdate) -> Unit
    ): Pair<List<SubtitleCue>, SubtitleSourceLang?> = mutex.withLock {
        runSttInternal(
            projectId = projectId,
            videoUriString = videoUriString,
            trackId = trackId,
            trackSegments = trackSegments,
            durationMs = durationMs,
            sourceLang = sourceLang,
            stepIndex = 1,
            totalSteps = 1,
            onUpdate = onUpdate
        )
    }

    suspend fun runTranslateOnly(
        projectId: Long,
        existingCues: List<SubtitleCue>,
        sourceLang: SubtitleSourceLang,
        onUpdate: (SubtitlePipelineUpdate) -> Unit
    ): List<SubtitleCue> = mutex.withLock {
        runTranslateInternal(
            projectId = projectId,
            sourceCues = existingCues,
            sourceLang = sourceLang,
            stepIndex = 1,
            totalSteps = 1,
            onUpdate = onUpdate
        )
    }

    suspend fun runBothSteps(
        projectId: Long,
        videoUriString: String,
        trackId: Long,
        trackSegments: List<DubSegmentEntity>,
        durationMs: Long,
        sourceLang: SubtitleSourceLang,
        onUpdate: (SubtitlePipelineUpdate) -> Unit
    ): List<SubtitleCue> = mutex.withLock {
        val (transcribed, detectedLang) = runSttInternal(
            projectId = projectId,
            videoUriString = videoUriString,
            trackId = trackId,
            trackSegments = trackSegments,
            durationMs = durationMs,
            sourceLang = sourceLang,
            stepIndex = 1,
            totalSteps = 2,
            onUpdate = onUpdate
        )
        currentCoroutineContext().ensureActive()

        if (transcribed.isEmpty()) {
            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.DONE,
                    progress = 1f,
                    stepIndex = 2,
                    totalSteps = 2,
                    statusMessage = "Речь не обнаружена — нечего переводить.",
                    detectedLang = detectedLang,
                    cues = transcribed
                )
            )
            return@withLock transcribed
        }

        // Release Whisper Base ONNX session before loading NLLB-200 translator to keep peak RAM low
        ensureSttUnloaded()

        val langForTranslator = if (sourceLang == SubtitleSourceLang.AUTO) {
            detectedLang ?: SubtitleSourceLang.AUTO
        } else {
            sourceLang
        }

        if (langForTranslator == SubtitleSourceLang.RU) {
            val copied = transcribed.map { it.copy(translatedRu = it.sourceText) }
            SubtitleStore.saveCues(context, projectId, copied)
            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.DONE,
                    progress = 1f,
                    stepIndex = 2,
                    totalSteps = 2,
                    statusMessage = "Определён русский язык — перевод не требуется (${copied.size} строк).",
                    detectedLang = langForTranslator,
                    cues = copied
                )
            )
            return@withLock copied
        }

        runTranslateInternal(
            projectId = projectId,
            sourceCues = transcribed,
            sourceLang = langForTranslator,
            stepIndex = 2,
            totalSteps = 2,
            onUpdate = onUpdate
        )
    }

    private suspend fun runSttInternal(
        projectId: Long,
        videoUriString: String,
        trackId: Long,
        trackSegments: List<DubSegmentEntity>,
        durationMs: Long,
        sourceLang: SubtitleSourceLang,
        stepIndex: Int,
        totalSteps: Int,
        onUpdate: (SubtitlePipelineUpdate) -> Unit
    ): Pair<List<SubtitleCue>, SubtitleSourceLang?> = withContext(Dispatchers.Default) {
        ensureTranslatorUnloaded()

        var tempWav: File? = null
        var detected: SubtitleSourceLang? = if (sourceLang == SubtitleSourceLang.AUTO) null else sourceLang
        try {
            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.LOADING_STT,
                    progress = 0.04f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = "Загрузка Whisper Base (${sourceLang.shortLabel})..."
                )
            )
            sttEngine.load()
            currentCoroutineContext().ensureActive()

            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.EXTRACTING_AUDIO,
                    progress = 0.10f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = "Извлечение аудио (16 кГц моно)...",
                    isSttLoaded = true
                )
            )
            tempWav = SubtitleAudioExtractor.extractToTempWav(
                context = context,
                projectId = projectId,
                videoUriString = videoUriString,
                trackId = trackId,
                trackSegments = trackSegments,
                durationMs = durationMs,
                onProgress = { p ->
                    onUpdate(
                        SubtitlePipelineUpdate(
                            stage = SubtitlePipelineStage.EXTRACTING_AUDIO,
                            progress = 0.10f + p * 0.25f,
                            stepIndex = stepIndex,
                            totalSteps = totalSteps,
                            statusMessage = "Извлечение аудио: ${(p * 100).toInt()}%",
                            isSttLoaded = true
                        )
                    )
                }
            )
            currentCoroutineContext().ensureActive()

            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.TRANSCRIBING,
                    progress = 0.36f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = "Распознавание речи (Whisper Base)...",
                    isSttLoaded = true
                )
            )
            val cues = sttEngine.transcribe(
                audioWavFile = tempWav,
                trackId = trackId,
                sourceLang = sourceLang,
                onLangDetected = { lang ->
                    detected = lang
                    onUpdate(
                        SubtitlePipelineUpdate(
                            stage = SubtitlePipelineStage.TRANSCRIBING,
                            progress = 0.37f,
                            stepIndex = stepIndex,
                            totalSteps = totalSteps,
                            statusMessage = "Язык: ${lang.shortLabel} — распознавание...",
                            detectedLang = lang,
                            isSttLoaded = true
                        )
                    )
                },
                onProgress = { p ->
                    val langTag = detected?.shortLabel ?: sourceLang.shortLabel
                    onUpdate(
                        SubtitlePipelineUpdate(
                            stage = SubtitlePipelineStage.TRANSCRIBING,
                            progress = 0.36f + p * 0.56f,
                            stepIndex = stepIndex,
                            totalSteps = totalSteps,
                            statusMessage = "Распознавание ($langTag): ${(p * 100).toInt()}%",
                            detectedLang = detected,
                            isSttLoaded = true
                        )
                    )
                }
            )
            currentCoroutineContext().ensureActive()

            SubtitleStore.saveCues(context, projectId, cues)
            onUpdate(
                SubtitlePipelineUpdate(
                    stage = if (stepIndex == totalSteps) SubtitlePipelineStage.DONE else SubtitlePipelineStage.UNLOADING_STT,
                    progress = if (stepIndex == totalSteps) 1f else 0.96f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = if (cues.isEmpty()) {
                        "Речь не распознана. Попробуйте «Импорт SRT» или «+ Строка»."
                    } else {
                        val langSuffix = detected?.let { " • ${it.shortLabel}" }.orEmpty()
                        "Распознано сегментов: ${cues.size}$langSuffix."
                    },
                    detectedLang = detected,
                    isSttLoaded = false,
                    cues = cues
                )
            )
            cues to detected
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            ensureSttUnloaded()
            try {
                if (tempWav != null && tempWav.exists()) tempWav.delete()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun runTranslateInternal(
        projectId: Long,
        sourceCues: List<SubtitleCue>,
        sourceLang: SubtitleSourceLang,
        stepIndex: Int,
        totalSteps: Int,
        onUpdate: (SubtitlePipelineUpdate) -> Unit
    ): List<SubtitleCue> = withContext(Dispatchers.Default) {
        if (sourceCues.isEmpty()) return@withContext sourceCues

        ensureSttUnloaded()

        val effectiveSrc = if (sourceLang == SubtitleSourceLang.AUTO) {
            SubtitleLangDetector.detectFromLines(sourceCues.map { it.sourceText })
        } else {
            sourceLang
        }

        if (effectiveSrc == SubtitleSourceLang.RU) {
            val copied = sourceCues.map {
                if (it.translatedRu.isBlank()) it.copy(translatedRu = it.sourceText) else it
            }
            SubtitleStore.saveCues(context, projectId, copied)
            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.DONE,
                    progress = 1f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = "Текст уже на русском языке (${copied.size} строк).",
                    detectedLang = effectiveSrc,
                    isTranslatorLoaded = false,
                    cues = copied
                )
            )
            return@withContext copied
        }

        val updated = sourceCues.toMutableList()
        var failedBatchCount = 0
        var keptOldLineCount = 0
        var lastErrorDetail: String? = null

        try {
            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.LOADING_TRANSLATOR,
                    progress = 0.08f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = "Загрузка NLLB-200 (${effectiveSrc.shortLabel} → RU)...",
                    detectedLang = effectiveSrc,
                    isSttLoaded = false
                )
            )
            translationEngine.load()
            currentCoroutineContext().ensureActive()

            val totalBatches = ((updated.size + safeBatchSize - 1) / safeBatchSize).coerceAtLeast(1)
            for (batchIdx in 0 until totalBatches) {
                currentCoroutineContext().ensureActive()
                val start = batchIdx * safeBatchSize
                val end = minOf(start + safeBatchSize, updated.size)
                val slice = updated.subList(start, end)
                val inputLines = slice.map { it.sourceText }

                onUpdate(
                    SubtitlePipelineUpdate(
                        stage = SubtitlePipelineStage.TRANSLATING,
                        progress = 0.14f + (batchIdx.toFloat() / totalBatches.toFloat()) * 0.80f,
                        stepIndex = stepIndex,
                        totalSteps = totalSteps,
                        statusMessage = "Перевод ${effectiveSrc.shortLabel}→RU: батч ${batchIdx + 1}/$totalBatches (${start + 1}–$end из ${updated.size})...",
                        detectedLang = effectiveSrc,
                        isTranslatorLoaded = true
                    )
                )

                val translatedBatch = try {
                    translationEngine.translateBatch(inputLines, sourceLang = effectiveSrc, targetLang = "ru")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    failedBatchCount++
                    lastErrorDetail = e.message ?: "Ошибка перевода батча"
                    Log.w(TAG, "Batch ${batchIdx + 1} failed, keeping previous text: $lastErrorDetail")
                    null
                }

                if (translatedBatch == null) {
                    continue
                }
                if (translatedBatch.size != slice.size) {
                    failedBatchCount++
                    lastErrorDetail = "Батч ${batchIdx + 1}: ожидалось ${slice.size} строк, получено ${translatedBatch.size}. Старый текст сохранён."
                    Log.w(TAG, lastErrorDetail)
                    continue
                }

                for (i in slice.indices) {
                    val cue = slice[i]
                    val candidate = translatedBatch[i].trim()
                    if (cue.sourceText.isNotBlank() && candidate.isEmpty()) {
                        keptOldLineCount++
                    } else if (cue.sourceText.isNotBlank()) {
                        updated[start + i] = cue.copy(translatedRu = candidate)
                    }
                }

                SubtitleStore.saveCues(context, projectId, updated)
                onUpdate(
                    SubtitlePipelineUpdate(
                        stage = SubtitlePipelineStage.TRANSLATING,
                        progress = 0.14f + ((batchIdx + 1).toFloat() / totalBatches.toFloat()) * 0.80f,
                        stepIndex = stepIndex,
                        totalSteps = totalSteps,
                        statusMessage = "Переведено ${end}/${updated.size} строк (${effectiveSrc.shortLabel} → RU)",
                        detectedLang = effectiveSrc,
                        isTranslatorLoaded = true,
                        cues = updated.toList()
                    )
                )
            }

            val warning = buildString {
                if (failedBatchCount > 0) {
                    append("Ошибок батчей: $failedBatchCount")
                    if (!lastErrorDetail.isNullOrBlank()) append(" ($lastErrorDetail)")
                }
                if (keptOldLineCount > 0) {
                    if (isNotEmpty()) append(" • ")
                    append("Пустых строк пропущено (сохранён старый текст): $keptOldLineCount")
                }
            }.ifBlank { null }

            onUpdate(
                SubtitlePipelineUpdate(
                    stage = SubtitlePipelineStage.DONE,
                    progress = 1f,
                    stepIndex = stepIndex,
                    totalSteps = totalSteps,
                    statusMessage = if (warning == null) {
                        "Перевод завершён (${updated.size} строк, ${effectiveSrc.shortLabel} → RU)."
                    } else {
                        "Перевод завершён с предупреждениями."
                    },
                    warningMessage = warning,
                    detectedLang = effectiveSrc,
                    isTranslatorLoaded = false,
                    cues = updated.toList()
                )
            )
            updated.toList()
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            ensureTranslatorUnloaded()
        }
    }

    private suspend fun ensureSttUnloaded() {
        try {
            if (sttEngine.isLoaded) {
                sttEngine.release()
                System.gc()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release STT: ${e.message}")
        }
    }

    private suspend fun ensureTranslatorUnloaded() {
        try {
            if (translationEngine.isLoaded) {
                translationEngine.release()
                System.gc()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release translator: ${e.message}")
        }
    }
}
