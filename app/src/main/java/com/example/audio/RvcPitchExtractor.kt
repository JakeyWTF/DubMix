package com.example.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Extracts emotion-preserving F0 pitch contours at 16 kHz / 160-sample hop (100 Hz = 10 ms/frame).
 *
 * Strategy:
 * 1. Primary: local `rmvpe.onnx` neural F0 extractor (handles both raw-waveform and mel-spectrogram inputs).
 * 2. Fallback: fast pure-Kotlin YIN pitch estimator (preserves questions, intonation, shouts, and keeps
 *    whispers/silence unvoiced at F0 = 0 Hz).
 *
 * Also handles semitone pitch transposition and RVC v2 coarse mel-scale quantization (`1..255`).
 */
internal object RvcPitchExtractor {
    private const val TAG = "RvcPitchExtractor"

    const val SAMPLE_RATE = 16_000
    const val HOP_SIZE = 160 // 10 ms @ 16 kHz
    const val F0_MIN_HZ = 50f
    const val F0_MAX_HZ = 1100f
    private const val RMVPE_BINS = 360
    private const val RMVPE_THRESHOLD = 0.03f

    // Standard RVC v2 coarse mel-scale constants
    private val F0_MEL_MIN = hzToMel(F0_MIN_HZ)
    private val F0_MEL_MAX = hzToMel(F0_MAX_HZ)

    private fun hzToMel(hz: Float): Float = (1127f * ln(1f + hz / 700f))

