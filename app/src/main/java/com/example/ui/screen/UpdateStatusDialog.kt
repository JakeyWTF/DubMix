package com.example.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.subtitles.SubtitlePackStatus
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import com.example.updates.GitHubUpdateManager
import com.example.updates.GitHubUpdateUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun UpdateStatusDialog(
    updateState: GitHubUpdateUiState,
    packStatus: SubtitlePackStatus,
    palette: StudioPalette,
    currentLang: String,
    onCheckNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val release = updateState.release
    val catalog = updateState.catalog

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = palette.panel,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp)
                .testTag("github_updates_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = Strings.get("upd_title", currentLang),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = palette.textPrimary
                        )
                        Text(
                            text = "DubMix v${updateState.installedVersionName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("btn_upd_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = Strings.get("close", currentLang),
                            tint = palette.textSecondary
                        )
                    }
                }

                // Card 1: App Release Check (GitHub Releases -> browser Intent)
                Surface(
                    color = if (updateState.hasAppUpdate) {
                        palette.accentCyan.copy(alpha = 0.12f)
                    } else {
                        palette.trackSlot.copy(alpha = 0.65f)
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        0.5.dp,
                        if (updateState.hasAppUpdate) palette.accentCyan.copy(alpha = 0.5f) else palette.border
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("upd_release_card")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (release != null && !release.isNewerThanInstalled && updateState.releaseError == null) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = palette.accentGreen,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = Strings.get("upd_release_section", currentLang),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = palette.textPrimary
                            )
                        }

                        val relText = when {
                            updateState.isChecking && release == null -> Strings.get("upd_checking", currentLang)
                            updateState.releaseError != null -> "${Strings.get("upd_error_prefix", currentLang)}: ${updateState.releaseError}"
                            release == null -> Strings.get("upd_not_checked", currentLang)
                            !release.hasRelease -> Strings.get("upd_no_releases_yet", currentLang)
                            release.isNewerThanInstalled -> "${Strings.get("upd_new_version", currentLang)} ${release.tagName}"
                            else -> "${Strings.get("upd_up_to_date", currentLang)} (${release.tagName})"
                        }
                        Text(
                            text = relText,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                updateState.releaseError != null -> palette.accentRed
                                updateState.hasAppUpdate -> palette.accentCyan
                                else -> palette.textSecondary
                            }
                        )

                        if (release != null && release.isNewerThanInstalled && release.releaseNotes.isNotBlank()) {
                            Text(
                                text = release.releaseNotes,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (release != null && release.hasRelease) {
                            if (release.apkAsset != null) {
                                val sizeStr = if (release.apkAsset.sizeBytes > 0) {
                                    " (%.1f МБ)".format(release.apkAsset.sizeBytes / (1024f * 1024f))
                                } else ""
                                Button(
                                    onClick = {
                                        GitHubUpdateManager.downloadApk(
                                            context = context,
                                            downloadUrl = release.apkAsset.downloadUrl,
                                            fileName = release.apkAsset.name
                                        )
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.accentCyan,
                                        contentColor = Color.Black
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("btn_upd_download_apk")
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "${Strings.get("upd_download_apk", currentLang)}$sizeStr",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (release.isNewerThanInstalled) {
                                        Text(
                                            text = Strings.get("upd_no_apk_attached", currentLang),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.accentRed
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { GitHubUpdateManager.openReleaseInBrowser(context, release.htmlUrl) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("btn_upd_open_release")
                                    ) {
                                        Text(
                                            text = Strings.get("upd_open_release_page", currentLang),
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Card 2: Remote Data Catalog (catalog.json)
                Surface(
                    color = if (packStatus.anyUpdateAvailable) {
                        Color(0xFFFF9500).copy(alpha = 0.12f)
                    } else {
                        palette.trackSlot.copy(alpha = 0.65f)
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        0.5.dp,
                        if (packStatus.anyUpdateAvailable) Color(0xFFFF9500).copy(alpha = 0.5f) else palette.border
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("upd_catalog_card")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = Strings.get("upd_catalog_section", currentLang),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = palette.textPrimary
                        )

                        val catText = when {
                            updateState.isChecking && catalog == null -> Strings.get("upd_checking", currentLang)
                            updateState.catalogError != null -> "${Strings.get("upd_catalog_missing", currentLang)} (${updateState.catalogError})"
                            catalog == null -> Strings.get("upd_catalog_builtin", currentLang)
                            else -> "v${catalog.catalogVersion}" +
                                (if (catalog.updatedAt.isNotBlank()) " • ${catalog.updatedAt}" else "") +
                                " • ${catalog.packs.size} ${Strings.get("upd_modules_count", currentLang)}"
                        }
                        Text(
                            text = catText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (updateState.catalogError != null) palette.textSecondary else palette.accentGreen
                        )

                        val notice = if (currentLang == "ru") catalog?.noticeRu else catalog?.noticeEn
                        if (!notice.isNullOrBlank()) {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (packStatus.anyUpdateAvailable) {
                            Text(
                                text = Strings.get("upd_pack_update_hint", currentLang),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFFFF9500)
                            )
                        }
                    }
                }

                if (updateState.lastCheckedMs > 0L) {
                    val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
                    Text(
                        text = "${Strings.get("upd_last_checked", currentLang)} ${fmt.format(Date(updateState.lastCheckedMs))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                }

                // Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(Strings.get("close", currentLang))
                    }
                    Button(
                        onClick = onCheckNow,
                        enabled = !updateState.isChecking,
                        modifier = Modifier
                            .weight(1.3f)
                            .heightIn(min = 48.dp)
                            .testTag("btn_upd_check_now")
                    ) {
                        if (updateState.isChecking) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = Strings.get("upd_check_btn", currentLang),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
