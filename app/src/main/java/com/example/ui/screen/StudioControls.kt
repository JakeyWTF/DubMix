package com.example.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import com.example.audio.DenoiseEngineStatus
import com.example.audio.VideoMediaUtils
import com.example.audio.VoiceProcessConfig
import com.example.audio.VoiceProcessingUiState
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VoiceTrackEntity
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import com.example.viewmodel.StudioState
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun MicLevelMeter(
    palette: StudioPalette,
    micLevel: Float,
    isMicMuted: Boolean,
    modifier: Modifier = Modifier
) {
    // Live 12-bar LED Microphone Level Meter (green -> yellow -> red)
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.testTag("mic_level_meter")
    ) {
        Icon(
            imageVector = if (isMicMuted) AppIcons.MicOff else AppIcons.Mic,
            contentDescription = null,
            tint = if (isMicMuted) palette.accentRed else palette.textSecondary,
            modifier = Modifier.size(16.dp)
        )
        val barsCount = 12
        val activeBars = if (isMicMuted) 0 else (micLevel * barsCount).roundToInt().coerceIn(0, barsCount)
        for (i in 0 until barsCount) {
            val activeColor = when {
                i < 7 -> Color(0xFF34C759)
                i < 10 -> Color(0xFFFFD60A)
                else -> Color(0xFFFF3B30)
            }
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i < activeBars) activeColor else palette.trackSlot)
            )
        }
    }
}

@Composable
fun OriginalVolumeStrip(
    palette: StudioPalette,
    originalVolume: Float,
    isOriginalMuted: Boolean,
    onToggleOriginalMute: () -> Unit,
    onOriginalVolumeChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(32.dp)
                .clip(CircleShape)
                .background(if (isOriginalMuted) palette.accentRed.copy(alpha = 0.18f) else palette.accentCyan.copy(alpha = 0.15f))
                .clickable { onToggleOriginalMute() }
                .testTag("btn_original_mute_toggle"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isOriginalMuted) AppIcons.VolumeOff else AppIcons.VolumeUp,
                contentDescription = "Toggle original audio",
                tint = if (isOriginalMuted) palette.accentRed else palette.accentCyan,
                modifier = Modifier.size(17.dp)
            )
        }
        Slider(
            value = if (isOriginalMuted) 0f else originalVolume,
            onValueChange = { onOriginalVolumeChange(it) },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = palette.accentCyan,
                activeTrackColor = palette.accentCyan,
                inactiveTrackColor = palette.trackSlot
            ),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp)
                .testTag("inline_original_volume_slider")
        )
        Text(
            text = if (isOriginalMuted) "Mute" else "${(originalVolume * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
            color = if (isOriginalMuted) palette.accentRed else palette.textSecondary,
            modifier = Modifier.widthIn(min = 38.dp)
        )
    }
}

