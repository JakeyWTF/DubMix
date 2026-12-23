package com.example.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.entity.DubProjectEntity
import com.example.ui.util.Strings

@Composable
fun MixerSettingsDialog(
    project: DubProjectEntity,
    currentLang: String,
    onLanguageChange: (String) -> Unit,
    onCheckUpdates: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (offsetMs: Int, rollback: Boolean, ducking: Boolean, volume: Float) -> Unit
) {
    var offset by remember { mutableStateOf(project.offsetMs.toFloat()) }
    var rollback by remember { mutableStateOf(project.rollbackOnPause) }
    var ducking by remember { mutableStateOf(project.duckingEnabled) }
    var volume by remember { mutableStateOf(project.originalVolume) }
    var selectedLang by remember { mutableStateOf(currentLang) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("mixer_settings", currentLang)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Language selection
                Column {
                    Text("${Strings.get("language", currentLang)}: ${if (selectedLang == "ru") "Русский" else "English"}")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { selectedLang = "ru"; onLanguageChange("ru") },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selectedLang == "ru") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Русский")
                        }
                        Button(
                            onClick = { selectedLang = "en"; onLanguageChange("en") },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selectedLang == "en") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("English")
                        }
                    }
                }

                // Original Volume
                Column {
                    Text("${Strings.get("orig_volume", currentLang)}: ${(volume * 100).toInt()}%")
                    Slider(
                        value = volume,
                        onValueChange = { volume = it },
                        valueRange = 0f..1f,
                        modifier = Modifier.testTag("slider_original_volume")
                    )
                }

                // Offset calibration
                Column {
                    Text("${Strings.get("av_offset", currentLang)}: ${offset.toInt()} ms")
                    Slider(
                        value = offset,
                        onValueChange = { offset = it },
                        valueRange = -500f..500f,
                        modifier = Modifier.testTag("slider_av_offset")
                    )
                }

                // Rollback on pause
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text(Strings.get("rollback", currentLang))
                    Switch(
                        checked = rollback,
                        onCheckedChange = { rollback = it },
                        modifier = Modifier.testTag("switch_rollback")
                    )
                }

                // Ducking
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text(Strings.get("ducking", currentLang))
                    Switch(
                        checked = ducking,
                        onCheckedChange = { ducking = it },
                        modifier = Modifier.testTag("switch_ducking")
                    )
                }

                if (onCheckUpdates != null) {
                    OutlinedButton(
                        onClick = onCheckUpdates,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("btn_mixer_check_updates")
                    ) {
                        Text(Strings.get("upd_title", currentLang))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(offset.toInt(), rollback, ducking, volume)
                    onDismiss()
                },
                modifier = Modifier.testTag("save_mixer_settings")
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
