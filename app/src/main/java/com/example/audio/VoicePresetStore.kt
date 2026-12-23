package com.example.audio

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class VoiceUserPreset(
    val id: String,
    val name: String,
    val config: VoiceProcessConfig
)

object VoicePresetStore {
    private const val TAG = "VoicePresetStore"
    private const val PRESETS_FILE_NAME = "voice_presets.json"

    private fun getPresetsFile(context: Context): File {
        return File(context.filesDir, PRESETS_FILE_NAME)
    }

    fun loadPresets(context: Context): List<VoiceUserPreset> {
        val file = getPresetsFile(context)
        if (!file.exists() || file.length() <= 2L) return emptyList()
        return try {
            val jsonStr = file.readText()
            val jsonArr = JSONArray(jsonStr)
            val list = mutableListOf<VoiceUserPreset>()
            for (i in 0 until jsonArr.length()) {
                val obj = jsonArr.optJSONObject(i) ?: continue
                val id = obj.optString("id", System.currentTimeMillis().toString())
                val name = obj.optString("name", "Preset $i")
                val cfgObj = obj.optJSONObject("config")
                val config = if (cfgObj != null) {
                    VoiceProcessConfig(
                        bypass = cfgObj.optBoolean("bypass", false),
                        presetId = id,
                        presetName = name,
                        hpfFreqHz = cfgObj.optDouble("hpfFreqHz", 80.0).toFloat(),
                        deEsserEnabled = cfgObj.optBoolean("deEsserEnabled", false),
                        deEsserAmount = cfgObj.optDouble("deEsserAmount", 0.5).toFloat(),
                        pitchSemitones = cfgObj.optDouble("pitchSemitones", 0.0).toFloat(),
                        formantSemitones = cfgObj.optDouble("formantSemitones", 0.0).toFloat(),
                        dryWetMix = cfgObj.optDouble("dryWetMix", 1.0).toFloat(),
                        eqLowFreq = cfgObj.optDouble("eqLowFreq", 120.0).toFloat(),
                        eqLowGainDb = cfgObj.optDouble("eqLowGainDb", 0.0).toFloat(),
                        eqMidFreq = cfgObj.optDouble("eqMidFreq", 1000.0).toFloat(),
                        eqMidGainDb = cfgObj.optDouble("eqMidGainDb", 0.0).toFloat(),
                        eqMidQ = cfgObj.optDouble("eqMidQ", 1.0).toFloat(),
                        eqHighFreq = cfgObj.optDouble("eqHighFreq", 6000.0).toFloat(),
                        eqHighGainDb = cfgObj.optDouble("eqHighGainDb", 0.0).toFloat(),
                        saturationDrive = cfgObj.optDouble("saturationDrive", 0.0).toFloat(),
                        compThresholdDb = cfgObj.optDouble("compThresholdDb", -20.0).toFloat(),
                        compRatio = cfgObj.optDouble("compRatio", 3.0).toFloat(),
                        compAttackMs = cfgObj.optDouble("compAttackMs", 10.0).toFloat(),
                        compReleaseMs = cfgObj.optDouble("compReleaseMs", 100.0).toFloat(),
                        outputGainDb = cfgObj.optDouble("outputGainDb", 0.0).toFloat()
                    )
                } else {
                    VoiceProcessConfig()
                }
                list.add(VoiceUserPreset(id, name, config))
            }
            list
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load presets: ${e.message}", e)
            emptyList()
        }
    }

