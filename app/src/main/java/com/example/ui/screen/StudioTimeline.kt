package com.example.ui.screen

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audio.VideoMediaUtils
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity
import com.example.ui.util.AppIcons
import com.example.ui.util.Strings
import com.example.viewmodel.DubViewModel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class StudioPalette(
    val bg: Color,
    val panel: Color,
    val trackBg: Color,
    val trackSlot: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accentRed: Color,
    val accentRedGlow: Color,
    val accentBlue: Color,
    val accentCyan: Color,
    val accentGreen: Color
)

fun studioPalette(isDark: Boolean): StudioPalette {
    return if (isDark) {
        StudioPalette(
            bg = Color(0xFF0C0F14),
            panel = Color(0xFF141821),
            trackBg = Color(0xFF1A1F2B),
            trackSlot = Color(0xFF212735),
            border = Color(0xFF2A3242),
            textPrimary = Color.White,
            textSecondary = Color(0xFF9AA3B2),
            accentRed = Color(0xFFFF3B30),
            accentRedGlow = Color(0x55FF3B30),
            accentBlue = Color(0xFF2F7CF6),
            accentCyan = Color(0xFF47B3FF),
            accentGreen = Color(0xFF34C759)
        )
    } else {
        StudioPalette(
            bg = Color(0xFFF2F4F8),
            panel = Color.White,
            trackBg = Color(0xFFEEF2F7),
            trackSlot = Color(0xFFE2E7F0),
            border = Color(0xFFD0D7E3),
            textPrimary = Color(0xFF12161F),
            textSecondary = Color(0xFF5D6676),
            accentRed = Color(0xFFE53935),
            accentRedGlow = Color(0x44E53935),
            accentBlue = Color(0xFF2563EB),
            accentCyan = Color(0xFF0284C7),
            accentGreen = Color(0xFF16A34A)
        )
    }
}

fun parseTrackColor(hex: String, fallback: Color = Color(0xFFFF3B30)): Color {
    return try {
        Color(android.graphics.Color.parseColor(hex))
    } catch (_: Exception) {
        fallback
    }
}

private data class ActiveTrimTooltip(
    val segmentId: Long,
    val trackId: Long,
    val anchorMs: Long,
    val label: String
)

