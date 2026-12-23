package com.example.audio

import java.io.File

/**
 * Pipeline stage emitted to the UI while RVC v2 offline conversion runs.
 */
enum class RvcStage(val labelKey: String) {
    PREPARING("rvc_stage_preparing"),
    EXTRACTING_F0("rvc_stage_f0"),
    SYNTHESIZING("rvc_stage_synthesizing"),
    STITCHING("rvc_stage_stitching")
}

/**
 * Kind of ONNX file stored locally for RVC v2 inference.
 */
enum class RvcModelKind {
    ENCODER,
    RMVPE,
    DTLN,
    VOICE
}

/**
 * Metadata for a discovered local `.onnx` file.
 */
data class RvcModelInfo(
    val name: String,
    val displayName: String,
    val file: File,
    val sizeBytes: Long,
    val kind: RvcModelKind
) {
    val sizeMb: Float get() = sizeBytes / (1024f * 1024f)
}

/**
 * Snapshot of all local models discovered in DubMix's offline folders
 * (`files/rvc_models/base` and `files/rvc_models/voices`).
 */
data class RvcModelInventory(
    val encoder: RvcModelInfo? = null,
    val rmvpe: RvcModelInfo? = null,
    val voices: List<RvcModelInfo> = emptyList(),
    val dtlnFiles: List<String> = emptyList(),
    val primaryRootDir: File? = null,
    val externalRootDir: File? = null
) {
    val isReadyToConvert: Boolean get() = encoder != null && voices.isNotEmpty()
    val hasRmvpe: Boolean get() = rmvpe != null
    val hasDtln: Boolean get() = dtlnFiles.size >= 2
}

/**
 * User-configurable parameters for an offline RVC v2 conversion job.
 */
data class RvcConversionConfig(
    val voiceModelFile: File,
    val encoderModelFile: File,
    val rmvpeModelFile: File? = null,
    /** Pitch shift in semitones (-12..+12). Applied directly to F0 to preserve intonation/emotions. */
    val pitchShiftSemitones: Int = 0,
    /** Chunk length in seconds for memory-safe inference on 4-6 GB RAM devices (3.0..5.0s). */
    val chunkDurationSec: Float = 4.0f,
    /** Overlap between consecutive chunks in milliseconds (150..250 ms) for smooth crossfading. */
    val overlapMs: Int = 200,
    /** Optional speaker ID index for multi-speaker RVC v2 models (`ds` tensor). */
    val speakerId: Long = 0L,
    /** Match RMS loudness of the converted voice to the original take and apply soft limiter. */
    val matchLoudness: Boolean = true,
    /** Prefer NNAPI execution provider if supported by the device (falls back safely to CPU). */
    val preferHardwareAccel: Boolean = false
)

/**
 * Progress snapshot delivered on background thread / collected via StateFlow.
 */
data class RvcConversionProgress(
    /** Progress in 0f..1f (0..100%). */
    val progress: Float,
    val stage: RvcStage,
    val chunkIndex: Int = 0,
    val totalChunks: Int = 0,
    val usedRmvpe: Boolean = false
)

/**
 * Output of a completed offline RVC v2 conversion.
 */
data class RvcConversionResult(
    val outputFile: File,
    val voiceModelName: String,
    val pitchShiftSemitones: Int,
    val sampleRate: Int,
    val durationMs: Long,
    val waveformPeaks: List<Float>,
    val usedRmvpe: Boolean,
    val totalChunks: Int
)

/**
 * Typed error codes with localized user-facing Russian/English messages.
 */
enum class RvcErrorCode {
    MISSING_ENCODER,
    MISSING_VOICE_MODEL,
    OUT_OF_MEMORY,
    MODEL_INCOMPATIBLE,
    AUDIO_READ_ERROR,
    IMPORT_ERROR,
    INTERNAL_ERROR
}

class RvcConversionException(
    val code: RvcErrorCode,
    override val message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * UI state holder for the RVC Voice Conversion modal and timeline progress feedback.
 */
data class RvcUiState(
    val segmentId: Long? = null,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val stage: RvcStage = RvcStage.PREPARING,
    val chunkIndex: Int = 0,
    val totalChunks: Int = 0,
    val usedRmvpe: Boolean = false,
    val inventory: RvcModelInventory = RvcModelInventory(),
    val isImportingModel: Boolean = false,
    val importStatusText: String? = null,
    val lastImportMessage: String? = null,
    val error: String? = null
)

/**
 * Clean bridge contract decoupling UI (Compose / optional WebView JS bridge) from the native ONNX engine.
 */
interface RvcConverterBridge {
    fun scanModels(): RvcModelInventory
    suspend fun convertSegmentAudio(
        segmentId: Long,
        sourceOriginalWav: File,
        config: RvcConversionConfig,
        onProgress: (RvcConversionProgress) -> Unit
    ): RvcConversionResult
}
