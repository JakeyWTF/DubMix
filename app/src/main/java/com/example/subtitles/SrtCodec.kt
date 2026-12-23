package com.example.subtitles

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Pure Kotlin SRT formatter, parser, and Downloads/DubMix exporter.
 */
object SrtCodec {
    private const val TAG = "SrtCodec"

    fun formatTimecodeSrt(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun formatTimecodeShort(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val minutes = safe / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val tenths = (safe % 1_000L) / 100L
        return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
    }

    fun formatSrt(cues: List<SubtitleCue>, mode: SrtExportMode): String {
        val sorted = cues.sortedWith(compareBy({ it.startMs }, { it.id }))
        val sb = StringBuilder()
        var index = 1
        for (cue in sorted) {
            val text = when (mode) {
                SrtExportMode.ORIGINAL -> cue.sourceText.trim()
                SrtExportMode.RUSSIAN -> cue.translatedRu.trim().ifBlank { cue.sourceText.trim() }
                SrtExportMode.BOTH -> {
                    val src = cue.sourceText.trim()
                    val ru = cue.translatedRu.trim()
                    when {
                        src.isNotEmpty() && ru.isNotEmpty() -> "$src\n$ru"
                        ru.isNotEmpty() -> ru
                        else -> src
                    }
                }
            }
            if (text.isBlank()) continue
            val start = formatTimecodeSrt(cue.startMs)
            val end = formatTimecodeSrt(cue.endMs.coerceAtLeast(cue.startMs + 200L))
            sb.append(index++)
            sb.append('\n')
            sb.append(start).append(" --> ").append(end).append('\n')
            sb.append(text).append("\n\n")
        }
        return sb.toString()
    }

    private val TIMECODE_REGEX = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )

    fun parseSrt(rawContent: String, trackId: Long = 0L): List<SubtitleCue> {
        val normalized = rawContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        if (normalized.isEmpty()) return emptyList()

        val blocks = normalized.split(Regex("\n{2,}"))
        val cues = mutableListOf<SubtitleCue>()
        var nextId = 1L

        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val timeLineIdx = lines.indexOfFirst { TIMECODE_REGEX.containsMatchIn(it) }
            if (timeLineIdx < 0) continue

            val match = TIMECODE_REGEX.find(lines[timeLineIdx]) ?: continue
            val startMs = toMillis(
                match.groupValues[1],
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4]
            )
            val endMs = toMillis(
                match.groupValues[5],
                match.groupValues[6],
                match.groupValues[7],
                match.groupValues[8]
            ).coerceAtLeast(startMs + 100L)

            val textLines = lines.drop(timeLineIdx + 1)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (textLines.isEmpty()) continue

            cues.add(
                SubtitleCue(
                    id = nextId++,
                    trackId = trackId,
                    startMs = startMs,
                    endMs = endMs,
                    sourceText = textLines.joinToString("\n"),
                    translatedRu = ""
                )
            )
        }
        return cues.sortedWith(compareBy({ it.startMs }, { it.id }))
    }

    private fun toMillis(h: String, m: String, s: String, ms: String): Long {
        val hh = h.toLongOrNull() ?: 0L
        val mm = m.toLongOrNull() ?: 0L
        val ss = s.toLongOrNull() ?: 0L
        val paddedMs = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (hh * 3_600_000L) + (mm * 60_000L) + (ss * 1_000L) + paddedMs
    }

    fun saveSrtToDownloads(
        context: Context,
        projectTitle: String,
        mode: SrtExportMode,
        cues: List<SubtitleCue>
    ): String {
        val content = formatSrt(cues, mode)
        if (content.isBlank()) {
            throw IllegalStateException("No subtitle text to export")
        }
        val safeTitle = projectTitle.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "project" }
        val fileName = "DubMix_${safeTitle}_${mode.suffix}_${System.currentTimeMillis()}.srt"
        val bytes = content.toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/x-subrip")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DubMix")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (itemUri != null) {
                    resolver.openOutputStream(itemUri)?.use { os ->
                        os.write(bytes)
                        os.flush()
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(itemUri, values, null, null)
                    return "Downloads/DubMix/$fileName"
                }
            } catch (e: Exception) {
                Log.e(TAG, "MediaStore SRT save failed, falling back to app folder", e)
            }
        }

        val fallbackDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
            "DubMix"
        ).apply { mkdirs() }
        val outFile = File(fallbackDir, fileName)
        FileOutputStream(outFile).use { it.write(bytes) }
        return outFile.absolutePath
    }
}
