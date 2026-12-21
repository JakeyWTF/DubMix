package com.example.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.viewmodel.DubViewModel
import com.example.viewmodel.StudioState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(
    projectId: Long,
    viewModel: DubViewModel,
    isDarkTheme: Boolean,
    onThemeToggle: () -> Unit,
    onBack: () -> Unit
) {
    val project by viewModel.currentProject.collectAsState()
    val segments by viewModel.segments.collectAsState()
    val studioState by viewModel.studioState.collectAsState()
    val playbackPos by viewModel.currentPlaybackPositionMs.collectAsState()
    val speed by viewModel.playbackSpeed.collectAsState()
    val countdown by viewModel.countdownValue.collectAsState()
    val isMicMuted by viewModel.isMicMuted.collectAsState()
    val selectedPreset by viewModel.selectedPreset.collectAsState()
    val micLevel by viewModel.micLevel.collectAsState()
    val exportStatus by viewModel.exportStatus.collectAsState()

    var showMixerDialog by remember { mutableStateOf(false) }
    var useCountdown by remember { mutableStateOf(true) }

    LaunchedEffect(projectId) {
        viewModel.loadProject(projectId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(project?.title ?: "Dubbing Studio", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Duration: ${(project?.durationMs ?: 15000L) / 1000}s • Pos: ${playbackPos / 1000}s",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("back_button")) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showMixerDialog = true }, modifier = Modifier.testTag("mixer_button")) {
                        Icon(Icons.Default.Tune, contentDescription = "Mixer Settings")
                    }
                    IconButton(onClick = onThemeToggle, modifier = Modifier.testTag("theme_toggle")) {
                        Icon(Icons.Default.BrightnessMedium, contentDescription = "Theme Toggle")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Video Player & Status Section
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                        .testTag("video_player_box"),
                    contentAlignment = Alignment.Center
                ) {
                    // Status Badge overlay
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val badgeColor = when (studioState) {
                            StudioState.RECORDING -> Color.Red
                            StudioState.PAUSED -> Color.Yellow
                            StudioState.COUNTDOWN -> Color.Cyan
                            else -> Color.Green
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(badgeColor, CircleShape)
                        )
                        Text(
                            text = studioState.name,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }

                    if (studioState == StudioState.COUNTDOWN) {
                        Text(
                            text = countdown.toString(),
                            style = MaterialTheme.typography.displayLarge,
                            color = Color.White
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Preview Video",
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(64.dp)
                        )
                    }

                    // Speed overlay
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val nextSpeed = if (speed == 1f) 1.5f else 1f
                                viewModel.setPlaybackSpeed(nextSpeed)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                            modifier = Modifier.testTag("speed_button")
                        ) {
                            Text("${speed}x")
                        }
                    }
                }

                // Timeline & Tracks
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Timeline & Tracks", style = MaterialTheme.typography.titleSmall)

                        Slider(
                            value = playbackPos.toFloat(),
                            onValueChange = { viewModel.setPlaybackPosition(it.toLong()) },
                            valueRange = 0f..(project?.durationMs?.toFloat() ?: 15000f),
                            modifier = Modifier.testTag("timeline_slider")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Original Audio Track", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = project?.duckingEnabled ?: true,
                                onCheckedChange = { viewModel.updateProjectSettings(ducking = it) },
                                modifier = Modifier.testTag("track_original_switch")
                            )
                        }

                        Text("My Voiceover Segments (${segments.size})", style = MaterialTheme.typography.bodyMedium)
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(segments) { seg ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .width(100.dp)
                                        .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                                        .clickable { viewModel.deleteSegment(seg.id) },
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Box(modifier = Modifier.padding(4.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "${seg.startTimeMs / 1000}s - ${seg.endTimeMs / 1000}s",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Options & Voice Presets Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LinearProgressIndicator(
                        progress = { micLevel },
                        modifier = Modifier
                            .weight(1f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .testTag("mic_level_meter"),
                        color = MaterialTheme.colorScheme.tertiary,
                    )

                    Spacer(modifier = Modifier.width(12.dp))

                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(
                            onClick = { expanded = true },
                            modifier = Modifier.testTag("preset_dropdown_btn")
                        ) {
                            Text("Preset: $selectedPreset")
                        }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            listOf("Normal", "Low", "High", "WalkieTalkie").forEach { preset ->
                                DropdownMenuItem(
                                    text = { Text(preset) },
                                    onClick = {
                                        viewModel.setSelectedPreset(preset)
                                        expanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                // Bottom Panel: 4 Large Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (studioState == StudioState.RECORDING) {
                                viewModel.pauseRecording()
                            } else {
                                viewModel.startCountdownAndRecord(useCountdown)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("btn_rec_pause"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (studioState == StudioState.RECORDING) Color.Red else MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(
                            imageVector = if (studioState == StudioState.RECORDING) Icons.Default.Pause else Icons.Default.FiberManualRecord,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (studioState == StudioState.RECORDING) "Pause" else "Rec")
                    }

                    Button(
                        onClick = { viewModel.setMicMuted() },
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("btn_mute_mic"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                        )
                    ) {
                        Icon(
                            imageVector = if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (isMicMuted) "Unmute" else "Mute")
                    }

                    Button(
                        onClick = { viewModel.stopRecording() },
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("btn_stop_rec"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Stop")
                    }

                    Button(
                        onClick = { viewModel.exportProject() },
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("btn_export"),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary)
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Export")
                    }
                }
            }

            if (showMixerDialog && project != null) {
                MixerSettingsDialog(
                    project = project!!,
                    onDismiss = { showMixerDialog = false },
                    onSave = { offset, rollback, ducking, volume ->
                        viewModel.updateProjectSettings(offset, rollback, ducking, volume)
                    }
                )
            }

            if (exportStatus != null) {
                ExportDialog(
                    status = exportStatus!!,
                    onDismiss = { viewModel.clearExportStatus() }
                )
            }
        }
    }
}
