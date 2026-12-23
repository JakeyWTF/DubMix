package com.example.audio

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Offline multi-track audio mixer & MP4 muxer.
 * Copies the original video track untouched, decodes original audio (if enabled),
 * mixes all unmuted voiceover tracks AND all unmuted external music/SFX tracks
 * (supports WAV, MP3, M4A, OGG, AAC via MediaExtractor+MediaCodec), applies trim bounds,
 * Fade In/Out ramps, global original ducking, per-track music ducking, trims audio at
 * video end, encodes AAC, muxes MP4, and saves directly to public Downloads/DubMix.
 */
object MultiTrackExporter {
    private const val TAG = "MultiTrackExporter"
    private const val TARGET_SAMPLE_RATE = 44100
    private const val AAC_BITRATE = 128000

    private data class ExportClip(
        val startSample: Int,
        val endSample: Int,
        val trimStartMs: Long,
        val fadeInSamples: Int,
        val fadeOutSamples: Int,
        val gain: Float,
        val isMusic: Boolean,
        val duckOnSpeech: Boolean,
        val file: File
    )

    suspend fun export(
        context: Context,
        project: DubProjectEntity,
        tracks: List<VoiceTrackEntity>,
        segments: List<DubSegmentEntity>,
        videoTracks: List<VideoTrackEntity> = emptyList(),
        videoClips: List<VideoClipEntity> = emptyList(),
        onProgress: (Float) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val safeTitle = project.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "project" }
        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        val outFile = File(outDir, "DubMix_${safeTitle}_${System.currentTimeMillis()}.mp4")
        val fallbackUri = Uri.parse(project.videoUri)

        onProgress(0.05f)

        val vTrackMap = videoTracks.associateBy { it.id }
        val mainTrackId = videoTracks.firstOrNull { it.isMain }?.id
        val visibleClips = videoClips.filter { clip ->
            val vt = vTrackMap[clip.trackId]
            vt == null || !vt.isHidden
        }
        val mainClips = visibleClips
            .filter { mainTrackId == null || it.trackId == mainTrackId }
            .sortedBy { it.startMs }

        val dynamicDurationMs = visibleClips.maxOfOrNull { it.endMs() } ?: project.durationMs
        val videoDurationMs = dynamicDurationMs.coerceAtLeast(1000L)
        val exportDurationMs = min(videoDurationMs, 900_000L)
        val totalSamples = ((exportDurationMs * TARGET_SAMPLE_RATE) / 1000L).toInt().coerceAtLeast(TARGET_SAMPLE_RATE)

        val trackMap = tracks.associateBy { it.id }
        val voiceClips = mutableListOf<ExportClip>()
        val musicClips = mutableListOf<ExportClip>()

