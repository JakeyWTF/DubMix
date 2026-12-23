package com.example.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 100% offline neural speech enhancement engine powered by DTLN (Dual-Signal Transformation LSTM Network)
 * running locally on-device via ONNX Runtime Android.
 *
 * Models bundled in `app/src/main/assets/models/`:
 *   - dtln_model_1.onnx (STFT magnitude mask estimation, 257 bins)
 *   - dtln_model_2.onnx (Time-domain synthesis refinement, 512 samples)
 *
 * License: MIT (Nils L. Westhausen / breizhn/DTLN)
 * Sample rate: 16 kHz mono, blockLen = 512, blockShift = 128, algorithmic delay = 384 samples (24 ms).
 */
object DtlnOnnxDenoiser {
    private const val TAG = "DtlnOnnxDenoiser"
    private const val MODEL_1_FILE = "dtln_model_1.onnx"
    private const val MODEL_2_FILE = "dtln_model_2.onnx"
    private const val MODEL_1_ASSET = "models/$MODEL_1_FILE"
    private const val MODEL_2_ASSET = "models/$MODEL_2_FILE"
    const val INTERNAL_MODELS_SUBDIR = "models"

    const val MODEL_SAMPLE_RATE = 16_000
    private const val BLOCK_LEN = 512
    private const val BLOCK_SHIFT = 128
    private const val FFT_BINS = BLOCK_LEN / 2 + 1 // 257
    private const val DELAY_BLOCKS = (BLOCK_LEN - BLOCK_SHIFT) / BLOCK_SHIFT // 3 blocks (384 samples)

    @Volatile
    private var availabilityCache: Boolean? = null

    fun clearCache() {
        availabilityCache = null
    }

    fun modelsDir(context: Context): java.io.File =
        java.io.File(context.filesDir, INTERNAL_MODELS_SUBDIR).apply { mkdirs() }

    private fun localModelFiles(context: Context): Pair<java.io.File, java.io.File> {
        val dir = java.io.File(context.filesDir, INTERNAL_MODELS_SUBDIR)
        return java.io.File(dir, MODEL_1_FILE) to java.io.File(dir, MODEL_2_FILE)
    }

    fun isAvailable(context: Context): Boolean {
        availabilityCache?.let { return it }
        val (f1, f2) = localModelFiles(context)
        val hasLocalFiles = f1.isFile && f1.length() > 1024L && f2.isFile && f2.length() > 1024L
        val ok = if (hasLocalFiles) {
            true
        } else {
            try {
                val assets = context.assets
                val m1 = assets.open(MODEL_1_ASSET).use { it.available() > 0 }
                val m2 = assets.open(MODEL_2_ASSET).use { it.available() > 0 }
                m1 && m2
            } catch (_: Exception) {
                false
            }
        }
        availabilityCache = ok
        return ok
    }

    /**
     * Runs full-clip 100% offline neural denoising via DTLN on a mono signal at [sourceSampleRate].
     * Preserves exact output length & timing (0.0 ms drift via exact 384-sample delay compensation)
     * and preserves subtle speech-gated high-frequency air (>7.2 kHz) so voice never sounds muffled!
     */
    suspend fun denoiseMono(
        context: Context,
        originalSamples: FloatArray,
        sourceSampleRate: Int,
        onProgress: (Float) -> Unit
    ): FloatArray {
        val originalCount = originalSamples.size
        if (originalCount == 0) return FloatArray(0)

        // 1. Resample input to DTLN's native 16 kHz mono
        val in16k = AudioDspUtils.resampleMono(
            input = originalSamples,
            fromRate = sourceSampleRate,
            toRate = MODEL_SAMPLE_RATE
        )
        val total16kSamples = in16k.size
        val paddedLen = total16kSamples + BLOCK_LEN + (DELAY_BLOCKS * BLOCK_SHIFT)
        val paddedIn = FloatArray(paddedLen)
        System.arraycopy(in16k, 0, paddedIn, 0, total16kSamples)

        val numBlocks = ((paddedLen - (BLOCK_LEN - BLOCK_SHIFT)) / BLOCK_SHIFT).coerceAtLeast(1)
        val out16kPadded = FloatArray(paddedLen)

        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }

        val (f1, f2) = localModelFiles(context)
        val useLocalFiles = f1.isFile && f1.length() > 1024L && f2.isFile && f2.length() > 1024L