    fun savePresets(context: Context, presets: List<VoiceUserPreset>) {
        val file = getPresetsFile(context)
        try {
            val jsonArr = JSONArray()
            for (p in presets) {
                val obj = JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    val cfgObj = JSONObject().apply {
                        put("bypass", p.config.bypass)
                        put("hpfFreqHz", p.config.hpfFreqHz.toDouble())
                        put("deEsserEnabled", p.config.deEsserEnabled)
                        put("deEsserAmount", p.config.deEsserAmount.toDouble())
                        put("pitchSemitones", p.config.pitchSemitones.toDouble())
                        put("formantSemitones", p.config.formantSemitones.toDouble())
                        put("dryWetMix", p.config.dryWetMix.toDouble())
                        put("eqLowFreq", p.config.eqLowFreq.toDouble())
                        put("eqLowGainDb", p.config.eqLowGainDb.toDouble())
                        put("eqMidFreq", p.config.eqMidFreq.toDouble())
                        put("eqMidGainDb", p.config.eqMidGainDb.toDouble())
                        put("eqMidQ", p.config.eqMidQ.toDouble())
                        put("eqHighFreq", p.config.eqHighFreq.toDouble())
                        put("eqHighGainDb", p.config.eqHighGainDb.toDouble())
                        put("saturationDrive", p.config.saturationDrive.toDouble())
                        put("compThresholdDb", p.config.compThresholdDb.toDouble())
                        put("compRatio", p.config.compRatio.toDouble())
                        put("compAttackMs", p.config.compAttackMs.toDouble())
                        put("compReleaseMs", p.config.compReleaseMs.toDouble())
                        put("outputGainDb", p.config.outputGainDb.toDouble())
                    }
                    put("config", cfgObj)
                }
                jsonArr.put(obj)
            }
            file.writeText(jsonArr.toString(2))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save presets: ${e.message}", e)
        }
    }

    fun addPreset(context: Context, name: String, config: VoiceProcessConfig): VoiceUserPreset {
        val current = loadPresets(context).toMutableList()
        val id = "preset_${System.currentTimeMillis()}"
        val cleanName = name.trim().ifBlank { "Preset ${current.size + 1}" }
        val updatedConfig = config.copy(presetId = id, presetName = cleanName)
        val newPreset = VoiceUserPreset(id, cleanName, updatedConfig)
        current.add(newPreset)
        savePresets(context, current)
        return newPreset
    }

    fun updatePreset(context: Context, id: String, name: String, config: VoiceProcessConfig): List<VoiceUserPreset> {
        val current = loadPresets(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        val cleanName = name.trim().ifBlank { "Preset" }
        val updatedConfig = config.copy(presetId = id, presetName = cleanName)
        if (idx >= 0) {
            current[idx] = VoiceUserPreset(id, cleanName, updatedConfig)
        } else {
            current.add(VoiceUserPreset(id, cleanName, updatedConfig))
        }
        savePresets(context, current)
        return current
    }

    fun deletePreset(context: Context, id: String): List<VoiceUserPreset> {
        val current = loadPresets(context).filter { it.id != id }
        savePresets(context, current)
        current
        return current
    }

    fun exportToJsonString(context: Context): String {
        return getPresetsFile(context).takeIf { it.exists() }?.readText().orEmpty()
    }

    fun importFromJsonString(context: Context, jsonStr: String): List<VoiceUserPreset> {
        return try {
            val jsonArr = JSONArray(jsonStr)
            val list = mutableListOf<VoiceUserPreset>()
            for (i in 0 until jsonArr.length()) {
                val obj = jsonArr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "preset_${System.currentTimeMillis()}_$i")
                val name = obj.optString("name", "Imported $i")
                val cfgObj = obj.optJSONObject("config")
                val config = if (cfgObj != null) {
                    VoiceProcessConfig(
                        bypass = cfgObj.optBoolean("bypass", false),
                        presetId = id,
                        presetName = name,
                        hpfFreqHz = cfgObj.optDouble("hpfFreqHz", 80.0).toFloat(),
                        deEsserEnabled = cfgObj.optBoolean("deEsserEnabled", false),
                        deEsserAmount = cfgObj.optDouble("deEsserAmount", 0.5).toFloat(),
                        pitchSemitones = cfgObj.optDouble("pitchSemitones", 0.0).toFloat(),
                        formantSemitones = cfgObj.optDouble("formantSemitones", 0.0).toFloat(),
                        dryWetMix = cfgObj.optDouble("dryWetMix", 1.0).toFloat(),
                        eqLowFreq = cfgObj.optDouble("eqLowFreq", 120.0).toFloat(),
                        eqLowGainDb = cfgObj.optDouble("eqLowGainDb", 0.0).toFloat(),
                        eqMidFreq = cfgObj.optDouble("eqMidFreq", 1000.0).toFloat(),
                        eqMidGainDb = cfgObj.optDouble("eqMidGainDb", 0.0).toFloat(),
                        eqMidQ = cfgObj.optDouble("eqMidQ", 1.0).toFloat(),
                        eqHighFreq = cfgObj.optDouble("eqHighFreq", 6000.0).toFloat(),
                        eqHighGainDb = cfgObj.optDouble("eqHighGainDb", 0.0).toFloat(),
                        saturationDrive = cfgObj.optDouble("saturationDrive", 0.0).toFloat(),
                        compThresholdDb = cfgObj.optDouble("compThresholdDb", -20.0).toFloat(),
                        compRatio = cfgObj.optDouble("compRatio", 3.0).toFloat(),
                        compAttackMs = cfgObj.optDouble("compAttackMs", 10.0).toFloat(),
                        compReleaseMs = cfgObj.optDouble("compReleaseMs", 100.0).toFloat(),
                        outputGainDb = cfgObj.optDouble("outputGainDb", 0.0).toFloat()
                    )
                } else {
                    VoiceProcessConfig()
                }
                list.add(VoiceUserPreset(id, name, config))
            }
            savePresets(context, list)
            list
        } catch (e: Exception) {
            Log.e(TAG, "Import failed: ${e.message}", e)
            loadPresets(context)
        }
    }
}
