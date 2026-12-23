package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

data class RecordingResult(
    val file: File,
    val actualDurationMs: Long,
    val waveformPeaks: List<Float>
)

class AudioRecorderManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private var monitorJob: Job? = null
    private var currentOutputFile: File? = null
    private var recordingStartWallMs: Long = 0L
    private var totalPcmBytesWritten: Long = 0L

    private val sampleRate = 44100
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    private val resolvedBufferSize: Int
        get() {
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            return if (minBuf > 0) max(minBuf * 2, 4096) else 8192
        }

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _liveWaveform = MutableStateFlow<List<Float>>(emptyList())
    val liveWaveform: StateFlow<List<Float>> = _liveWaveform.asStateFlow()

    private val _isSpeechDetected = MutableStateFlow(false)
    val isSpeechDetected: StateFlow<Boolean> = _isSpeechDetected.asStateFlow()

    private val _recorderError = MutableStateFlow<String?>(null)
    val recorderError: StateFlow<String?> = _recorderError.asStateFlow()

    @Volatile
    private var isRecording = false

    @Volatile
    private var isMonitoring = false

    @Volatile
    private var isMuted = false

    private val collectedPeaks = ArrayList<Float>(512)
    private var lowPassPrev = 0f
    private var highPassPrevIn = 0f
    private var highPassPrevOut = 0f
    private var bpLowPrev = 0f
    private var bpHighPrevIn = 0f
    private var bpHighPrevOut = 0f

    fun setMuted(muted: Boolean) {
        isMuted = muted
        if (muted) {
            _micLevel.value = 0f
            _isSpeechDetected.value = false
        }
    }

    fun clearError() {
        _recorderError.value = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.DEFAULT
        )
        for (source in sources) {
            try {
                val record = AudioRecord(source, sampleRate, channelConfig, audioFormat, bufferSize)
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    disableSystemVoiceEffects(record.audioSessionId)
                    return record
                }
                record.release()
            } catch (e: Exception) {
                Log.w("AudioRecorder", "Source $source failed: ${e.message}")
            }
        }
        return null
    }

    /**
     * Prevents double-processing ("metallic chewing") when user runs DubMix offline RNNoise/DSP denoiser.
     */
    private fun disableSystemVoiceEffects(audioSessionId: Int) {
        try {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = false
                    release()
                }
            }
        } catch (_: Exception) {
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(audioSessionId)?.apply {
                    enabled = false
                    release()
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Perceptual dB scaling so normal speaking volume lights up 40-90% of the LED meter.
     */
    private fun computeNormalizedLevel(buffer: ByteArray, bytesRead: Int): Float {
        val sampleCount = bytesRead / 2
        if (sampleCount <= 0) return 0f
        var sumSq = 0.0
        var peak = 0
        for (i in 0 until sampleCount) {
            val lo = buffer[i * 2].toInt() and 0xFF
            val hi = buffer[i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            val signed = sample.toShort().toInt()
            sumSq += signed.toDouble() * signed.toDouble()
            val a = abs(signed)
            if (a > peak) peak = a
        }
        val rms = sqrt(sumSq / sampleCount)
        if (rms <= 1.0) return 0f
        val db = 20.0 * log10(rms / 32767.0)
        // Map -52 dB (quiet room) .. -4 dB (loud speech) -> 0.0 .. 1.0
        val rmsNorm = ((db + 52.0) / 48.0).toFloat().coerceIn(0f, 1f)
        // Blend lightly with peak so transients feel responsive
        val peakNorm = (peak / 24000f).coerceIn(0f, 1f)
        return max(rmsNorm, peakNorm * 0.7f).coerceIn(0f, 1f)
    }

    @SuppressLint("MissingPermission")
    fun startMonitoring() {
        if (isRecording || isMonitoring) return
        if (!ActivityCompatCheck.hasAudioPermission(context)) return

        isMonitoring = true
        monitorJob = scope.launch {
            val bufSize = resolvedBufferSize
            val record = createAudioRecord(bufSize)
            if (record == null) {
                isMonitoring = false
                return@launch
            }
            val buffer = ByteArray(minOf(bufSize, 4096))
            try {
                record.startRecording()
                var smoothed = 0f
                while (isMonitoring && !isRecording) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read >= 2) {
                        val level = if (isMuted) 0f else computeNormalizedLevel(buffer, read)
                        smoothed = if (level > smoothed) level else smoothed * 0.78f + level * 0.22f
                        _micLevel.value = smoothed
                        _isSpeechDetected.value = !isMuted && smoothed > 0.28f
                    }
                }
            } catch (e: Exception) {
                Log.w("AudioRecorder", "Monitor loop stopped: ${e.message}")
            } finally {
                try {
                    record.stop()
                } catch (_: Exception) {
                }
                try {
                    record.release()
                } catch (_: Exception) {
                }
                if (!isRecording) {
                    _micLevel.value = 0f
                    _isSpeechDetected.value = false
                }
                isMonitoring = false
            }
        }
    }

    suspend fun stopMonitoring() {
        isMonitoring = false
        monitorJob?.join()
        monitorJob = null
    }

    @SuppressLint("MissingPermission")
    suspend fun startRecording(outputFile: File, preset: String): Boolean = withContext(Dispatchers.IO) {
        if (isRecording) return@withContext false
        if (!ActivityCompatCheck.hasAudioPermission(context)) {
            _recorderError.value = "no_mic_permission"
            return@withContext false
        }

        // Cleanly release passive monitor before opening recorder
        stopMonitoring()

        val bufSize = resolvedBufferSize
        val record = createAudioRecord(bufSize)
        if (record == null) {
            _recorderError.value = "mic_init_failed"
            return@withContext false
        }

        audioRecord = record
        currentOutputFile = outputFile
        totalPcmBytesWritten = 0L
        synchronized(collectedPeaks) { collectedPeaks.clear() }
        _liveWaveform.value = emptyList()
        lowPassPrev = 0f
        highPassPrevIn = 0f
        highPassPrevOut = 0f
        bpLowPrev = 0f
        bpHighPrevIn = 0f
        bpHighPrevOut = 0f

        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                record.release()
                audioRecord = null
                _recorderError.value = "mic_start_failed"
                return@withContext false
            }
        } catch (e: Exception) {
            Log.e("AudioRecorder", "Failed to start recording", e)
            try {
                record.release()
            } catch (_: Exception) {
            }
            audioRecord = null
            _recorderError.value = "mic_start_failed"
            return@withContext false
        }

        isRecording = true
        recordingStartWallMs = System.currentTimeMillis()
        _recorderError.value = null

        recordingJob = scope.launch {
            outputFile.parentFile?.mkdirs()
            val pcmFile = File(outputFile.parentFile, "temp_${System.currentTimeMillis()}.pcm")
            val fos = FileOutputStream(pcmFile)
            val buffer = ByteArray(minOf(bufSize, 4096))
            var smoothed = 0f
            var peakCounter = 0

            try {
                while (isRecording) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                    if (read >= 2) {
                        val evenBytes = read - (read % 2)
                        val level = if (isMuted) 0f else computeNormalizedLevel(buffer, evenBytes)
                        smoothed = if (level > smoothed) level else smoothed * 0.72f + level * 0.28f
                        _micLevel.value = smoothed
                        _isSpeechDetected.value = !isMuted && smoothed > 0.28f

                        if (isMuted) {
                            buffer.fill(0, 0, evenBytes)
                        } else {
                            applyPresetEffects(buffer, evenBytes, preset)
                        }

                        fos.write(buffer, 0, evenBytes)
                        totalPcmBytesWritten += evenBytes

                        peakCounter++
                        if (peakCounter >= 2) {
                            peakCounter = 0
                            val storedPeak = if (isMuted) 0.03f else smoothed.coerceIn(0.06f, 1f)
                            synchronized(collectedPeaks) {
                                collectedPeaks.add(storedPeak)
                                if (collectedPeaks.size > 600) {
                                    // Keep memory bounded on very long takes
                                    val downsampled = ArrayList<Float>(300)
                                    for (i in 0 until collectedPeaks.size step 2) {
                                        val a = collectedPeaks[i]
                                        val b = if (i + 1 < collectedPeaks.size) collectedPeaks[i + 1] else a
                                        downsampled.add(max(a, b))
                                    }
                                    collectedPeaks.clear()
                                    collectedPeaks.addAll(downsampled)
                                }
                            }
                            val tail = synchronized(collectedPeaks) {
                                if (collectedPeaks.size <= 36) collectedPeaks.toList()
                                else collectedPeaks.takeLast(36)
                            }
                            _liveWaveform.value = tail
                        }
                    } else if (read < 0) {
                        Log.e("AudioRecorder", "AudioRecord.read error: $read")
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e("AudioRecorder", "Recording loop error", e)
            } finally {
                try {
                    fos.flush()
                    fos.close()
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.stop()
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.release()
                } catch (_: Exception) {
                }
                audioRecord = null

                try {
                    rawToWave(pcmFile, outputFile)
                } catch (e: Exception) {
                    Log.e("AudioRecorder", "WAV conversion failed", e)
                } finally {
                    if (pcmFile.exists()) pcmFile.delete()
                }
            }
        }
        true
    }

    /**
     * Stops recording cleanly and waits for the WAV file to be fully flushed and written.
     */
    suspend fun stopRecordingAndFinalize(): RecordingResult? = withContext(Dispatchers.IO) {
        if (!isRecording && recordingJob == null) return@withContext null
        val outFile = currentOutputFile
        val elapsedMs = (System.currentTimeMillis() - recordingStartWallMs).coerceAtLeast(0L)
        isRecording = false
        val job = recordingJob
        recordingJob = null
        job?.join()

        val pcmDurationMs = if (totalPcmBytesWritten > 0L) {
            (totalPcmBytesWritten * 1000L) / (sampleRate * 2L)
        } else {
            elapsedMs
        }
        val finalDurationMs = max(pcmDurationMs, elapsedMs).coerceAtLeast(100L)

        val peaksSnapshot = synchronized(collectedPeaks) {
            downsamplePeaks(collectedPeaks, targetCount = 48)
        }

        _micLevel.value = 0f
        _isSpeechDetected.value = false
        _liveWaveform.value = emptyList()
        currentOutputFile = null

        if (outFile != null && outFile.exists() && outFile.length() > 44L) {
            RecordingResult(outFile, finalDurationMs, peaksSnapshot)
        } else {
            null
        }
    }

    fun forceStop() {
        isRecording = false
        isMonitoring = false
        monitorJob?.cancel()
        monitorJob = null
        recordingJob?.cancel()
        recordingJob = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        _micLevel.value = 0f
        _isSpeechDetected.value = false
    }

    private fun downsamplePeaks(source: List<Float>, targetCount: Int): List<Float> {
        if (source.isEmpty()) return List(targetCount) { 0.15f }
        if (source.size <= targetCount) return source.toList()
        val out = ArrayList<Float>(targetCount)
        val bucket = source.size.toFloat() / targetCount.toFloat()
        for (i in 0 until targetCount) {
            val start = (i * bucket).toInt().coerceIn(0, source.size - 1)
            val end = (((i + 1) * bucket).toInt()).coerceIn(start + 1, source.size)
            var m = 0f
            for (j in start until end) {
                if (source[j] > m) m = source[j]
            }
            out.add(m.coerceIn(0.06f, 1f))
        }
        return out
    }

    private fun applyPresetEffects(buffer: ByteArray, length: Int, preset: String) {
        val sampleCount = length / 2
        when (preset) {
            "Low" -> {
                // Warm low-pass filter + subtle boost for fuller deep voice
                val alpha = 0.22f
                for (i in 0 until sampleCount) {
                    val sample = (((buffer[i * 2 + 1].toInt()) shl 8) or (buffer[i * 2].toInt() and 0xFF)).toShort().toFloat()
                    lowPassPrev += alpha * (sample - lowPassPrev)
                    val out = (lowPassPrev * 1.35f).toInt().coerceIn(-32768, 32767)
                    buffer[i * 2] = (out and 0xFF).toByte()
                    buffer[i * 2 + 1] = ((out shr 8) and 0xFF).toByte()
                }
            }
            "High" -> {
                // Bright high-emphasis filter for crisp, lighter voice
                val alpha = 0.88f
                for (i in 0 until sampleCount) {
                    val x = (((buffer[i * 2 + 1].toInt()) shl 8) or (buffer[i * 2].toInt() and 0xFF)).toShort().toFloat()
                    val hp = alpha * (highPassPrevOut + x - highPassPrevIn)
                    highPassPrevIn = x
                    highPassPrevOut = hp
                    val out = (hp * 1.25f + x * 0.25f).toInt().coerceIn(-32768, 32767)
                    buffer[i * 2] = (out and 0xFF).toByte()
                    buffer[i * 2 + 1] = ((out shr 8) and 0xFF).toByte()
                }
            }
            "WalkieTalkie" -> {
                // Bandpass + soft saturation for radio crunch
                val hpAlpha = 0.78f
                val lpAlpha = 0.30f
                for (i in 0 until sampleCount) {
                    val x = (((buffer[i * 2 + 1].toInt()) shl 8) or (buffer[i * 2].toInt() and 0xFF)).toShort().toFloat()
                    val hp = hpAlpha * (bpHighPrevOut + x - bpHighPrevIn)
                    bpHighPrevIn = x
                    bpHighPrevOut = hp
                    bpLowPrev += lpAlpha * (hp - bpLowPrev)
                    val driven = bpLowPrev * 2.2f
                    val clipped = when {
                        driven > 16000f -> 16000f + (driven - 16000f) * 0.15f
                        driven < -16000f -> -16000f + (driven + 16000f) * 0.15f
                        else -> driven
                    }
                    val out = clipped.toInt().coerceIn(-32768, 32767)
                    buffer[i * 2] = (out and 0xFF).toByte()
                    buffer[i * 2 + 1] = ((out shr 8) and 0xFF).toByte()
                }
            }
            else -> {
                // Normal: subtle clean makeup gain so phone mic speech sounds clear
                for (i in 0 until sampleCount) {
                    val x = (((buffer[i * 2 + 1].toInt()) shl 8) or (buffer[i * 2].toInt() and 0xFF)).toShort().toFloat()
                    val out = (x * 1.15f).toInt().coerceIn(-32768, 32767)
                    buffer[i * 2] = (out and 0xFF).toByte()
                    buffer[i * 2 + 1] = ((out shr 8) and 0xFF).toByte()
                }
            }
        }
    }

    private fun rawToWave(rawFile: File, waveFile: File) {
        val rawLength = rawFile.length().toInt().coerceAtLeast(0)
        val totalDataLen = rawLength + 36
        val byteRate = sampleRate * 2 // 16-bit mono

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte()
        header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        header[16] = 16
        header[17] = 0
        header[18] = 0
        header[19] = 0
        header[20] = 1
        header[21] = 0
        header[22] = 1
        header[23] = 0
        header[24] = (sampleRate and 0xff).toByte()
        header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte()
        header[27] = ((sampleRate shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = 2
        header[33] = 0
        header[34] = 16
        header[35] = 0
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte() // Fixed: was "date" instead of "data"
        header[40] = (rawLength and 0xff).toByte()
        header[41] = ((rawLength shr 8) and 0xff).toByte()
        header[42] = ((rawLength shr 16) and 0xff).toByte()
        header[43] = ((rawLength shr 24) and 0xff).toByte()

        FileOutputStream(waveFile).use { fos ->
            fos.write(header)
            RandomAccessFile(rawFile, "r").use { raf ->
                val buff = ByteArray(4096)
                var read: Int
                while (raf.read(buff).also { read = it } != -1) {
                    fos.write(buff, 0, read)
                }
            }
        }
    }
}

object ActivityCompatCheck {
    fun hasAudioPermission(context: Context): Boolean {
        return androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}