    /**
     * Runs `rmvpe.onnx` if provided; falls back safely to pure-Kotlin YIN when absent or incompatible.
     *
     * Expected `rmvpe.onnx` tensor contracts supported:
     * - Raw waveform mode: input `[1, samples]` Float32 -> output `[1, T, 360]` (salience) or `[1, T]` (Hz)
     * - Mel spectrogram mode: input `[1, 128, T_mel]` (or `[1, T_mel, 128]`) Float32 -> output `[1, T, 360]`
     *
     * Returns `(f0Hz, usedRmvpe)`.
     */
    fun extractF0(
        env: OrtEnvironment?,
        rmvpeSession: OrtSession?,
        audio16k: FloatArray,
        targetFrames: Int
    ): Pair<FloatArray, Boolean> {
        if (env != null && rmvpeSession != null) {
            try {
                val f0 = runRmvpeOnnx(env, rmvpeSession, audio16k, targetFrames)
                return f0 to true
            } catch (e: OutOfMemoryError) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "RMVPE ONNX unavailable for chunk, falling back to YIN F0: ${e.message}")
            }
        }
        return extractYinF0(audio16k, targetFrames) to false
    }

    /**
     * Applies semitone transposition strictly to voiced F0 values so unvoiced frames
     * (breaths, whispers, consonants, pauses) remain at `0 Hz`.
     */
    fun applyPitchShift(f0Hz: FloatArray, semitones: Int): FloatArray {
        if (semitones == 0) return f0Hz.copyOf()
        val factor = 2.0.pow(semitones.toDouble() / 12.0).toFloat()
        return FloatArray(f0Hz.size) { i ->
            val f = f0Hz[i]
            if (f > 1f) (f * factor).coerceIn(F0_MIN_HZ, F0_MAX_HZ) else 0f
        }
    }

    /**
     * Quantizes continuous F0 (Hz) into RVC v2 coarse integer pitch bins `1..255` (`Int64`).
     * Unvoiced frames (`f0 <= 0`) map to bin `1`.
     */
    fun quantizeF0Coarse(f0Hz: FloatArray): LongArray {
        val out = LongArray(f0Hz.size)
        val melSpan = (F0_MEL_MAX - F0_MEL_MIN).coerceAtLeast(1f)
        for (i in f0Hz.indices) {
            val hz = f0Hz[i]
            if (hz <= 1f) {
                out[i] = 1L
            } else {
                val mel = hzToMel(hz)
                val bin = ((mel - F0_MEL_MIN) * 254f / melSpan + 1f).roundToInt()
                out[i] = bin.coerceIn(1, 255).toLong()
            }
        }
        return out
    }

    private fun runRmvpeOnnx(
        env: OrtEnvironment,
        session: OrtSession,
        audio16k: FloatArray,
        targetFrames: Int
    ): FloatArray {
        val inName = session.inputNames.firstOrNull()
            ?: throw IllegalStateException("RMVPE session has no inputs")
        val inInfo = session.inputInfo[inName]?.info as? TensorInfo
        val inShape = inInfo?.shape ?: longArrayOf(1, audio16k.size.toLong())

        val rawOut: FloatArray = if (inShape.size == 2) {
            // Raw waveform input: [1, samples]
            val shape = longArrayOf(1L, audio16k.size.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(audio16k), shape).use { tensor ->
                session.run(mapOf(inName to tensor)).use { res ->
                    readRmvpeOutput(res[0] as OnnxTensor)
                }
            }
        } else {
            // Mel-spectrogram input: [1, 128, T_mel] (standard RMVPE export)
            val melBins = 128
            val nFrames = targetFrames.coerceAtLeast(1)
            val melData = computeLightweightLogMel(audio16k, nFrames, melBins)
            // Pad T_mel up to multiple of 32 for U-Net pooling inside RMVPE
            val paddedT = ((nFrames + 31) / 32) * 32
            val isChannelLast = inShape.size == 3 && inShape[2] == melBins.toLong()
            val tensorData = if (isChannelLast) {
                // [1, T_mel, 128]
                FloatArray(paddedT * melBins).also { dst ->
                    for (t in 0 until nFrames) {
                        for (m in 0 until melBins) {
                            dst[t * melBins + m] = melData[m * nFrames + t]
                        }
                    }
                }
            } else {
                // [1, 128, T_mel]
                FloatArray(melBins * paddedT).also { dst ->
                    for (m in 0 until melBins) {
                        System.arraycopy(melData, m * nFrames, dst, m * paddedT, nFrames)
                    }
                }
            }
            val shape = if (isChannelLast) {
                longArrayOf(1L, paddedT.toLong(), melBins.toLong())
            } else {
                longArrayOf(1L, melBins.toLong(), paddedT.toLong())
            }
            OnnxTensor.createTensor(env, FloatBuffer.wrap(tensorData), shape).use { tensor ->
                session.run(mapOf(inName to tensor)).use { res ->
                    readRmvpeOutput(res[0] as OnnxTensor)
                }
            }
        }

        return alignLength(rawOut, targetFrames)
    }

    private fun readRmvpeOutput(tensor: OnnxTensor): FloatArray {
        val info = tensor.info as? TensorInfo
        val shape = info?.shape ?: longArrayOf()
        val buf = tensor.floatBuffer
        val flat = FloatArray(buf.remaining())
        buf.get(flat)

        // Salience matrix: [1, T, 360] or [T, 360]
        if (shape.isNotEmpty() && shape.last().toInt() == RMVPE_BINS) {
            val frames = (flat.size / RMVPE_BINS).coerceAtLeast(1)
            return decodeRmvpeSalience(flat, frames)
        }
        // Direct F0 output in Hz: [1, T] or [T]
        return FloatArray(flat.size) { i ->
            val v = flat[i]
            if (v.isFinite() && v in F0_MIN_HZ..F0_MAX_HZ) v else 0f
        }
    }

    /**
     * Standard RMVPE 360-bin pitch salience decoder:
     * cents[k] = 1997.3794084376191 + k * 20.0
     * f0 = 10 * 2^(weightedCents / 1200)
     */
    private fun decodeRmvpeSalience(salience: FloatArray, frames: Int): FloatArray {
        val out = FloatArray(frames)
        val baseCents = 1997.3794084376191
        for (t in 0 until frames) {
            val offset = t * RMVPE_BINS
            var bestBin = 0
            var bestVal = -1f
            for (k in 0 until RMVPE_BINS) {
                val v = salience[offset + k]
                if (v > bestVal) {
                    bestVal = v
                    bestBin = k
                }
            }
            if (bestVal < RMVPE_THRESHOLD) {
                out[t] = 0f
                continue
            }
            val lo = max(0, bestBin - 4)
            val hi = min(RMVPE_BINS - 1, bestBin + 4)
            var num = 0.0
            var den = 0.0
            for (k in lo..hi) {
                val w = salience[offset + k].coerceAtLeast(0f).toDouble()
                num += w * (baseCents + k * 20.0)
                den += w
            }
            if (den <= 1e-6) {
                out[t] = 0f
            } else {
                val cents = num / den
                val hz = (10.0 * 2.0.pow(cents / 1200.0)).toFloat()
                out[t] = if (hz in F0_MIN_HZ..F0_MAX_HZ) hz else 0f
            }
        }
        return out
    }

    /**
     * Lightweight log-mel spectrogram (128 bins, 1024-pt Hann window, 160-sample hop)
     * used only when the user supplies a mel-input `rmvpe.onnx`.
     */
    private fun computeLightweightLogMel(audio: FloatArray, nFrames: Int, nMels: Int): FloatArray {
        val winSize = 1024
        val nFreq = winSize / 2 + 1
        val out = FloatArray(nMels * nFrames)
        val window = FloatArray(winSize) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / winSize)).toFloat()
        }
        val melCenters = IntArray(nMels + 2) { m ->
            val melMin = hzToMel(30f)
            val melMax = hzToMel(8000f)
            val mel = melMin + (melMax - melMin) * m / (nMels + 1)
            val hz = 700f * (kotlin.math.exp(mel / 1127f) - 1f)
            ((hz / (SAMPLE_RATE / 2f)) * (nFreq - 1)).roundToInt().coerceIn(0, nFreq - 1)
        }
        val real = FloatArray(winSize)
        val imag = FloatArray(winSize)
        val mag = FloatArray(nFreq)
        val fft = Radix2Fft1024()

        for (t in 0 until nFrames) {
            val center = t * HOP_SIZE
            val start = center - winSize / 2
            for (i in 0 until winSize) {
                val idx = start + i
                val s = if (idx in audio.indices) audio[idx] else 0f
                real[i] = s * window[i]
                imag[i] = 0f
            }
            fft.fft(real, imag)
            for (k in 0 until nFreq) {
                mag[k] = sqrt(real[k] * real[k] + imag[k] * imag[k])
            }
            for (m in 0 until nMels) {
                val l = melCenters[m]
                val c = melCenters[m + 1]
                val r = melCenters[m + 2]
                var energy = 0f
                if (c > l) {
                    for (k in l..c) {
                        energy += mag[k] * ((k - l).toFloat() / (c - l))
                    }
                }
                if (r > c) {
                    for (k in c..r) {
                        energy += mag[k] * ((r - k).toFloat() / (r - c))
                    }
                }
                out[m * nFrames + t] = ln(max(energy, 1e-5f))
            }
        }
        return out
    }

    /**
     * Pure-Kotlin YIN pitch tracker fallback (no external model required).
     * Carefully separates voiced speech/singing from unvoiced whispers/breaths/silence.
     */
    fun extractYinF0(audio16k: FloatArray, targetFrames: Int): FloatArray {
        val out = FloatArray(targetFrames)
        if (audio16k.isEmpty() || targetFrames <= 0) return out

        val winSize = 640 // 40 ms window
        val minLag = (SAMPLE_RATE / 650f).toInt().coerceAtLeast(16) // ~650 Hz max vocal F0
        val maxLag = (SAMPLE_RATE / 65f).toInt().coerceAtMost(winSize / 2) // ~65 Hz min vocal F0
        val threshold = 0.18f
        val d = FloatArray(maxLag + 1)
        val cmnd = FloatArray(maxLag + 1)

        for (t in 0 until targetFrames) {
            val start = t * HOP_SIZE - winSize / 4
            var energy = 0f
            for (i in 0 until winSize) {
                val idx = start + i
                if (idx in audio16k.indices) {
                    val s = audio16k[idx]
                    energy += s * s
                }
            }
            val rms = sqrt(energy / winSize)
            if (rms < 0.008f) {
                out[t] = 0f // silence / whisper
                continue
            }

            // Squared difference function
            d[0] = 0f
            for (tau in 1..maxLag) {
                var sum = 0f
                val limit = winSize - tau
                var i = 0
                while (i < limit) {
                    val idx1 = start + i
                    val idx2 = idx1 + tau
                    val x1 = if (idx1 in audio16k.indices) audio16k[idx1] else 0f
                    val x2 = if (idx2 in audio16k.indices) audio16k[idx2] else 0f
                    val diff = x1 - x2
                    sum += diff * diff
                    i += 2 // 2x decimation for fast mobile CPU execution
                }
                d[tau] = sum
            }

            // Cumulative mean normalized difference (CMND)
            cmnd[0] = 1f
            var runningSum = 0f
            var chosenLag = -1
            for (tau in 1..maxLag) {
                runningSum += d[tau]
                cmnd[tau] = if (runningSum > 1e-9f) d[tau] * tau / runningSum else 1f
            }

            for (tau in minLag until maxLag) {
                if (cmnd[tau] < threshold) {
                    var best = tau
                    while (best + 1 < maxLag && cmnd[best + 1] < cmnd[best]) {
                        best++
                    }
                    chosenLag = best
                    break
                }
            }

            if (chosenLag > 0) {
                // Parabolic interpolation for smooth sub-sample pitch contours
                val x0 = if (chosenLag > 1) cmnd[chosenLag - 1] else cmnd[chosenLag]
                val x1 = cmnd[chosenLag]
                val x2 = if (chosenLag + 1 < maxLag) cmnd[chosenLag + 1] else cmnd[chosenLag]
                val denom = 2f * (2f * x1 - x2 - x0)
                val shift = if (kotlin.math.abs(denom) > 1e-6f) ((x2 - x0) / denom).coerceIn(-0.5f, 0.5f) else 0f
                val hz = SAMPLE_RATE.toFloat() / (chosenLag + shift).coerceAtLeast(1f)
                out[t] = if (hz in F0_MIN_HZ..F0_MAX_HZ) hz else 0f
            } else {
                out[t] = 0f
            }
        }

        // Light 3-point median smoothing to remove isolated octave glitches while preserving intonation jumps
        val smoothed = out.copyOf()
        for (i in 1 until out.lastIndex) {
            val a = out[i - 1]
            val b = out[i]
            val c = out[i + 1]
            if (b > 0f && a > 0f && c > 0f) {
                smoothed[i] = max(min(a, b), min(max(a, b), c))
            }
        }
        return smoothed
    }

    private fun alignLength(src: FloatArray, target: Int): FloatArray {
        if (src.size == target) return src
        if (src.isEmpty() || target <= 0) return FloatArray(max(0, target))
        return FloatArray(target) { i ->
            val pos = (i.toFloat() / max(1, target - 1)) * (src.size - 1)
            src[pos.toInt().coerceIn(0, src.lastIndex)]
        }
    }

    private class Radix2Fft1024 {
        private val n = 1024
        private val bits = 10
        private val bitRev = IntArray(n)
        private val cosTable = FloatArray(n / 2)
        private val sinTable = FloatArray(n / 2)

        init {
            for (i in 0 until n) {
                var x = i
                var r = 0
                for (b in 0 until bits) {
                    r = (r shl 1) or (x and 1)
                    x = x shr 1
                }
                bitRev[i] = r
            }
            for (k in 0 until n / 2) {
                val angle = -2.0 * PI * k / n
                cosTable[k] = cos(angle).toFloat()
                sinTable[k] = sin(angle).toFloat()
            }
        }

        fun fft(real: FloatArray, imag: FloatArray) {
            for (i in 0 until n) {
                val j = bitRev[i]
                if (j > i) {
                    val tr = real[i]; real[i] = real[j]; real[j] = tr
                    val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
                }
            }
            var size = 2
            while (size <= n) {
                val half = size shr 1
                val step = n / size
                var i = 0
                while (i < n) {
                    var tableIdx = 0
                    for (j in 0 until half) {
                        val wr = cosTable[tableIdx]
                        val wi = sinTable[tableIdx]
                        val idx1 = i + j
                        val idx2 = idx1 + half
                        val tr = wr * real[idx2] - wi * imag[idx2]
                        val ti = wr * imag[idx2] + wi * real[idx2]
                        real[idx2] = real[idx1] - tr
                        imag[idx2] = imag[idx1] - ti
                        real[idx1] += tr
                        imag[idx1] += ti
                        tableIdx += step
                    }
                    i += size
                }
                size = size shl 1
            }
        }
    }
}
