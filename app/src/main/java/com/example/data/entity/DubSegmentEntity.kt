package com.example.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "segments")
data class DubSegmentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val projectId: Long,
    val trackId: Long = 0L,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val trimStartMs: Long = 0L,
    val rawStartMs: Long = 0L,
    val rawDurationMs: Long = 0L,
    val trimStartOffsetMs: Long = 0L,
    val trimEndOffsetMs: Long = 0L,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val audioFilePath: String,
    val presetType: String = "Normal",
    val isMuted: Boolean = false,
    val gain: Float = 1.0f,
    val waveform: String = "",
    // --- Non-destructive offline voice processing & A/B version fields (v7) ---
    val originalAudioFilePath: String = "",
    val originalWaveform: String = "",
    val processedAudioFilePath: String = "",
    val processedWaveform: String = "",
    val denoiseEnabled: Boolean = false,
    val voicePreset: String = "original",
    val presetIntensity: Float = 1.0f,
    val isProcessedActive: Boolean = false,
    val processingEngine: String = ""
) {
    /**
     * Effective physical start of the un-trimmed recording/file on the timeline.
     */
    fun effectiveRawStartMs(): Long =
        if (rawDurationMs > 0L) rawStartMs else (startTimeMs - trimStartMs).coerceAtLeast(0L)

    /**
     * Effective physical duration of the un-trimmed audio file.
     */
    fun effectiveRawDurationMs(): Long =
        if (rawDurationMs > 0L) rawDurationMs else ((endTimeMs - startTimeMs) + trimStartMs).coerceAtLeast(200L)

    /**
     * Effective physical end of the un-trimmed audio file on the timeline.
     */
    fun effectiveRawEndMs(): Long = effectiveRawStartMs() + effectiveRawDurationMs()

    /**
     * Effective head trim offset in ms.
     */
    fun effectiveTrimStartOffsetMs(): Long =
        if (rawDurationMs > 0L) trimStartOffsetMs.coerceAtLeast(0L) else trimStartMs.coerceAtLeast(0L)

    /**
     * Effective tail trim offset in ms.
     */
    fun effectiveTrimEndOffsetMs(): Long =
        if (rawDurationMs > 0L) trimEndOffsetMs.coerceAtLeast(0L) else 0L

    /** Always points to the untouched original recorded file. */
    fun effectiveOriginalAudioPath(): String =
        originalAudioFilePath.ifBlank { audioFilePath }

    /** Always points to the untouched original waveform string. */
    fun effectiveOriginalWaveform(): String =
        originalWaveform.ifBlank { waveform }

    /** Active file used by preview playback and final MP4 export (supports instant A/B toggle). */
    fun effectiveAudioFilePath(): String =
        if (isProcessedActive && processedAudioFilePath.isNotBlank()) processedAudioFilePath
        else effectiveOriginalAudioPath()

    /** Active waveform displayed on the timeline (supports instant A/B toggle). */
    fun effectiveWaveform(): String =
        if (isProcessedActive && processedWaveform.isNotBlank()) processedWaveform
        else effectiveOriginalWaveform()

    fun hasProcessedVersion(): Boolean = processedAudioFilePath.isNotBlank()
}
