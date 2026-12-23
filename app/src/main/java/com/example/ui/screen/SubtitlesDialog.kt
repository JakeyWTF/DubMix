package com.example.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.entity.VoiceTrackEntity
import com.example.subtitles.SrtCodec
import com.example.subtitles.SrtExportMode
import com.example.subtitles.SubtitleCue
import com.example.subtitles.SubtitlePackKind
import com.example.subtitles.SubtitlePackManager
import com.example.subtitles.SubtitleSourceLang
import com.example.subtitles.SubtitleUiState
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import kotlin.math.roundToInt

/**
 * Offline multilingual subtitles dialog backed by two independent downloadable modules:
 * 1. Whisper Base (STT, ~132 MB) — EN, JA, KO, DE, ZH, FR, ES, RU + Auto
 * 2. NLLB-200 distilled 600M (Translator -> RU, ~867 MB) — 200 languages incl. JA/KO/DE/ZH
 *
 * SRT import, manual "+ Line", inline editing, jump-to-cue, and SRT export always work without packs.
 */
@Composable
fun SubtitlesDialog(
    state: SubtitleUiState,
    voiceTracks: List<VoiceTrackEntity>,
    legacyPackBytes: Long,
    palette: StudioPalette,
    currentLang: String,
    onSelectSourceTrack: (Long) -> Unit,
    onSelectSourceLang: (SubtitleSourceLang) -> Unit,
    onDownloadPack: (SubtitlePackKind) -> Unit,
    onDeletePack: (SubtitlePackKind) -> Unit,
    onDeleteLegacyPack: () -> Unit,
    onRecognize: () -> Unit,
    onTranslate: () -> Unit,
    onRunBoth: () -> Unit,
    onCancel: () -> Unit,
    onUpdateSourceText: (cueId: Long, newText: String) -> Unit,
    onUpdateTranslation: (cueId: Long, newText: String) -> Unit,
    onJumpToCue: (SubtitleCue) -> Unit,
    onDeleteCue: (Long) -> Unit,
    onAddManualCue: () -> Unit,
    onImportSrt: () -> Unit,
    onExportSrt: (SrtExportMode) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDeleteKind by remember { mutableStateOf<SubtitlePackKind?>(null) }
    val busy = state.isRunning || state.isImportingPack
    val sttReady = state.packStatus.sttReady
    val trReady = state.packStatus.translatorReady

    pendingDeleteKind?.let { kind ->
        AlertDialog(
            onDismissRequest = { pendingDeleteKind = null },
            containerColor = palette.panel,
            title = {
                Text(
                    text = "${Strings.get("sub_pack_delete_title", currentLang)} (${kind.displayLabel})",
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    text = Strings.get("sub_pack_delete_confirm", currentLang),
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteKind = null
                        onDeletePack(kind)
                    },
                    modifier = Modifier.testTag("btn_sub_pack_delete_confirm")
                ) {
                    Text(Strings.get("sub_pack_delete", currentLang), color = palette.accentRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteKind = null }) {
                    Text(Strings.get("cancel", currentLang), color = palette.textSecondary)
                }
            }
        )
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = palette.panel,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .testTag("subtitles_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = AppIcons.Subtitles,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = Strings.get("sub_title", currentLang),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        modifier = Modifier.testTag("btn_sub_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = Strings.get("close", currentLang),
                            tint = palette.textSecondary
                        )
                    }
                }

                // Active download progress banner
                if (state.isImportingPack) {
                    Surface(
                        color = palette.accentCyan.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, palette.accentCyan.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sub_pack_import_progress_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val title = state.activePackDownload?.displayLabel ?: Strings.get("sub_pack_downloading", currentLang)
                                Text(
                                    text = "$title • ${(state.packImportProgress * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = palette.textPrimary,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(
                                    onClick = onCancel,
                                    modifier = Modifier.testTag("btn_sub_pack_import_cancel")
                                ) {
                                    Text(Strings.get("cancel", currentLang), color = palette.accentRed)
                                }
                            }
                            LinearProgressIndicator(
                                progress = { state.packImportProgress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("sub_pack_progress_bar")
                            )
                            if (!state.packImportMessage.isNullOrBlank()) {
                                Text(
                                    text = state.packImportMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                } else {
                    // Two modular downloadable pack cards (Whisper Base + NLLB-200)
                    ModularPackCard(
                        title = Strings.get("sub_pack_stt_title", currentLang),
                        subtitle = if (sttReady) {
                            val updSuffix = if (state.packStatus.sttUpdateAvailable) " → v${state.packStatus.sttRemoteVersion}" else ""
                            "v${state.packStatus.sttVersion}$updSuffix • ${SubtitlePackManager.formatSizeMb(state.packStatus.sttBytes)}"
                        } else {
                            Strings.get("sub_pack_stt_desc", currentLang)
                        },
                        installed = sttReady,
                        updateAvailable = state.packStatus.sttUpdateAvailable,
                        enabled = !busy,
                        palette = palette,
                        currentLang = currentLang,
                        cardTag = "sub_pack_stt_card",
                        actionTag = if (sttReady) "btn_sub_delete_stt" else "btn_sub_download_stt",
                        onDownload = { onDownloadPack(SubtitlePackKind.STT_WHISPER_BASE) },
                        onDelete = { pendingDeleteKind = SubtitlePackKind.STT_WHISPER_BASE }
                    )

                    ModularPackCard(
                        title = Strings.get("sub_pack_tr_title", currentLang),
                        subtitle = if (trReady) {
                            val updSuffix = if (state.packStatus.translatorUpdateAvailable) " → v${state.packStatus.translatorRemoteVersion}" else ""
                            "v${state.packStatus.translatorVersion}$updSuffix • ${SubtitlePackManager.formatSizeMb(state.packStatus.translatorBytes)}"
                        } else {
                            Strings.get("sub_pack_tr_desc", currentLang)
                        },
                        installed = trReady,
                        updateAvailable = state.packStatus.translatorUpdateAvailable,
                        enabled = !busy,
                        palette = palette,
                        currentLang = currentLang,
                        cardTag = "sub_pack_tr_card",
                        actionTag = if (trReady) "btn_sub_delete_tr" else "btn_sub_download_tr",
                        onDownload = { onDownloadPack(SubtitlePackKind.TRANSLATOR_NLLB) },
                        onDelete = { pendingDeleteKind = SubtitlePackKind.TRANSLATOR_NLLB }
                    )

                    // Optional legacy v1 pack cleanup strip
                    if (legacyPackBytes > 0L) {
                        Surface(
                            color = Color(0xFFFF9500).copy(alpha = 0.12f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(0.5.dp, Color(0xFFFF9500).copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sub_legacy_cleanup_strip")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "${Strings.get("sub_legacy_found", currentLang)} ${SubtitlePackManager.formatSizeMb(legacyPackBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFF9500),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(
                                    onClick = onDeleteLegacyPack,
                                    enabled = !busy,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("btn_sub_clean_legacy")
                                ) {
                                    Text(
                                        text = Strings.get("sub_legacy_clean", currentLang),
                                        fontSize = 11.sp,
                                        color = Color(0xFFFF9500),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                // Source language chips (AUTO / EN / JA / KO / DE / ZH / FR / ES / RU)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = Strings.get("sub_lang_label", currentLang),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                    SubtitleSourceLang.entries.forEach { langOption ->
                        FilterChip(
                            selected = state.selectedSourceLang == langOption,
                            enabled = !busy,
                            onClick = { onSelectSourceLang(langOption) },
                            label = {
                                Text(
                                    text = langOption.shortLabel,
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.testTag("chip_sub_lang_${langOption.code}")
                        )
                    }
                    if (state.selectedSourceLang == SubtitleSourceLang.AUTO && state.detectedLang != null) {
                        Text(
                            text = "${Strings.get("sub_lang_detected", currentLang)} ${state.detectedLang.shortLabel}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accentCyan,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }

                // Source track selector (0L = original video audio) when STT is available
                if (sttReady) {
                    val nonMusicTracks = remember(voiceTracks) { voiceTracks.filter { !it.isMusicTrack() } }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = state.selectedSourceTrackId == 0L,
                            enabled = !busy,
                            onClick = { onSelectSourceTrack(0L) },
                            label = { Text(Strings.get("sub_source_video", currentLang), fontSize = 11.sp, maxLines = 1) },
                            modifier = Modifier.testTag("chip_sub_src_video")
                        )
                        nonMusicTracks.forEach { tr ->
                            FilterChip(
                                selected = state.selectedSourceTrackId == tr.id,
                                enabled = !busy,
                                onClick = { onSelectSourceTrack(tr.id) },
                                label = { Text(tr.name, fontSize = 11.sp, maxLines = 1) },
                                modifier = Modifier.testTag("chip_sub_src_${tr.id}")
                            )
                        }
                    }
                }

                // Primary pipeline actions (independently enabled by module availability)
                if (sttReady || trReady) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onRecognize,
                            enabled = !busy && sttReady,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("btn_sub_recognize")
                        ) {
                            Text(
                                text = Strings.get("sub_btn_recognize", currentLang),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = onTranslate,
                            enabled = !busy && trReady && state.cues.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("btn_sub_translate")
                        ) {
                            Text(
                                text = Strings.get("sub_btn_translate", currentLang),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (sttReady && trReady) {
                        FilledTonalButton(
                            onClick = onRunBoth,
                            enabled = !busy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("btn_sub_both")
                        ) {
                            Icon(AppIcons.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(Strings.get("sub_btn_both", currentLang), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                // Always-available utility strip: Import SRT / + Line
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onImportSrt,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_sub_import_srt")
                    ) {
                        Text(Strings.get("sub_btn_import_srt", currentLang), fontSize = 11.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onAddManualCue,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_sub_add_cue")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(Strings.get("sub_btn_add_cue", currentLang).removePrefix("+ "), fontSize = 11.sp, maxLines = 1)
                    }
                }

                // Step-by-step pipeline progress bar + Cancel
                if (state.isRunning) {
                    Surface(
                        color = palette.accentCyan.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${Strings.get("sub_step_label", currentLang)} ${state.stepIndex}/${state.totalSteps} • ${(state.progress * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = palette.textPrimary
                                )
                                TextButton(
                                    onClick = onCancel,
                                    modifier = Modifier.testTag("btn_sub_cancel")
                                ) {
                                    Text(Strings.get("cancel", currentLang), color = palette.accentRed)
                                }
                            }
                            LinearProgressIndicator(
                                progress = { state.progress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("sub_progress_bar")
                            )
                            if (!state.statusMessage.isNullOrBlank()) {
                                Text(
                                    text = state.statusMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary
                                )
                            }
                        }
                    }
                } else if (!state.isImportingPack) {
                    if (!state.errorMessage.isNullOrBlank()) {
                        Surface(
                            color = palette.accentRed.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sub_error_banner")
                        ) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accentRed,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                    if (!state.warningMessage.isNullOrBlank()) {
                        Surface(
                            color = Color(0xFFFF9500).copy(alpha = 0.15f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("sub_warning_banner")
                        ) {
                            Text(
                                text = state.warningMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFF9500),
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                    if (!state.statusMessage.isNullOrBlank() && state.errorMessage.isNullOrBlank()) {
                        Text(
                            text = state.statusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.accentGreen,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("sub_status_text")
                        )
                    }
                }

                HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

                // Flat subtitle cue list
                if (state.cues.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(palette.trackSlot.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.Subtitles,
                                contentDescription = null,
                                tint = palette.textSecondary.copy(alpha = 0.6f),
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = Strings.get("sub_empty", currentLang),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("sub_cue_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.cues, key = { it.id }) { cue ->
                            SubtitleCueRow(
                                cue = cue,
                                palette = palette,
                                currentLang = currentLang,
                                onSourceChange = { onUpdateSourceText(cue.id, it) },
                                onTranslationChange = { onUpdateTranslation(cue.id, it) },
                                onJump = { onJumpToCue(cue) },
                                onDelete = { onDeleteCue(cue.id) }
                            )
                        }
                    }
                }

                HorizontalDivider(color = palette.border.copy(alpha = 0.6f))

                // Bottom SRT export buttons (Original, Russian, Both)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { onExportSrt(SrtExportMode.ORIGINAL) },
                        enabled = state.cues.isNotEmpty() && !busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_sub_export_orig")
                    ) {
                        Text(
                            Strings.get("sub_export_orig", currentLang),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { onExportSrt(SrtExportMode.RUSSIAN) },
                        enabled = state.cues.isNotEmpty() && !busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_sub_export_ru")
                    ) {
                        Text(
                            Strings.get("sub_export_ru", currentLang),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { onExportSrt(SrtExportMode.BOTH) },
                        enabled = state.cues.isNotEmpty() && !busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_sub_export_both")
                    ) {
                        Text(
                            Strings.get("sub_export_both", currentLang),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModularPackCard(
    title: String,
    subtitle: String,
    installed: Boolean,
    updateAvailable: Boolean,
    enabled: Boolean,
    palette: StudioPalette,
    currentLang: String,
    cardTag: String,
    actionTag: String,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    val bgColor = when {
        updateAvailable -> Color(0xFFFF9500).copy(alpha = 0.12f)
        installed -> palette.accentGreen.copy(alpha = 0.11f)
        else -> palette.trackSlot.copy(alpha = 0.65f)
    }
    val borderColor = when {
        updateAvailable -> Color(0xFFFF9500).copy(alpha = 0.5f)
        installed -> palette.accentGreen.copy(alpha = 0.45f)
        else -> palette.border
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.5.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(cardTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (installed) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = Strings.get("sub_pack_ready", currentLang),
                    tint = palette.accentGreen,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (installed) "$title • ${Strings.get("sub_pack_ready", currentLang)}" else title,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (installed) palette.accentGreen else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (installed) {
                if (updateAvailable) {
                    FilledTonalButton(
                        onClick = onDownload,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("${actionTag}_update")
                    ) {
                        Text(
                            text = Strings.get("upd_update_module_btn", currentLang),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                TextButton(
                    onClick = onDelete,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(actionTag)
                ) {
                    Text(
                        text = Strings.get("sub_pack_delete", currentLang),
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                        maxLines = 1
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onDownload,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(actionTag)
                ) {
                    Text(
                        text = Strings.get("sub_pack_download_btn", currentLang),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SubtitleCueRow(
    cue: SubtitleCue,
    palette: StudioPalette,
    currentLang: String,
    onSourceChange: (String) -> Unit,
    onTranslationChange: (String) -> Unit,
    onJump: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = palette.trackSlot.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.5.dp, palette.border.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sub_cue_row_${cue.id}")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${SrtCodec.formatTimecodeShort(cue.startMs)} – ${SrtCodec.formatTimecodeShort(cue.endMs)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = palette.accentCyan
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onJump,
                        modifier = Modifier.testTag("btn_sub_jump_${cue.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = Strings.get("sub_jump", currentLang),
                            tint = palette.accentCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("btn_sub_del_${cue.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = Strings.get("sub_delete_cue", currentLang),
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = cue.sourceText,
                onValueChange = onSourceChange,
                placeholder = {
                    Text(
                        text = Strings.get("sub_edit_src_hint", currentLang),
                        fontSize = 12.sp
                    )
                },
                textStyle = MaterialTheme.typography.bodySmall.copy(color = palette.textPrimary),
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("input_sub_src_${cue.id}")
            )

            OutlinedTextField(
                value = cue.translatedRu,
                onValueChange = onTranslationChange,
                placeholder = {
                    Text(
                        text = Strings.get("sub_edit_ru_hint", currentLang),
                        fontSize = 12.sp
                    )
                },
                textStyle = MaterialTheme.typography.bodySmall.copy(color = palette.textPrimary),
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("input_sub_ru_${cue.id}")
            )
        }
    }
}
