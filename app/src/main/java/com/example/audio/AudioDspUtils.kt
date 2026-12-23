package com.example.audio

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class WavMonoBuffer(
    val samples: FloatArray,
    val sampleRate: Int
)

/**
 * Pure Kotlin offline audio DSP utilities:
 * - Chunk-safe RIFF/WAV PCM16 reader & writer
 * - Duration-preserving mono resampler (arbitrary rate <-> 48 kHz)
 * - Audio EQ Cookbook biquad filters (HPF, LPF, LowShelf, HighShelf, Peaking)
 * - Feed-forward dynamics compressor + soft-knee limiter
 * - Waveform peak extractor for timeline visualization
 */
object AudioDspUtils {

    fun readWavMono(file: File): WavMonoBuffer {
        BufferedInputStream(FileInputStream(file)).use { bis ->
            val allBytes = bis.readBytes()
            if (allBytes.size < 44) {
                throw IllegalArgumentException("WAV file too small: ${file.name}")
            }
            val bb = ByteBuffer.wrap(allBytes).order(ByteOrder.LITTLE_ENDIAN)
            val riff = String(allBytes, 0, 4, Charsets.US_ASCII)
            val wave = String(allBytes, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") {
                throw IllegalArgumentException("Unsupported WAV header in ${file.name}")
            }

            var audioFormat = 1
            var numChannels = 1
            var sampleRate = 44100
            var bitsPerSample = 16
            var dataOffset = -1
            var dataSize = 0

            var offset = 12
            while (offset + 8 <= allBytes.size) {
                val chunkId = String(allBytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = bb.getInt(offset + 4).coerceAtLeast(0)
                val payloadStart = offset + 8
                when (chunkId) {
                    "fmt " -> {
                        if (payloadStart + 16 <= allBytes.size) {
                            audioFormat = bb.getShort(payloadStart).toInt() and 0xFFFF
                            numChannels = (bb.getShort(payloadStart + 2).toInt() and 0xFFFF).coerceAtLeast(1)
                            sampleRate = bb.getInt(payloadStart + 4).coerceIn(8000, 96000)
                            bitsPerSample = (bb.getShort(payloadStart + 14).toInt() and 0xFFFF).coerceAtLeast(8)
                        }
                    }
                    "data" -> {
                        dataOffset = payloadStart
                        dataSize = min(chunkSize, allBytes.size - payloadStart).coerceAtLeast(0)
                        break
                    }
                }
                val paddedSize = chunkSize + (chunkSize and 1)
                offset = payloadStart + paddedSize
            }

            if (dataOffset < 0 || dataSize <= 0) {
                throw IllegalArgumentException("No PCM data chunk in ${file.name}")
            }

            val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
            val frameBytes = bytesPerSample * numChannels
            val frameCount = dataSize / frameBytes
            val mono = FloatArray(frameCount)

            var pos = dataOffset
            for (i in 0 until frameCount) {
                var sum = 0f
                for (ch in 0 until numChannels) {
                    val sampleVal = when {
                        audioFormat == 3 && bitsPerSample == 32 && pos + 4 <= allBytes.size -> {
                            bb.getFloat(pos).coerceIn(-1f, 1f)
                        }
                        bitsPerSample == 16 && pos + 2 <= allBytes.size -> {
                            bb.getShort(pos).toFloat() / 32768f
                        }
                        bitsPerSample == 24 && pos + 3 <= allBytes.size -> {
                            val b0 = allBytes[pos].toInt() and 0xFF
                            val b1 = allBytes[pos + 1].toInt() and 0xFF
                            val b2 = allBytes[pos + 2].toInt() // signed MSB
                            val raw = (b2 shl 16) or (b1 shl 8) or b0
                            raw.toFloat() / 8388608f
                        }
                        bitsPerSample == 8 && pos < allBytes.size -> {
                            ((allBytes[pos].toInt() and 0xFF) - 128) / 128f
                        }
                        else -> 0f
                    }
                    sum += sampleVal
                    pos += bytesPerSample
                }
                mono[i] = (sum / numChannels).coerceIn(-1f, 1f)
            }
            return WavMonoBuffer(mono, sampleRate)
        }
    }

    fun writeWavMono(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        val tmpFile = File(file.parentFile, "${file.name}.tmp")
        val dataSize = samples.size * 2
        val totalDataLen = dataSize + 36
        val byteRate = sampleRate * 2

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // Block align
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val pcmBuffer = ByteBuffer.allocate(min(samples.size, 8192) * 2).order(ByteOrder.LITTLE_ENDIAN)
        FileOutputStream(tmpFile).use { fos ->
            fos.write(header)
            var idx = 0
            while (idx < samples.size) {
                pcmBuffer.clear()
                val end = min(samples.size, idx + 8192)
                for (i in idx until end) {
                    val s = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
                    pcmBuffer.putShort(s.toShort())
                }
                fos.write(pcmBuffer.array(), 0, (end - idx) * 2)
                idx = end
            }
            fos.flush()
        }
        if (file.exists()) file.delete()
        if (!tmpFile.renameTo(file)) {
            tmpFile.copyTo(file, overwrite = true)
            tmpFile.delete()
        }
    }

    /**
     * Resamples mono float PCM using Catmull-Rom / cubic interpolation with exact duration preservation.
     * When [targetLengthOverride] is provided (e.g. original sample count), output length matches identically.
     */
    fun resampleMono(
        input: FloatArray,
        fromRate: Int,
        toRate: Int,
        targetLengthOverride: Int? = null
    ): FloatArray {
        if (input.isEmpty()) return FloatArray(0)
        if (fromRate == toRate && (targetLengthOverride == null || targetLengthOverride == input.size)) {
            return input.copyOf()
        }
        val targetLength = (targetLengthOverride
            ?: ((input.size.toLong() * toRate.toLong()) / fromRate.toLong()).toInt())
            .coerceAtLeast(1)

        if (input.size < 4) {
            return FloatArray(targetLength) { i ->
                val srcPos = (i.toDouble() * fromRate.toDouble()) / toRate.toDouble()
                val idx = srcPos.toInt().coerceIn(0, input.lastIndex)
                input[idx]
            }
        }

        val out = FloatArray(targetLength)
        val ratio = if (targetLength > 1 && targetLengthOverride != null) {
            (input.size - 1).toDouble() / (targetLength - 1).toDouble()
        } else {
            fromRate.toDouble() / toRate.toDouble()
        }
        val lastIdx = input.lastIndex

        for (i in 0 until targetLength) {
            val pos = i * ratio
            val idx = pos.toInt()
            val t = (pos - idx).toFloat()

            val p0 = input[(idx - 1).coerceIn(0, lastIdx)]
            val p1 = input[idx.coerceIn(0, lastIdx)]
            val p2 = input[(idx + 1).coerceIn(0, lastIdx)]
            val p3 = input[(idx + 2).coerceIn(0, lastIdx)]

            // Catmull-Rom cubic interpolation for smooth resampling without aliasing hiss
            val a0 = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3
            val a1 = p0 - 2.5f * p1 + 2.0f * p2 - 0.5f * p3
            val a2 = -0.5f * p0 + 0.5f * p2
            val a3 = p1
            out[i] = (((a0 * t + a1) * t + a2) * t + a3).coerceIn(-1f, 1f)
        }
        return out
    }

    /**
     * Direct Form II Transposed Biquad Filter (Robert Bristow-Johnson Audio EQ Cookbook).
     */
    class BiquadFilter(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun processSample(x: Float): Float {
            val xd = x.toDouble()
            val y = b0 * xd + z1
            z1 = b1 * xd - a1 * y + z2
            z2 = b2 * xd - a2 * y
            return y.toFloat()
        }

        fun processInPlace(samples: FloatArray) {
            for (i in samples.indices) {
                samples[i] = processSample(samples[i])
            }
        }

        companion object {
            private fun normalize(
                b0: Double, b1: Double, b2: Double,
                a0: Double, a1: Double, a2: Double
            ): BiquadFilter = BiquadFilter(
                b0 / a0, b1 / a0, b2 / a0,
                a1 / a0, a2 / a0
            )

            fun highPass(sampleRate: Int, freqHz: Double, q: Double = 0.707): BiquadFilter {
                val w0 = 2.0 * PI * freqHz.coerceIn(20.0, sampleRate * 0.45) / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                return normalize(
                    b0 = (1.0 + cosW0) / 2.0,
                    b1 = -(1.0 + cosW0),
                    b2 = (1.0 + cosW0) / 2.0,
                    a0 = 1.0 + alpha,
                    a1 = -2.0 * cosW0,
                    a2 = 1.0 - alpha
                )
            }

            fun lowPass(sampleRate: Int, freqHz: Double, q: Double = 0.707): BiquadFilter {
                val w0 = 2.0 * PI * freqHz.coerceIn(100.0, sampleRate * 0.47) / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                return normalize(
                    b0 = (1.0 - cosW0) / 2.0,
                    b1 = 1.0 - cosW0,
                    b2 = (1.0 - cosW0) / 2.0,
                    a0 = 1.0 + alpha,
                    a1 = -2.0 * cosW0,
                    a2 = 1.0 - alpha
                )
            }

            fun lowShelf(sampleRate: Int, freqHz: Double, gainDb: Double, slope: Double = 0.9): BiquadFilter {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * freqHz.coerceIn(20.0, sampleRate * 0.45) / sampleRate
                val cosW0 = cos(w0)
                val sinW0 = sin(w0)
                val alpha = (sinW0 / 2.0) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                return normalize(
                    b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha),
                    b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0),
                    b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha),
                    a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha,
                    a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0),
                    a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
                )
            }

            fun highShelf(sampleRate: Int, freqHz: Double, gainDb: Double, slope: Double = 0.9): BiquadFilter {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * freqHz.coerceIn(100.0, sampleRate * 0.47) / sampleRate
                val cosW0 = cos(w0)
                val sinW0 = sin(w0)
                val alpha = (sinW0 / 2.0) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                return normalize(
                    b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha),
                    b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0),
                    b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha),
                    a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha,
                    a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0),
                    a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
                )
            }

            fun peakingEQ(sampleRate: Int, freqHz: Double, gainDb: Double, q: Double = 1.0): BiquadFilter {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * freqHz.coerceIn(20.0, sampleRate * 0.46) / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                return normalize(
                    b0 = 1.0 + alpha * a,
                    b1 = -2.0 * cosW0,
                    b2 = 1.0 - alpha * a,
                    a0 = 1.0 + alpha / a,
                    a1 = -2.0 * cosW0,
                    a2 = 1.0 - alpha / a
                )
            }
        }
    }

    /**
     * Feed-forward soft-knee dynamics compressor for natural broadcast speech leveling.
     */
    class DynamicsCompressor(
        sampleRate: Int,
        private val thresholdDb: Float = -18f,
        private val ratio: Float = 3.0f,
        attackMs: Float = 8f,
        releaseMs: Float = 110f,
        private val makeupDb: Float = 2.0f,
        private val kneeDb: Float = 4.0f
    ) {
        private val attackCoeff = exp(-1.0 / (sampleRate * (attackMs / 1000.0))).toFloat()
        private val releaseCoeff = exp(-1.0 / (sampleRate * (releaseMs / 1000.0))).toFloat()
        private val makeupLin = 10.0.pow(makeupDb / 20.0).toFloat()
        private var envDb = -96f

        fun processSample(x: Float): Float {
            val absX = max(1e-6f, abs(x))
            val inputDb = (20.0 * log10(absX.toDouble())).toFloat()
            envDb = if (inputDb > envDb) {
                attackCoeff * envDb + (1f - attackCoeff) * inputDb
            } else {
                releaseCoeff * envDb + (1f - releaseCoeff) * inputDb
            }

            val overDb = envDb - thresholdDb
            val gainReductionDb = when {
                2f * overDb < -kneeDb -> 0f
                2f * overDb > kneeDb -> overDb * (1f / ratio - 1f)
                else -> {
                    val t = overDb + kneeDb / 2f
                    (1f / ratio - 1f) * (t * t) / (2f * kneeDb)
                }
            }
            val gain = 10.0.pow(gainReductionDb / 20.0).toFloat() * makeupLin
            return x * gain
        }

        fun processInPlace(samples: FloatArray) {
            for (i in samples.indices) {
                samples[i] = processSample(samples[i])
            }
        }
    }

    /**
     * Smooth soft-knee ceiling limiter to prevent digital clipping.
     */
    fun applySoftLimiter(samples: FloatArray, ceilingDb: Float = -0.5f) {
        val ceiling = 10.0.pow(ceilingDb / 20.0).toFloat()
        val knee = ceiling * 0.82f
        val range = (ceiling - knee).coerceAtLeast(0.01f)
        for (i in samples.indices) {
            val x = samples[i]
            val ax = abs(x)
            samples[i] = if (ax <= knee) {
                x
            } else {
                val sign = if (x >= 0f) 1f else -1f
                val excess = (ax - knee) / range
                val limited = knee + range * tanh(excess.toDouble()).toFloat()
                sign * limited.coerceAtMost(ceiling)
            }
        }
    }

    /**
     * Computes perceptual waveform peaks matching AudioRecorderManager's scale.
     */
    fun extractWaveformPeaks(samples: FloatArray, targetCount: Int = 48): List<Float> {
        if (samples.isEmpty() || targetCount <= 0) return List(targetCount.coerceAtLeast(1)) { 0.1f }
        val bucketSize = max(1, samples.size / targetCount)
        val out = ArrayList<Float>(targetCount)
        for (b in 0 until targetCount) {
            val start = (b * samples.size) / targetCount
            val end = min(samples.size, max(start + 1, start + bucketSize))
            var sumSq = 0.0
            var peak = 0f
            val count = (end - start).coerceAtLeast(1)
            for (i in start until end) {
                val v = samples[i]
                sumSq += (v * v).toDouble()
                val av = abs(v)
                if (av > peak) peak = av
            }
            val rms = sqrt(sumSq / count)
            val db = if (rms <= 1e-5) -60.0 else 20.0 * log10(rms)
            val rmsNorm = ((db + 52.0) / 48.0).toFloat().coerceIn(0f, 1f)
            val blended = max(rmsNorm, peak * 0.7f).coerceIn(0.06f, 1f)
            out.add(blended)
        }
        return out
    }
}