@Composable
fun StudioBottomBar(
    palette: StudioPalette,
    currentLang: String,
    studioState: StudioState,
    isMicMuted: Boolean,
    onRecPauseClick: () -> Unit,
    onMuteMicClick: () -> Unit,
    onStopClick: () -> Unit,
    onExportClick: () -> Unit
) {
    val isRecording = studioState == StudioState.RECORDING

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top
    ) {
        // 1. REC / PAUSE
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .shadow(
                        elevation = 10.dp,
                        shape = CircleShape,
                        ambientColor = palette.accentRed,
                        spotColor = palette.accentRed
                    )
                    .clip(CircleShape)
                    .background(if (isRecording) Color.White else palette.panel)
                    .border(2.5.dp, palette.accentRed, CircleShape)
                    .clickable(onClick = onRecPauseClick)
                    .testTag("btn_rec_pause"),
                contentAlignment = Alignment.Center
            ) {
                if (isRecording) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = AppIcons.Pause,
                            contentDescription = Strings.get("btn_pause", currentLang),
                            tint = palette.accentRed,
                            modifier = Modifier.size(26.dp)
                        )
                        Text(
                            text = Strings.get("pause_label", currentLang),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 8.sp,
                                fontWeight = FontWeight.ExtraBold
                            ),
                            color = palette.accentRed
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(palette.accentRed, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(19.dp)
                                .background(Color.White, CircleShape)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = if (isRecording) Strings.get("btn_pause", currentLang) else Strings.get("btn_rec", currentLang),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.textPrimary,
                maxLines = 1
            )
        }

        // 2. MIC ON / MUTE
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(palette.panel)
                    .border(
                        1.5.dp,
                        if (isMicMuted) palette.accentRed else palette.accentGreen.copy(alpha = 0.45f),
                        CircleShape
                    )
                    .clickable(onClick = onMuteMicClick)
                    .testTag("btn_mute_mic"),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = if (isMicMuted) AppIcons.MicOff else AppIcons.Mic,
                        contentDescription = Strings.get("btn_mic", currentLang),
                        tint = if (isMicMuted) palette.accentRed else palette.accentGreen,
                        modifier = Modifier.size(23.dp)
                    )
                    Text(
                        text = if (isMicMuted) Strings.get("mic_muted_short", currentLang) else Strings.get("mic_on_short", currentLang),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (isMicMuted) palette.accentRed else palette.accentGreen
                    )
                }
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = Strings.get("btn_mic", currentLang),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.textPrimary,
                maxLines = 1
            )
        }

        // 3. STOP REC
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(palette.panel)
                    .border(1.5.dp, palette.border, CircleShape)
                    .clickable(onClick = onStopClick)
                    .testTag("btn_stop_rec"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .background(palette.accentRed, RoundedCornerShape(4.dp))
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = Strings.get("btn_stop", currentLang),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.textPrimary,
                maxLines = 1
            )
        }

        // 4. DOWNLOAD
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(palette.accentBlue)
                    .clickable(onClick = onExportClick)
                    .testTag("btn_download"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.Download,
                    contentDescription = Strings.get("btn_download", currentLang),
                    tint = Color.White,
                    modifier = Modifier.size(27.dp)
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = Strings.get("btn_download", currentLang),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = palette.textPrimary,
                maxLines = 1
            )
        }
    }
}

