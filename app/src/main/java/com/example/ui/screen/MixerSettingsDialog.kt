package com.example.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.entity.DubProjectEntity

@Composable
fun MixerSettingsDialog(
    project: DubProjectEntity,
    onDismiss: () -> Unit,
    onSave: (offsetMs: Int, rollback: Boolean, ducking: Boolean, volume: Float) -> Unit
) {
    var offset by remember { mutableStateOf(project.offsetMs.toFloat()) }
    var rollback by remember { mutableStateOf(project.rollbackOnPause) }
    var ducking by remember { mutableStateOf(project.duckingEnabled) }
    var volume by remember { mutableStateOf(project.originalVolume) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Audio & Video Mixer Settings") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Original Volume
                Column {
                    Text("Original Audio Volume: ${(volume * 100).toInt()}%")
                    Slider(
                        value = volume,
                        onValueChange = { volume = it },
                        valueRange = 0f..1f,
                        modifier = Modifier.testTag("slider_original_volume")
                    )
                }

                // Offset calibration
                Column {
                    Text("AV Offset Calibration: ${offset.toInt()} ms")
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
                    Text("Rollback 2s on Pause")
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
                    Text("Duck Original Audio during Speech")
                    Switch(
                        checked = ducking,
                        onCheckedChange = { ducking = it },
                        modifier = Modifier.testTag("switch_ducking")
                    )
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
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