        var session1: OrtSession? = null
        var session2: OrtSession? = null
        try {
            if (useLocalFiles) {
                session1 = env.createSession(f1.absolutePath, opts)
                session2 = env.createSession(f2.absolutePath, opts)
            } else {
                val m1Bytes = context.assets.open(MODEL_1_ASSET).use { it.readBytes() }
                val m2Bytes = context.assets.open(MODEL_2_ASSET).use { it.readBytes() }
                session1 = env.createSession(m1Bytes, opts)
                session2 = env.createSession(m2Bytes, opts)
            }

            val m1InNames = session1.inputNames.toList()
            val m2InNames = session2.inputNames.toList()
            require(m1InNames.size >= 2 && m2InNames.size >= 2) {
                "Unexpected DTLN ONNX input count: m1=${m1InNames.size}, m2=${m2InNames.size}"
            }

            val stateShape1 = resolveConcreteShape(session1.inputInfo[m1InNames[1]]?.info as? TensorInfo)
            val stateShape2 = resolveConcreteShape(session2.inputInfo[m2InNames[1]]?.info as? TensorInfo)
            val magShape = longArrayOf(1, 1, FFT_BINS.toLong())
            val blockShape = longArrayOf(1, 1, BLOCK_LEN.toLong())

            var stateData1 = FloatArray(elementCount(stateShape1))
            var stateData2 = FloatArray(elementCount(stateShape2))

            val inBuffer = FloatArray(BLOCK_LEN)
            val outBuffer = FloatArray(BLOCK_LEN)
            val fftReal = FloatArray(BLOCK_LEN)
            val fftImag = FloatArray(BLOCK_LEN)
            val mag = FloatArray(FFT_BINS)
            val cosPhase = FloatArray(FFT_BINS)
            val sinPhase = FloatArray(FFT_BINS)
            val estBlock = FloatArray(BLOCK_LEN)

            val fft = Radix2Fft512()

            for (idx in 0 until numBlocks) {
                if (idx % 12 == 0) {
                    currentCoroutineContext().ensureActive()
                    onProgress((idx.toFloat() / numBlocks.toFloat()).coerceIn(0f, 1f))
                }

                // Shift input sliding window left by BLOCK_SHIFT (128) and append new samples
                System.arraycopy(inBuffer, BLOCK_SHIFT, inBuffer, 0, BLOCK_LEN - BLOCK_SHIFT)
                val srcStart = idx * BLOCK_SHIFT
                System.arraycopy(paddedIn, srcStart, inBuffer, BLOCK_LEN - BLOCK_SHIFT, BLOCK_SHIFT)

                // Forward real FFT (512) -> magnitude + unit phase
                System.arraycopy(inBuffer, 0, fftReal, 0, BLOCK_LEN)
                fftImag.fill(0f)
                fft.fft(fftReal, fftImag, inverse = false)

                for (k in 0 until FFT_BINS) {
                    val re = fftReal[k]
                    val im = fftImag[k]
                    val m = sqrt(re * re + im * im)
                    mag[k] = m
                    if (m > 1e-9f) {
                        cosPhase[k] = re / m
                        sinPhase[k] = im / m
                    } else {
                        cosPhase[k] = 1f
                        sinPhase[k] = 0f
                    }
                }

                // Stage 1: STFT magnitude mask prediction
                val mask = OnnxTensor.createTensor(env, FloatBuffer.wrap(mag), magShape).use { magTensor ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(stateData1), stateShape1).use { state1Tensor ->
                        val inputs1 = mapOf(
                            m1InNames[0] to magTensor,
                            m1InNames[1] to state1Tensor
                        )
                        session1.run(inputs1).use { res1 ->
                            val maskBuf = (res1[0] as OnnxTensor).floatBuffer
                            val outMask = FloatArray(FFT_BINS)
                            maskBuf.get(outMask)

                            val nextStateBuf = (res1[1] as OnnxTensor).floatBuffer
                            nextStateBuf.get(stateData1)
                            outMask
                        }
                    }
                }

                // Apply predicted mask to complex spectrum + conjugate symmetry + inverse FFT
                for (k in 0 until FFT_BINS) {
                    val scaled = mag[k] * mask[k]
                    fftReal[k] = scaled * cosPhase[k]
                    fftImag[k] = if (k == 0 || k == FFT_BINS - 1) 0f else scaled * sinPhase[k]
                }
                for (k in 1 until FFT_BINS - 1) {
                    val mirror = BLOCK_LEN - k
                    fftReal[mirror] = fftReal[k]
                    fftImag[mirror] = -fftImag[k]
                }
                fft.fft(fftReal, fftImag, inverse = true)
                System.arraycopy(fftReal, 0, estBlock, 0, BLOCK_LEN)

                // Stage 2: Time-domain synthesis refinement
                val outBlock = OnnxTensor.createTensor(env, FloatBuffer.wrap(estBlock), blockShape).use { blkTensor ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(stateData2), stateShape2).use { state2Tensor ->
                        val inputs2 = mapOf(
                            m2InNames[0] to blkTensor,
                            m2InNames[1] to state2Tensor
                        )
                        session2.run(inputs2).use { res2 ->
                            val outBuf = (res2[0] as OnnxTensor).floatBuffer
                            val refined = FloatArray(BLOCK_LEN)
                            outBuf.get(refined)

                            val nextStateBuf = (res2[1] as OnnxTensor).floatBuffer
                            nextStateBuf.get(stateData2)
                            refined
                        }
                    }
                }

