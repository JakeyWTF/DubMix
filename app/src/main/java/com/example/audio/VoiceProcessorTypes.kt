package com.example.audio

import java.io.File

data class VoiceProcessConfig(
    val bypass: Boolean = false,
    val presetId: String? = null,
    val presetName: String? = null,
    // 1. High-Pass Filter (40..160 Hz)
    val hpfFreqHz: Float = 80f,
    // 2. De-esser / soft sibilance reduction
    val deEsserEnabled: Boolean = false,
    val deEsserAmount: Float = 0.5f, // 0..1
    // 3. Independent Pitch & Formant Shift (-12..+12 semitones, step 0.5)
    val pitchSemitones: Float = 0f,
    val formantSemitones: Float = 0f,
    // Blend / Dry-Wet (0..1)
    val dryWetMix: Float = 1.0f,
    // 4. 3-band Parametric EQ
    val eqLowFreq: Float = 120f, // 60..300
    val eqLowGainDb: Float = 0f, // -12..+12
    val eqMidFreq: Float = 1000f, // 400..2500
    val eqMidGainDb: Float = 0f, // -12..+12
    val eqMidQ: Float = 1.0f, // 0.5..5.0
    val eqHighFreq: Float = 6000f, // 3000..12000
    val eqHighGainDb: Float = 0f, // -12..+12
    // 5. Saturation / Drive (0..1)
    val saturationDrive: Float = 0f,
    // 6. Compressor (-40..0 dB, ratio 1..20, attack 1..100ms, release 10..500ms)
    val compThresholdDb: Float = -20f,
    val compRatio: Float = 3.0f,
    val compAttackMs: Float = 10f,
    val compReleaseMs: Float = 100f,
    // 7. Limiter / Output Gain (-12..+6 dB)
    val outputGainDb: Float = 0f
)

data class VoiceProcessResult(
    val outputFile: File,
    val originalSampleRate: Int,
    val durationMs: Long,
    val waveformPeaks: List<Float>,
    val engineUsed: DenoiseEngineStatus
)

data class VoiceProcessingUiState(
    val segmentId: Long? = null,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val engineStatus: DenoiseEngineStatus = DenoiseEngineStatus.FALLBACK_DSP,
    val error: String? = null
)

enum class DenoiseEngineStatus(val badgeText: String) {
    DTLN_ONNX("DTLN Neural AI"),
    RNNOISE_NATIVE("RNNoise Native"),
    FALLBACK_DSP("DSP Studio")
}