@Composable
fun SegmentActionDialog(
    segment: DubSegmentEntity,
    trackName: String,
    isMusicTrack: Boolean = false,
    currentLang: String,
    voiceProcessingState: VoiceProcessingUiState = VoiceProcessingUiState(),
    rvcState: com.example.audio.RvcUiState = com.example.audio.RvcUiState(),
    onApplyVoiceProcessing: (VoiceProcessConfig) -> Unit = {},
    onCancelVoiceProcessing: () -> Unit = {},
    onToggleSegmentAB: (Boolean) -> Unit = {},
    onResetSegmentProcessing: () -> Unit = {},
    onAuditionSegment: () -> Unit = {},
    onOpenRvc: () -> Unit = {},
    onImportModels: () -> Unit = {},
    onPlayFrom: () -> Unit,
    onRerecord: () -> Unit,
    onTrim: () -> Unit,
    onToggleMute: () -> Unit,
    onGainChange: (Float) -> Unit,
    onFadeChange: (Long, Long) -> Unit = { _, _ -> },
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val segDurMs = max(200L, segment.endTimeMs - segment.startTimeMs)
    val durSec = segDurMs / 1000f
    val maxFadeMs = minOf(5000L, segDurMs / 2L).coerceAtLeast(100L)
    var localGain by remember(segment.id, segment.gain) { mutableStateOf(segment.gain) }
    var localFadeIn by remember(segment.id, segment.fadeInMs) { mutableFloatStateOf(segment.fadeInMs.toFloat().coerceIn(0f, maxFadeMs.toFloat())) }
    var localFadeOut by remember(segment.id, segment.fadeOutMs) { mutableFloatStateOf(segment.fadeOutMs.toFloat().coerceIn(0f, maxFadeMs.toFloat())) }

    val isProcessingThis = voiceProcessingState.isRunning && voiceProcessingState.segmentId == segment.id
    val engineBadge = if (segment.processingEngine.isNotBlank()) segment.processingEngine else voiceProcessingState.engineStatus.badgeText

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("segment_actions", currentLang)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = buildString {
                        append(trackName)
                        append(" • ")
                        append(VideoMediaUtils.formatTime(segment.startTimeMs))
                        append(" – ")
                        append(VideoMediaUtils.formatTime(segment.endTimeMs))
                        append(" (")
                        append(String.format(java.util.Locale.US, "%.1fs", durSec))
                        append(")")
                        if (!isMusicTrack) {
                            append(" • ")
                            append(presetDisplayName(segment.presetType, currentLang))
                        }
                    },
                    style = MaterialTheme.typography.bodySmall
                )

                Column {
                    Text(
                        text = "${if (currentLang == "ru") "Громкость фрагмента" else "Clip volume"}: ${(localGain * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = localGain,
                        onValueChange = {
                            localGain = it
                            onGainChange(it)
                        },
                        valueRange = 0f..1.5f
                    )
                }

                // Fade In / Fade Out sliders
                Column {
                    Text(
                        text = "${Strings.get("fade_in", currentLang)}: ${String.format(java.util.Locale.US, "%.1fs", localFadeIn / 1000f)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = localFadeIn,
                        onValueChange = {
                            localFadeIn = it
                            onFadeChange(it.toLong(), localFadeOut.toLong())
                        },
                        valueRange = 0f..maxFadeMs.toFloat(),
                        modifier = Modifier.testTag("slider_fade_in")
                    )
                }

                Column {
                    Text(
                        text = "${Strings.get("fade_out", currentLang)}: ${String.format(java.util.Locale.US, "%.1fs", localFadeOut / 1000f)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = localFadeOut,
                        onValueChange = {
                            localFadeOut = it
                            onFadeChange(localFadeIn.toLong(), it.toLong())
                        },
                        valueRange = 0f..maxFadeMs.toFloat(),
                        modifier = Modifier.testTag("slider_fade_out")
                    )
                }

                if (!isMusicTrack) {
                    // Advanced Voice Studio Card (User Presets + Pipeline Architecture + A/B + Clipping Warning)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                            var userPresetsState by remember { mutableStateOf(com.example.audio.VoicePresetStore.loadPresets(context)) }
                            var selectedPresetId by remember(segment.id) { mutableStateOf<String?>(null) }

                            var bypass by remember(segment.id) { mutableStateOf(false) }
                            var hpfFreq by remember(segment.id) { mutableFloatStateOf(80f) }
                            var deEsserEnabled by remember(segment.id) { mutableStateOf(false) }
                            var deEsserAmount by remember(segment.id) { mutableFloatStateOf(0.5f) }
                            var pitchSemitones by remember(segment.id) { mutableFloatStateOf(0f) }
                            var formantSemitones by remember(segment.id) { mutableFloatStateOf(0f) }
                            var dryWetMix by remember(segment.id) { mutableFloatStateOf(1.0f) }
                            var eqLowGain by remember(segment.id) { mutableFloatStateOf(0f) }
                            var eqMidGain by remember(segment.id) { mutableFloatStateOf(0f) }
                            var eqMidQ by remember(segment.id) { mutableFloatStateOf(1.0f) }
                            var eqHighGain by remember(segment.id) { mutableFloatStateOf(0f) }
                            var saturationDrive by remember(segment.id) { mutableFloatStateOf(0f) }
                            var compThreshold by remember(segment.id) { mutableFloatStateOf(-20f) }
                            var compRatio by remember(segment.id) { mutableFloatStateOf(3.0f) }
                            var outputGain by remember(segment.id) { mutableFloatStateOf(0f) }

                            var presetNameInput by remember { mutableStateOf("") }
                            var showSaveDialog by remember { mutableStateOf(false) }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = Strings.get("rvc_dialog_title", currentLang),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Surface(
                                    color = Color(0xFFA855F7).copy(alpha = 0.2f),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = Strings.get("rvc_offline_badge", currentLang),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                        color = Color(0xFFA855F7),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            if (userPresetsState.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    userPresetsState.forEach { p ->
                                        FilterChip(
                                            selected = selectedPresetId == p.id,
                                            onClick = {
                                                selectedPresetId = p.id
                                                bypass = p.config.bypass
                                                hpfFreq = p.config.hpfFreqHz
                                                deEsserEnabled = p.config.deEsserEnabled
                                                deEsserAmount = p.config.deEsserAmount
                                                pitchSemitones = p.config.pitchSemitones
                                                formantSemitones = p.config.formantSemitones
                                                dryWetMix = p.config.dryWetMix
                                                eqLowGain = p.config.eqLowGainDb
                                                eqMidGain = p.config.eqMidGainDb
                                                eqMidQ = p.config.eqMidQ
                                                eqHighGain = p.config.eqHighGainDb
                                                saturationDrive = p.config.saturationDrive
                                                compThreshold = p.config.compThresholdDb
                                                compRatio = p.config.compRatio
                                                outputGain = p.config.outputGainDb
                                            },
                                            label = { Text(p.name, fontSize = 11.sp) }
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { showSaveDialog = true },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                ) {
                                    Text(Strings.get("studio_preset_save", currentLang), fontSize = 10.sp)
                                }
                                if (selectedPresetId != null) {
                                    OutlinedButton(
                                        onClick = {
                                            val cfg = VoiceProcessConfig(
                                                bypass = bypass,
                                                presetId = selectedPresetId,
                                                presetName = userPresetsState.find { it.id == selectedPresetId }?.name,
                                                hpfFreqHz = hpfFreq,
                                                deEsserEnabled = deEsserEnabled,
                                                deEsserAmount = deEsserAmount,
                                                pitchSemitones = pitchSemitones,
                                                formantSemitones = formantSemitones,
                                                dryWetMix = dryWetMix,
                                                eqLowGainDb = eqLowGain,
                                                eqMidGainDb = eqMidGain,
                                                eqMidQ = eqMidQ,
                                                eqHighGainDb = eqHighGain,
                                                saturationDrive = saturationDrive,
                                                compThresholdDb = compThreshold,
                                                compRatio = compRatio,
                                                outputGainDb = outputGain
                                            )
                                            val cur = userPresetsState.find { it.id == selectedPresetId }
                                            if (cur != null) {
                                                userPresetsState = com.example.audio.VoicePresetStore.updatePreset(context, selectedPresetId!!, cur.name, cfg)
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                    ) {
                                        Text(Strings.get("studio_preset_update", currentLang), fontSize = 10.sp)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            userPresetsState = com.example.audio.VoicePresetStore.deletePreset(context, selectedPresetId!!)
                                            selectedPresetId = null
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF3B30)),
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                    ) {
                                        Text(Strings.get("studio_preset_delete", currentLang), fontSize = 10.sp)
                                    }
                                }
                            }

                            if (showSaveDialog) {
                                AlertDialog(
                                    onDismissRequest = { showSaveDialog = false },
                                    title = { Text(Strings.get("studio_preset_save", currentLang)) },
                                    text = {
                                        OutlinedTextField(
                                            value = presetNameInput,
                                            onValueChange = { presetNameInput = it },
                                            label = { Text(Strings.get("studio_preset_name_hint", currentLang)) },
                                            singleLine = true
                                        )
                                    },
                                    confirmButton = {
                                        Button(onClick = {
                                            val cfg = VoiceProcessConfig(
                                                bypass = bypass,
                                                hpfFreqHz = hpfFreq,
                                                deEsserEnabled = deEsserEnabled,
                                                deEsserAmount = deEsserAmount,
                                                pitchSemitones = pitchSemitones,
                                                formantSemitones = formantSemitones,
                                                dryWetMix = dryWetMix,
                                                eqLowGainDb = eqLowGain,
                                                eqMidGainDb = eqMidGain,
                                                eqMidQ = eqMidQ,
                                                eqHighGainDb = eqHighGain,
                                                saturationDrive = saturationDrive,
                                                compThresholdDb = compThreshold,
                                                compRatio = compRatio,
                                                outputGainDb = outputGain
                                            )
                                            val newP = com.example.audio.VoicePresetStore.addPreset(context, presetNameInput.ifBlank { "My Voice" }, cfg)
                                            userPresetsState = com.example.audio.VoicePresetStore.loadPresets(context)
                                            selectedPresetId = newP.id
                                            presetNameInput = ""
                                            showSaveDialog = false
                                        }) {
                                            Text(Strings.get("save", currentLang))
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { showSaveDialog = false }) {
                                            Text(Strings.get("cancel", currentLang))
                                        }
                                    }
                                )
                            }

                            Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(Strings.get("studio_bypass", currentLang), style = MaterialTheme.typography.bodySmall)
                                Switch(checked = bypass, onCheckedChange = { bypass = it })
                            }

                            if (!bypass) {
                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_hpf", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text("${hpfFreq.roundToInt()} Hz", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Slider(value = hpfFreq, onValueChange = { hpfFreq = it }, valueRange = 40f..160f)
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(Strings.get("studio_desser", currentLang), style = MaterialTheme.typography.bodySmall)
                                    Switch(checked = deEsserEnabled, onCheckedChange = { deEsserEnabled = it })
                                }
                                if (deEsserEnabled) {
                                    Column {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("De-esser strength", style = MaterialTheme.typography.bodySmall)
                                            Text("${(deEsserAmount * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Slider(value = deEsserAmount, onValueChange = { deEsserAmount = it }, valueRange = 0f..1f)
                                    }
                                }

                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_pitch", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text(String.format(java.util.Locale.US, "%.1f st", pitchSemitones), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Slider(value = pitchSemitones, onValueChange = { pitchSemitones = it }, valueRange = -12f..12f)
                                }

                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_formant", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text(String.format(java.util.Locale.US, "%.1f st", formantSemitones), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Slider(value = formantSemitones, onValueChange = { formantSemitones = it }, valueRange = -12f..12f)
                                }

                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_dry_wet", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text("${(dryWetMix * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = dryWetMix, onValueChange = { dryWetMix = it }, valueRange = 0f..1f)
                                }

                                Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                                Text("3-Band Parametric EQ", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold))
                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_eq_low", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text(String.format(java.util.Locale.US, "%.1f dB", eqLowGain), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = eqLowGain, onValueChange = { eqLowGain = it }, valueRange = -12f..12f)
                                }
                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_eq_mid", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text(String.format(java.util.Locale.US, "%.1f dB (Q %.1f)", eqMidGain, eqMidQ), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = eqMidGain, onValueChange = { eqMidGain = it }, valueRange = -12f..12f)
                                    Slider(value = eqMidQ, onValueChange = { eqMidQ = it }, valueRange = 0.5f..5.0f)
                                }
                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_eq_high", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text(String.format(java.util.Locale.US, "%.1f dB", eqHighGain), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = eqHighGain, onValueChange = { eqHighGain = it }, valueRange = -12f..12f)
                                }

                                Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_saturation", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text("${(saturationDrive * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = saturationDrive, onValueChange = { saturationDrive = it }, valueRange = 0f..1f)
                                }

                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_compressor", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text("Thr: ${compThreshold.roundToInt()} dB", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = compThreshold, onValueChange = { compThreshold = it }, valueRange = -40f..0f)
                                }

                                Column {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(Strings.get("studio_output_gain", currentLang), style = MaterialTheme.typography.bodySmall)
                                        Text(String.format(java.util.Locale.US, "%+.1f dB", outputGain), style = MaterialTheme.typography.bodySmall)
                                    }
                                    Slider(value = outputGain, onValueChange = { outputGain = it }, valueRange = -12f..6f)
                                }

                                if (outputGain > 3f || eqLowGain > 8f || eqMidGain > 8f || eqHighGain > 8f) {
                                    Text(
                                        text = Strings.get("studio_clipping_warn", currentLang),
                                        style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFFF3B30), fontWeight = FontWeight.Bold)
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    val config = VoiceProcessConfig(
                                        bypass = bypass,
                                        presetId = selectedPresetId,
                                        presetName = userPresetsState.find { it.id == selectedPresetId }?.name,
                                        hpfFreqHz = hpfFreq,
                                        deEsserEnabled = deEsserEnabled,
                                        deEsserAmount = deEsserAmount,
                                        pitchSemitones = pitchSemitones,
                                        formantSemitones = formantSemitones,
                                        dryWetMix = dryWetMix,
                                        eqLowGainDb = eqLowGain,
                                        eqMidGainDb = eqMidGain,
                                        eqMidQ = eqMidQ,
                                        eqHighGainDb = eqHighGain,
                                        saturationDrive = saturationDrive,
                                        compThresholdDb = compThreshold,
                                        compRatio = compRatio,
                                        outputGainDb = outputGain
                                    )
                                    onApplyVoiceProcessing(config)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(AppIcons.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(Strings.get("vp_apply", currentLang))
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = !segment.isProcessedActive,
                                    onClick = { onToggleSegmentAB(false) },
                                    label = { Text(Strings.get("vp_ab_before", currentLang), fontSize = 11.sp) },
                                    modifier = Modifier.weight(1f)
                                )
                                FilterChip(
                                    selected = segment.isProcessedActive,
                                    onClick = { onToggleSegmentAB(true) },
                                    label = { Text(Strings.get("vp_ab_after", currentLang), fontSize = 11.sp) },
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onResetSegmentProcessing) {
                                    Text(Strings.get("vp_reset", currentLang), fontSize = 11.sp, color = Color(0xFFFF9500))
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = onPlayFrom,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(Strings.get("play_from_seg", currentLang))
                }

                if (!isMusicTrack) {
                    OutlinedButton(
                        onClick = onRerecord,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(Strings.get("rerecord_seg", currentLang))
                    }
                }

                OutlinedButton(
                    onClick = onTrim,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(AppIcons.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(Strings.get("trim_seg", currentLang))
                }

                OutlinedButton(
                    onClick = onToggleMute,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = if (segment.isMuted) AppIcons.VolumeUp else AppIcons.VolumeOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (segment.isMuted) Strings.get("unmute_seg", currentLang) else Strings.get("mute_seg", currentLang))
                }

                OutlinedButton(
                    onClick = onRequestDelete,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF3B30)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(Strings.get("delete_seg", currentLang))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(Strings.get("close", currentLang))
            }
        }
    )
}