                // Overlap-add into synthesis buffer
                System.arraycopy(outBuffer, BLOCK_SHIFT, outBuffer, 0, BLOCK_LEN - BLOCK_SHIFT)
                for (i in (BLOCK_LEN - BLOCK_SHIFT) until BLOCK_LEN) {
                    outBuffer[i] = 0f
                }
                for (i in 0 until BLOCK_LEN) {
                    outBuffer[i] += outBlock[i]
                }

                val outStart = idx * BLOCK_SHIFT
                if (outStart + BLOCK_SHIFT <= out16kPadded.size) {
                    System.arraycopy(outBuffer, 0, out16kPadded, outStart, BLOCK_SHIFT)
                }
            }
        } finally {
            try { session1?.close() } catch (_: Exception) {}
            try { session2?.close() } catch (_: Exception) {}
            try { opts.close() } catch (_: Exception) {}
        }

        // Exact algorithmic delay compensation (3 * 128 = 384 samples) -> 0.0 ms drift!
        val delaySamples = DELAY_BLOCKS * BLOCK_SHIFT
        val aligned16k = FloatArray(total16kSamples)
        val avail = min(total16kSamples, (out16kPadded.size - delaySamples).coerceAtLeast(0))
        if (avail > 0) {
            System.arraycopy(out16kPadded, delaySamples, aligned16k, 0, avail)
        }

        // 2. Resample cleanly back to original sample rate with EXACT original sample count
        val cleanFull = AudioDspUtils.resampleMono(
            input = aligned16k,
            fromRate = MODEL_SAMPLE_RATE,
            toRate = sourceSampleRate,
            targetLengthOverride = originalCount
        )

        // 3. Preserve natural consonant "air" (>7.2 kHz) gated strictly by DTLN's cleaned speech envelope
        //    so speech stays full-band & crisp while silent pauses stay completely noise-free!
        if (sourceSampleRate >= 24_000) {
            val airFilter = AudioDspUtils.BiquadFilter.highPass(sourceSampleRate, 7200.0, q = 0.707)
            var envFollower = 0f
            for (i in 0 until originalCount) {
                val cleanAbs = kotlin.math.abs(cleanFull[i])
                envFollower = if (cleanAbs > envFollower) {
                    envFollower * 0.96f + cleanAbs * 0.04f
                } else {
                    envFollower * 0.9992f + cleanAbs * 0.0008f
                }
                val airGate = ((envFollower - 0.015f) / 0.055f).coerceIn(0f, 1f)
                val air = airFilter.processSample(originalSamples[i]) * airGate * 0.72f
                cleanFull[i] = (cleanFull[i] + air).coerceIn(-1f, 1f)
            }
        }

        onProgress(1f)
        Log.d(TAG, "DTLN processed $originalCount samples @ ${sourceSampleRate}Hz cleanly")
        return cleanFull
    }

    private fun resolveConcreteShape(info: TensorInfo?): LongArray {
        val raw = info?.shape ?: return longArrayOf(1, 2, 128, 2)
        return LongArray(raw.size) { i -> if (raw[i] > 0L) raw[i] else 1L }
    }

    private fun elementCount(shape: LongArray): Int {
        var acc = 1L
        for (d in shape) acc *= max(1L, d)
        return acc.toInt().coerceAtLeast(1)
    }

    /**
     * Zero-allocation in-place Radix-2 Cooley-Tukey FFT for N = 512.
     */
    private class Radix2Fft512 {
        private val n = BLOCK_LEN
        private val bits = 9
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

        fun fft(real: FloatArray, imag: FloatArray, inverse: Boolean) {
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
                        val wi = if (inverse) -sinTable[tableIdx] else sinTable[tableIdx]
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

            if (inverse) {
                val invN = 1f / n
                for (i in 0 until n) {
                    real[i] *= invN
                    imag[i] *= invN
                }
            }
        }
    }
}
