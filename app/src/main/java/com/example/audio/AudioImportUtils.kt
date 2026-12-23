package com.example.audio

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class ImportedAudioInfo(
    val localFile: File,
    val displayName: String,
    val durationMs: Long,
    val waveformPeaks: List<Float>
)

/**
 * Copies user-selected local audio files (MP3, WAV, M4A, OGG, AAC) into the project's
 * offline app storage so projects stay fully playable even after restart or moving originals.
 */
object AudioImportUtils {
    private const val TAG = "AudioImportUtils"

    suspend fun importLocalAudio(
        context: Context,
        projectId: Long,
        uri: Uri
    ): ImportedAudioInfo? = withContext(Dispatchers.IO) {
        try {
            val rawName = resolveDisplayName(context, uri) ?: "Audio_${System.currentTimeMillis()}"
            val cleanBaseName = rawName.substringBeforeLast(".").trim().ifBlank { "Music" }.take(28)
            val ext = rawName.substringAfterLast(".", "m4a").lowercase().take(5).ifBlank { "m4a" }

            val dir = File(context.filesDir, "audio_$projectId")
            if (!dir.exists()) dir.mkdirs()

            val destFile = File(dir, "ext_${System.currentTimeMillis()}.$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext null

            if (!destFile.exists() || destFile.length() == 0L) {
                return@withContext null
            }

            val durationMs = extractAudioDurationMs(destFile).coerceAtLeast(500L)
            val barCount = ((durationMs / 1000L) * 2L).toInt().coerceIn(48, 220)
            val peaks = VideoMediaUtils.extractOriginalWaveform(context, Uri.fromFile(destFile), durationMs, barCount)

            ImportedAudioInfo(
                localFile = destFile,
                displayName = cleanBaseName,
                durationMs = durationMs,
                waveformPeaks = peaks
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import local audio file", e)
            null
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractAudioDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val ms = durStr?.toLongOrNull() ?: 0L
            if (ms > 0L) return ms
        } catch (e: Exception) {
            Log.w(TAG, "MediaMetadataRetriever failed for ${file.name}, trying MediaExtractor", e)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/") && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    return (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
                }
            }
            0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }
}
