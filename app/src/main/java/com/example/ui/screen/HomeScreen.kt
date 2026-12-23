package com.example.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.audio.VideoMediaUtils
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import com.example.viewmodel.DubViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: DubViewModel,
    isDarkTheme: Boolean,
    onThemeToggle: () -> Unit,
    onOpenStudio: (Long) -> Unit
) {
    val context = LocalContext.current
    val projects by viewModel.allProjects.collectAsState(initial = emptyList())
    val currentLang by viewModel.currentLanguage.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val subtitleState by viewModel.subtitleState.collectAsState()
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var showUpdatesDialog by remember { mutableStateOf(false) }
    var newProjectTitle by remember { mutableStateOf("") }
    var selectedVideoUri by remember { mutableStateOf<Uri?>(null) }
    var isCreating by remember { mutableStateOf(false) }

    val bgColor = if (isDarkTheme) Color(0xFF0E1016) else Color(0xFFF3F5F9)
    val cardColor = if (isDarkTheme) Color(0xFF181C25) else Color.White
    val textPrimary = if (isDarkTheme) Color.White else Color(0xFF141821)
    val textSecondary = if (isDarkTheme) Color(0xFF9AA3B2) else Color(0xFF5D6676)
    val accentRed = Color(0xFFFF3B30)
    val accentBlue = Color(0xFF2F7CF6)

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            selectedVideoUri = uri
            showNewProjectDialog = true
        }
    }

    Scaffold(
        containerColor = bgColor,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = Strings.get("studio_title", currentLang),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = textPrimary
                    )
                },
                actions = {
                    val hasAnyUpdate = updateState.hasAppUpdate || subtitleState.packStatus.anyUpdateAvailable
                    Box(contentAlignment = Alignment.Center) {
                        IconButton(
                            onClick = {
                                showUpdatesDialog = true
                                viewModel.checkGitHubUpdates(silent = false)
                            },
                            modifier = Modifier.testTag("home_updates_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = Strings.get("upd_title", currentLang),
                                tint = if (hasAnyUpdate) accentBlue else textPrimary
                            )
                        }
                        if (hasAnyUpdate) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 10.dp, end = 10.dp)
                                    .size(8.dp)
                                    .background(accentRed, CircleShape)
                            )
                        }
                    }
                    IconButton(
                        onClick = onThemeToggle,
                        modifier = Modifier.testTag("theme_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (isDarkTheme) AppIcons.LightMode else AppIcons.DarkMode,
                            contentDescription = "Toggle Theme",
                            tint = textPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = bgColor,
                    titleContentColor = textPrimary
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    videoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                    )
                },
                containerColor = accentRed,
                contentColor = Color.White,
                modifier = Modifier
                    .navigationBarsPadding()
                    .testTag("fab_add_project")
            ) {
                Icon(Icons.Default.Add, contentDescription = "New Dub Project")
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(bgColor)
        ) {
            if (projects.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        color = cardColor,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.size(88.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AppIcons.Movie,
                                contentDescription = null,
                                modifier = Modifier.size(44.dp),
                                tint = accentRed
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        Strings.get("no_projects", currentLang),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = textPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        Strings.get("tap_add", currentLang),
                        style = MaterialTheme.typography.bodyMedium,
                        color = textSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(projects, key = { it.id }) { project ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenStudio(project.id) }
                                .testTag("project_card_${project.id}"),
                            color = cardColor,
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Surface(
                                        color = accentBlue.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = AppIcons.Movie,
                                                contentDescription = null,
                                                tint = accentBlue
                                            )
                                        }
                                    }
                                    Column {
                                        Text(
                                            text = project.title,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = textPrimary
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        val durText = if (project.durationMs > 0L) {
                                            VideoMediaUtils.formatTime(project.durationMs)
                                        } else {
                                            "--:--"
                                        }
                                        Text(
                                            text = "${Strings.get("duration", currentLang)}: $durText • ${Strings.get("offline", currentLang)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = textSecondary
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    tint = textSecondary
                                )
                            }
                        }
                    }
                }
            }

            if (showNewProjectDialog) {
                AlertDialog(
                    onDismissRequest = {
                        if (!isCreating) showNewProjectDialog = false
                    },
                    title = { Text(Strings.get("new_project", currentLang)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                value = newProjectTitle,
                                onValueChange = { newProjectTitle = it },
                                label = { Text(Strings.get("project_title", currentLang)) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("project_title_input")
                            )
                            if (isCreating) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text(Strings.get("loading_video", currentLang), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = !isCreating,
                            onClick = {
                                val title = if (newProjectTitle.isBlank()) "My Dub" else newProjectTitle.trim()
                                selectedVideoUri?.let { uri ->
                                    isCreating = true
                                    viewModel.createNewProject(title, uri) { projectId ->
                                        isCreating = false
                                        showNewProjectDialog = false
                                        newProjectTitle = ""
                                        onOpenStudio(projectId)
                                    }
                                }
                            },
                            modifier = Modifier.testTag("confirm_project_btn")
                        ) {
                            Text(Strings.get("create", currentLang))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !isCreating,
                            onClick = { showNewProjectDialog = false }
                        ) {
                            Text(Strings.get("cancel", currentLang))
                        }
                    }
                )
            }

            if (showUpdatesDialog) {
                UpdateStatusDialog(
                    updateState = updateState,
                    packStatus = subtitleState.packStatus,
                    palette = studioPalette(isDarkTheme),
                    currentLang = currentLang,
                    onCheckNow = { viewModel.checkGitHubUpdates(silent = false) },
                    onDismiss = { showUpdatesDialog = false }
                )
            }
        }
    }
}
