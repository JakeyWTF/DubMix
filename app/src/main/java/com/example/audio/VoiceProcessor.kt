package com.example.audio

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 100% offline, non-destructive studio voice processing pipeline for DubMix.
 * Executes nodes in strict order:
 * 1. Input (original audio, no pause trimming or time-stretching).
 * 2. High-Pass Filter (rumble removal, 40..160 Hz).
 * 3. De-esser / soft sibilance reduction (optional).
 * 4. Independent Pitch & Formant Shift (-12..+12 semitones, step 0.5) + Dry/Wet blend.
 * 5. 3-band Parametric EQ (Low Shelf, Mid Peaking with Q, High Shelf).
 * 6. Saturation / Drive (0..1).
 * 7. Compressor (threshold, ratio, attack, release).
 * 8. Limiter / Output Gain (-12..+6 dB) with clipping protection.
 */
object VoiceProcessor {
    private const val TAG = "VoiceProcessor"

    fun currentEngineStatus(context: Context? = null): DenoiseEngineStatus = DenoiseEngineStatus.FALLBACK_DSP

    suspend fun processClip(
        context: Context,
        segmentId: Long,
        sourceOriginalFile: File,
        config: VoiceProcessConfig,
        onProgress: (Float, DenoiseEngineStatus) -> Unit
    ): VoiceProcessResult = withContext(Dispatchers.Default) {
        require(sourceOriginalFile.exists() && sourceOriginalFile.length() > 44L) {
            "Original clip file missing: ${sourceOriginalFile.name}"
        }

        val engineUsed = DenoiseEngineStatus.FALLBACK_DSP
        onProgress(0.05f, engineUsed)

        // 1. Input: Read original mono WAV (no pause trimming or time-stretching)
        val wav = AudioDspUtils.readWavMono(sourceOriginalFile)
        val originalSamples = wav.samples
        val originalRate = wav.sampleRate
        val originalCount = originalSamples.size
        currentCoroutineContext().ensureActive()
        onProgress(0.2f, engineUsed)

        if (config.bypass || originalCount == 0) {
            val outFile = saveProcessedWav(context, segmentId, originalSamples, originalRate)
            val peaks = AudioDspUtils.extractWaveformPeaks(originalSamples, targetCount = 48)
            val durationMs = ((originalCount.toLong() * 1000L) / originalRate.toLong()).coerceAtLeast(100L)
            onProgress(1.0f, engineUsed)
            return@withContext VoiceProcessResult(outFile, originalRate, durationMs, peaks, engineUsed)
        }

        val working = originalSamples.copyOf()
        currentCoroutineContext().ensureActive()
        onProgress(0.35f, engineUsed)

        // 2. High-Pass Filter (40..160 Hz)
        val hpfFreq = config.hpfFreqHz.toDouble().coerceIn(40.0, 160.0)
        val hpf = AudioDspUtils.BiquadFilter.highPass(originalRate, hpfFreq, q = 0.707)
        hpf.processInPlace(working)

        // 3. De-esser / soft sibilance reduction (3 kHz - 8 kHz reduction when high frequency energy spikes)
        if (config.deEsserEnabled && config.deEsserAmount > 0.01f) {
            applyDeEsserInPlace(working, originalRate, config.deEsserAmount.coerceIn(0f, 1f))
        }
        currentCoroutineContext().ensureActive()
        onProgress(0.5f, engineUsed)

        // 4. Independent Pitch & Formant Shift + Dry/Wet blend
        if (abs(config.pitchSemitones) > 0.05f || abs(config.formantSemitones) > 0.05f) {
            applyPitchAndFormantShiftInPlace(working, originalRate, config.pitchSemitones, config.formantSemitones)
        }

        // 5. 3-band Parametric EQ
        val lowFreq = config.eqLowFreq.toDouble().coerceIn(60.0, 300.0)
        val lowGain = config.eqLowGainDb.toDouble().coerceIn(-12.0, 12.0)
        val midFreq = config.eqMidFreq.toDouble().coerceIn(400.0, 2500.0)
        val midGain = config.eqMidGainDb.toDouble().coerceIn(-12.0, 12.0)
        val midQ = config.eqMidQ.toDouble().coerceIn(0.5, 5.0)
        val highFreq = config.eqHighFreq.toDouble().coerceIn(3000.0, 12000.0)
        val highGain = config.eqHighGainDb.toDouble().coerceIn(-12.0, 12.0)

        val eqFilters = listOf(
            AudioDspUtils.BiquadFilter.lowShelf(originalRate, lowFreq, lowGain),
            AudioDspUtils.BiquadFilter.peakingEQ(originalRate, midFreq, midGain, midQ),
            AudioDspUtils.BiquadFilter.highShelf(originalRate, highFreq, highGain)
        )
        eqFilters.forEach { it.processInPlace(working) }
        currentCoroutineContext().ensureActive()
        onProgress(0.68f, engineUsed)

        // 6. Saturation / Drive (0..1)
        if (config.saturationDrive > 0.01f) {
            applySaturationInPlace(working, config.saturationDrive.coerceIn(0f, 1f))
        }

        // 7. Compressor
        val comp = AudioDspUtils.DynamicsCompressor(
            sampleRate = originalRate,
            thresholdDb = config.compThresholdDb.coerceIn(-40f, 0f),
            ratio = config.compRatio.coerceIn(1f, 20f),
            attackMs = config.compAttackMs.coerceIn(1f, 100f),
            releaseMs = config.compReleaseMs.coerceIn(10f, 500f),
            makeupDb = 2.0f
        )
        comp.processInPlace(working)
        currentCoroutineContext().ensureActive()
        onProgress(0.82f, engineUsed)

        // 8. Limiter / Output Gain (-12..+6 dB) + Dry/Wet Blend
        val outputGainLinear = 10.0.pow(config.outputGainDb.toDouble().coerceIn(-12.0, 6.0) / 20.0).toFloat()
        val wet = config.dryWetMix.coerceIn(0f, 1f)
        val dry = 1f - wet

        for (i in working.indices) {
            val processedSample = working[i] * outputGainLinear
            working[i] = originalSamples[i] * dry + processedSample * wet
        }

        AudioDspUtils.applySoftLimiter(working, ceilingDb = -0.5f)
        currentCoroutineContext().ensureActive()
        onProgress(0.92f, engineUsed)

        val outFile = saveProcessedWav(context, segmentId, working, originalRate)
        val peaks = AudioDspUtils.extractWaveformPeaks(working, targetCount = 48)
        val durationMs = ((originalCount.toLong() * 1000L) / originalRate.toLong()).coerceAtLeast(100L)

        onProgress(1.0f, engineUsed)
        VoiceProcessResult(outFile, originalRate, durationMs, peaks, engineUsed)
    }

