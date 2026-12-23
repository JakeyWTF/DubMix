package com.example.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlin.math.max

@Entity(tableName = "video_clips")
data class VideoClipEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val projectId: Long,
    val trackId: Long,
    val sourceUri: String,
    val rawDurationMs: Long,
    val startMs: Long = 0L,
    val trimStartOffsetMs: Long = 0L,
    val trimEndOffsetMs: Long = 0L,
    val isMuted: Boolean = false,
    val volume: Float = 1.0f,
    val opacity: Float = 1.0f,
    val scale: Float = 1.0f,
    val positionX: Float = 0.5f,
    val positionY: Float = 0.5f,
    val waveform: String = ""
) {
    fun safeRawDurationMs(): Long = max(200L, rawDurationMs)

    fun visibleDurationMs(): Long {
        val raw = safeRawDurationMs()
        val trimStart = trimStartOffsetMs.coerceIn(0L, max(0L, raw - 200L))
        val trimEnd = trimEndOffsetMs.coerceIn(0L, max(0L, raw - trimStart - 200L))
        return max(200L, raw - trimStart - trimEnd)
    }

    fun endMs(): Long = startMs + visibleDurationMs()

    /** Virtual timeline position of the un-trimmed source start (0ms inside source file). */
    fun rawTimelineStartMs(): Long = (startMs - trimStartOffsetMs).coerceAtLeast(Long.MIN_VALUE / 4)

    /** Virtual timeline position of the un-trimmed source end (rawDurationMs inside source file). */
    fun rawTimelineEndMs(): Long = startMs - trimStartOffsetMs + safeRawDurationMs()

    fun safeTrimStartOffsetMs(): Long {
        val raw = safeRawDurationMs()
        return trimStartOffsetMs.coerceIn(0L, max(0L, raw - 200L))
    }

    fun safeTrimEndOffsetMs(): Long {
        val raw = safeRawDurationMs()
        return trimEndOffsetMs.coerceIn(0L, max(0L, raw - safeTrimStartOffsetMs() - 200L))
    }

    /** Maps a timeline timestamp inside this clip to the source video position in ms. */
    fun sourcePositionAt(timelineMs: Long): Long {
        val rel = (timelineMs - startMs).coerceIn(0L, visibleDurationMs())
        return (safeTrimStartOffsetMs() + rel).coerceIn(0L, safeRawDurationMs())
    }
}
