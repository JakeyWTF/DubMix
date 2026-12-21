package com.example.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

class AudioRecorderManager(private val context: Context) {
    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private val sampleRate = 44100
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    private val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel

    private var isRecording = false
    private var isMuted = false

    fun setMuted(muted: Boolean) {
        isMuted = muted
    }

    fun startRecording(outputFile: File, preset: String, onAmplitude: (Float) -> Unit): Boolean {
        if (isRecording) return false
        try {
            if (ActivityCompatCheck.hasAudioPermission(context)) {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    maxOf(bufferSize, 2048 * 2)
                )
            } else {
                return false
            }

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                return false
            }

            audioRecord?.startRecording()
            isRecording = true

            recordingJob = CoroutineScope(Dispatchers.IO).launch {
                val pcmFile = File(outputFile.parentFile, "temp_${System.currentTimeMillis()}.pcm")
                val fos = FileOutputStream(pcmFile)
                val buffer = ByteArray(bufferSize)

                try {
                    while (isRecording) {
                        val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                        if (read > 0) {
                            var sum = 0L
                            for (i in 0 until read step 2) {
                                val sample = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
                                val shortSample = if (sample > 32767) sample - 65536 else sample
                                sum += (shortSample * shortSample).toLong()
                            }
                            val rms = kotlin.math.sqrt((sum / (read / 2)).toDouble())
                            val norm = (rms / 32767.0).toFloat().coerceIn(0f, 1f)
                            _micLevel.value = norm
                            onAmplitude(norm)

                            if (isMuted) {
                                java.util.Arrays.fill(buffer, 0, read, 0.toByte())
                            } else {
                                applyPresetEffects(buffer, read, preset)
                            }

                            fos.write(buffer, 0, read)
                        }
                    }
                } catch (e: Exception) {
                    Log.e("AudioRecorder", "Recording error", e)
                } finally {
                    fos.close()
                    audioRecord?.stop()
                    audioRecord?.release()
                    audioRecord = null

                    rawToWave(pcmFile, outputFile)
                    if (pcmFile.exists()) pcmFile.delete()
                }
            }
            return true
        } catch (e: Exception) {
            Log.e("AudioRecorder", "Failed to start recording", e)
            isRecording = false
            return false
        }
    }

    fun stopRecording() {
        isRecording = false
        recordingJob?.cancel()
        recordingJob = null
        _micLevel.value = 0f
    }

    private fun applyPresetEffects(buffer: ByteArray, length: Int, preset: String) {
        when (preset) {
            "Low" -> {
                for (i in 0 until length step 4) {
                    if (i + 1 < length) {
                        val s1 = (buffer[i].toInt() and 0xFF) or (buffer[i+1].toInt() shl 8)
                        val v1 = if (s1 > 32767) s1 - 65536 else s1
                        val muffled = (v1 * 0.85).toInt().coerceIn(-32768, 32767)
                        buffer[i] = (muffled and 0xFF).toByte()
                        buffer[i+1] = ((muffled shr 8) and 0xFF).toByte()
                    }
                }
            }
            "High" -> {
                for (i in 0 until length step 2) {
                    val s = (buffer[i].toInt() and 0xFF) or ((if(i+1<length) buffer[i+1].toInt() else 0) shl 8)
                    val v = if (s > 32767) s - 65536 else s
                    val boosted = (v * 1.2).toInt().coerceIn(-32768, 32767)
                    buffer[i] = (boosted and 0xFF).toByte()
                    if(i+1<length) buffer[i+1] = ((boosted shr 8) and 0xFF).toByte()
                }
            }
            "WalkieTalkie" -> {
                for (i in 0 until length step 2) {
                    val s = (buffer[i].toInt() and 0xFF) or ((if(i+1<length) buffer[i+1].toInt() else 0) shl 8)
                    val v = if (s > 32767) s - 65536 else s
                    val distorted = if (v > 10000) 15000 else if (v < -10000) -15000 else v * 1.5
                    val clipped = distorted.toInt().coerceIn(-32768, 32767)
                    buffer[i] = (clipped and 0xFF).toByte()
                    if(i+1<length) buffer[i+1] = ((clipped shr 8) and 0xFF).toByte()
                }
            }
            else -> {}
        }
    }

    private fun rawToWave(rawFile: File, waveFile: File) {
        val rawLength = rawFile.length().toInt()
        val totalDataLen = rawLength + 36
        val byteRate = sampleRate * 2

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
        header[39] = 'e'.code.toByte()
        header[40] = (rawLength and 0xff).toByte()
        header[41] = ((rawLength shr 8) and 0xff).toByte()
        header[42] = ((rawLength shr 16) and 0xff).toByte()
        header[43] = ((rawLength shr 24) and 0xff).toByte()

        val fos = FileOutputStream(waveFile)
        fos.write(header)
        val raf = RandomAccessFile(rawFile, "r")
        val buff = ByteArray(4096)
        var read: Int
        while (raf.read(buff).also { read = it } != -1) {
            fos.write(buff, 0, read)
        }
        raf.close()
        fos.close()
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