private fun formatTimePrecise(ms: Long, showTenths: Boolean): String {
    val safeMs = max(0L, ms)
    val totalSec = safeMs / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (showTenths) {
        val tenths = (safeMs % 1000L) / 100L
        String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

private fun formatSignedDelta(deltaMs: Long): String {
    val sec = deltaMs / 1000f
    return if (deltaMs >= 0L) {
        String.format(Locale.US, "+%.1fс", sec)
    } else {
        String.format(Locale.US, "−%.1fс", abs(sec))
    }
}

@Composable
fun StudioTimelineCard(
    palette: StudioPalette,
    currentLang: String,
    videoDurationMs: Long,
    playbackPosMs: Long,
    isPlayingOrRecording: Boolean,
    isRecording: Boolean,
    isPreview: Boolean,
    activeRecordingStartMs: Long?,
    activeRecordingTrackId: Long?,
    liveWaveform: List<Float>,
    duckingEnabled: Boolean,
    isDuckingActive: Boolean,
    originalVolume: Float,
    isOriginalMuted: Boolean,
    filmstripFrames: List<Bitmap>,
    originalWaveform: List<Float>,
    voiceTracks: List<VoiceTrackEntity>,
    activeTrackId: Long?,
    segments: List<DubSegmentEntity>,
    selectedSegmentId: Long?,
    activePlayingSegmentIds: Set<Long>,
    isLoadingMedia: Boolean,
    videoTracks: List<VideoTrackEntity> = emptyList(),
    videoClips: List<VideoClipEntity> = emptyList(),
    clipFilmstrips: Map<Long, List<Bitmap>> = emptyMap(),
    selectedVideoClipId: Long? = null,
    micLevel: Float = 0f,
    isMicMuted: Boolean = false,
    modifier: Modifier = Modifier,
    onToggleDucking: (Boolean) -> Unit,
    onTogglePreview: () -> Unit,
    onToggleOriginalMute: () -> Unit,
    onSeek: (Long) -> Unit,
    onSelectActiveTrack: (Long) -> Unit,
    onAddVoiceTrack: () -> Unit,
    onImportAudioClick: () -> Unit,
    onAddVideoMainClick: () -> Unit = {},
    onAddVideoOverlayClick: () -> Unit = {},
    onToggleVideoTrackHidden: (VideoTrackEntity) -> Unit = {},
    onToggleVideoTrackMute: (VideoTrackEntity) -> Unit = {},
    onEditVideoTrack: (VideoTrackEntity) -> Unit = {},
    onRequestDeleteVideoTrack: (VideoTrackEntity) -> Unit = {},
    onSelectVideoClip: (VideoClipEntity?) -> Unit = {},
    onOpenVideoClipMenu: (VideoClipEntity) -> Unit = {},
    onTrimVideoClip: (VideoClipEntity, Long, Long) -> Unit = { _, _, _ -> },
    onMoveVideoClip: (VideoClipEntity, Long) -> Unit = { _, _ -> },
    onToggleTrackMute: (VoiceTrackEntity) -> Unit,
    onToggleTrackDuck: (VoiceTrackEntity) -> Unit,
    onUpdateTrackPreset: (VoiceTrackEntity, String) -> Unit,
    onUpdateTrackGain: (VoiceTrackEntity, Float) -> Unit,
    onEditTrack: (VoiceTrackEntity) -> Unit,
    onSelectSegment: (DubSegmentEntity?) -> Unit,
    onOpenSegmentMenu: (DubSegmentEntity) -> Unit,
    onTrimSegment: (DubSegmentEntity, Long, Long) -> Unit,
    onMoveSegment: (DubSegmentEntity, Long) -> Unit
) {
    val safeVideoDuration = videoDurationMs.coerceAtLeast(1000L)
    val tailMs = 5000L
    val totalTimelineMs = safeVideoDuration + tailMs
    val totalSec = totalTimelineMs / 1000f

    var zoomLevel by rememberSaveable { mutableFloatStateOf(1.0f) }
    val clampedZoom = zoomLevel.coerceIn(1.0f, 10.0f)

    val hScrollState = rememberScrollState()
    val vScrollState = rememberScrollState()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val leftColumnWidth = 114.dp
    val trackRowHeight = 60.dp

    // Floating trim tooltip while dragging a Vegas/CapCut handle
    var activeTooltip by remember { mutableStateOf<ActiveTrimTooltip?>(null) }

    // Remember playhead viewport anchor before zoom changes so user never loses playback spot
    var prevZoom by remember { mutableFloatStateOf(1.0f) }
    var lastViewportWidthPx by remember { mutableFloatStateOf(240f) }

    val selectedSegment = remember(selectedSegmentId, segments) {
        segments.firstOrNull { it.id == selectedSegmentId }
    }
    val selectedVideoClip = remember(selectedVideoClipId, videoClips) {
        videoClips.firstOrNull { it.id == selectedVideoClipId }
    }
    // Display overlay tracks above the main video track (visual layer stack order!)
    val orderedVideoTracks = remember(videoTracks) {
        val overlays = videoTracks.filter { !it.isMain }.sortedByDescending { it.sortOrder }
        val mains = videoTracks.filter { it.isMain }
        overlays + mains
    }
    val mainVideoTrack = remember(videoTracks) {
        videoTracks.firstOrNull { it.isMain }
    }
    val mainVideoClips = remember(videoClips, mainVideoTrack) {
        if (mainVideoTrack == null) emptyList()
        else videoClips.filter { it.trackId == mainVideoTrack.id }.sortedBy { it.startMs }
    }
    var addTrackMenuExpanded by remember { mutableStateOf(false) }

    val currentEffectiveOriginalVol = when {
        isOriginalMuted -> 0f
        duckingEnabled && isDuckingActive -> originalVolume * 0.30f
        else -> originalVolume
    }

    val statusText = when {
        isOriginalMuted -> Strings.get("off", currentLang) + " · Mute"
        duckingEnabled && isDuckingActive -> "${Strings.get("duck_short", currentLang)} · ${(currentEffectiveOriginalVol * 100).roundToInt()}%"
        else -> "${Strings.get("on", currentLang)} · ${(originalVolume * 100).roundToInt()}%"
    }

    fun applyZoom(newZoomRaw: Float) {
        val target = newZoomRaw.coerceIn(1.0f, 10.0f)
        if (abs(target - zoomLevel) > 0.005f) {
            zoomLevel = target
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = palette.panel,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, palette.border.copy(alpha = 0.65f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // Unified top bar: Play/Pause icon + enlarged Zoom controls + Ducking switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = onTogglePreview,
                        color = if (isPreview) palette.accentRed else palette.accentBlue,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .width(42.dp)
                            .height(34.dp)
                            .testTag("btn_preview_mode")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPreview) AppIcons.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPreview) Strings.get("btn_pause", currentLang) else Strings.get("preview", currentLang),
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Enlarged Zoom controls (− | 1.0x | +) placed right beside Play/Pause
                    Surface(
                        color = palette.trackSlot,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, palette.border.copy(alpha = 0.8f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.height(34.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clickable(enabled = clampedZoom > 1.01f) {
                                        applyZoom(clampedZoom / 1.35f)
                                    }
                                    .testTag("btn_zoom_out"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.ZoomOut,
                                    contentDescription = "Zoom out",
                                    tint = if (clampedZoom > 1.01f) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = String.format(Locale.US, "%.1fx", clampedZoom),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                ),
                                color = if (clampedZoom > 1.05f) palette.accentCyan else palette.textSecondary,
                                modifier = Modifier
                                    .clickable { applyZoom(1.0f) }
                                    .padding(horizontal = 5.dp)
                                    .testTag("btn_zoom_reset")
                            )
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clickable(enabled = clampedZoom < 9.99f) {
                                        applyZoom(clampedZoom * 1.35f)
                                    }
                                    .testTag("btn_zoom_in"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.ZoomIn,
                                    contentDescription = "Zoom in",
                                    tint = if (clampedZoom < 9.99f) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = Strings.get("ducking", currentLang),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Switch(
                        checked = duckingEnabled,
                        onCheckedChange = onToggleDucking,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = palette.accentRed,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = palette.border
                        ),
                        modifier = Modifier.testTag("track_original_switch")
                    )
                }
            }

            // Selected segment or video clip quick menu bar
            if (selectedVideoClip != null && activeTooltip == null) {
                val vtName = videoTracks.firstOrNull { it.id == selectedVideoClip.trackId }?.name ?: ""
                val selDurSec = selectedVideoClip.visibleDurationMs() / 1000f
                Surface(
                    color = palette.trackSlot,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color(0xFFFFD60A).copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "🎬 $vtName • ${formatTimePrecise(selectedVideoClip.startMs, true)}–${formatTimePrecise(selectedVideoClip.endMs(), true)} (${String.format(Locale.US, "%.1fs", selDurSec)})",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { onOpenVideoClipMenu(selectedVideoClip) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(24.dp)
                                .testTag("btn_selected_video_menu")
                        ) {
                            Icon(AppIcons.MoreHoriz, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(Strings.get("actions_short", currentLang), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else if (selectedSegment != null && activeTooltip == null) {
                val trackName = voiceTracks.firstOrNull { it.id == selectedSegment.trackId }?.name ?: ""
                val selDurSec = max(0.1f, (selectedSegment.endTimeMs - selectedSegment.startTimeMs) / 1000f)
                Surface(
                    color = palette.trackSlot,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color(0xFFFFD60A).copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "$trackName • ${formatTimePrecise(selectedSegment.startTimeMs, true)}–${formatTimePrecise(selectedSegment.endTimeMs, true)} (${String.format(Locale.US, "%.1fs", selDurSec)})",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { onOpenSegmentMenu(selectedSegment) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(24.dp)
                                .testTag("btn_selected_segment_menu")
                        ) {
                            Icon(AppIcons.MoreHoriz, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(Strings.get("actions_short", currentLang), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else if (activeTooltip != null) {
                // Live prominent trim tooltip above timeline while dragging a handle
                Surface(
                    color = Color(0xFFFFD60A),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = activeTooltip!!.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.sp
                            ),
                            color = Color(0xFF111318)
                        )
                    }
                }
            }

            // Synchronized multi-track block measured with BoxWithConstraints so 1.0x fits entire clip!
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.trackBg)
                    .border(1.dp, palette.border.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    // Multi-touch Pinch-to-Zoom (does not block 1-finger scroll/tap/trim drag!)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    val zoomChange = event.calculateZoom()
                                    if (abs(zoomChange - 1f) > 0.01f) {
                                        applyZoom(zoomLevel * zoomChange)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
            ) {
                val trackViewportWidthDp = (maxWidth - leftColumnWidth).coerceAtLeast(180.dp)
                val trackViewportWidthPx = with(density) { trackViewportWidthDp.toPx() }.coerceAtLeast(1f)
                lastViewportWidthPx = trackViewportWidthPx

                // 1.0x fits the ENTIRE video+tail cleanly inside viewport; 10.0x zooms 10× closer!
                val baseDpPerSec = (trackViewportWidthDp.value / max(1f, totalSec)).coerceAtLeast(1f)
                val dpPerSecond = baseDpPerSec * clampedZoom
                val timelineWidthDp: Dp = (trackViewportWidthDp.value * clampedZoom).coerceIn(trackViewportWidthDp.value, 18000f).dp
                val timelineWidthPx = with(density) { timelineWidthDp.toPx() }.coerceAtLeast(1f)

                val videoEndFraction = (safeVideoDuration.toFloat() / totalTimelineMs.toFloat()).coerceIn(0f, 1f)
                val videoWidthDp: Dp = timelineWidthDp * videoEndFraction
                val playheadFraction = (playbackPosMs.toFloat() / totalTimelineMs.toFloat()).coerceIn(0f, 1f)
                val playheadX = timelineWidthDp * playheadFraction

                // Anchor zoom strictly to the current PLAYHEAD position so user never loses spot!
                LaunchedEffect(clampedZoom, timelineWidthPx) {
                    if (abs(clampedZoom - prevZoom) > 0.005f) {
                        val playheadPx = playheadFraction * timelineWidthPx
                        val target = (playheadPx - trackViewportWidthPx * 0.5f)
                            .toInt()
                            .coerceIn(0, hScrollState.maxValue)
                        hScrollState.scrollTo(target)
                        prevZoom = clampedZoom
                    }
                }

                // Keep playhead in view during active playback/recording
                LaunchedEffect(playbackPosMs, isPlayingOrRecording) {
                    if (isPlayingOrRecording) {
                        val playheadPx = playheadFraction * timelineWidthPx
                        val target = (playheadPx - trackViewportWidthPx * 0.45f)
                            .toInt()
                            .coerceIn(0, hScrollState.maxValue)
                        hScrollState.scrollTo(target)
                    }
                }

                // Adaptive ruler ticks: seconds & tenths of a second at high zoom!
                val rulerStepSec: Float = remember(dpPerSecond) {
                    when {
                        dpPerSecond >= 160f -> 0.5f
                        dpPerSecond >= 75f -> 1f
                        dpPerSecond >= 36f -> 2f
                        dpPerSecond >= 15f -> 5f
                        dpPerSecond >= 7f -> 10f
                        dpPerSecond >= 3f -> 30f
                        else -> 60f
                    }
                }
                val minorSubdivisions: Int = remember(rulerStepSec, dpPerSecond) {
                    when {
                        rulerStepSec <= 0.5f -> 5 // 0.1s ticks!
                        rulerStepSec <= 1f && dpPerSecond >= 100f -> 10 // 0.1s ticks!
                        rulerStepSec <= 2f -> 4 // 0.5s ticks
                        else -> 5
                    }
                }
                val showTenthsOnRuler = rulerStepSec < 1f

                // Compute snap interval (ms) & snap tolerance (~10.dp at current zoom!)
                val snapToleranceMs = remember(dpPerSecond) {
                    ((10f / dpPerSecond) * 1000f).toLong().coerceIn(50L, 600L)
                }
                val snapGridStepMs = remember(dpPerSecond) {
                    when {
                        dpPerSecond >= 120f -> 100L // 0.1s grid snap
                        dpPerSecond >= 50f -> 250L
                        dpPerSecond >= 20f -> 500L
                        else -> 1000L
                    }
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    // PINNED TOP ROW: Time header + Adaptive Ruler + Filmstrip
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .width(leftColumnWidth)
                                .background(palette.panel.copy(alpha = 0.96f))
                                .border(width = 0.5.dp, color = palette.border)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = formatTimePrecise(playbackPosMs, showTenthsOnRuler),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp
                                    ),
                                    color = palette.accentRed
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = VideoMediaUtils.formatTime(safeVideoDuration),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = palette.textSecondary
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(hScrollState)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(timelineWidthDp)
                                    .pointerInput(totalTimelineMs, timelineWidthPx) {
                                        detectTapGestures { offset ->
                                            val frac = (offset.x / timelineWidthPx).coerceIn(0f, 1f)
                                            onSeek((frac * totalTimelineMs).toLong())
                                        }
                                    }
                            ) {
                                Column(modifier = Modifier.width(timelineWidthDp)) {
                                    // Adaptive Ruler with drag-to-seek
                                    Box(
                                        modifier = Modifier
                                            .width(timelineWidthDp)
                                            .height(24.dp)
                                            .background(palette.panel.copy(alpha = 0.7f))
                                            .pointerInput(totalTimelineMs, timelineWidthPx) {
                                                detectHorizontalDragGestures { change, _ ->
                                                    change.consume()
                                                    val frac = (change.position.x / timelineWidthPx).coerceIn(0f, 1f)
                                                    onSeek((frac * totalTimelineMs).toLong())
                                                }
                                            }
                                    ) {
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            val pxPerS = size.width / totalSec
                                            val endX = size.width * videoEndFraction
                                            drawRect(
                                                color = palette.accentRed.copy(alpha = 0.08f),
                                                topLeft = Offset(endX, 0f),
                                                size = Size(size.width - endX, size.height)
                                            )
                                            val minorStep = rulerStepSec / minorSubdivisions
                                            val totalSteps = (totalSec / minorStep).toInt()
                                            for (i in 0..totalSteps) {
                                                val t = i * minorStep
                                                val x = t * pxPerS
                                                val isMajor = i % minorSubdivisions == 0
                                                drawLine(
                                                    color = if (isMajor) palette.textSecondary.copy(alpha = 0.8f) else palette.textSecondary.copy(alpha = 0.3f),
                                                    start = Offset(x, if (isMajor) size.height * 0.4f else size.height * 0.7f),
                                                    end = Offset(x, size.height),
                                                    strokeWidth = if (isMajor) 2f else 1f
                                                )
                                            }
                                        }
                                        val majorCount = (safeVideoDuration / 1000f / rulerStepSec).toInt()
                                        val maxLabels = 40
                                        val labelSkip = max(1, majorCount / maxLabels)
                                        for (idx in 0..majorCount step labelSkip) {
                                            val tSec = idx * rulerStepSec
                                            val xDp = (tSec * dpPerSecond).dp
                                            Text(
                                                text = formatTimePrecise((tSec * 1000f).toLong(), showTenthsOnRuler),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
                                                color = palette.textSecondary,
                                                modifier = Modifier.offset(x = xDp + 2.dp, y = 2.dp)
                                            )
                                        }
                                    }

                                    // Real Video Filmstrip
                                    Box(
                                        modifier = Modifier
                                            .width(timelineWidthDp)
                                            .height(38.dp)
                                            .background(Color.Black.copy(alpha = 0.4f))
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .width(videoWidthDp)
                                                .fillMaxHeight()
                                                .padding(vertical = 2.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                        ) {
                                            if (filmstripFrames.isNotEmpty()) {
                                                val frameW = videoWidthDp / filmstripFrames.size
                                                filmstripFrames.forEach { bmp ->
                                                    Image(
                                                        bitmap = bmp.asImageBitmap(),
                                                        contentDescription = null,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier
                                                            .width(frameW)
                                                            .fillMaxHeight()
                                                    )
                                                }
                                            } else {
                                                val slots = max(6, (videoWidthDp / 48.dp).toInt())
                                                val slotW = videoWidthDp / slots
                                                for (i in 0 until slots) {
                                                    Box(
                                                        modifier = Modifier
                                                            .width(slotW)
                                                            .fillMaxHeight()
                                                            .padding(end = 1.dp)
                                                            .background(if (i % 2 == 0) palette.trackSlot else palette.trackBg)
                                                    )
                                                }
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .offset(x = videoWidthDp)
                                                .width(timelineWidthDp - videoWidthDp)
                                                .fillMaxHeight()
                                                .background(palette.accentRed.copy(alpha = 0.08f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "+5s",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                color = palette.accentRed.copy(alpha = 0.7f)
                                            )
                                        }
                                        if (isLoadingMedia && filmstripFrames.isEmpty()) {
                                            LinearProgressIndicator(
                                                modifier = Modifier
                                                    .width(videoWidthDp)
                                                    .height(2.dp)
                                                    .align(Alignment.BottomStart),
                                                color = palette.accentCyan
                                            )
                                        }
                                    }
                                }

                                PlayheadOverlayCanvas(
                                    palette = palette,
                                    videoEndFraction = videoEndFraction,
                                    playheadFraction = playheadFraction,
                                    startY = 16f,
                                    modifier = Modifier.matchParentSize()
                                )

                                Surface(
                                    color = palette.accentRed,
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.offset(
                                        x = (playheadX - 22.dp).coerceIn(0.dp, (timelineWidthDp - 48.dp).coerceAtLeast(0.dp)),
                                        y = 1.dp
                                    )
                                ) {
                                    Text(
                                        text = formatTimePrecise(playbackPosMs, showTenthsOnRuler),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 9.sp
                                        ),
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = palette.border)

                    // VERTICALLY SCROLLABLE TRACKS LIST
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(vScrollState)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            // FIXED LEFT COLUMN
                            Column(
                                modifier = Modifier
                                    .width(leftColumnWidth)
                                    .background(palette.panel.copy(alpha = 0.96f))
                                    .border(width = 0.5.dp, color = palette.border)
                            ) {
                                // Video Track Headers (overlays above main video track)
                                orderedVideoTracks.forEach { vTrack ->
                                    val accent = if (vTrack.isMain) palette.accentBlue else Color(0xFFFF9500)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .background(
                                                if (vTrack.isHidden) palette.trackSlot.copy(alpha = 0.45f)
                                                else accent.copy(alpha = 0.10f)
                                            )
                                            .testTag("video_track_header_${vTrack.id}")
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.CenterStart)
                                                .width(3.dp)
                                                .fillMaxHeight()
                                                .background(if (vTrack.isHidden) palette.border else accent)
                                        )
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(start = 6.dp, end = 2.dp, top = 3.dp, bottom = 2.dp),
                                            verticalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { onEditVideoTrack(vTrack) },
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Icon(
                                                    imageVector = AppIcons.Videocam,
                                                    contentDescription = null,
                                                    tint = if (vTrack.isHidden) palette.textSecondary else accent,
                                                    modifier = Modifier.size(11.dp)
                                                )
                                                Text(
                                                    text = vTrack.name,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 10.sp
                                                    ),
                                                    color = if (vTrack.isHidden) palette.textSecondary else palette.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .clickable { onToggleVideoTrackHidden(vTrack) }
                                                        .testTag("btn_vtrack_eye_${vTrack.id}"),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = if (vTrack.isHidden) AppIcons.VisibilityOff else AppIcons.Visibility,
                                                        contentDescription = "Toggle visibility",
                                                        tint = if (vTrack.isHidden) palette.accentRed else accent,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .clickable { onToggleVideoTrackMute(vTrack) }
                                                        .testTag("btn_vtrack_mute_${vTrack.id}"),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = if (vTrack.isMuted) AppIcons.VolumeOff else AppIcons.VolumeUp,
                                                        contentDescription = "Mute video track",
                                                        tint = if (vTrack.isMuted) palette.accentRed else palette.textSecondary,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                }
                                                Spacer(modifier = Modifier.weight(1f))
                                                if (!vTrack.isMain) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(22.dp)
                                                            .clip(CircleShape)
                                                            .clickable { onRequestDeleteVideoTrack(vTrack) }
                                                            .testTag("btn_vtrack_delete_${vTrack.id}"),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Delete,
                                                            contentDescription = "Delete video track",
                                                            tint = palette.accentRed.copy(alpha = 0.8f),
                                                            modifier = Modifier.size(13.dp)
                                                        )
                                                    }
                                                } else if (vTrack.isHidden) {
                                                    Text(
                                                        text = Strings.get("video_track_hidden", currentLang),
                                                        fontSize = 8.sp,
                                                        color = palette.textSecondary
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    HorizontalDivider(color = palette.border.copy(alpha = 0.55f))
                                }

                                // Original Audio Header
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .clickable { onToggleOriginalMute() }
                                        .padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = Strings.get("original_short", currentLang),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 11.sp
                                            ),
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (isOriginalMuted) "Mute" else "${(originalVolume * 100).roundToInt()}%",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = if (isOriginalMuted) palette.accentRed else palette.accentCyan
                                        )
                                    }
                                    Icon(
                                        imageVector = if (isOriginalMuted) AppIcons.VolumeOff else AppIcons.VolumeUp,
                                        contentDescription = "Mute original",
                                        tint = if (isOriginalMuted) palette.accentRed else palette.accentCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                HorizontalDivider(color = palette.border.copy(alpha = 0.65f))

                                // Voice & Music Track Headers
                                voiceTracks.forEach { track ->
                                    val isMusic = track.isMusicTrack()
                                    val isActive = !isMusic && track.id == activeTrackId
                                    val trackColor = parseTrackColor(
                                        track.colorHex,
                                        if (isMusic) palette.accentCyan else palette.accentRed
                                    )
                                    var presetExpanded by remember(track.id) { mutableStateOf(false) }

                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(trackRowHeight)
                                            .background(
                                                when {
                                                    isActive -> trackColor.copy(alpha = 0.14f)
                                                    isMusic -> trackColor.copy(alpha = 0.08f)
                                                    else -> Color.Transparent
                                                }
                                            )
                                            .border(
                                                width = if (isActive) 1.5.dp else 0.dp,
                                                color = if (isActive) trackColor else Color.Transparent
                                            )
                                            .clickable {
                                                if (!isMusic) onSelectActiveTrack(track.id)
                                            }
                                            .testTag("voice_track_header_${track.id}")
                                    ) {
                                        if (isActive || isMusic) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.CenterStart)
                                                    .width(if (isActive) 4.dp else 3.dp)
                                                    .fillMaxHeight()
                                                    .background(trackColor)
                                            )
                                        }

                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(start = 7.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                                            verticalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clickable {
                                                            if (!isMusic) onSelectActiveTrack(track.id)
                                                            onEditTrack(track)
                                                        },
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                ) {
                                                    if (isMusic) {
                                                        Icon(
                                                            imageVector = AppIcons.MusicNote,
                                                            contentDescription = null,
                                                            tint = if (track.isMuted) palette.textSecondary else trackColor,
                                                            modifier = Modifier.size(11.dp)
                                                        )
                                                    } else {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(8.dp)
                                                                .background(
                                                                    if (track.isMuted) palette.textSecondary.copy(alpha = 0.4f) else trackColor,
                                                                    CircleShape
                                                                )
                                                        )
                                                    }
                                                    Text(
                                                        text = track.name,
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontWeight = if (isActive || isMusic) FontWeight.Bold else FontWeight.Medium,
                                                            fontSize = 10.sp
                                                        ),
                                                        color = if (track.isMuted) palette.textSecondary else palette.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    Icon(
                                                        imageVector = Icons.Default.Edit,
                                                        contentDescription = "Edit track",
                                                        tint = palette.textSecondary.copy(alpha = 0.7f),
                                                        modifier = Modifier.size(10.dp)
                                                    )
                                                }

                                                Box(
                                                    modifier = Modifier
                                                        .size(26.dp)
                                                        .clip(CircleShape)
                                                        .background(if (track.isMuted) palette.accentRed.copy(alpha = 0.2f) else Color.Transparent)
                                                        .clickable { onToggleTrackMute(track) }
                                                        .testTag("btn_track_mute_${track.id}"),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = if (track.isMuted) AppIcons.VolumeOff else AppIcons.VolumeUp,
                                                        contentDescription = "Mute track",
                                                        tint = if (track.isMuted) palette.accentRed else palette.textSecondary,
                                                        modifier = Modifier.size(15.dp)
                                                    )
                                                }
                                            }

                                            if (isMusic) {
                                                // Music track bottom row: compact duck toggle + crisp unclipped volume fader bar (0–100%)
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Surface(
                                                        color = if (track.duckOnSpeech) trackColor.copy(alpha = 0.24f) else palette.trackSlot,
                                                        shape = RoundedCornerShape(5.dp),
                                                        modifier = Modifier
                                                            .clickable { onToggleTrackDuck(track) }
                                                            .testTag("btn_music_duck_${track.id}")
                                                    ) {
                                                        Text(
                                                            text = Strings.get("duck_short_toggle", currentLang),
                                                            style = MaterialTheme.typography.labelSmall.copy(
                                                                fontSize = 7.5.sp,
                                                                fontWeight = if (track.duckOnSpeech) FontWeight.Bold else FontWeight.Normal
                                                            ),
                                                            color = if (track.duckOnSpeech) trackColor else palette.textSecondary,
                                                            maxLines = 1,
                                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                    val displayGain = if (track.isMuted) 0f else track.gain.coerceIn(0f, 1f)
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(22.dp)
                                                            .pointerInput(track.id) {
                                                                detectTapGestures { offset ->
                                                                    val frac = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                                                    onUpdateTrackGain(track, frac)
                                                                }
                                                            }
                                                            .pointerInput(track.id) {
                                                                detectHorizontalDragGestures { change, _ ->
                                                                    change.consume()
                                                                    val frac = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                                                    onUpdateTrackGain(track, frac)
                                                                }
                                                            }
                                                            .testTag("music_gain_fader_${track.id}"),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Canvas(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .height(14.dp)
                                                        ) {
                                                            val trackY = size.height / 2f
                                                            val trackH = 4.dp.toPx()
                                                            val thumbR = 5.dp.toPx()
                                                            val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
                                                            val thumbX = thumbR + usableW * displayGain
                                                            drawRoundRect(
                                                                color = palette.trackSlot,
                                                                topLeft = Offset(thumbR, trackY - trackH / 2f),
                                                                size = Size(usableW, trackH),
                                                                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
                                                            )
                                                            drawRoundRect(
                                                                color = if (track.isMuted) palette.textSecondary.copy(alpha = 0.4f) else trackColor,
                                                                topLeft = Offset(thumbR, trackY - trackH / 2f),
                                                                size = Size((thumbX - thumbR).coerceAtLeast(0f), trackH),
                                                                cornerRadius = CornerRadius(trackH / 2f, trackH / 2f)
                                                            )
                                                            drawCircle(
                                                                color = if (track.isMuted) palette.textSecondary else Color.White,
                                                                radius = thumbR,
                                                                center = Offset(thumbX, trackY)
                                                            )
                                                            drawCircle(
                                                                color = if (track.isMuted) palette.textSecondary else trackColor,
                                                                radius = thumbR - 1.5.dp.toPx(),
                                                                center = Offset(thumbX, trackY)
                                                            )
                                                        }
                                                    }
                                                }
                                            } else {
                                                Box {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Surface(
                                                            color = if (isActive) trackColor.copy(alpha = 0.2f) else palette.trackSlot,
                                                            shape = RoundedCornerShape(6.dp),
                                                            modifier = Modifier.clickable {
                                                                onSelectActiveTrack(track.id)
                                                                presetExpanded = true
                                                            }
                                                        ) {
                                                            Text(
                                                                text = presetDisplayName(track.presetType, currentLang),
                                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                                color = if (isActive) palette.textPrimary else palette.textSecondary,
                                                                maxLines = 1,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                        Text(
                                                            text = "${(track.gain * 100).roundToInt()}%",
                                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                                            color = palette.textSecondary
                                                        )
                                                    }
                                                    DropdownMenu(
                                                        expanded = presetExpanded,
                                                        onDismissRequest = { presetExpanded = false }
                                                    ) {
                                                        listOf("Normal", "Low", "High", "WalkieTalkie").forEach { p ->
                                                            DropdownMenuItem(
                                                                text = { Text(presetDisplayName(p, currentLang)) },
                                                                onClick = {
                                                                    onUpdateTrackPreset(track, p)
                                                                    presetExpanded = false
                                                                }
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    HorizontalDivider(color = palette.border.copy(alpha = 0.45f))
                                }
                            }

                            // RIGHT HORIZONTALLY SCROLLABLE LANES
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(hScrollState)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(timelineWidthDp)
                                        .pointerInput(totalTimelineMs, timelineWidthPx) {
                                            detectTapGestures { offset ->
                                                val frac = (offset.x / timelineWidthPx).coerceIn(0f, 1f)
                                                onSelectSegment(null)
                                                onSelectVideoClip(null)
                                                onSeek((frac * totalTimelineMs).toLong())
                                            }
                                        }
                                ) {
                                    // Faint adaptive vertical gridlines matching ruler ticks at medium/high zoom
                                    if (clampedZoom >= 1.5f) {
                                        Canvas(modifier = Modifier.matchParentSize()) {
                                            val pxPerS = size.width / totalSec
                                            val step = rulerStepSec
                                            var t = 0f
                                            while (t <= totalSec) {
                                                val x = t * pxPerS
                                                drawLine(
                                                    color = palette.border.copy(alpha = 0.25f),
                                                    start = Offset(x, 0f),
                                                    end = Offset(x, size.height),
                                                    strokeWidth = 1f
                                                )
                                                t += step
                                            }
                                        }
                                    }

                                    Column(modifier = Modifier.width(timelineWidthDp)) {
                                        // Video Track Lanes (non-destructive filmstrip clips with Vegas-style trim handles & snapping!)
                                        orderedVideoTracks.forEach { vTrack ->
                                            val accent = if (vTrack.isMain) palette.accentBlue else Color(0xFFFF9500)
                                            val clipsOnTrack = remember(videoClips, vTrack.id) {
                                                videoClips.filter { it.trackId == vTrack.id }.sortedBy { it.startMs }
                                            }

                                            Box(
                                                modifier = Modifier
                                                    .width(timelineWidthDp)
                                                    .height(48.dp)
                                                    .background(
                                                        if (vTrack.isHidden) palette.trackSlot.copy(alpha = 0.25f)
                                                        else Color.Transparent
                                                    )
                                                    .padding(vertical = 3.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(palette.trackSlot.copy(alpha = 0.35f))
                                                )

                                                clipsOnTrack.forEachIndexed { clipIdx, clip ->
                                                    val rawStart = clip.rawTimelineStartMs()
                                                    val rawDur = clip.safeRawDurationMs()
                                                    val rawEnd = rawStart + rawDur
                                                    val prevLimit = if (clipIdx > 0) clipsOnTrack[clipIdx - 1].endMs() else 0L
                                                    val nextLimit = if (clipIdx < clipsOnTrack.lastIndex) clipsOnTrack[clipIdx + 1].startMs else Long.MAX_VALUE
                                                    val minAllowedStart = max(0L, max(rawStart, prevLimit))
                                                    val maxAllowedEnd = minOf(rawEnd, nextLimit)
                                                    val neighborSnapPoints = remember(clipsOnTrack, clip.id) {
                                                        clipsOnTrack.filter { it.id != clip.id }.flatMap { listOf(it.startMs, it.endMs()) }
                                                    }

                                                    val isSelected = selectedVideoClipId == clip.id
                                                    val isMutedEff = clip.isMuted || vTrack.isMuted
                                                    var dragStartMs by remember(clip.id, clip.startMs) { mutableLongStateOf(clip.startMs) }
                                                    var dragEndMs by remember(clip.id, clip.startMs, clip.trimStartOffsetMs, clip.trimEndOffsetMs) {
                                                        mutableLongStateOf(clip.endMs())
                                                    }
                                                    var lastSnappedMs by remember(clip.id) { mutableLongStateOf(-1L) }

                                                    val clipStartDp = ((dragStartMs.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                    val clipDurMs = max(200L, dragEndMs - dragStartMs)
                                                    val clipWidthDp = ((clipDurMs.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp.coerceAtLeast(38.dp)
                                                    val frames = clipFilmstrips[clip.id].orEmpty()
                                                    val sliceStartFrac = ((dragStartMs - rawStart).toFloat() / rawDur.toFloat()).coerceIn(0f, 0.98f)
                                                    val sliceEndFrac = ((dragEndMs - rawStart).toFloat() / rawDur.toFloat()).coerceIn(sliceStartFrac + 0.02f, 1f)

                                                    // Ghosted outline of full source clip bounds when selected and trimmed
                                                    if (isSelected && (dragStartMs > max(0L, rawStart) + 20L || dragEndMs < rawEnd - 20L)) {
                                                        val gStart = max(0L, rawStart)
                                                        val gStartDp = ((gStart.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                        val gDur = max(200L, rawEnd - gStart)
                                                        val gWidthDp = ((gDur.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                        Canvas(
                                                            modifier = Modifier
                                                                .offset(x = gStartDp)
                                                                .width(gWidthDp)
                                                                .fillMaxHeight()
                                                        ) {
                                                            drawRoundRect(
                                                                color = accent.copy(alpha = 0.09f),
                                                                cornerRadius = CornerRadius(7f, 7f)
                                                            )
                                                            drawRoundRect(
                                                                color = accent.copy(alpha = 0.45f),
                                                                cornerRadius = CornerRadius(7f, 7f),
                                                                style = androidx.compose.ui.graphics.drawscope.Stroke(
                                                                    width = 2f,
                                                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                                                                )
                                                            )
                                                        }
                                                    }

                                                    // Main trimmed video clip card
                                                    Box(
                                                        modifier = Modifier
                                                            .offset(x = clipStartDp)
                                                            .width(clipWidthDp)
                                                            .fillMaxHeight()
                                                            .clip(RoundedCornerShape(7.dp))
                                                            .background(if (vTrack.isHidden) Color.DarkGray.copy(alpha = 0.5f) else accent.copy(alpha = 0.25f))
                                                            .border(
                                                                width = if (isSelected) 2.2.dp else 1.2.dp,
                                                                color = if (isSelected) Color(0xFFFFD60A) else if (vTrack.isHidden) palette.border else accent,
                                                                shape = RoundedCornerShape(7.dp)
                                                            )
                                                            .clickable {
                                                                if (isSelected) onOpenVideoClipMenu(clip) else onSelectVideoClip(clip)
                                                            }
                                                            .then(
                                                                if (isSelected) {
                                                                    Modifier.pointerInput(clip.id, prevLimit, nextLimit, totalTimelineMs, timelineWidthPx, playbackPosMs, snapToleranceMs, snapGridStepMs) {
                                                                        val msPerPx = totalTimelineMs.toFloat() / timelineWidthPx.coerceAtLeast(1f)
                                                                        detectHorizontalDragGestures(
                                                                            onDragStart = {
                                                                                lastSnappedMs = -1L
                                                                                activeTooltip = ActiveTrimTooltip(
                                                                                    clip.id, vTrack.id, dragStartMs,
                                                                                    "⇄ ${formatTimePrecise(dragStartMs, true)} – ${formatTimePrecise(dragEndMs, true)}"
                                                                                )
                                                                            },
                                                                            onDragEnd = {
                                                                                onMoveVideoClip(clip, dragStartMs)
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            },
                                                                            onDragCancel = {
                                                                                dragStartMs = clip.startMs
                                                                                dragEndMs = clip.endMs()
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                        ) { change, dragAmount ->
                                                                            change.consume()
                                                                            val span = max(200L, dragEndMs - dragStartMs)
                                                                            val maxStart = if (nextLimit == Long.MAX_VALUE) (totalTimelineMs - 200L).coerceAtLeast(prevLimit) else max(prevLimit, nextLimit - span)
                                                                            var nextStart = (dragStartMs + (dragAmount * msPerPx).toLong()).coerceIn(prevLimit, maxStart)
                                                                            val snapped = snapTimestamp(nextStart, playbackPosMs, snapGridStepMs, snapToleranceMs, neighborSnapPoints)
                                                                            if (snapped != null && snapped in prevLimit..maxStart) {
                                                                                nextStart = snapped
                                                                                if (snapped != lastSnappedMs) {
                                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                                    lastSnappedMs = snapped
                                                                                }
                                                                            } else {
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                            dragStartMs = nextStart
                                                                            dragEndMs = nextStart + span
                                                                            activeTooltip = ActiveTrimTooltip(
                                                                                clip.id, vTrack.id, nextStart,
                                                                                "⇄ ${formatTimePrecise(dragStartMs, true)} – ${formatTimePrecise(dragEndMs, true)}"
                                                                            )
                                                                        }
                                                                    }
                                                                } else Modifier
                                                            )
                                                            .testTag("video_clip_card_${clip.id}")
                                                    ) {
                                                        // Trimmed filmstrip frames
                                                        if (frames.isNotEmpty()) {
                                                            val sIdx = (sliceStartFrac * frames.size).toInt().coerceIn(0, frames.lastIndex)
                                                            val eIdx = (sliceEndFrac * frames.size).toInt().coerceIn(sIdx, frames.lastIndex)
                                                            val visibleFrames = frames.subList(sIdx, eIdx + 1)
                                                            Row(modifier = Modifier.fillMaxSize()) {
                                                                val fW = clipWidthDp / max(1, visibleFrames.size)
                                                                visibleFrames.forEach { bmp ->
                                                                    Image(
                                                                        bitmap = bmp.asImageBitmap(),
                                                                        contentDescription = null,
                                                                        contentScale = ContentScale.Crop,
                                                                        alpha = if (vTrack.isHidden) 0.3f else 0.9f,
                                                                        modifier = Modifier
                                                                            .width(fW)
                                                                            .fillMaxHeight()
                                                                    )
                                                                }
                                                            }
                                                        }

                                                        if (isMutedEff || vTrack.isHidden) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .matchParentSize()
                                                                    .background(Color.Black.copy(alpha = if (vTrack.isHidden) 0.55f else 0.25f))
                                                            )
                                                        }

                                                        Surface(
                                                            color = Color.Black.copy(alpha = 0.72f),
                                                            shape = RoundedCornerShape(4.dp),
                                                            modifier = Modifier
                                                                .align(Alignment.BottomEnd)
                                                                .padding(end = if (isSelected) 14.dp else 3.dp, bottom = 2.dp)
                                                        ) {
                                                            Text(
                                                                text = buildString {
                                                                    if (vTrack.isHidden) append("HIDDEN ")
                                                                    else if (isMutedEff) append("MUTE ")
                                                                    append(String.format(Locale.US, "%.1fs", clipDurMs / 1000f))
                                                                },
                                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
                                                                color = if (isMutedEff || vTrack.isHidden) palette.textSecondary else Color.White,
                                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                            )
                                                        }

                                                        // LEFT & RIGHT TRIM HANDLES («Шторки»)
                                                        if (isSelected) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .align(Alignment.CenterStart)
                                                                    .width(14.dp)
                                                                    .fillMaxHeight()
                                                                    .background(Color(0xFFFFD60A), RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp))
                                                                    .pointerInput(clip.id, minAllowedStart, dragEndMs, totalTimelineMs, timelineWidthPx, playbackPosMs, snapToleranceMs, snapGridStepMs) {
                                                                        val msPerPx = totalTimelineMs.toFloat() / timelineWidthPx.coerceAtLeast(1f)
                                                                        detectHorizontalDragGestures(
                                                                            onDragStart = {
                                                                                lastSnappedMs = -1L
                                                                                activeTooltip = ActiveTrimTooltip(
                                                                                    clip.id, vTrack.id, dragStartMs,
                                                                                    "L: ${formatTimePrecise(dragStartMs, true)} (${formatSignedDelta(dragStartMs - clip.startMs)})"
                                                                                )
                                                                            },
                                                                            onDragEnd = {
                                                                                onTrimVideoClip(clip, dragStartMs, dragEndMs)
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            },
                                                                            onDragCancel = {
                                                                                dragStartMs = clip.startMs
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                        ) { change, dragAmount ->
                                                                            change.consume()
                                                                            val upperLimit = (dragEndMs - 200L).coerceAtLeast(minAllowedStart)
                                                                            var next = (dragStartMs + (dragAmount * msPerPx).toLong()).coerceIn(minAllowedStart, upperLimit)
                                                                            val snapped = snapTimestamp(next, playbackPosMs, snapGridStepMs, snapToleranceMs, neighborSnapPoints)
                                                                            if (snapped != null && snapped in minAllowedStart..upperLimit) {
                                                                                next = snapped
                                                                                if (snapped != lastSnappedMs) {
                                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                                    lastSnappedMs = snapped
                                                                                }
                                                                            } else {
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                            dragStartMs = next
                                                                            activeTooltip = ActiveTrimTooltip(
                                                                                clip.id, vTrack.id, next,
                                                                                "L: ${formatTimePrecise(next, true)} (${formatSignedDelta(next - clip.startMs)})"
                                                                            )
                                                                        }
                                                                    }
                                                                    .testTag("video_trim_left_${clip.id}"),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                HandleGripNotches()
                                                            }

                                                            Box(
                                                                modifier = Modifier
                                                                    .align(Alignment.CenterEnd)
                                                                    .width(14.dp)
                                                                    .fillMaxHeight()
                                                                    .background(Color(0xFFFFD60A), RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp))
                                                                    .pointerInput(clip.id, dragStartMs, maxAllowedEnd, totalTimelineMs, timelineWidthPx, playbackPosMs, snapToleranceMs, snapGridStepMs) {
                                                                        val msPerPx = totalTimelineMs.toFloat() / timelineWidthPx.coerceAtLeast(1f)
                                                                        detectHorizontalDragGestures(
                                                                            onDragStart = {
                                                                                lastSnappedMs = -1L
                                                                                activeTooltip = ActiveTrimTooltip(
                                                                                    clip.id, vTrack.id, dragEndMs,
                                                                                    "R: ${formatTimePrecise(dragEndMs, true)} (${formatSignedDelta(dragEndMs - clip.endMs())})"
                                                                                )
                                                                            },
                                                                            onDragEnd = {
                                                                                onTrimVideoClip(clip, dragStartMs, dragEndMs)
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            },
                                                                            onDragCancel = {
                                                                                dragEndMs = clip.endMs()
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                        ) { change, dragAmount ->
                                                                            change.consume()
                                                                            val lowerLimit = (dragStartMs + 200L).coerceAtMost(maxAllowedEnd)
                                                                            var next = (dragEndMs + (dragAmount * msPerPx).toLong()).coerceIn(lowerLimit, maxAllowedEnd)
                                                                            val snapped = snapTimestamp(next, playbackPosMs, snapGridStepMs, snapToleranceMs, neighborSnapPoints)
                                                                            if (snapped != null && snapped in lowerLimit..maxAllowedEnd) {
                                                                                next = snapped
                                                                                if (snapped != lastSnappedMs) {
                                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                                    lastSnappedMs = snapped
                                                                                }
                                                                            } else {
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                            dragEndMs = next
                                                                            activeTooltip = ActiveTrimTooltip(
                                                                                clip.id, vTrack.id, next,
                                                                                "R: ${formatTimePrecise(next, true)} (${formatSignedDelta(next - clip.endMs())})"
                                                                            )
                                                                        }
                                                                    }
                                                                    .testTag("video_trim_right_${clip.id}"),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                HandleGripNotches()
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            HorizontalDivider(color = palette.border.copy(alpha = 0.55f))
                                        }

                                        // Original Audio Waveform Lane (rigidly linked to main track video clips!)
                                        Box(
                                            modifier = Modifier
                                                .width(timelineWidthDp)
                                                .height(48.dp)
                                                .padding(vertical = 4.dp)
                                        ) {
                                            if (mainVideoClips.isNotEmpty()) {
                                                mainVideoClips.forEach { mClip ->
                                                    val clipMuted = isOriginalMuted || mClip.isMuted || (mainVideoTrack?.isMuted == true)
                                                    val cStartDp = ((mClip.startMs.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                    val cWidthDp = ((mClip.visibleDurationMs().toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp.coerceAtLeast(18.dp)
                                                    val rawDur = mClip.safeRawDurationMs()
                                                    val sFrac = (mClip.safeTrimStartOffsetMs().toFloat() / rawDur.toFloat()).coerceIn(0f, 0.98f)
                                                    val eFrac = ((mClip.safeTrimStartOffsetMs() + mClip.visibleDurationMs()).toFloat() / rawDur.toFloat()).coerceIn(sFrac + 0.02f, 1f)
                                                    val peaks = remember(mClip.waveform, originalWaveform) {
                                                        val decoded = VideoMediaUtils.decodeWaveform(mClip.waveform)
                                                        if (decoded.isNotEmpty()) decoded else originalWaveform
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .offset(x = cStartDp)
                                                            .width(cWidthDp)
                                                            .fillMaxHeight()
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(
                                                                if (clipMuted) palette.trackSlot.copy(alpha = 0.6f)
                                                                else palette.accentCyan.copy(alpha = 0.10f)
                                                            )
                                                            .border(
                                                                1.dp,
                                                                if (clipMuted) palette.border else palette.accentCyan.copy(alpha = 0.45f),
                                                                RoundedCornerShape(6.dp)
                                                            )
                                                    ) {
                                                        WaveformBarsCanvas(
                                                            peaks = peaks,
                                                            fallbackSeed = mClip.id.toInt() + 17,
                                                            barCount = max(12, (cWidthDp / 4.dp).toInt().coerceAtMost(240)),
                                                            activeColor = if (clipMuted) palette.textSecondary.copy(alpha = 0.35f) else palette.accentCyan,
                                                            inactiveColor = palette.textSecondary.copy(alpha = 0.25f),
                                                            progressFraction = if (playbackPosMs in mClip.startMs..mClip.endMs()) {
                                                                ((playbackPosMs - mClip.startMs).toFloat() / mClip.visibleDurationMs().toFloat()).coerceIn(0f, 1f)
                                                            } else if (playbackPosMs > mClip.endMs()) 1f else 0f,
                                                            gainScale = if (clipMuted) 0.22f else (0.35f + (currentEffectiveOriginalVol * mClip.volume).coerceIn(0f, 1f) * 0.65f),
                                                            sliceStartFrac = sFrac,
                                                            sliceEndFrac = eFrac,
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                                        )
                                                    }
                                                }
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .width(videoWidthDp)
                                                        .fillMaxHeight()
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(
                                                            if (isOriginalMuted) palette.trackSlot.copy(alpha = 0.6f)
                                                            else palette.accentCyan.copy(alpha = 0.10f)
                                                        )
                                                        .border(
                                                            1.dp,
                                                            if (isOriginalMuted) palette.border else palette.accentCyan.copy(alpha = 0.4f),
                                                            RoundedCornerShape(6.dp)
                                                        )
                                                ) {
                                                    WaveformBarsCanvas(
                                                        peaks = originalWaveform,
                                                        fallbackSeed = 17,
                                                        barCount = max(48, (videoWidthDp / 4.dp).toInt().coerceAtMost(400)),
                                                        activeColor = if (isOriginalMuted) palette.textSecondary.copy(alpha = 0.35f) else palette.accentCyan,
                                                        inactiveColor = palette.textSecondary.copy(alpha = 0.25f),
                                                        progressFraction = if (safeVideoDuration > 0L) (playbackPosMs.toFloat() / safeVideoDuration.toFloat()).coerceIn(0f, 1f) else 0f,
                                                        gainScale = if (isOriginalMuted) 0.25f else (0.35f + currentEffectiveOriginalVol * 0.65f),
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .padding(horizontal = 4.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                            Surface(
                                                color = Color.Black.copy(alpha = 0.68f),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier
                                                    .align(Alignment.CenterStart)
                                                    .padding(start = 8.dp)
                                                    .clickable { onToggleOriginalMute() }
                                            ) {
                                                Text(
                                                    text = statusText,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Medium
                                                    ),
                                                    color = if (isOriginalMuted) palette.accentRed else Color.White,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }

                                        HorizontalDivider(color = palette.border.copy(alpha = 0.65f))

                                        // Voice Track Lanes with Non-Destructive Draggable Trim Handles!
                                        voiceTracks.forEach { track ->
                                            val isActive = !track.isMusicTrack() && track.id == activeTrackId
                                            val trackColor = parseTrackColor(track.colorHex, if (track.isMusicTrack()) palette.accentCyan else palette.accentRed)
                                            val trackSegments = remember(segments, track.id) {
                                                segments.filter { it.trackId == track.id }.sortedBy { it.startTimeMs }
                                            }
                                            val isRecordingThisTrack = isRecording && activeRecordingTrackId == track.id

                                            Box(
                                                modifier = Modifier
                                                    .width(timelineWidthDp)
                                                    .height(trackRowHeight)
                                                    .background(if (isActive) trackColor.copy(alpha = 0.06f) else Color.Transparent)
                                                    .padding(vertical = 4.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(palette.trackSlot.copy(alpha = 0.4f))
                                                )

                                                if (trackSegments.isEmpty() && !isRecordingThisTrack) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxHeight()
                                                            .padding(start = 10.dp),
                                                        contentAlignment = Alignment.CenterStart
                                                    ) {
                                                        Text(
                                                            text = if (isActive) Strings.get("empty_voiceover", currentLang) else track.name,
                                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                            color = palette.textSecondary.copy(alpha = 0.65f)
                                                        )
                                                    }
                                                }

                                                trackSegments.forEachIndexed { segIdx, seg ->
                                                    val rawStart = seg.effectiveRawStartMs()
                                                    val rawDur = seg.effectiveRawDurationMs()
                                                    val rawEnd = rawStart + rawDur
                                                    val prevLimit = if (segIdx > 0) trackSegments[segIdx - 1].endTimeMs else 0L
                                                    val nextLimit = if (segIdx < trackSegments.lastIndex) trackSegments[segIdx + 1].startTimeMs else Long.MAX_VALUE
                                                    val minAllowedStart = max(rawStart, prevLimit)
                                                    val maxAllowedEnd = minOf(rawEnd, nextLimit)

                                                    val isSelected = selectedSegmentId == seg.id
                                                    val isActivePlay = seg.id in activePlayingSegmentIds
                                                    val isMutedEffective = seg.isMuted || track.isMuted

                                                    // Local smooth 60fps preview bounds while dragging handles
                                                    var dragStartMs by remember(seg.id, seg.startTimeMs) { mutableLongStateOf(seg.startTimeMs) }
                                                    var dragEndMs by remember(seg.id, seg.endTimeMs) { mutableLongStateOf(seg.endTimeMs) }
                                                    var lastSnappedMs by remember(seg.id) { mutableLongStateOf(-1L) }

                                                    val segStartDp = ((dragStartMs.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                    val segDurMs = max(200L, dragEndMs - dragStartMs)
                                                    val segWidthDp = ((segDurMs.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp.coerceAtLeast(38.dp)
                                                    val durSec = segDurMs / 1000f

                                                    // Raw waveform slice fractions so trimming truly crops peaks!
                                                    val trimStartFrac = ((dragStartMs - rawStart).toFloat() / rawDur.toFloat()).coerceIn(0f, 0.98f)
                                                    val trimEndFrac = ((dragEndMs - rawStart).toFloat() / rawDur.toFloat()).coerceIn(trimStartFrac + 0.02f, 1f)
                                                    val activeWaveformStr = seg.effectiveWaveform()
                                                    val allRawPeaks = remember(activeWaveformStr) {
                                                        VideoMediaUtils.decodeWaveform(activeWaveformStr)
                                                    }

                                                    // Show ghosted outline of trimmed raw audio when selected!
                                                    if (isSelected && (dragStartMs > rawStart + 20L || dragEndMs < rawEnd - 20L)) {
                                                        val ghostStartDp = ((rawStart.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                        val ghostWidthDp = ((rawDur.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                        Canvas(
                                                            modifier = Modifier
                                                                .offset(x = ghostStartDp)
                                                                .width(ghostWidthDp)
                                                                .fillMaxHeight()
                                                        ) {
                                                            drawRoundRect(
                                                                color = trackColor.copy(alpha = 0.09f),
                                                                cornerRadius = CornerRadius(8f, 8f)
                                                            )
                                                            drawRoundRect(
                                                                color = trackColor.copy(alpha = 0.45f),
                                                                cornerRadius = CornerRadius(8f, 8f),
                                                                style = androidx.compose.ui.graphics.drawscope.Stroke(
                                                                    width = 2f,
                                                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                                                                )
                                                            )
                                                        }
                                                    }

                                                    // Main visible trimmed segment block (supports drag-to-move body when selected!)
                                                    Box(
                                                        modifier = Modifier
                                                            .offset(x = segStartDp)
                                                            .width(segWidthDp)
                                                            .fillMaxHeight()
                                                            .then(
                                                                if (isSelected || isActivePlay) {
                                                                    Modifier.shadow(8.dp, RoundedCornerShape(8.dp), ambientColor = trackColor, spotColor = trackColor)
                                                                } else Modifier
                                                            )
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .then(
                                                                if (isMutedEffective) {
                                                                    Modifier.background(palette.trackSlot)
                                                                } else {
                                                                    Modifier.background(
                                                                        Brush.verticalGradient(
                                                                            listOf(
                                                                                trackColor.copy(alpha = 0.36f),
                                                                                trackColor.copy(alpha = 0.17f)
                                                                            )
                                                                        )
                                                                    )
                                                                }
                                                            )
                                                            .border(
                                                                width = if (isSelected) 2.2.dp else if (isActivePlay) 2.dp else 1.2.dp,
                                                                color = when {
                                                                    isSelected -> Color(0xFFFFD60A)
                                                                    isActivePlay -> palette.accentGreen
                                                                    isMutedEffective -> palette.border
                                                                    else -> trackColor.copy(alpha = 0.9f)
                                                                },
                                                                shape = RoundedCornerShape(8.dp)
                                                            )
                                                            .clickable {
                                                                if (!track.isMusicTrack()) onSelectActiveTrack(track.id)
                                                                if (isSelected) {
                                                                    onOpenSegmentMenu(seg)
                                                                } else {
                                                                    onSelectSegment(seg)
                                                                }
                                                            }
                                                            .then(
                                                                if (isSelected) {
                                                                    Modifier.pointerInput(seg.id, prevLimit, nextLimit, totalTimelineMs, timelineWidthPx, playbackPosMs, snapToleranceMs, snapGridStepMs) {
                                                                        val msPerPx = totalTimelineMs.toFloat() / timelineWidthPx.coerceAtLeast(1f)
                                                                        detectHorizontalDragGestures(
                                                                            onDragStart = {
                                                                                lastSnappedMs = -1L
                                                                                activeTooltip = ActiveTrimTooltip(
                                                                                    seg.id,
                                                                                    track.id,
                                                                                    dragStartMs,
                                                                                    "⇄ ${formatTimePrecise(dragStartMs, true)} – ${formatTimePrecise(dragEndMs, true)}"
                                                                                )
                                                                            },
                                                                            onDragEnd = {
                                                                                onMoveSegment(seg, dragStartMs)
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            },
                                                                            onDragCancel = {
                                                                                dragStartMs = seg.startTimeMs
                                                                                dragEndMs = seg.endTimeMs
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                        ) { change, dragAmount ->
                                                                            change.consume()
                                                                            val span = max(200L, dragEndMs - dragStartMs)
                                                                            val maxStart = if (nextLimit == Long.MAX_VALUE) (totalTimelineMs - 200L).coerceAtLeast(prevLimit) else max(prevLimit, nextLimit - span)
                                                                            var nextStart = (dragStartMs + (dragAmount * msPerPx).toLong()).coerceIn(prevLimit, maxStart)
                                                                            val snapped = snapTimestamp(nextStart, playbackPosMs, snapGridStepMs, snapToleranceMs)
                                                                            if (snapped != null && snapped in prevLimit..maxStart) {
                                                                                nextStart = snapped
                                                                                if (snapped != lastSnappedMs) {
                                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                                    lastSnappedMs = snapped
                                                                                }
                                                                            } else {
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                            dragStartMs = nextStart
                                                                            dragEndMs = nextStart + span
                                                                            activeTooltip = ActiveTrimTooltip(
                                                                                seg.id,
                                                                                track.id,
                                                                                nextStart,
                                                                                "⇄ ${formatTimePrecise(dragStartMs, true)} – ${formatTimePrecise(dragEndMs, true)}"
                                                                            )
                                                                        }
                                                                    }
                                                                } else Modifier
                                                            )
                                                            .testTag("segment_card_${seg.id}")
                                                    ) {
                                                        WaveformBarsCanvas(
                                                            peaks = allRawPeaks,
                                                            fallbackSeed = seg.id.toInt() + 7,
                                                            barCount = max(8, (segWidthDp / 4.dp).toInt().coerceAtMost(120)),
                                                            activeColor = if (isMutedEffective) palette.textSecondary.copy(alpha = 0.4f) else trackColor,
                                                            inactiveColor = if (isMutedEffective) palette.textSecondary.copy(alpha = 0.25f) else trackColor.copy(alpha = 0.65f),
                                                            progressFraction = if (playbackPosMs in dragStartMs..dragEndMs) {
                                                                ((playbackPosMs - dragStartMs).toFloat() / segDurMs.toFloat()).coerceIn(0f, 1f)
                                                            } else 1f,
                                                            gainScale = if (isMutedEffective) 0.25f else 1f,
                                                            sliceStartFrac = trimStartFrac,
                                                            sliceEndFrac = trimEndFrac,
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .padding(horizontal = if (isSelected) 12.dp else 4.dp, vertical = 5.dp)
                                                        )

                                                        // Visual Fade In / Fade Out wedges + overhang shade past video end
                                                        if (seg.fadeInMs > 0L || seg.fadeOutMs > 0L || (track.isMusicTrack() && dragEndMs > safeVideoDuration)) {
                                                            Canvas(modifier = Modifier.matchParentSize()) {
                                                                if (seg.fadeInMs > 0L) {
                                                                    val w = (size.width * (seg.fadeInMs.toFloat() / segDurMs.toFloat())).coerceIn(0f, size.width * 0.5f)
                                                                    val path = androidx.compose.ui.graphics.Path().apply {
                                                                        moveTo(0f, 0f)
                                                                        lineTo(w, 0f)
                                                                        lineTo(0f, size.height)
                                                                        close()
                                                                    }
                                                                    drawPath(path, color = Color.Black.copy(alpha = 0.42f))
                                                                }
                                                                if (seg.fadeOutMs > 0L) {
                                                                    val w = (size.width * (seg.fadeOutMs.toFloat() / segDurMs.toFloat())).coerceIn(0f, size.width * 0.5f)
                                                                    val path = androidx.compose.ui.graphics.Path().apply {
                                                                        moveTo(size.width - w, 0f)
                                                                        lineTo(size.width, 0f)
                                                                        lineTo(size.width, size.height)
                                                                        close()
                                                                    }
                                                                    drawPath(path, color = Color.Black.copy(alpha = 0.42f))
                                                                }
                                                                if (track.isMusicTrack() && dragEndMs > safeVideoDuration) {
                                                                    val cutFrac = ((safeVideoDuration - dragStartMs).toFloat() / segDurMs.toFloat()).coerceIn(0f, 1f)
                                                                    val cutX = size.width * cutFrac
                                                                    drawRect(
                                                                        color = Color.Black.copy(alpha = 0.55f),
                                                                        topLeft = Offset(cutX, 0f),
                                                                        size = Size(size.width - cutX, size.height)
                                                                    )
                                                                }
                                                            }
                                                        }

                                                        if (seg.isProcessedActive && seg.hasProcessedVersion()) {
                                                            val isRvc = seg.processingEngine.contains("RVC", ignoreCase = true)
                                                            Surface(
                                                                color = if (isRvc) Color(0xFFA855F7).copy(alpha = 0.92f) else palette.accentGreen.copy(alpha = 0.90f),
                                                                shape = RoundedCornerShape(4.dp),
                                                                modifier = Modifier
                                                                    .align(Alignment.TopStart)
                                                                    .padding(start = if (isSelected) 16.dp else 4.dp, top = 2.dp)
                                                            ) {
                                                                Text(
                                                                    text = when {
                                                                        isRvc -> "RVC"
                                                                        seg.processingEngine.contains("DTLN", ignoreCase = true) -> "AI"
                                                                        seg.processingEngine.contains("RNNoise", ignoreCase = true) -> "RN"
                                                                        else -> "DSP"
                                                                    },
                                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                                        fontSize = 7.5.sp,
                                                                        fontWeight = FontWeight.ExtraBold
                                                                    ),
                                                                    color = if (isRvc) Color.White else Color.Black,
                                                                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 0.5.dp)
                                                                )
                                                            }
                                                        }

                                                        Surface(
                                                            color = Color.Black.copy(alpha = 0.72f),
                                                            shape = RoundedCornerShape(4.dp),
                                                            modifier = Modifier
                                                                .align(Alignment.BottomEnd)
                                                                .padding(end = if (isSelected) 14.dp else 3.dp, bottom = 2.dp)
                                                        ) {
                                                            Text(
                                                                text = if (isMutedEffective) "MUTE" else String.format(Locale.US, "%.1fs", durSec),
                                                                style = MaterialTheme.typography.labelSmall.copy(
                                                                    fontSize = 8.5.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                ),
                                                                color = if (isMutedEffective) palette.textSecondary else Color.White,
                                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                            )
                                                        }

                                                        // LEFT TRIM HANDLE («Шторка») — visible when selected!
                                                        if (isSelected) {
                                                            val handleWidth = 14.dp
                                                            Box(
                                                                modifier = Modifier
                                                                    .align(Alignment.CenterStart)
                                                                    .width(handleWidth)
                                                                    .fillMaxHeight()
                                                                    .background(Color(0xFFFFD60A), RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp))
                                                                    .pointerInput(seg.id, minAllowedStart, dragEndMs, totalTimelineMs, timelineWidthPx, playbackPosMs, snapToleranceMs, snapGridStepMs) {
                                                                        val msPerPx = totalTimelineMs.toFloat() / timelineWidthPx.coerceAtLeast(1f)
                                                                        detectHorizontalDragGestures(
                                                                            onDragStart = {
                                                                                lastSnappedMs = -1L
                                                                                activeTooltip = ActiveTrimTooltip(
                                                                                    seg.id,
                                                                                    track.id,
                                                                                    dragStartMs,
                                                                                    "${formatTimePrecise(dragStartMs, true)} (${formatSignedDelta(dragStartMs - seg.startTimeMs)})"
                                                                                )
                                                                            },
                                                                            onDragEnd = {
                                                                                onTrimSegment(seg, dragStartMs, dragEndMs)
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            },
                                                                            onDragCancel = {
                                                                                dragStartMs = seg.startTimeMs
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                        ) { change, dragAmount ->
                                                                            change.consume()
                                                                            val rawCandidate = dragStartMs + (dragAmount * msPerPx).toLong()
                                                                            val upperLimit = (dragEndMs - 200L).coerceAtLeast(minAllowedStart)
                                                                            var next = rawCandidate.coerceIn(minAllowedStart, upperLimit)

                                                                            // Snap to playhead OR grid marks with haptic tick
                                                                            val snapped = snapTimestamp(next, playbackPosMs, snapGridStepMs, snapToleranceMs)
                                                                            if (snapped != null && snapped in minAllowedStart..upperLimit) {
                                                                                next = snapped
                                                                                if (snapped != lastSnappedMs) {
                                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                                    lastSnappedMs = snapped
                                                                                }
                                                                            } else {
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                            dragStartMs = next
                                                                            activeTooltip = ActiveTrimTooltip(
                                                                                seg.id,
                                                                                track.id,
                                                                                next,
                                                                                "L: ${formatTimePrecise(next, true)} (${formatSignedDelta(next - seg.startTimeMs)})"
                                                                            )
                                                                        }
                                                                    }
                                                                    .testTag("trim_handle_left_${seg.id}"),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                HandleGripNotches()
                                                            }

                                                            // RIGHT TRIM HANDLE («Шторка»)
                                                            Box(
                                                                modifier = Modifier
                                                                    .align(Alignment.CenterEnd)
                                                                    .width(handleWidth)
                                                                    .fillMaxHeight()
                                                                    .background(Color(0xFFFFD60A), RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp))
                                                                    .pointerInput(seg.id, maxAllowedEnd, dragStartMs, totalTimelineMs, timelineWidthPx, playbackPosMs, snapToleranceMs, snapGridStepMs) {
                                                                        val msPerPx = totalTimelineMs.toFloat() / timelineWidthPx.coerceAtLeast(1f)
                                                                        detectHorizontalDragGestures(
                                                                            onDragStart = {
                                                                                lastSnappedMs = -1L
                                                                                activeTooltip = ActiveTrimTooltip(
                                                                                    seg.id,
                                                                                    track.id,
                                                                                    dragEndMs,
                                                                                    "${formatTimePrecise(dragEndMs, true)} (${formatSignedDelta(dragEndMs - seg.endTimeMs)})"
                                                                                )
                                                                            },
                                                                            onDragEnd = {
                                                                                onTrimSegment(seg, dragStartMs, dragEndMs)
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            },
                                                                            onDragCancel = {
                                                                                dragEndMs = seg.endTimeMs
                                                                                activeTooltip = null
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                        ) { change, dragAmount ->
                                                                            change.consume()
                                                                            val rawCandidate = dragEndMs + (dragAmount * msPerPx).toLong()
                                                                            val lowerLimit = (dragStartMs + 200L).coerceAtMost(maxAllowedEnd)
                                                                            var next = rawCandidate.coerceIn(lowerLimit, maxAllowedEnd)

                                                                            val snapped = snapTimestamp(next, playbackPosMs, snapGridStepMs, snapToleranceMs)
                                                                            if (snapped != null && snapped in lowerLimit..maxAllowedEnd) {
                                                                                next = snapped
                                                                                if (snapped != lastSnappedMs) {
                                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                                    lastSnappedMs = snapped
                                                                                }
                                                                            } else {
                                                                                lastSnappedMs = -1L
                                                                            }
                                                                            dragEndMs = next
                                                                            activeTooltip = ActiveTrimTooltip(
                                                                                seg.id,
                                                                                track.id,
                                                                                next,
                                                                                "R: ${formatTimePrecise(next, true)} (${formatSignedDelta(next - seg.endTimeMs)})"
                                                                            )
                                                                        }
                                                                    }
                                                                    .testTag("trim_handle_right_${seg.id}"),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                HandleGripNotches()
                                                            }
                                                        }
                                                    }
                                                }

                                                // Live growing recording block strictly on the active track
                                                if (isRecordingThisTrack && activeRecordingStartMs != null) {
                                                    val startDp = ((activeRecordingStartMs.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp
                                                    val liveDur = max(150L, playbackPosMs - activeRecordingStartMs)
                                                    val liveWidthDp = ((liveDur.toFloat() / totalTimelineMs.toFloat()) * timelineWidthDp.value).dp.coerceAtLeast(16.dp)
                                                    Box(
                                                        modifier = Modifier
                                                            .offset(x = startDp)
                                                            .width(liveWidthDp)
                                                            .fillMaxHeight()
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(trackColor.copy(alpha = 0.30f))
                                                            .border(2.dp, palette.accentRed, RoundedCornerShape(8.dp))
                                                    ) {
                                                        WaveformBarsCanvas(
                                                            peaks = liveWaveform,
                                                            fallbackSeed = 99,
                                                            barCount = max(6, (liveWidthDp / 4.dp).toInt().coerceAtMost(60)),
                                                            activeColor = Color.White,
                                                            inactiveColor = palette.accentRed,
                                                            progressFraction = 1f,
                                                            gainScale = 1f,
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .padding(horizontal = 2.dp, vertical = 4.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            HorizontalDivider(color = palette.border.copy(alpha = 0.45f))
                                        }
                                    }

                                    PlayheadOverlayCanvas(
                                        palette = palette,
                                        videoEndFraction = videoEndFraction,
                                        playheadFraction = playheadFraction,
                                        startY = 0f,
                                        modifier = Modifier.matchParentSize()
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Footer: Single "Add track" dropdown button (left) + Live 12-LED Mic meter (right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val voiceCount = voiceTracks.count { !it.isMusicTrack() }
                val canAddVoice = voiceCount < DubViewModel.MAX_VOICE_TRACKS
                Box {
                    FilledTonalButton(
                        onClick = { addTrackMenuExpanded = true },
                        contentPadding = PaddingValues(start = 10.dp, end = 6.dp, top = 0.dp, bottom = 0.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = palette.trackSlot,
                            contentColor = palette.textPrimary
                        ),
                        modifier = Modifier
                            .height(34.dp)
                            .testTag("btn_add_track_menu")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = Strings.get("add_track", currentLang),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            ),
                            maxLines = 1
                        )
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(
                        expanded = addTrackMenuExpanded,
                        onDismissRequest = { addTrackMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Videocam,
                                    contentDescription = null,
                                    tint = Color(0xFFFF9500)
                                )
                            },
                            text = { Text(Strings.get("append_main_video", currentLang)) },
                            onClick = {
                                addTrackMenuExpanded = false
                                onAddVideoMainClick()
                            }
                        )
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Layers,
                                    contentDescription = null,
                                    tint = Color(0xFFFF9500)
                                )
                            },
                            text = { Text(Strings.get("new_overlay_video", currentLang)) },
                            onClick = {
                                addTrackMenuExpanded = false
                                onAddVideoOverlayClick()
                            }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Mic,
                                    contentDescription = null,
                                    tint = if (canAddVoice) palette.accentRed else palette.textSecondary.copy(alpha = 0.5f)
                                )
                            },
                            text = {
                                Text("${Strings.get("add_voice_short", currentLang)} ($voiceCount/${DubViewModel.MAX_VOICE_TRACKS})")
                            },
                            enabled = canAddVoice,
                            onClick = {
                                addTrackMenuExpanded = false
                                onAddVoiceTrack()
                            }
                        )
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.MusicNote,
                                    contentDescription = null,
                                    tint = palette.accentCyan
                                )
                            },
                            text = { Text(Strings.get("add_audio_music", currentLang)) },
                            onClick = {
                                addTrackMenuExpanded = false
                                onImportAudioClick()
                            }
                        )
                    }
                }

                MicLevelMeter(
                    palette = palette,
                    micLevel = micLevel,
                    isMicMuted = isMicMuted
                )
            }
        }
    }
}

private fun snapTimestamp(
    candidateMs: Long,
    playheadMs: Long,
    gridStepMs: Long,
    toleranceMs: Long,
    extraSnapPointsMs: List<Long> = emptyList()
): Long? {
    if (abs(candidateMs - playheadMs) <= toleranceMs) {
        return playheadMs
    }
    for (pt in extraSnapPointsMs) {
        if (abs(candidateMs - pt) <= toleranceMs) {
            return pt
        }
    }
    if (gridStepMs > 0L) {
        val nearestGrid = ((candidateMs + gridStepMs / 2L) / gridStepMs) * gridStepMs
        if (abs(candidateMs - nearestGrid) <= toleranceMs) {
            return nearestGrid
        }
    }
    return null
}

@Composable
private fun HandleGripNotches() {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(2) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(18.dp)
                    .background(Color(0xFF1A1C22), RoundedCornerShape(1.dp))
            )
        }
    }
}

@Composable
private fun PlayheadOverlayCanvas(
    palette: StudioPalette,
    videoEndFraction: Float,
    playheadFraction: Float,
    startY: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val endX = size.width * videoEndFraction
        drawLine(
            color = palette.accentRed.copy(alpha = 0.65f),
            start = Offset(endX, 0f),
            end = Offset(endX, size.height),
            strokeWidth = 2f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
        )
        val cursorX = (size.width * playheadFraction).coerceIn(1f, (size.width - 1f).coerceAtLeast(1f))
        drawLine(
            color = palette.accentRedGlow,
            start = Offset(cursorX, startY),
            end = Offset(cursorX, size.height),
            strokeWidth = 10f
        )
        drawLine(
            color = palette.accentRed,
            start = Offset(cursorX, startY),
            end = Offset(cursorX, size.height),
            strokeWidth = 3.5f
        )
    }
}

@Composable
fun WaveformBarsCanvas(
    peaks: List<Float>,
    fallbackSeed: Int,
    barCount: Int,
    activeColor: Color,
    inactiveColor: Color,
    progressFraction: Float,
    gainScale: Float = 1f,
    sliceStartFrac: Float = 0f,
    sliceEndFrac: Float = 1f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val count = barCount.coerceAtLeast(4)
        val totalW = size.width
        val totalH = size.height
        if (totalW <= 0f || totalH <= 0f) return@Canvas
        val slotW = totalW / count
        val barW = (slotW * 0.56f).coerceIn(1.5f, 5f)
        val centerY = totalH / 2f
        val startF = sliceStartFrac.coerceIn(0f, 0.99f)
        val endF = sliceEndFrac.coerceIn(startF + 0.01f, 1f)
        val spanF = endF - startF

        for (i in 0 until count) {
            val localF = i.toFloat() / count.toFloat()
            val rawFrac = (startF + localF * spanF).coerceIn(0f, 1f)
            val rawPeak = if (peaks.isNotEmpty()) {
                val srcIdx = (rawFrac * peaks.size).toInt().coerceIn(0, peaks.size - 1)
                peaks[srcIdx]
            } else {
                val seedIdx = (rawFrac * 48f).toInt() + fallbackSeed
                val wave = abs(kotlin.math.sin(seedIdx * 0.65) * kotlin.math.cos(seedIdx * 0.23))
                (0.14f + wave.toFloat() * 0.55f)
            }
            val h = (rawPeak * gainScale * totalH * 0.88f).coerceIn(3f, totalH * 0.92f)
            val x = i * slotW + (slotW - barW) / 2f
            val isActive = localF <= progressFraction
            drawRoundRect(
                color = if (isActive) activeColor else inactiveColor,
                topLeft = Offset(x, centerY - h / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
            )
        }
    }
}

fun presetDisplayName(preset: String, lang: String): String {
    return when (preset) {
        "Low" -> Strings.get("preset_low", lang)
        "High" -> Strings.get("preset_high", lang)
        "WalkieTalkie" -> Strings.get("preset_walkie", lang)
        else -> Strings.get("preset_normal", lang)
    }
}