@Composable
fun TrimSegmentDialog(
    segment: DubSegmentEntity,
    currentLang: String,
    onConfirmTrim: (newStartMs: Long, newEndMs: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val rawStart = segment.effectiveRawStartMs().toFloat()
    val rawEnd = max(segment.effectiveRawStartMs() + 200L, segment.effectiveRawEndMs()).toFloat()
    var sliderRange by remember(segment.id) {
        mutableStateOf(
            segment.startTimeMs.toFloat().coerceIn(rawStart, rawEnd - 200f)..
                segment.endTimeMs.toFloat().coerceIn(rawStart + 200f, rawEnd)
        )
    }

    val newStartMs = sliderRange.start.toLong()
    val newEndMs = max(newStartMs + 200L, sliderRange.endInclusive.toLong())
    val newDurSec = (newEndMs - newStartMs) / 1000f

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("trim_title", currentLang)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "${String.format(java.util.Locale.US, "%.2fs", newStartMs / 1000f)} – ${String.format(java.util.Locale.US, "%.2fs", newEndMs / 1000f)} (${String.format(java.util.Locale.US, "%.1fs", newDurSec)})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
                RangeSlider(
                    value = sliderRange,
                    onValueChange = { range ->
                        if (range.endInclusive - range.start >= 200f) {
                            sliderRange = range
                        }
                    },
                    valueRange = rawStart..rawEnd,
                    modifier = Modifier.testTag("trim_range_slider")
                )
                if (sliderRange.start > rawStart + 10f || sliderRange.endInclusive < rawEnd - 10f) {
                    TextButton(
                        onClick = { sliderRange = rawStart..rawEnd },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(Strings.get("restore_take", currentLang))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmTrim(newStartMs, newEndMs) },
                modifier = Modifier.testTag("confirm_trim_segment")
            ) {
                Text(Strings.get("save", currentLang))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(Strings.get("cancel", currentLang))
            }
        }
    )
}

