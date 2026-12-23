package com.example.ui.screen

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.audio.ActivityCompatCheck
import com.example.audio.VideoMediaUtils
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import com.example.viewmodel.DubViewModel
import com.example.viewmodel.StudioState
import kotlinx.coroutines.delay
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(
    projectId: Long,
    viewModel: DubViewModel,
    isDarkTheme: Boolean,
    onThemeToggle: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val project by viewModel.currentProject.collectAsState()
    val voiceTracks by viewModel.voiceTracks.collectAsState()
    val activeTrackId by viewModel.activeTrackId.collectAsState()
    val segments by viewModel.segments.collectAsState()
    val studioState by viewModel.studioState.collectAsState()
    val playbackPos by viewModel.currentPlaybackPositionMs.collectAsState()
    val speed by viewModel.playbackSpeed.collectAsState()
    val countdown by viewModel.countdownValue.collectAsState()
    val usePreRoll by viewModel.usePreRoll.collectAsState()
    val isMicMuted by viewModel.isMicMuted.collectAsState()
    val micLevel by viewModel.micLevel.collectAsState()
    val liveWaveform by viewModel.liveWaveform.collectAsState()
    val exportStatus by viewModel.exportStatus.collectAsState()
    val currentLang by viewModel.currentLanguage.collectAsState()
    val selectedSegment by viewModel.selectedSegment.collectAsState()
    val activePlayingSegmentIds by viewModel.activePlayingSegmentIds.collectAsState()
    val isDuckingActive by viewModel.isDuckingActive.collectAsState()
    val filmstripFrames by viewModel.filmstripFrames.collectAsState()
    val originalWaveform by viewModel.originalWaveform.collectAsState()
    val activeRecordingStartMs by viewModel.activeRecordingStartMs.collectAsState()
    val activeRecordingTrackId by viewModel.activeRecordingTrackId.collectAsState()
    val isLoadingMedia by viewModel.isLoadingMedia.collectAsState()
    val recorderError by viewModel.recorderError.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val videoTracks by viewModel.videoTracks.collectAsState()
    val videoClips by viewModel.videoClips.collectAsState()
    val clipFilmstrips by viewModel.clipFilmstrips.collectAsState()
    val selectedVideoClip by viewModel.selectedVideoClip.collectAsState()
    val dynamicProjectDuration by viewModel.projectDurationMs.collectAsState()
    val voiceProcessingState by viewModel.voiceProcessingState.collectAsState()
    val rvcState by viewModel.rvcState.collectAsState()
    val subtitleState by viewModel.subtitleState.collectAsState()
    val legacySubPackBytes by viewModel.legacySubPackBytes.collectAsState()
    val updateState by viewModel.updateState.collectAsState()

    val palette = remember(isDarkTheme) { studioPalette(isDarkTheme) }

    var showMixerDialog by remember { mutableStateOf(false) }
    var showSubtitlesDialog by remember { mutableStateOf(false) }
    var showUpdatesDialog by remember { mutableStateOf(false) }
    var actionDialogSegment by remember { mutableStateOf<DubSegmentEntity?>(null) }
    var rvcDialogSegment by remember { mutableStateOf<DubSegmentEntity?>(null) }
    var trimDialogSegment by remember { mutableStateOf<DubSegmentEntity?>(null) }
    var pendingDeleteSegment by remember { mutableStateOf<DubSegmentEntity?>(null) }
    var editTrackDialogTarget by remember { mutableStateOf<VoiceTrackEntity?>(null) }
    var pendingDeleteTrack by remember { mutableStateOf<VoiceTrackEntity?>(null) }
    var actionDialogVideoClip by remember { mutableStateOf<VideoClipEntity?>(null) }
    var pendingDeleteVideoClip by remember { mutableStateOf<VideoClipEntity?>(null) }
    var editVideoTrackTarget by remember { mutableStateOf<VideoTrackEntity?>(null) }
    var pendingDeleteVideoTrack by remember { mutableStateOf<VideoTrackEntity?>(null) }
    var pendingVideoAddMode by remember { mutableStateOf("main") }
    var pendingRecordAfterPermission by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = ExoPlayer.REPEAT_MODE_OFF
        }
    }
    val overlayPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = ExoPlayer.REPEAT_MODE_OFF
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            if (pendingRecordAfterPermission) {
                pendingRecordAfterPermission = false
                viewModel.startCountdownAndRecord(usePreRoll)
            } else {
                viewModel.startMicMonitoring()
            }
        } else {
            pendingRecordAfterPermission = false
        }
    }

    // Zero-permission local audio file importer (MP3, WAV, M4A, OGG, AAC)
    val audioFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importMusicTrack(uri)
        }
    }

    // Zero-permission local RVC/DTLN ONNX & ZIP model importer (supports single or multiple selection)
    val rvcModelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importRvcModels(uris)
        }
    }
    val launchRvcModelPicker: () -> Unit = {
        try {
            rvcModelPickerLauncher.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            viewModel.reportRvcImportError(
                "${Strings.get("rvc_import_picker_error", currentLang)}: ${e.message ?: ""}"
            )
        }
    }

    // Zero-permission local SRT picker
    val srtFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importSrtUri(uri)
        }
    }

    // Zero-permission local video picker for main track append & overlay B-roll
    val videoFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            if (pendingVideoAddMode == "overlay") {
                viewModel.addNewOverlayVideoTrack(uri)
            } else {
                viewModel.addVideoToMainTrack(uri)
            }
        }
    }

    LaunchedEffect(projectId) {
        viewModel.loadProject(projectId)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (ActivityCompatCheck.hasAudioPermission(context)) {
                        viewModel.startMicMonitoring()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.stopMicMonitoring()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (ActivityCompatCheck.hasAudioPermission(context)) {
            viewModel.startMicMonitoring()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopMicMonitoring()
        }
    }

    LaunchedEffect(recorderError, currentLang) {
        val err = recorderError ?: return@LaunchedEffect
        val msg = when (err) {
            "no_mic_permission" -> Strings.get("mic_error_perm", currentLang)
            else -> Strings.get("mic_error_init", currentLang)
        }
        snackbarHostState.showSnackbar(msg)
        viewModel.clearRecorderError()
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearToastMessage()
    }

    // Compute active main clip & topmost visible overlay clip at current playhead!
    val mainVTrack = remember(videoTracks) { videoTracks.firstOrNull { it.isMain } }
    val activeMainClip = remember(videoClips, mainVTrack, playbackPos) {
        if (mainVTrack == null || mainVTrack.isHidden) null
        else videoClips.firstOrNull {
            it.trackId == mainVTrack.id && playbackPos >= it.startMs && playbackPos < it.endMs()
        }
    }
    val overlayVTracksTopDown = remember(videoTracks) {
        videoTracks.filter { !it.isMain && !it.isHidden }.sortedByDescending { it.sortOrder }
    }
    val activeOverlayPair = remember(videoClips, overlayVTracksTopDown, playbackPos) {
        var found: Pair<VideoTrackEntity, VideoClipEntity>? = null
        for (vt in overlayVTracksTopDown) {
            val clip = videoClips.firstOrNull {
                it.trackId == vt.id && playbackPos >= it.startMs && playbackPos < it.endMs()
            }
            if (clip != null) {
                found = vt to clip
                break
            }
        }
        found
    }

    var currentMainUri by remember { mutableStateOf<String?>(null) }
    var currentOverlayUri by remember { mutableStateOf<String?>(null) }

    // Fallback initial load when project has no video clips yet
    LaunchedEffect(project?.videoUri, videoClips.size) {
        if (videoClips.isEmpty()) {
            project?.videoUri?.let { uriStr ->
                if (currentMainUri != uriStr) {
                    try {
                        exoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
                        exoPlayer.prepare()
                        currentMainUri = uriStr
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    DisposableEffect(exoPlayer, overlayPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && videoClips.size <= 1) {
                    val realDur = exoPlayer.duration
                    if (realDur > 0L) {
                        viewModel.syncProjectDurationFromPlayer(realDur)
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            overlayPlayer.release()
        }
    }

    // Smooth ducking attenuation on original audio (main + overlay video tracks!)
    val mainDuckFactor = if ((project?.duckingEnabled ?: true) && isDuckingActive) 0.28f else 1.0f
    val targetMainVol = remember(
        project?.originalVolume,
        project?.isOriginalMuted,
        mainVTrack?.isMuted,
        activeMainClip?.isMuted,
        activeMainClip?.volume,
        mainDuckFactor,
        videoClips.isNotEmpty()
    ) {
        val globalMuted = project?.isOriginalMuted ?: false
        val baseVol = project?.originalVolume ?: 0.8f
        val clipMuted = activeMainClip?.isMuted == true || mainVTrack?.isMuted == true
        val noMainClip = videoClips.isNotEmpty() && activeMainClip == null
        when {
            globalMuted || clipMuted || noMainClip -> 0f
            else -> baseVol * (activeMainClip?.volume ?: 1f) * mainDuckFactor
        }.coerceIn(0f, 1f)
    }
    val smoothMainVol by animateFloatAsState(
        targetValue = targetMainVol,
        animationSpec = tween(durationMillis = 150),
        label = "ducking_main_vol"
    )
    LaunchedEffect(smoothMainVol) {
        exoPlayer.volume = smoothMainVol
    }

    val targetOverlayVol = remember(activeOverlayPair, mainDuckFactor) {
        val pair = activeOverlayPair
        if (pair == null || pair.first.isMuted || pair.second.isMuted) 0f
        else (pair.second.volume * mainDuckFactor).coerceIn(0f, 1f)
    }
    LaunchedEffect(targetOverlayVol) {
        overlayPlayer.volume = targetOverlayVol
    }

    val videoDuration = dynamicProjectDuration.takeIf { it > 0L } ?: (project?.durationMs ?: 0L)
    val isPlayingOrRecording = studioState == StudioState.RECORDING || studioState == StudioState.PREVIEW

    LaunchedEffect(speed) {
        exoPlayer.playbackParameters = PlaybackParameters(speed)
        overlayPlayer.playbackParameters = PlaybackParameters(speed)
    }

    // Keep MAIN video player synced to active main clip (handles seamless clip switching, trims & gaps!)
    LaunchedEffect(activeMainClip?.id, activeMainClip?.sourceUri, playbackPos, isPlayingOrRecording) {
        val clip = activeMainClip
        if (clip == null) {
            if (exoPlayer.isPlaying) exoPlayer.pause()
            return@LaunchedEffect
        }
        val uriChanged = currentMainUri != clip.sourceUri
        if (uriChanged) {
            try {
                exoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(clip.sourceUri)))
                exoPlayer.prepare()
                currentMainUri = clip.sourceUri
            } catch (_: Exception) {
            }
        }
        val wantedSourceMs = clip.sourcePositionAt(playbackPos)
        val drift = abs(exoPlayer.currentPosition - wantedSourceMs)
        if (uriChanged || drift > (if (isPlayingOrRecording) 380L else 180L)) {
            exoPlayer.seekTo(wantedSourceMs)
        }
        if (isPlayingOrRecording) {
            if (!exoPlayer.isPlaying) exoPlayer.play()
        } else {
            if (exoPlayer.isPlaying) exoPlayer.pause()
        }
    }

    // Keep OVERLAY video player synced to topmost visible overlay clip (B-roll / PiP)
    LaunchedEffect(activeOverlayPair?.second?.id, activeOverlayPair?.second?.sourceUri, playbackPos, isPlayingOrRecording) {
        val clip = activeOverlayPair?.second
        if (clip == null) {
            if (overlayPlayer.isPlaying) overlayPlayer.pause()
            return@LaunchedEffect
        }
        val uriChanged = currentOverlayUri != clip.sourceUri
        if (uriChanged) {
            try {
                overlayPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(clip.sourceUri)))
                overlayPlayer.prepare()
                currentOverlayUri = clip.sourceUri
            } catch (_: Exception) {
            }
        }
        val wantedSourceMs = clip.sourcePositionAt(playbackPos)
        val drift = abs(overlayPlayer.currentPosition - wantedSourceMs)
        if (uriChanged || drift > (if (isPlayingOrRecording) 380L else 180L)) {
            overlayPlayer.seekTo(wantedSourceMs)
        }
        if (isPlayingOrRecording) {
            if (!overlayPlayer.isPlaying) overlayPlayer.play()
        } else {
            if (overlayPlayer.isPlaying) overlayPlayer.pause()
        }
    }

    // Master timeline wall-clock ticker for smooth playback through clips, trims, gaps & overlays!
    LaunchedEffect(studioState, speed, videoDuration) {
        if (studioState == StudioState.RECORDING || studioState == StudioState.PREVIEW) {
            var lastTickNs = System.nanoTime()
            while (studioState == StudioState.RECORDING || studioState == StudioState.PREVIEW) {
                delay(33)
                val nowNs = System.nanoTime()
                val elapsedMs = (((nowNs - lastTickNs) / 1_000_000.0) * speed).toLong().coerceIn(0L, 250L)
                lastTickNs = nowNs
                val nextPos = viewModel.currentPlaybackPositionMs.value + elapsedMs
                viewModel.setPlaybackPosition(nextPos, fromPlayer = true)
            }
        } else {
            exoPlayer.pause()
            overlayPlayer.pause()
        }
    }

    val currentActionSegment = actionDialogSegment?.let { dlgSeg ->
        segments.firstOrNull { it.id == dlgSeg.id } ?: dlgSeg
    }
    val currentActionTrack = currentActionSegment?.let { seg ->
        voiceTracks.firstOrNull { it.id == seg.trackId }
    }
    val currentActionTrackName = currentActionTrack?.name ?: Strings.get("voice_default_prefix", currentLang)

    val speedOptions = remember { listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.bg)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.textPrimary
                        )
                    }
                    Text(
                        text = Strings.get("app_title", currentLang),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 21.sp
                        ),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            viewModel.refreshSubtitleStatus()
                            showSubtitlesDialog = true
                        },
                        modifier = Modifier.testTag("subtitles_button")
                    ) {
                        Icon(
                            imageVector = AppIcons.Subtitles,
                            contentDescription = Strings.get("sub_title", currentLang),
                            tint = palette.textPrimary
                        )
                    }
                    IconButton(
                        onClick = onThemeToggle,
                        modifier = Modifier.testTag("theme_toggle")
                    ) {
                        Icon(
                            imageVector = if (isDarkTheme) AppIcons.LightMode else AppIcons.DarkMode,
                            contentDescription = "Toggle theme",
                            tint = palette.textPrimary
                        )
                    }
                    IconButton(
                        onClick = { showMixerDialog = true },
                        modifier = Modifier.testTag("mixer_button")
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = "Mixer settings",
                            tint = palette.textPrimary
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.panel.copy(alpha = 0.85f))
                        .border(width = 0.5.dp, color = palette.border.copy(alpha = 0.5f))
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val durLabel = if (videoDuration > 0L) VideoMediaUtils.formatTime(videoDuration) else Strings.get("loading_video", currentLang)
                    val activeTrackLabel = voiceTracks.firstOrNull { it.id == activeTrackId }?.name
                    val subtitle = if (activeTrackLabel != null) {
                        "${project?.title ?: "DubMix"} • $durLabel • $activeTrackLabel"
                    } else {
                        "${project?.title ?: "DubMix"} • $durLabel"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium, fontSize = 11.sp),
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        containerColor = palette.bg
    ) { padding ->
        // Pinned layout: Video Player TOP + Scrollable Multi-Voice Tracks MIDDLE + 4 Buttons BOTTOM always visible!
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(palette.bg)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Pinned Dual-Layer Video Player (Main + Overlay/B-roll + pure black screen in gaps)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(186.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .testTag("video_player_box"),
                contentAlignment = Alignment.Center
            ) {
                val showMainFrame = videoClips.isEmpty() || activeMainClip != null
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = false
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (showMainFrame) 1f else 0f)
                )

                val overlayClip = activeOverlayPair?.second
                if (overlayClip != null) {
                    val alignX = ((overlayClip.positionX - 0.5f) * 2f).coerceIn(-1f, 1f)
                    val alignY = ((overlayClip.positionY - 0.5f) * 2f).coerceIn(-1f, 1f)
                    val isFullOverlay = overlayClip.scale >= 0.96f
                    Box(
                        modifier = Modifier
                            .then(
                                if (isFullOverlay) {
                                    Modifier.fillMaxSize()
                                } else {
                                    Modifier
                                        .align(BiasAlignment(alignX, alignY))
                                        .fillMaxWidth(overlayClip.scale.coerceIn(0.25f, 1.0f))
                                        .fillMaxHeight(overlayClip.scale.coerceIn(0.25f, 1.0f))
                                        .padding(6.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                }
                            )
                            .graphicsLayer { alpha = overlayClip.opacity.coerceIn(0.1f, 1.0f) }
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = overlayPlayer
                                    useController = false
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // Top-left status badge + live mini-waveform during recording
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val badgeColor = when (studioState) {
                        StudioState.RECORDING -> palette.accentRed
                        StudioState.PREVIEW -> palette.accentBlue
                        StudioState.COUNTDOWN -> Color(0xFFFF9500)
                        StudioState.ENDED -> Color(0xFF5856D6)
                        else -> Color.Black.copy(alpha = 0.72f)
                    }
                    Row(
                        modifier = Modifier
                            .background(badgeColor, RoundedCornerShape(16.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(
                                    if (studioState == StudioState.IDLE) palette.accentGreen else Color.White,
                                    CircleShape
                                )
                        )
                        val posText = VideoMediaUtils.formatTime(playbackPos)
                        val durText = VideoMediaUtils.formatTime(videoDuration)
                        Text(
                            text = when (studioState) {
                                StudioState.RECORDING -> "REC • $posText / $durText"
                                StudioState.PREVIEW -> "PREVIEW • $posText / $durText"
                                StudioState.COUNTDOWN -> "GET READY • $countdown"
                                StudioState.PAUSED -> "PAUSED • $posText"
                                StudioState.ENDED -> "ENDED • $durText"
                                StudioState.IDLE -> "IDLE • $posText"
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        )
                    }

                    if (studioState == StudioState.RECORDING) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, palette.accentRed.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .width(142.dp)
                                .height(32.dp)
                        ) {
                            WaveformBarsCanvas(
                                peaks = liveWaveform,
                                fallbackSeed = 5,
                                barCount = 26,
                                activeColor = palette.accentRed,
                                inactiveColor = Color.White.copy(alpha = 0.35f),
                                progressFraction = 0.65f,
                                gainScale = 1f,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                // Top-right speed & pre-roll pills
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .clickable {
                                val idx = speedOptions.indexOfFirst { abs(it - speed) < 0.05f }
                                viewModel.setPlaybackSpeed(speedOptions[(idx + 1) % speedOptions.size])
                            }
                            .testTag("btn_speed_cycle")
                    ) {
                        Text(
                            text = "${speed}x",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .clickable { viewModel.togglePreRoll() }
                            .testTag("btn_preroll_toggle")
                    ) {
                        Text(
                            text = "${Strings.get("preroll", currentLang)}: ${if (usePreRoll) "ON" else "OFF"}",
                            color = if (usePreRoll) palette.accentGreen else Color(0xFF9AA3B2),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }

                if (studioState == StudioState.RECORDING || studioState == StudioState.PREVIEW) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp)
                    ) {
                        Text(
                            text = if (studioState == StudioState.RECORDING) {
                                Strings.get("dub_in_progress", currentLang)
                            } else {
                                Strings.get("preview_in_progress", currentLang)
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }

                if (studioState == StudioState.COUNTDOWN) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.72f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = countdown.toString(),
                            style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.ExtraBold, fontSize = 68.sp),
                            color = Color.White
                        )
                    }
                }
            }

            // 2. Multi-Voice Timeline & Vertically Scrollable Tracks (fills available space)
            StudioTimelineCard(
                palette = palette,
                currentLang = currentLang,
                videoDurationMs = videoDuration,
                playbackPosMs = playbackPos,
                isPlayingOrRecording = isPlayingOrRecording,
                isRecording = studioState == StudioState.RECORDING,
                isPreview = studioState == StudioState.PREVIEW,
                activeRecordingStartMs = activeRecordingStartMs,
                activeRecordingTrackId = activeRecordingTrackId,
                liveWaveform = liveWaveform,
                duckingEnabled = project?.duckingEnabled ?: true,
                isDuckingActive = isDuckingActive,
                originalVolume = project?.originalVolume ?: 0.8f,
                isOriginalMuted = project?.isOriginalMuted ?: false,
                filmstripFrames = filmstripFrames,
                originalWaveform = originalWaveform,
                voiceTracks = voiceTracks,
                activeTrackId = activeTrackId,
                segments = segments,
                selectedSegmentId = selectedSegment?.id,
                activePlayingSegmentIds = activePlayingSegmentIds,
                isLoadingMedia = isLoadingMedia,
                videoTracks = videoTracks,
                videoClips = videoClips,
                clipFilmstrips = clipFilmstrips,
                selectedVideoClipId = selectedVideoClip?.id,
                micLevel = micLevel,
                isMicMuted = isMicMuted,
                modifier = Modifier.weight(1f),
                onToggleDucking = { viewModel.updateProjectSettings(ducking = it) },
                onTogglePreview = { viewModel.togglePreviewMode() },
                onToggleOriginalMute = { viewModel.toggleOriginalMute() },
                onSeek = { targetMs ->
                    viewModel.setPlaybackPosition(targetMs, fromPlayer = false)
                },
                onSelectActiveTrack = { trackId -> viewModel.selectActiveTrack(trackId) },
                onAddVoiceTrack = { viewModel.addVoiceTrack() },
                onImportAudioClick = {
                    audioFilePickerLauncher.launch(arrayOf("audio/*"))
                },
                onAddVideoMainClick = {
                    pendingVideoAddMode = "main"
                    videoFilePickerLauncher.launch(arrayOf("video/*"))
                },
                onAddVideoOverlayClick = {
                    pendingVideoAddMode = "overlay"
                    videoFilePickerLauncher.launch(arrayOf("video/*"))
                },
                onToggleVideoTrackHidden = { vt -> viewModel.toggleVideoTrackHidden(vt) },
                onToggleVideoTrackMute = { vt -> viewModel.toggleVideoTrackMute(vt) },
                onEditVideoTrack = { vt -> editVideoTrackTarget = vt },
                onRequestDeleteVideoTrack = { vt -> pendingDeleteVideoTrack = vt },
                onSelectVideoClip = { clip -> viewModel.setSelectedVideoClip(clip) },
                onOpenVideoClipMenu = { clip ->
                    viewModel.setSelectedVideoClip(clip)
                    actionDialogVideoClip = clip
                },
                onTrimVideoClip = { clip, newStart, newEnd ->
                    viewModel.trimVideoClip(clip, newStart, newEnd)
                },
                onMoveVideoClip = { clip, newStart ->
                    viewModel.moveVideoClip(clip, newStart)
                },
                onToggleTrackMute = { track -> viewModel.toggleTrackMute(track) },
                onToggleTrackDuck = { track -> viewModel.toggleTrackDuckOnSpeech(track) },
                onUpdateTrackPreset = { track, preset -> viewModel.updateTrackPreset(track, preset) },
                onUpdateTrackGain = { track, gain -> viewModel.updateTrackGain(track, gain) },
                onEditTrack = { track -> editTrackDialogTarget = track },
                onSelectSegment = { seg -> viewModel.setSelectedSegment(seg) },
                onOpenSegmentMenu = { seg ->
                    viewModel.setSelectedSegment(seg)
                    actionDialogSegment = seg
                },
                onTrimSegment = { seg, newStart, newEnd ->
                    viewModel.trimSegment(seg, newStart, newEnd)
                },
                onMoveSegment = { seg, newStart ->
                    viewModel.moveSegment(seg, newStart)
                }
            )

            // 3. Pinned Original Audio Volume & Mute Bar (moved below timeline; Rollback stays in Settings)
            OriginalVolumeStrip(
                palette = palette,
                originalVolume = project?.originalVolume ?: 0.8f,
                isOriginalMuted = project?.isOriginalMuted ?: false,
                onToggleOriginalMute = { viewModel.toggleOriginalMute() },
                onOriginalVolumeChange = { newVol ->
                    viewModel.updateProjectSettings(
                        originalVolume = newVol,
                        isOriginalMuted = newVol <= 0.005f
                    )
                }
            )

            // 4. Pinned Bottom 4 Circular Buttons
            StudioBottomBar(
                palette = palette,
                currentLang = currentLang,
                studioState = studioState,
                isMicMuted = isMicMuted,
                onRecPauseClick = {
                    if (studioState == StudioState.RECORDING) {
                        viewModel.pauseRecording()
                    } else {
                        if (videoDuration > 0L && playbackPos >= videoDuration) {
                            viewModel.setPlaybackPosition(0L, fromPlayer = false)
                            exoPlayer.seekTo(0L)
                        }
                        if (ActivityCompatCheck.hasAudioPermission(context)) {
                            viewModel.startCountdownAndRecord(usePreRoll)
                        } else {
                            pendingRecordAfterPermission = true
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                },
                onMuteMicClick = { viewModel.setMicMuted() },
                onStopClick = { viewModel.stopRecording() },
                onExportClick = { viewModel.exportProject() }
            )
        }

        // Safe Take Action Menu Dialog
        if (currentActionSegment != null) {
            SegmentActionDialog(
                segment = currentActionSegment,
                trackName = currentActionTrackName,
                isMusicTrack = currentActionTrack?.isMusicTrack() == true,
                currentLang = currentLang,
                voiceProcessingState = voiceProcessingState,
                rvcState = rvcState,
                onApplyVoiceProcessing = { cfg -> viewModel.processVoiceSegment(currentActionSegment, cfg) },
                onCancelVoiceProcessing = { viewModel.cancelVoiceProcessing() },
                onToggleSegmentAB = { useProcessed -> viewModel.toggleSegmentProcessedAB(currentActionSegment, useProcessed) },
                onResetSegmentProcessing = { viewModel.resetSegmentProcessing(currentActionSegment) },
                onAuditionSegment = {
                    viewModel.playFromSegment(currentActionSegment)
                    if (videoDuration > 0L) {
                        exoPlayer.seekTo(currentActionSegment.startTimeMs.coerceIn(0L, videoDuration))
                    }
                },
                onOpenRvc = {
                    rvcDialogSegment = currentActionSegment
                    actionDialogSegment = null
                    viewModel.refreshRvcModels()
                },
                onImportModels = launchRvcModelPicker,
                onPlayFrom = {
                    val seg = currentActionSegment
                    actionDialogSegment = null
                    viewModel.playFromSegment(seg)
                    if (videoDuration > 0L) {
                        exoPlayer.seekTo(seg.startTimeMs.coerceIn(0L, videoDuration))
                    }
                },
                onRerecord = {
                    val seg = currentActionSegment
                    actionDialogSegment = null
                    if (ActivityCompatCheck.hasAudioPermission(context)) {
                        viewModel.rerecordSegment(seg)
                    } else {
                        pendingRecordAfterPermission = true
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onTrim = {
                    trimDialogSegment = currentActionSegment
                    actionDialogSegment = null
                },
                onToggleMute = { viewModel.toggleSegmentMute(currentActionSegment) },
                onGainChange = { newGain -> viewModel.updateSegmentGain(currentActionSegment, newGain) },
                onFadeChange = { fadeIn, fadeOut -> viewModel.updateSegmentFades(currentActionSegment, fadeIn, fadeOut) },
                onRequestDelete = {
                    pendingDeleteSegment = currentActionSegment
                    actionDialogSegment = null
                },
                onDismiss = { actionDialogSegment = null }
            )
        }

        // Offline RVC v2 Voice Conversion Dialog
        val currentRvcSeg = rvcDialogSegment?.let { target ->
            segments.firstOrNull { it.id == target.id } ?: target
        }
        if (currentRvcSeg != null) {
            val rvcTrackName = voiceTracks.firstOrNull { it.id == currentRvcSeg.trackId }?.name
                ?: Strings.get("voice_default_prefix", currentLang)
            RvcVoiceConversionDialog(
                segment = currentRvcSeg,
                trackName = rvcTrackName,
                currentLang = currentLang,
                rvcState = rvcState,
                onRefreshModels = { viewModel.refreshRvcModels() },
                onImportModelClick = launchRvcModelPicker,
                onDeleteVoiceModel = { model -> viewModel.deleteRvcVoiceModel(model) },
                onConvert = { voiceModel, pitchShift, chunkSec, matchLoudness, preferNnapi ->
                    viewModel.convertSegmentVoiceRvc(
                        segment = currentRvcSeg,
                        voiceModel = voiceModel,
                        pitchShiftSemitones = pitchShift,
                        chunkDurationSec = chunkSec,
                        matchLoudness = matchLoudness,
                        preferNnapi = preferNnapi
                    )
                },
                onCancelConversion = { viewModel.cancelRvcConversion() },
                onToggleAB = { useProcessed ->
                    viewModel.toggleSegmentProcessedAB(currentRvcSeg, useProcessed)
                },
                onAudition = {
                    viewModel.playFromSegment(currentRvcSeg)
                    if (videoDuration > 0L) {
                        exoPlayer.seekTo(currentRvcSeg.startTimeMs.coerceIn(0L, videoDuration))
                    }
                },
                onDismiss = { rvcDialogSegment = null }
            )
        }

        // Non-destructive Trim Dialog
        if (trimDialogSegment != null) {
            val segToTrim = trimDialogSegment!!
            TrimSegmentDialog(
                segment = segToTrim,
                currentLang = currentLang,
                onConfirmTrim = { newStart, newEnd ->
                    viewModel.trimSegment(segToTrim, newStart, newEnd)
                    trimDialogSegment = null
                },
                onDismiss = { trimDialogSegment = null }
            )
        }

        // Explicit Segment Delete Confirmation
        if (pendingDeleteSegment != null) {
            val segToDelete = pendingDeleteSegment!!
            AlertDialog(
                onDismissRequest = { pendingDeleteSegment = null },
                title = { Text(Strings.get("delete_confirm_title", currentLang)) },
                text = { Text(Strings.get("delete_confirm_body", currentLang)) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteSegment(segToDelete.id)
                            pendingDeleteSegment = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed, contentColor = Color.White),
                        modifier = Modifier.testTag("confirm_delete_segment")
                    ) {
                        Text(Strings.get("delete", currentLang))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteSegment = null }) {
                        Text(Strings.get("cancel", currentLang))
                    }
                }
            )
        }

        // Edit Voice / Music Track Dialog (rename, preset / ducking, volume, delete)
        if (editTrackDialogTarget != null) {
            val trackToEdit = voiceTracks.firstOrNull { it.id == editTrackDialogTarget!!.id } ?: editTrackDialogTarget!!
            val canDelete = if (trackToEdit.isMusicTrack()) {
                true
            } else {
                voiceTracks.count { !it.isMusicTrack() } > 1
            }
            EditTrackDialog(
                track = trackToEdit,
                canDelete = canDelete,
                currentLang = currentLang,
                onSave = { newName, newPreset, newGain, newDuck ->
                    viewModel.updateTrack(
                        trackToEdit.copy(
                            name = newName,
                            presetType = newPreset,
                            gain = newGain.coerceIn(0f, 1.5f),
                            duckOnSpeech = newDuck
                        )
                    )
                    editTrackDialogTarget = null
                },
                onRequestDelete = {
                    pendingDeleteTrack = trackToEdit
                    editTrackDialogTarget = null
                },
                onDismiss = { editTrackDialogTarget = null }
            )
        }

        // Explicit Track Delete Confirmation
        if (pendingDeleteTrack != null) {
            val trackToDelete = pendingDeleteTrack!!
            AlertDialog(
                onDismissRequest = { pendingDeleteTrack = null },
                title = { Text(trackToDelete.name) },
                text = { Text(Strings.get("delete_track_confirm", currentLang)) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteVoiceTrack(trackToDelete)
                            pendingDeleteTrack = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed, contentColor = Color.White)
                    ) {
                        Text(Strings.get("delete", currentLang))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteTrack = null }) {
                        Text(Strings.get("cancel", currentLang))
                    }
                }
            )
        }

        if (showMixerDialog && project != null) {
            MixerSettingsDialog(
                project = project!!,
                currentLang = currentLang,
                onLanguageChange = { newLang -> viewModel.setLanguage(newLang) },
                onCheckUpdates = {
                    showMixerDialog = false
                    showUpdatesDialog = true
                    viewModel.checkGitHubUpdates(silent = false)
                },
                onDismiss = { showMixerDialog = false },
                onSave = { offset, rollback, ducking, volume ->
                    viewModel.updateProjectSettings(
                        offsetMs = offset,
                        rollback = rollback,
                        ducking = ducking,
                        originalVolume = volume,
                        isOriginalMuted = volume <= 0.005f
                    )
                }
            )
        }

        if (showUpdatesDialog) {
            UpdateStatusDialog(
                updateState = updateState,
                packStatus = subtitleState.packStatus,
                palette = palette,
                currentLang = currentLang,
                onCheckNow = { viewModel.checkGitHubUpdates(silent = false) },
                onDismiss = { showUpdatesDialog = false }
            )
        }

        if (actionDialogVideoClip != null) {
            val liveClip = videoClips.firstOrNull { it.id == actionDialogVideoClip!!.id } ?: actionDialogVideoClip!!
            val vt = videoTracks.firstOrNull { it.id == liveClip.trackId }
            VideoClipActionDialog(
                clip = liveClip,
                trackName = vt?.name ?: Strings.get("main_video_default", currentLang),
                isMainTrack = vt?.isMain == true,
                playheadMs = playbackPos,
                currentLang = currentLang,
                onSplit = {
                    viewModel.splitVideoClipAtPlayhead(liveClip, playbackPos)
                    actionDialogVideoClip = null
                },
                onToggleMute = { viewModel.toggleVideoClipMute(liveClip) },
                onUpdateProps = { vol, op, sc, px, py ->
                    viewModel.updateVideoClipProps(liveClip, vol, op, sc, px, py)
                },
                onRequestDelete = {
                    pendingDeleteVideoClip = liveClip
                    actionDialogVideoClip = null
                },
                onDismiss = { actionDialogVideoClip = null }
            )
        }

        if (pendingDeleteVideoClip != null) {
            val clipToDelete = pendingDeleteVideoClip!!
            AlertDialog(
                onDismissRequest = { pendingDeleteVideoClip = null },
                title = { Text(Strings.get("delete_video_clip", currentLang)) },
                text = { Text(Strings.get("delete_video_clip_confirm", currentLang)) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteVideoClip(clipToDelete.id)
                            pendingDeleteVideoClip = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed, contentColor = Color.White)
                    ) {
                        Text(Strings.get("delete", currentLang))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteVideoClip = null }) {
                        Text(Strings.get("cancel", currentLang))
                    }
                }
            )
        }

        if (editVideoTrackTarget != null) {
            val liveVt = videoTracks.firstOrNull { it.id == editVideoTrackTarget!!.id } ?: editVideoTrackTarget!!
            EditVideoTrackDialog(
                track = liveVt,
                currentLang = currentLang,
                onSave = { newName ->
                    viewModel.renameVideoTrack(liveVt, newName)
                    editVideoTrackTarget = null
                },
                onRequestDelete = {
                    pendingDeleteVideoTrack = liveVt
                    editVideoTrackTarget = null
                },
                onDismiss = { editVideoTrackTarget = null }
            )
        }

        if (pendingDeleteVideoTrack != null) {
            val vtToDelete = pendingDeleteVideoTrack!!
            AlertDialog(
                onDismissRequest = { pendingDeleteVideoTrack = null },
                title = { Text(vtToDelete.name) },
                text = { Text(Strings.get("delete_video_track_confirm", currentLang)) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteVideoTrack(vtToDelete)
                            pendingDeleteVideoTrack = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentRed, contentColor = Color.White)
                    ) {
                        Text(Strings.get("delete", currentLang))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteVideoTrack = null }) {
                        Text(Strings.get("cancel", currentLang))
                    }
                }
            )
        }

        if (showSubtitlesDialog) {
            SubtitlesDialog(
                state = subtitleState,
                voiceTracks = voiceTracks,
                legacyPackBytes = legacySubPackBytes,
                palette = palette,
                currentLang = currentLang,
                onSelectSourceTrack = { viewModel.selectSubtitleSourceTrack(it) },
                onSelectSourceLang = { viewModel.selectSubtitleSourceLang(it) },
                onDownloadPack = { kind -> viewModel.downloadSubtitlePack(kind) },
                onDeletePack = { kind -> viewModel.deleteSubtitlePack(kind) },
                onDeleteLegacyPack = { viewModel.deleteLegacySubtitlePack() },
                onRecognize = { viewModel.runSubtitleStt() },
                onTranslate = { viewModel.runSubtitleTranslate() },
                onRunBoth = { viewModel.runSubtitleBothSteps() },
                onCancel = { viewModel.cancelSubtitleOperation() },
                onUpdateSourceText = { cueId, newText -> viewModel.updateSubtitleSourceText(cueId, newText) },
                onUpdateTranslation = { cueId, newText -> viewModel.updateSubtitleTranslation(cueId, newText) },
                onJumpToCue = { cue ->
                    val target = if (videoDuration > 0L) cue.startMs.coerceIn(0L, videoDuration) else cue.startMs.coerceAtLeast(0L)
                    viewModel.setPlaybackPosition(target, fromPlayer = false)
                    exoPlayer.seekTo(target)
                    showSubtitlesDialog = false
                },
                onDeleteCue = { cueId -> viewModel.deleteSubtitleCue(cueId) },
                onAddManualCue = { viewModel.addManualSubtitleCue(playbackPos) },
                onImportSrt = {
                    try {
                        srtFilePickerLauncher.launch(arrayOf("*/*"))
                    } catch (_: Exception) {
                    }
                },
                onExportSrt = { mode -> viewModel.exportSubtitlesSrt(mode) },
                onDismiss = { showSubtitlesDialog = false }
            )
        }

        if (exportStatus != null) {
            ExportDialog(
                status = exportStatus!!,
                currentLang = currentLang,
                onDismiss = { viewModel.clearExportStatus() }
            )
        }
    }
}
