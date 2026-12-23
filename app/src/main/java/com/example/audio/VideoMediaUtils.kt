package com.example.audio

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

object VideoMediaUtils {
    private const val TAG = "VideoMediaUtils"

    fun formatTime(ms: Long): String {
        val totalSeconds = max(0L, ms) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%02d:%02d", minutes, seconds)
        }
    }

    suspend fun extractDurationMs(context: Context, uri: Uri): Long = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durationStr?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract video duration", e)
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun extractFilmstripFrames(
        context: Context,
        uri: Uri,
        durationMs: Long,
        frameCount: Int,
        targetHeightPx: Int = 96
    ): List<Bitmap> = withContext(Dispatchers.IO) {
        if (durationMs <= 0L || frameCount <= 0) return@withContext emptyList()
        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<Bitmap>()
        try {
            retriever.setDataSource(context, uri)
            val safeCount = frameCount.coerceIn(1, 60)
            for (i in 0 until safeCount) {
                val fraction = if (safeCount == 1) 0f else i.toFloat() / safeCount.toFloat()
                val timeUs = (fraction * durationMs * 1000f).toLong().coerceIn(0L, durationMs * 1000L)
                val raw = try {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } catch (_: Exception) {
                    null
                }
                if (raw != null) {
                    val scale = targetHeightPx.toFloat() / raw.height.coerceAtLeast(1)
                    val targetW = (raw.width * scale).toInt().coerceIn(32, 240)
                    val scaled = Bitmap.createScaledBitmap(raw, targetW, targetHeightPx, true)
                    if (scaled !== raw) raw.recycle()
                    frames.add(scaled)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract filmstrip frames", e)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
        frames
    }

    suspend fun extractOriginalWaveform(
        context: Context,
        uri: Uri,
        durationMs: Long,
        barCount: Int
    ): List<Float> = withContext(Dispatchers.IO) {
        if (durationMs <= 0L || barCount <= 0) return@withContext emptyList()
        val safeBars = barCount.coerceIn(24, 300)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex == -1 || audioFormat == null) {
                return@withContext emptyList()
            }

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return@withContext emptyList()
            extractor.selectTrack(audioTrackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val peaks = FloatArray(safeBars)
            val counts = IntArray(safeBars)

            // Sample evenly across the whole video so long videos stay fast
            val maxWindows = minOf(safeBars, 120)
            for (w in 0 until maxWindows) {
                val windowTimeUs = ((w.toDouble() / maxWindows.toDouble()) * durationMs * 1000.0).toLong()
                extractor.seekTo(windowTimeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                codec.flush()

                var decodedChunks = 0
                var sawInputEos = false
                while (decodedChunks < 3) {
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(5_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEos = true
                                } else {
                                    val sampleTime = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inIdx, 0, size, sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 5_000)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size >= 2) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            var sumSq = 0.0
                            val n = shortBuf.remaining()
                            val step = max(1, n / 256)
                            var sampled = 0
                            var idx = 0
                            while (idx < n) {
                                val s = abs(shortBuf.get(idx).toInt()).toDouble()
                                sumSq += s * s
                                sampled++
                                idx += step
                            }
                            if (sampled > 0) {
                                val rms = sqrt(sumSq / sampled) / 32768.0
                                val barIdx = ((bufferInfo.presentationTimeUs / 1000.0 / durationMs.toDouble()) * safeBars)
                                    .toInt()
                                    .coerceIn(0, safeBars - 1)
                                peaks[barIdx] += rms.toFloat()
                                counts[barIdx]++
                            }
                            decodedChunks++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && sawInputEos) {
                        break
                    }
                }
            }

            // Fill bars and interpolate any unsampled gaps
            var maxPeak = 0.001f
            val avg = FloatArray(safeBars) { i ->
                val v = if (counts[i] > 0) peaks[i] / counts[i] else -1f
                if (v > maxPeak) maxPeak = v
                v
            }
            var lastKnown = maxPeak * 0.25f
            for (i in 0 until safeBars) {
                if (avg[i] < 0f) {
                    avg[i] = lastKnown
                } else {
                    lastKnown = avg[i]
                }
            }
            // Also smooth backwards if leading bars were empty
            avg.map { v -> (v / maxPeak).coerceIn(0.08f, 1.0f) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract original audio waveform", e)
            emptyList()
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    fun encodeWaveform(peaks: List<Float>): String {
        if (peaks.isEmpty()) return ""
        return peaks.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it.coerceIn(0f, 1f)) }
    }

    fun decodeWaveform(encoded: String): List<Float> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split(",").mapNotNull { it.trim().toFloatOrNull()?.coerceIn(0.05f, 1f) }
    }
}