@Composable
fun EditTrackDialog(
    track: VoiceTrackEntity,
    canDelete: Boolean,
    currentLang: String,
    onSave: (name: String, preset: String, gain: Float, duckOnSpeech: Boolean) -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val isMusic = track.isMusicTrack()
    var name by remember(track.id) { mutableStateOf(track.name) }
    var preset by remember(track.id) { mutableStateOf(track.presetType) }
    var gain by remember(track.id) { mutableStateOf(track.gain) }
    var duck by remember(track.id) { mutableStateOf(track.duckOnSpeech) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("track_settings", currentLang)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(Strings.get("track_name", currentLang)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("track_name_input")
                )

                if (!isMusic) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = Strings.get("preset", currentLang),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("Normal", "Low", "High", "WalkieTalkie").forEach { p ->
                                val selected = preset == p
                                FilterChip(
                                    selected = selected,
                                    onClick = { preset = p },
                                    label = {
                                        Text(
                                            text = presetDisplayName(p, currentLang),
                                            fontSize = 10.sp,
                                            maxLines = 1
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = Strings.get("ducking", currentLang),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Switch(
                            checked = duck,
                            onCheckedChange = { duck = it }
                        )
                    }
                }

                Column {
                    Text(
                        text = "${Strings.get("track_volume", currentLang)}: ${(gain * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = gain,
                        onValueChange = { gain = it },
                        valueRange = if (isMusic) 0f..1f else 0f..1.5f
                    )
                }

                if (canDelete) {
                    OutlinedButton(
                        onClick = onRequestDelete,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF3B30)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(Strings.get("delete_track", currentLang))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name.trim().ifBlank { track.name }, preset, gain, duck) },
                modifier = Modifier.testTag("save_track_settings")
            ) {
                Text(Strings.get("save", currentLang))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(Strings.get("cancel", currentLang))
            }
        }
    )
}

