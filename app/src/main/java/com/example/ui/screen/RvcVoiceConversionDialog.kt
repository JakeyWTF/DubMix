package com.example.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.RvcModelInfo
import com.example.audio.RvcUiState
import com.example.audio.VideoMediaUtils
import com.example.data.entity.DubSegmentEntity
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private val RvcAccentPurple = Color(0xFFA855F7)
private val RvcOkGreen = Color(0xFF34C759)
private val RvcWarnAmber = Color(0xFFFF9500)
private val RvcErrorRed = Color(0xFFFF3B30)
private val RvcInfoBlue = Color(0xFF38BDF8)

@Composable
fun RvcVoiceConversionDialog(
    segment: DubSegmentEntity,
    trackName: String,
    currentLang: String,
    rvcState: RvcUiState,
    onRefreshModels: () -> Unit,
    onImportModelClick: () -> Unit,
    onDeleteVoiceModel: (RvcModelInfo) -> Unit,
    onConvert: (
        voiceModel: RvcModelInfo,
        pitchShiftSemitones: Int,
        chunkDurationSec: Float,
        matchLoudness: Boolean,
        preferNnapi: Boolean
    ) -> Unit,
    onCancelConversion: () -> Unit,
    onToggleAB: (Boolean) -> Unit,
    onAudition: () -> Unit,
    onDismiss: () -> Unit
) {
    val inventory = rvcState.inventory
    val voices = inventory.voices
    var selectedVoicePath by remember(voices) {
        mutableStateOf(
            voices.firstOrNull()?.file?.absolutePath ?: ""
        )
    }
    val selectedVoice = voices.firstOrNull { it.file.absolutePath == selectedVoicePath } ?: voices.firstOrNull()

    var pitchSemitones by remember(segment.id) { mutableFloatStateOf(0f) }
    var chunkSec by remember(segment.id) { mutableFloatStateOf(4.0f) }
    var matchLoudness by remember(segment.id) { mutableStateOf(true) }
    var preferNnapi by remember(segment.id) { mutableStateOf(false) }

    val isRunningThis = rvcState.isRunning && rvcState.segmentId == segment.id
    val segDurSec = max(200L, segment.endTimeMs - segment.startTimeMs) / 1000f
    val pitchInt = pitchSemitones.roundToInt().coerceIn(-12, 12)

    LaunchedEffect(Unit) {
        onRefreshModels()
    }

    AlertDialog(
        onDismissRequest = { if (!isRunningThis) onDismiss() },
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = AppIcons.RecordVoiceOver,
                        contentDescription = null,
                        tint = RvcAccentPurple,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = Strings.get("rvc_dialog_title", currentLang),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = RvcOkGreen.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = Strings.get("rvc_offline_badge", currentLang),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = RvcOkGreen,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Clip summary
                Text(
                    text = "$trackName • ${VideoMediaUtils.formatTime(segment.startTimeMs)} – ${VideoMediaUtils.formatTime(segment.endTimeMs)} (${String.format(Locale.US, "%.1fs", segDurSec)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Base models status card (Encoder + RMVPE)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (inventory.encoder != null) Icons.Default.CheckCircle else Icons.Default.Warning,
                                contentDescription = null,
                                tint = if (inventory.encoder != null) RvcOkGreen else RvcWarnAmber,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (inventory.encoder != null) {
                                    "${Strings.get("rvc_encoder_ok", currentLang)}: ${inventory.encoder.file.name}"
                                } else {
                                    Strings.get("rvc_encoder_missing", currentLang)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (inventory.encoder != null) RvcOkGreen else RvcWarnAmber,
                                maxLines = 2
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (inventory.hasRmvpe) Icons.Default.CheckCircle else Icons.Default.Info,
                                contentDescription = null,
                                tint = if (inventory.hasRmvpe) RvcOkGreen else RvcInfoBlue,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (inventory.hasRmvpe) {
                                    "${Strings.get("rvc_rmvpe_ok", currentLang)} (${inventory.rmvpe?.file?.name})"
                                } else {
                                    Strings.get("rvc_rmvpe_fallback", currentLang)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (inventory.hasDtln) Icons.Default.CheckCircle else Icons.Default.Info,
                                contentDescription = null,
                                tint = when {
                                    inventory.hasDtln -> RvcOkGreen
                                    inventory.dtlnFiles.isNotEmpty() -> RvcWarnAmber
                                    else -> RvcInfoBlue
                                },
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = when {
                                    inventory.hasDtln -> "${Strings.get("rvc_dtln_ok", currentLang)} (${inventory.dtlnFiles.size}/2)"
                                    inventory.dtlnFiles.isNotEmpty() -> "${Strings.get("rvc_dtln_partial", currentLang)} (${inventory.dtlnFiles.joinToString(", ")})"
                                    else -> Strings.get("rvc_dtln_missing", currentLang)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    inventory.hasDtln -> RvcOkGreen
                                    inventory.dtlnFiles.isNotEmpty() -> RvcWarnAmber
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 2
                            )
                        }
                        Text(
                            text = Strings.get("rvc_folder_hint", currentLang),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                        )
                    }
                }

                // Voice model selector header + Import & Refresh
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = Strings.get("rvc_model_select", currentLang),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onRefreshModels,
                        enabled = !isRunningThis && !rvcState.isImportingModel,
                        modifier = Modifier.testTag("btn_rvc_refresh_models")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = Strings.get("rvc_refresh_models", currentLang),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (voices.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = Strings.get("rvc_no_voices", currentLang),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        voices.forEach { model ->
                            val isSelected = selectedVoice?.file?.absolutePath == model.file.absolutePath
                            Surface(
                                color = if (isSelected) {
                                    RvcAccentPurple.copy(alpha = 0.18f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = if (isSelected) BorderStroke(1.5.dp, RvcAccentPurple) else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isRunningThis) {
                                        selectedVoicePath = model.file.absolutePath
                                    }
                                    .testTag("rvc_voice_item_${model.name}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = model.displayName,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${model.file.name} • ${String.format(Locale.US, "%.1f MB", model.sizeMb)}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteVoiceModel(model) },
                                        enabled = !isRunningThis,
                                        modifier = Modifier.testTag("btn_rvc_delete_${model.name}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = Strings.get("rvc_delete_model", currentLang),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Zero-permission SAF import button
                OutlinedButton(
                    onClick = onImportModelClick,
                    enabled = !isRunningThis && !rvcState.isImportingModel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("btn_rvc_import_model")
                ) {
                    if (rvcState.isImportingModel) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = rvcState.importStatusText ?: Strings.get("rvc_importing", currentLang),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Icon(AppIcons.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(Strings.get("rvc_import_model", currentLang))
                    }
                }

                // Immediate in-dialog feedback right under import button (Snackbar is hidden behind AlertDialog!)
                if (!rvcState.lastImportMessage.isNullOrBlank() && !rvcState.isImportingModel) {
                    Surface(
                        color = RvcOkGreen.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rvc_import_success_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = RvcOkGreen,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = rvcState.lastImportMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = RvcOkGreen
                            )
                        }
                    }
                }
                if (!rvcState.error.isNullOrBlank() && !isRunningThis && !rvcState.isImportingModel) {
                    Surface(
                        color = RvcErrorRed.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rvc_import_error_banner")
                    ) {
                        Text(
                            text = rvcState.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = RvcErrorRed,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Pitch shift slider (-12..+12 semitones)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val signPrefix = if (pitchInt > 0) "+" else ""
                        Text(
                            text = "${Strings.get("rvc_pitch_shift", currentLang)}: $signPrefix$pitchInt ${Strings.get("rvc_semitones", currentLang)}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                        if (pitchInt != 0) {
                            TextButton(
                                onClick = { pitchSemitones = 0f },
                                enabled = !isRunningThis,
                                modifier = Modifier.testTag("btn_rvc_pitch_reset")
                            ) {
                                Text("0", fontSize = 11.sp)
                            }
                        }
                    }
                    Slider(
                        value = pitchSemitones,
                        onValueChange = { pitchSemitones = it },
                        enabled = !isRunningThis,
                        valueRange = -12f..12f,
                        steps = 23,
                        modifier = Modifier.testTag("slider_rvc_pitch")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = Strings.get("rvc_pitch_hint_f2m", currentLang),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = Strings.get("rvc_pitch_hint_m2f", currentLang),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Memory-safe chunk size selector (3s / 4s / 5s)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = Strings.get("rvc_chunk_size", currentLang),
                        style = MaterialTheme.typography.labelSmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(3f, 4f, 5f).forEach { sec ->
                            FilterChip(
                                selected = chunkSec.roundToInt() == sec.toInt(),
                                enabled = !isRunningThis,
                                onClick = { chunkSec = sec },
                                label = { Text("${sec.toInt()}s", fontSize = 11.sp) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("chip_rvc_chunk_${sec.toInt()}s")
                            )
                        }
                    }
                }

                // Loudness normalization toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = Strings.get("rvc_match_loudness", currentLang),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = matchLoudness,
                        onCheckedChange = { matchLoudness = it },
                        enabled = !isRunningThis,
                        modifier = Modifier.testTag("switch_rvc_loudness")
                    )
                }

                // Optional NNAPI toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = Strings.get("rvc_hw_accel", currentLang),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = preferNnapi,
                        onCheckedChange = { preferNnapi = it },
                        enabled = !isRunningThis,
                        modifier = Modifier.testTag("switch_rvc_nnapi")
                    )
                }

                // Progress bar & Cancel while running
                if (isRunningThis) {
                    Surface(
                        color = RvcAccentPurple.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { rvcState.progress.coerceIn(0f, 1f) },
                                color = RvcAccentPurple,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("rvc_progress_bar")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val chunkLabel = if (rvcState.totalChunks > 0) {
                                    " • ${Strings.get("rvc_chunk_progress", currentLang)} ${rvcState.chunkIndex}/${rvcState.totalChunks}"
                                } else ""
                                Text(
                                    text = "${Strings.get(rvcState.stage.labelKey, currentLang)} ${(rvcState.progress * 100).roundToInt()}%$chunkLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onCancelConversion,
                                    modifier = Modifier.testTag("btn_rvc_cancel")
                                ) {
                                    Text(Strings.get("cancel", currentLang), color = RvcErrorRed)
                                }
                            }
                        }
                    }
                } else {
                    Button(
                        onClick = {
                            if (selectedVoice != null) {
                                onConvert(selectedVoice, pitchInt, chunkSec, matchLoudness, preferNnapi)
                            }
                        },
                        enabled = inventory.encoder != null && selectedVoice != null && !rvcState.isImportingModel,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RvcAccentPurple,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_rvc_convert")
                    ) {
                        Icon(AppIcons.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(Strings.get("rvc_convert_btn", currentLang))
                    }
                }

                // Instant non-destructive A/B comparison after completion
                if (segment.hasProcessedVersion() && !isRunningThis) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = !segment.isProcessedActive,
                            onClick = { onToggleAB(false) },
                            label = { Text(Strings.get("vp_ab_before", currentLang), fontSize = 11.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_rvc_ab_before")
                        )
                        FilterChip(
                            selected = segment.isProcessedActive,
                            onClick = { onToggleAB(true) },
                            label = { Text(Strings.get("vp_ab_after", currentLang), fontSize = 11.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_rvc_ab_after")
                        )
                        FilledTonalIconButton(
                            onClick = onAudition,
                            modifier = Modifier.testTag("btn_rvc_audition")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = Strings.get("play_from_seg", currentLang)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isRunningThis,
                modifier = Modifier.testTag("btn_rvc_close")
            ) {
                Text(Strings.get("close", currentLang))
            }
        }
    )
}