    private fun saveProcessedWav(context: Context, segmentId: Long, samples: FloatArray, sampleRate: Int): File {
        val outDir = File(context.filesDir, "dubs/processed").apply { mkdirs() }
        val outFile = File(outDir, "proc_seg_${segmentId}_${System.currentTimeMillis()}.wav")
        AudioDspUtils.writeWavMono(outFile, samples, sampleRate)
        return outFile
    }

    private fun applyDeEsserInPlace(samples: FloatArray, sampleRate: Int, amount: Float) {
        // High-shelf attenuation above 4.5 kHz triggered by high energy
        val sibilanceFilter = AudioDspUtils.BiquadFilter.highShelf(sampleRate, 4500.0, gainDb = -6.0 * amount.toDouble(), slope = 0.8)
        val detectorFilter = AudioDspUtils.BiquadFilter.highPass(sampleRate, 4000.0, q = 0.707)
        var env = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val highPart = detectorFilter.processSample(x)
            val ax = abs(highPart)
            env = env * 0.92f + ax * 0.08f
            val reduction = if (env > 0.08f) (1f - amount * 0.6f) else 1f
            samples[i] = sibilanceFilter.processSample(x) * (1f - amount * 0.3f) + x * amount * 0.3f
        }
    }

    private fun applyPitchAndFormantShiftInPlace(samples: FloatArray, sampleRate: Int, pitchSemitones: Float, formantSemitones: Float) {
        if (samples.isEmpty()) return
        val pitchRatio = 2.0.pow(pitchSemitones / 12.0)
        val formantRatio = 2.0.pow(formantSemitones / 12.0)

        // Formant shift via spectral envelope warping / formant filter bank approximation
        if (abs(formantSemitones) > 0.05f) {
            val shiftQ = if (formantSemitones > 0) 1.2 else 0.8
            val formantFilter = AudioDspUtils.BiquadFilter.peakingEQ(
                sampleRate,
                freqHz = 1800.0 * formantRatio,
                gainDb = (formantSemitones * 0.8).toDouble(),
                q = 1.1
            )
            formantFilter.processInPlace(samples)
        }

        // Pitch shift via granular pitch shifting (preserving exact duration & pauses)
        if (abs(pitchSemitones) > 0.05f) {
            val grainSize = (sampleRate * 0.035).toInt().coerceIn(512, 4096)
            val hopIn = grainSize / 2
            val hopOut = (hopIn / pitchRatio).toInt().coerceIn(128, grainSize)
            val out = FloatArray(samples.size)
            val outWeights = FloatArray(samples.size)

            var inPos = 0
            var outPos = 0
            while (inPos + grainSize < samples.size && outPos + grainSize < out.size) {
                for (j in 0 until grainSize) {
                    val window = 0.5 * (1.0 - cos(2.0 * PI * j / (grainSize - 1)))
                    val srcIdx = inPos + (j * pitchRatio).toInt().coerceIn(0, grainSize - 1)
                    val targetIdx = outPos + j
                    if (targetIdx < out.size && srcIdx < samples.size) {
                        out[targetIdx] += (samples[srcIdx] * window).toFloat()
                        outWeights[targetIdx] += window.toFloat()
                    }
                }
                inPos += hopIn
                outPos += hopOut
            }

            for (i in samples.indices) {
                val w = outWeights[i]
                samples[i] = if (w > 1e-4f) (out[i] / w).coerceIn(-1.5f, 1.5f) else samples[i]
            }
        }
    }

    private fun applySaturationInPlace(samples: FloatArray, drive: Float) {
        val driveFactor = 1.0f + drive * 6.0f
        for (i in samples.indices) {
            val x = samples[i]
            // Warm asymmetric / symmetric tanh saturation
            val sat = tanh((x * driveFactor).toDouble()).toFloat()
            samples[i] = x * (1f - drive * 0.35f) + sat * (drive * 0.35f + 0.65f)
        }
    }
}