@Composable
fun VideoClipActionDialog(
    clip: com.example.data.entity.VideoClipEntity,
    trackName: String,
    isMainTrack: Boolean,
    playheadMs: Long,
    currentLang: String,
    onSplit: () -> Unit,
    onToggleMute: () -> Unit,
    onUpdateProps: (volume: Float, opacity: Float, scale: Float, posX: Float, posY: Float) -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val durSec = clip.visibleDurationMs() / 1000f
    val canSplit = playheadMs > clip.startMs + 200L && playheadMs < clip.endMs() - 200L

    var localVol by remember(clip.id, clip.volume) { mutableFloatStateOf(clip.volume) }
    var localOpacity by remember(clip.id, clip.opacity) { mutableFloatStateOf(clip.opacity) }
    var localScale by remember(clip.id, clip.scale) { mutableFloatStateOf(clip.scale) }
    var localPosX by remember(clip.id, clip.positionX) { mutableFloatStateOf(clip.positionX) }
    var localPosY by remember(clip.id, clip.positionY) { mutableFloatStateOf(clip.positionY) }

    val posPresets = remember(currentLang) {
        listOf(
            Triple(Strings.get("pos_center", currentLang), 0.5f, 0.5f),
            Triple(Strings.get("pos_tl", currentLang), 0.22f, 0.26f),
            Triple(Strings.get("pos_tr", currentLang), 0.78f, 0.26f),
            Triple(Strings.get("pos_bl", currentLang), 0.22f, 0.74f),
            Triple(Strings.get("pos_br", currentLang), 0.78f, 0.74f)
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("video_clip_actions", currentLang)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "$trackName • ${VideoMediaUtils.formatTime(clip.startMs)} – ${VideoMediaUtils.formatTime(clip.endMs())} (${String.format(java.util.Locale.US, "%.1fs", durSec)})",
                    style = MaterialTheme.typography.bodySmall
                )

                // Split at playhead
                Button(
                    onClick = onSplit,
                    enabled = canSplit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("btn_split_video_clip")
                ) {
                    Icon(AppIcons.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(Strings.get("split_at_playhead", currentLang))
                }
                if (!canSplit) {
                    Text(
                        text = Strings.get("split_hint_error", currentLang),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Native clip audio volume
                Column {
                    Text(
                        text = "${Strings.get("video_clip_volume", currentLang)}: ${(localVol * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = localVol,
                        onValueChange = {
                            localVol = it
                            onUpdateProps(it, localOpacity, localScale, localPosX, localPosY)
                        },
                        valueRange = 0f..1.5f
                    )
                }

                if (!isMainTrack) {
                    Column {
                        Text(
                            text = "${Strings.get("video_opacity", currentLang)}: ${(localOpacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Slider(
                            value = localOpacity,
                            onValueChange = {
                                localOpacity = it
                                onUpdateProps(localVol, it, localScale, localPosX, localPosY)
                            },
                            valueRange = 0.1f..1.0f
                        )
                    }

                    Column {
                        Text(
                            text = "${Strings.get("video_scale", currentLang)}: ${(localScale * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Slider(
                            value = localScale,
                            onValueChange = {
                                localScale = it
                                onUpdateProps(localVol, localOpacity, it, localPosX, localPosY)
                            },
                            valueRange = 0.25f..1.0f
                        )
                    }

                    Text(
                        text = Strings.get("video_position", currentLang),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        posPresets.forEach { (label, px, py) ->
                            val selected = kotlin.math.abs(localPosX - px) < 0.08f && kotlin.math.abs(localPosY - py) < 0.08f
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    localPosX = px
                                    localPosY = py
                                    onUpdateProps(localVol, localOpacity, localScale, px, py)
                                },
                                label = { Text(label, fontSize = 9.sp, maxLines = 1) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = onToggleMute,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = if (clip.isMuted) AppIcons.VolumeUp else AppIcons.VolumeOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (clip.isMuted) Strings.get("unmute_clip_audio", currentLang) else Strings.get("mute_clip_audio", currentLang))
                }

                OutlinedButton(
                    onClick = onRequestDelete,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF3B30)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(Strings.get("delete_video_clip", currentLang))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(Strings.get("close", currentLang))
            }
        }
    )
}

@Composable
fun EditVideoTrackDialog(
    track: com.example.data.entity.VideoTrackEntity,
    currentLang: String,
    onSave: (name: String) -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(track.id) { mutableStateOf(track.name) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("video_track_settings", currentLang)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(Strings.get("track_name", currentLang)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!track.isMain) {
                    OutlinedButton(
                        onClick = onRequestDelete,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF3B30)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(Strings.get("delete_track", currentLang))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name.trim().ifBlank { track.name }) }) {
                Text(Strings.get("save", currentLang))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(Strings.get("cancel", currentLang))
            }
        }
    )
}
