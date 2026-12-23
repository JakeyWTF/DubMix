package com.example.subtitles

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Atomic local JSON persistence for project subtitle cues.
 * Does not modify Room schema or existing timeline tables.
 */
object SubtitleStore {
    private const val TAG = "SubtitleStore"
    private const val SUBTITLES_DIR = "subtitles"

    fun getProjectSubtitlesFile(context: Context, projectId: Long): File {
        val dir = File(context.filesDir, SUBTITLES_DIR).apply { mkdirs() }
        return File(dir, "project_${projectId}.json")
    }

    fun loadCues(context: Context, projectId: Long): List<SubtitleCue> {
        val file = getProjectSubtitlesFile(context, projectId)
        if (!file.exists() || file.length() <= 2L) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            val result = ArrayList<SubtitleCue>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optLong("id", (i + 1).toLong())
                val trackId = obj.optLong("trackId", 0L)
                val startMs = obj.optLong("startMs", 0L).coerceAtLeast(0L)
                val endMs = obj.optLong("endMs", startMs + 500L).coerceAtLeast(startMs)
                val sourceText = obj.optString("sourceText", "")
                val translatedRu = obj.optString("translatedRu", "")
                result.add(
                    SubtitleCue(
                        id = id,
                        trackId = trackId,
                        startMs = startMs,
                        endMs = endMs,
                        sourceText = sourceText,
                        translatedRu = translatedRu
                    )
                )
            }
            result.sortedWith(compareBy({ it.startMs }, { it.id }))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load subtitles for project $projectId: ${e.message}", e)
            emptyList()
        }
    }

    fun saveCues(context: Context, projectId: Long, cues: List<SubtitleCue>) {
        val file = getProjectSubtitlesFile(context, projectId)
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        try {
            val arr = JSONArray()
            cues.sortedWith(compareBy({ it.startMs }, { it.id })).forEach { cue ->
                arr.put(
                    JSONObject().apply {
                        put("id", cue.id)
                        put("trackId", cue.trackId)
                        put("startMs", cue.startMs.coerceAtLeast(0L))
                        put("endMs", cue.endMs.coerceAtLeast(cue.startMs))
                        put("sourceText", cue.sourceText)
                        put("translatedRu", cue.translatedRu)
                    }
                )
            }
            tmpFile.writeText(arr.toString(2), Charsets.UTF_8)
            if (!tmpFile.renameTo(file)) {
                tmpFile.copyTo(file, overwrite = true)
                tmpFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save subtitles for project $projectId: ${e.message}", e)
            try {
                if (tmpFile.exists()) tmpFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    fun nextCueId(existing: List<SubtitleCue>): Long =
        (existing.maxOfOrNull { it.id } ?: 0L) + 1L
}