        for (seg in segments) {
            if (seg.isMuted) continue
            val track = trackMap[seg.trackId]
            if (track != null && track.isMuted) continue
            val f = File(seg.effectiveAudioFilePath())
            if (!f.exists() || f.length() <= 44L) continue
            val gain = (seg.gain * (track?.gain ?: 1f)).coerceIn(0f, 1.5f)
            if (gain <= 0.005f) continue

            val isMusic = track?.isMusicTrack() == true
            val startMs = max(0L, if (isMusic) seg.startTimeMs else seg.startTimeMs + project.offsetMs)
            val rawEndMs = if (isMusic) seg.endTimeMs else seg.endTimeMs + project.offsetMs
            val endMs = min(exportDurationMs, max(startMs + 50L, rawEndMs))
            if (startMs >= exportDurationMs || endMs <= startMs) continue

            val clip = ExportClip(
                startSample = ((startMs * TARGET_SAMPLE_RATE) / 1000L).toInt(),
                endSample = ((endMs * TARGET_SAMPLE_RATE) / 1000L).toInt().coerceAtMost(totalSamples),
                trimStartMs = seg.effectiveTrimStartOffsetMs(),
                fadeInSamples = ((seg.fadeInMs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1000L).toInt(),
                fadeOutSamples = ((seg.fadeOutMs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1000L).toInt(),
                gain = gain,
                isMusic = isMusic,
                duckOnSpeech = isMusic && (track?.duckOnSpeech == true),
                file = f
            )
            if (isMusic) musicClips.add(clip) else voiceClips.add(clip)
        }

        // 1. Decode native audio from every visible, unmuted main & overlay video clip
        val origPcm = FloatArray(totalSamples)
        if (visibleClips.isNotEmpty()) {
            for (vClip in visibleClips) {
                val vt = vTrackMap[vClip.trackId]
                if (vClip.isMuted || vt?.isMuted == true) continue
                val effectiveClipGain = if (vt?.isMain == true) {
                    if (project.isOriginalMuted) 0f else vClip.volume * project.originalVolume
                } else {
                    vClip.volume
                }.coerceIn(0f, 1.5f)
                if (effectiveClipGain <= 0.005f) continue

                val cStartMs = max(0L, vClip.startMs)
                val cEndMs = min(exportDurationMs, vClip.endMs())
                if (cStartMs >= exportDurationMs || cEndMs <= cStartMs) continue

                decodeAudioToMonoRange(
                    context = context,
                    uri = Uri.parse(vClip.sourceUri),
                    dest = origPcm,
                    targetRate = TARGET_SAMPLE_RATE,
                    destStartSample = ((cStartMs * TARGET_SAMPLE_RATE) / 1000L).toInt(),
                    destEndSample = ((cEndMs * TARGET_SAMPLE_RATE) / 1000L).toInt().coerceAtMost(totalSamples),
                    trimStartMs = vClip.safeTrimStartOffsetMs(),
                    gain = effectiveClipGain,
                    fadeInSamples = 0,
                    fadeOutSamples = 0
                )
            }
        } else if (!project.isOriginalMuted && project.originalVolume > 0.005f) {
            decodeAudioToMonoRange(
                context = context,
                uri = fallbackUri,
                dest = origPcm,
                targetRate = TARGET_SAMPLE_RATE,
                destStartSample = 0,
                destEndSample = totalSamples,
                trimStartMs = 0L,
                gain = project.originalVolume.coerceIn(0f, 1f),
                fadeInSamples = 0,
                fadeOutSamples = 0
            )
        }
        onProgress(0.28f)

        // 2. Mix all unmuted voice clips + build voice activity mask for ducking
        val voiceMix = FloatArray(totalSamples)
        val hasVoice = BooleanArray(totalSamples)
        for (clip in voiceClips) {
            val mixed = mixClipInto(context, clip, voiceMix, totalSamples)
            if (mixed) {
                for (i in max(0, clip.startSample) until min(totalSamples, clip.endSample)) {
                    hasVoice[i] = true
                }
            }
        }
        onProgress(0.46f)

        // 3. Mix external music/SFX clips with per-track smooth ducking envelope
        val musicMix = FloatArray(totalSamples)
        val duckTargetMusic = 0.20f
        val attackCoeff = 1f / (TARGET_SAMPLE_RATE * 0.08f)
        val releaseCoeff = 1f / (TARGET_SAMPLE_RATE * 0.24f)

        for (clip in musicClips) {
            val clipBuf = FloatArray(totalSamples)
            val ok = mixClipInto(context, clip, clipBuf, totalSamples)
            if (!ok) continue
            if (clip.duckOnSpeech) {
                var env = 1.0f
                for (i in max(0, clip.startSample) until min(totalSamples, clip.endSample)) {
                    val target = if (hasVoice[i]) duckTargetMusic else 1.0f
                    env += if (target < env) (target - env) * attackCoeff else (target - env) * releaseCoeff
                    musicMix[i] += clipBuf[i] * env
                }
            } else {
                for (i in max(0, clip.startSample) until min(totalSamples, clip.endSample)) {
                    musicMix[i] += clipBuf[i]
                }
            }
        }
        onProgress(0.62f)

        // 4. Combine original (with global ducking; per-clip volume already applied) + voices + music + soft limiter
        val mixedPcm = ShortArray(totalSamples)
        val duckTargetOrig = 0.28f
        var origEnv = 1.0f

        for (i in 0 until totalSamples) {
            val targetOrig = if (project.duckingEnabled && hasVoice[i]) duckTargetOrig else 1.0f
            origEnv += if (targetOrig < origEnv) {
                (targetOrig - origEnv) * attackCoeff
            } else {
                (targetOrig - origEnv) * releaseCoeff
            }
            var sample = origPcm[i] * origEnv + voiceMix[i] + musicMix[i]
            if (sample > 0.92f) {
                sample = 0.92f + (sample - 0.92f) * 0.15f
            } else if (sample < -0.92f) {
                sample = -0.92f + (sample + 0.92f) * 0.15f
            }
            mixedPcm[i] = (sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        onProgress(0.72f)

        // 5. Encode mixed PCM -> AAC and mux with trimmed main video clip(s)
        val tempAacFile = File(context.cacheDir, "dubmix_temp_${System.currentTimeMillis()}.aac.mp4")
        try {
            val aacOk = encodePcmToAacMp4(mixedPcm, TARGET_SAMPLE_RATE, tempAacFile)
            onProgress(0.86f)
            if (aacOk) {
                if (mainClips.isNotEmpty()) {
                    muxMainClipsAndAudio(context, mainClips, tempAacFile, outFile)
                } else {
                    muxVideoAndAudio(context, fallbackUri, tempAacFile, outFile)
                }
            } else {
                throw IllegalStateException("AAC encode failed")
            }
        } finally {
            if (tempAacFile.exists()) tempAacFile.delete()
        }

        // 6. Save to public Downloads/DubMix folder
        onProgress(0.95f)
        val savedDisplayPath = saveToPublicDownloads(context, outFile)
        onProgress(1.0f)
        savedDisplayPath
    }

    private fun mixClipInto(
        context: Context,
        clip: ExportClip,
        dest: FloatArray,
        totalSamples: Int
    ): Boolean {
        val ext = clip.file.extension.lowercase()
        return if (ext == "wav") {
            mixWavFileInto(clip, dest, totalSamples)
        } else {
            decodeAudioToMonoRange(
                context = context,
                uri = Uri.fromFile(clip.file),
                dest = dest,
                targetRate = TARGET_SAMPLE_RATE,
                destStartSample = clip.startSample,
                destEndSample = clip.endSample,
                trimStartMs = clip.trimStartMs,
                gain = clip.gain,
                fadeInSamples = clip.fadeInSamples,
                fadeOutSamples = clip.fadeOutSamples
            )
        }
    }

    private fun mixWavFileInto(
        clip: ExportClip,
        dest: FloatArray,
        totalSamples: Int
    ): Boolean {
        if (clip.startSample >= totalSamples) return false
        return try {
            FileInputStream(clip.file).use { fis ->
                val header = ByteArray(44)
                if (fis.read(header) < 44) return false
                val wavRate = ByteBuffer.wrap(header, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.let {
                    if (it in 8000..96000) it else TARGET_SAMPLE_RATE
                }
                val skipBytes = ((clip.trimStartMs * wavRate) / 1000L) * 2L
                if (skipBytes > 0L) {
                    var skipped = 0L
                    while (skipped < skipBytes) {
                        val s = fis.skip(skipBytes - skipped)
                        if (s <= 0L) break
                        skipped += s
                    }
                }
                val availableBytes = fis.available().coerceAtLeast(0)
                if (availableBytes < 2) return false
                val raw = ByteArray(availableBytes)
                var totalRead = 0
                while (totalRead < raw.size) {
                    val r = fis.read(raw, totalRead, raw.size - totalRead)
                    if (r <= 0) break
                    totalRead += r
                }
                val sampleCount = totalRead / 2
                if (sampleCount <= 0) return false

                val shortBuf = ByteBuffer.wrap(raw, 0, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val destEnd = min(totalSamples, clip.endSample)
                val destStart = max(0, clip.startSample)
                val ratio = wavRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()

                for (destIdx in destStart until destEnd) {
                    val rel = destIdx - destStart
                    val srcIdx = (rel * ratio).toInt()
                    if (srcIdx >= sampleCount) break
                    val fade = computeFadeMultiplier(rel, destEnd - destIdx, clip.fadeInSamples, clip.fadeOutSamples)
                    dest[destIdx] += (shortBuf.get(srcIdx).toFloat() / 32768f) * clip.gain * fade
                }
                true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mix WAV clip ${clip.file.name}", e)
            false
        }
    }

    /**
     * Universal audio decoder (MP3, M4A, AAC, OGG, WAV, FLAC, video audio tracks) via MediaExtractor + MediaCodec.
     */
    private fun decodeAudioToMonoRange(
        context: Context,
        uri: Uri,
        dest: FloatArray,
        targetRate: Int,
        destStartSample: Int,
        destEndSample: Int,
        trimStartMs: Long,
        gain: Float,
        fadeInSamples: Int,
        fadeOutSamples: Int
    ): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = fmt
                    break
                }
            }
            if (audioTrackIndex == -1 || format == null) return false

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            val srcRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else targetRate
            val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            extractor.selectTrack(audioTrackIndex)
            if (trimStartMs > 0L) {
                extractor.seekTo(trimStartMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            val rateRatio = srcRate.toDouble() / targetRate.toDouble()
            var srcFrameCursor = 0L
            var destWriteIdx = max(0, destStartSample)
            val safeEnd = min(dest.size, destEndSample)
            var wroteAny = false

            while (!sawOutputEos && destWriteIdx < safeEnd) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extractor.readSampleData(inBuf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size >= 2) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val shorts = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalShorts = shorts.remaining()
                        val framesInChunk = totalShorts / max(1, channels)
                        val chunkStartFrame = srcFrameCursor
                        val chunkEndFrame = chunkStartFrame + framesInChunk

                        while (destWriteIdx < safeEnd) {
                            val relDest = destWriteIdx - max(0, destStartSample)
                            val wantedSrcFrame = (relDest * rateRatio).toLong()
                            if (wantedSrcFrame >= chunkEndFrame) break
                            val localFrame = (wantedSrcFrame - chunkStartFrame).toInt().coerceIn(0, max(0, framesInChunk - 1))
                            var monoSum = 0f
                            val base = localFrame * max(1, channels)
                            for (ch in 0 until max(1, channels)) {
                                val sIdx = base + ch
                                if (sIdx < totalShorts) {
                                    monoSum += shorts.get(sIdx).toFloat() / 32768f
                                }
                            }
                            val fade = computeFadeMultiplier(relDest, safeEnd - destWriteIdx, fadeInSamples, fadeOutSamples)
                            dest[destWriteIdx] += (monoSum / max(1, channels)) * gain * fade
                            destWriteIdx++
                            wroteAny = true
                        }
                        srcFrameCursor = chunkEndFrame
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEos = true
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && sawInputEos) {
                    break
                }
            }
            wroteAny
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode audio URI $uri", e)
            false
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

    private fun computeFadeMultiplier(
        elapsedSamples: Int,
        remainingSamples: Int,
        fadeInSamples: Int,
        fadeOutSamples: Int
    ): Float {
        var mult = 1.0f
        if (fadeInSamples > 0 && elapsedSamples < fadeInSamples) {
            mult = min(mult, elapsedSamples.toFloat() / fadeInSamples.toFloat())
        }
        if (fadeOutSamples > 0 && remainingSamples < fadeOutSamples) {
            mult = min(mult, remainingSamples.toFloat() / fadeOutSamples.toFloat())
        }
        return mult.coerceIn(0f, 1f)
    }

    private fun saveToPublicDownloads(context: Context, sourceFile: File): String {
        val fileName = sourceFile.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DubMix")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (itemUri != null) {
                    resolver.openOutputStream(itemUri)?.use { out ->
                        FileInputStream(sourceFile).use { input ->
                            input.copyTo(out)
                        }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(itemUri, values, null, null)
                    sourceFile.delete()
                    return fileName
                }
            } catch (e: Exception) {
                Log.e(TAG, "MediaStore download copy failed, using fallback path", e)
            }
        } else {
            try {
                val downloadsDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "DubMix"
                )
                if (!downloadsDir.exists()) downloadsDir.mkdirs()
                val dest = File(downloadsDir, fileName)
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(dest).use { out ->
                        input.copyTo(out)
                    }
                }
                sourceFile.delete()
                return dest.name
            } catch (e: Exception) {
                Log.e(TAG, "Legacy downloads copy failed", e)
            }
        }
        return sourceFile.absolutePath
    }

    private fun encodePcmToAacMp4(
        pcm: ShortArray,
        sampleRate: Int,
        outFile: File
    ): Boolean {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        return try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false

            val info = MediaCodec.BufferInfo()
            var sampleCursor = 0
            var inputDone = false
            var outputDone = false
            val chunkSamples = 1024

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            if (sampleCursor >= pcm.size) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    (sampleCursor.toLong() * 1_000_000L) / sampleRate,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val count = min(chunkSamples, pcm.size - sampleCursor)
                                val ptsUs = (sampleCursor.toLong() * 1_000_000L) / sampleRate
                                val sb = inBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                sb.put(pcm, sampleCursor, count)
                                codec.queueInputBuffer(inIdx, 0, count * 2, ptsUs, 0)
                                sampleCursor += count
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            muxerStarted
        } catch (e: Exception) {
            Log.e(TAG, "AAC encode error", e)
            false
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                muxer?.stop()
                muxer?.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Muxes one or more sequential trimmed main video clips (preserving startMs & gaps)
     * with the newly mixed AAC audio track. Uses first clip's video format as track format.
     */
    private fun muxMainClipsAndAudio(
        context: Context,
        mainClips: List<VideoClipEntity>,
        aacMp4File: File,
        outFile: File
    ) {
        val sortedClips = mainClips.sortedBy { it.startMs }
        val firstUri = Uri.parse(sortedClips.first().sourceUri)
        val probe = MediaExtractor()
        val audioExtractor = MediaExtractor()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            probe.setDataSource(context, firstUri, null)
            audioExtractor.setDataSource(aacMp4File.absolutePath)

            var vFormat: MediaFormat? = null
            var baseMime: String? = null
            for (i in 0 until probe.trackCount) {
                val fmt = probe.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    vFormat = fmt
                    baseMime = mime
                    break
                }
            }

            var aSrcIdx = -1
            var aFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    aSrcIdx = i
                    aFormat = fmt
                    break
                }
            }

            val vOutIdx = if (vFormat != null) muxer.addTrack(vFormat) else -1
            val aOutIdx = if (aSrcIdx != -1 && aFormat != null) {
                audioExtractor.selectTrack(aSrcIdx)
                muxer.addTrack(aFormat)
            } else -1

            muxer.start()

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var lastWrittenPtsUs = -1L

            if (vOutIdx != -1) {
                for (clip in sortedClips) {
                    val clipExtractor = MediaExtractor()
                    try {
                        clipExtractor.setDataSource(context, Uri.parse(clip.sourceUri), null)
                        var vSrcIdx = -1
                        var cMime: String? = null
                        for (i in 0 until clipExtractor.trackCount) {
                            val fmt = clipExtractor.getTrackFormat(i)
                            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                            if (mime.startsWith("video/")) {
                                vSrcIdx = i
                                cMime = mime
                                break
                            }
                        }
                        if (vSrcIdx == -1 || (baseMime != null && cMime != baseMime)) continue

                        clipExtractor.selectTrack(vSrcIdx)
                        val trimStartUs = clip.safeTrimStartOffsetMs() * 1000L
                        val trimEndUs = (clip.safeTrimStartOffsetMs() + clip.visibleDurationMs()) * 1000L
                        val clipStartUs = clip.startMs.coerceAtLeast(0L) * 1000L

                        if (trimStartUs > 0L) {
                            clipExtractor.seekTo(trimStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        }

                        var firstSamplePtsUs: Long? = null
                        while (true) {
                            val sampleSize = clipExtractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) break
                            val srcPtsUs = clipExtractor.sampleTime.coerceAtLeast(0L)
                            if (srcPtsUs > trimEndUs + 40_000L) break

                            if (firstSamplePtsUs == null) {
                                firstSamplePtsUs = srcPtsUs
                            }
                            val relPtsUs = (srcPtsUs - firstSamplePtsUs).coerceAtLeast(0L)
                            val outPtsUs = max(lastWrittenPtsUs + 1L, clipStartUs + relPtsUs)

                            info.offset = 0
                            info.size = sampleSize
                            info.presentationTimeUs = outPtsUs
                            info.flags = if ((clipExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else 0
                            muxer.writeSampleData(vOutIdx, buffer, info)
                            lastWrittenPtsUs = outPtsUs
                            clipExtractor.advance()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Skipping incompatible clip during mux: ${clip.sourceUri}", e)
                    } finally {
                        try {
                            clipExtractor.release()
                        } catch (_: Exception) {
                        }
                    }
                }
            }

            if (aOutIdx != -1) {
                while (true) {
                    val sampleSize = audioExtractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                    info.flags = if ((audioExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else 0
                    muxer.writeSampleData(aOutIdx, buffer, info)
                    audioExtractor.advance()
                }
            }
        } finally {
            try {
                muxer.stop()
                muxer.release()
            } catch (_: Exception) {
            }
            try {
                probe.release()
            } catch (_: Exception) {
            }
            try {
                audioExtractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun muxVideoAndAudio(
        context: Context,
        videoUri: Uri,
        aacMp4File: File,
        outFile: File
    ) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            videoExtractor.setDataSource(context, videoUri, null)
            audioExtractor.setDataSource(aacMp4File.absolutePath)

            var vSrcIdx = -1
            var vFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    vSrcIdx = i
                    vFormat = fmt
                    break
                }
            }

            var aSrcIdx = -1
            var aFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    aSrcIdx = i
                    aFormat = fmt
                    break
                }
            }

            val vOutIdx = if (vSrcIdx != -1 && vFormat != null) {
                videoExtractor.selectTrack(vSrcIdx)
                muxer.addTrack(vFormat)
            } else -1

            val aOutIdx = if (aSrcIdx != -1 && aFormat != null) {
                audioExtractor.selectTrack(aSrcIdx)
                muxer.addTrack(aFormat)
            } else -1

            muxer.start()

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()

            if (vOutIdx != -1) {
                while (true) {
                    val sampleSize = videoExtractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = videoExtractor.sampleTime.coerceAtLeast(0L)
                    info.flags = if ((videoExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else 0
                    muxer.writeSampleData(vOutIdx, buffer, info)
                    videoExtractor.advance()
                }
            }

            if (aOutIdx != -1) {
                while (true) {
                    val sampleSize = audioExtractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                    info.flags = if ((audioExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else 0
                    muxer.writeSampleData(aOutIdx, buffer, info)
                    audioExtractor.advance()
                }
            }
        } finally {
            try {
                muxer.stop()
                muxer.release()
            } catch (_: Exception) {
            }
            try {
                videoExtractor.release()
            } catch (_: Exception) {
            }
            try {
                audioExtractor.release()
            } catch (_: Exception) {
            }
        }
    }
}
