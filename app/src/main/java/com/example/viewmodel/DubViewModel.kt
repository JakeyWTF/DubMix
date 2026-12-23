package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AudioImportUtils
import com.example.audio.AudioRecorderManager
import com.example.audio.DenoiseEngineStatus
import com.example.audio.MultiTrackExporter
import com.example.audio.OpenVoiceConverter
import com.example.audio.RvcConversionConfig
import com.example.audio.RvcConversionException
import com.example.audio.RvcModelInfo
import com.example.audio.RvcModelKind
import com.example.audio.RvcModelStore
import com.example.audio.RvcStage
import com.example.audio.RvcUiState
import com.example.audio.RvcVoiceConverter
import com.example.audio.VideoMediaUtils
import com.example.audio.VoiceProcessConfig
import com.example.audio.VoiceProcessingUiState
import com.example.audio.VoiceProcessor
import com.example.audio.VoiceoverPlayer
import com.example.data.database.AppDatabase
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity
import com.example.data.repository.DubRepository
import com.example.subtitles.SrtCodec
import com.example.subtitles.SrtExportMode
import com.example.subtitles.SubtitleCue
import com.example.subtitles.SubtitleEngineException
import com.example.subtitles.SubtitlePackKind
import com.example.subtitles.SubtitlePackManager
import com.example.subtitles.SubtitlePipeline
import com.example.subtitles.SubtitlePipelineStage
import com.example.subtitles.SubtitleSourceLang
import com.example.subtitles.SubtitleStore
import com.example.subtitles.SubtitleUiState
import com.example.ui.util.Strings
import com.example.updates.GitHubUpdateManager
import com.example.updates.GitHubUpdateUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max

enum class StudioState {
    IDLE,
    COUNTDOWN,
    RECORDING,
    PAUSED,
    ENDED,
    PREVIEW
}

class DubViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        const val MAX_VOICE_TRACKS = 6
        val TRACK_COLOR_PALETTE = listOf(
            "#FF3B30", // Red
            "#FF9500", // Orange
            "#AF52DE", // Purple
            "#34C759", // Green
            "#FF2D55", // Pink
            "#5856D6"  // Indigo
        )
        val MUSIC_COLOR_PALETTE = listOf(
            "#00BFA5", // Teal
            "#38BDF8", // Sky
            "#3B82F6", // Blue
            "#06B6D4"  // Cyan
        )
    }

    private val repository: DubRepository
    val allProjects: Flow<List<DubProjectEntity>>

    private val audioRecorder = AudioRecorderManager(application)
    private val voiceoverPlayer = VoiceoverPlayer()

    val micLevel: StateFlow<Float> = audioRecorder.micLevel
    val liveWaveform: StateFlow<List<Float>> = audioRecorder.liveWaveform
    val isSpeechDetected: StateFlow<Boolean> = audioRecorder.isSpeechDetected
    val recorderError: StateFlow<String?> = audioRecorder.recorderError

    private val _voiceProcessingState = MutableStateFlow(
        VoiceProcessingUiState(engineStatus = VoiceProcessor.currentEngineStatus(application))
    )
    val voiceProcessingState: StateFlow<VoiceProcessingUiState> = _voiceProcessingState.asStateFlow()
    private var voiceProcessingJob: Job? = null

    private val rvcConverter = OpenVoiceConverter(application.applicationContext)
    private val _rvcState = MutableStateFlow(
        RvcUiState(inventory = RvcModelStore.scanModels(application.applicationContext))
    )
    val rvcState: StateFlow<RvcUiState> = _rvcState.asStateFlow()
    private var rvcJob: Job? = null

    private val subtitlePipeline = SubtitlePipeline(application.applicationContext)
    private val _subtitleState = MutableStateFlow(
        SubtitleUiState(
            selectedSourceLang = SubtitlePackManager.loadSourceLang(application.applicationContext),
            packStatus = SubtitlePackManager.getPackStatus(application.applicationContext)
        )
    )
    private val _legacySubPackBytes = MutableStateFlow(
        SubtitlePackManager.getLegacyPackBytes(application.applicationContext)
    )
    val legacySubPackBytes: StateFlow<Long> = _legacySubPackBytes.asStateFlow()
    val subtitleState: StateFlow<SubtitleUiState> = _subtitleState.asStateFlow()
    private var subtitleJob: Job? = null

    private val _updateState = MutableStateFlow(
        GitHubUpdateUiState(
            catalog = GitHubUpdateManager.loadCachedCatalog(application.applicationContext),
            lastCheckedMs = GitHubUpdateManager.loadLastCheckedMs(application.applicationContext)
        )
    )
    val updateState: StateFlow<GitHubUpdateUiState> = _updateState.asStateFlow()

    private val _currentProject = MutableStateFlow<DubProjectEntity?>(null)
    val currentProject: StateFlow<DubProjectEntity?> = _currentProject.asStateFlow()

    private val _voiceTracks = MutableStateFlow<List<VoiceTrackEntity>>(emptyList())
    val voiceTracks: StateFlow<List<VoiceTrackEntity>> = _voiceTracks.asStateFlow()

    private val _activeTrackId = MutableStateFlow<Long?>(null)
    val activeTrackId: StateFlow<Long?> = _activeTrackId.asStateFlow()

    private val _segments = MutableStateFlow<List<DubSegmentEntity>>(emptyList())
    val segments: StateFlow<List<DubSegmentEntity>> = _segments.asStateFlow()

    private val _studioState = MutableStateFlow(StudioState.IDLE)
    val studioState: StateFlow<StudioState> = _studioState.asStateFlow()

    private val _currentPlaybackPositionMs = MutableStateFlow(0L)
    val currentPlaybackPositionMs: StateFlow<Long> = _currentPlaybackPositionMs.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _countdownValue = MutableStateFlow(3)
    val countdownValue: StateFlow<Int> = _countdownValue.asStateFlow()

    private val _usePreRoll = MutableStateFlow(true)
    val usePreRoll: StateFlow<Boolean> = _usePreRoll.asStateFlow()

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _selectedPreset = MutableStateFlow("Normal")
    val selectedPreset: StateFlow<String> = _selectedPreset.asStateFlow()

    private val _exportStatus = MutableStateFlow<String?>(null)
    val exportStatus: StateFlow<String?> = _exportStatus.asStateFlow()

    private val _currentLanguage = MutableStateFlow("ru")
    val currentLanguage: StateFlow<String> = _currentLanguage.asStateFlow()

    private val _selectedSegment = MutableStateFlow<DubSegmentEntity?>(null)
    val selectedSegment: StateFlow<DubSegmentEntity?> = _selectedSegment.asStateFlow()

    private val _activePlayingSegmentIds = MutableStateFlow<Set<Long>>(emptySet())
    val activePlayingSegmentIds: StateFlow<Set<Long>> = _activePlayingSegmentIds.asStateFlow()

    private val _isDuckingActive = MutableStateFlow(false)
    val isDuckingActive: StateFlow<Boolean> = _isDuckingActive.asStateFlow()

    private val _filmstripFrames = MutableStateFlow<List<Bitmap>>(emptyList())
    val filmstripFrames: StateFlow<List<Bitmap>> = _filmstripFrames.asStateFlow()

    private val _originalWaveform = MutableStateFlow<List<Float>>(emptyList())
    val originalWaveform: StateFlow<List<Float>> = _originalWaveform.asStateFlow()

    private val _activeRecordingStartMs = MutableStateFlow<Long?>(null)
    val activeRecordingStartMs: StateFlow<Long?> = _activeRecordingStartMs.asStateFlow()

    private val _activeRecordingTrackId = MutableStateFlow<Long?>(null)
    val activeRecordingTrackId: StateFlow<Long?> = _activeRecordingTrackId.asStateFlow()

    private val _isLoadingMedia = MutableStateFlow(false)
    val isLoadingMedia: StateFlow<Boolean> = _isLoadingMedia.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    // --- Multi-video tracks & clips ---
    private val _videoTracks = MutableStateFlow<List<VideoTrackEntity>>(emptyList())
    val videoTracks: StateFlow<List<VideoTrackEntity>> = _videoTracks.asStateFlow()

    private val _videoClips = MutableStateFlow<List<VideoClipEntity>>(emptyList())
    val videoClips: StateFlow<List<VideoClipEntity>> = _videoClips.asStateFlow()

    private val _clipFilmstrips = MutableStateFlow<Map<Long, List<Bitmap>>>(emptyMap())
    val clipFilmstrips: StateFlow<Map<Long, List<Bitmap>>> = _clipFilmstrips.asStateFlow()

    private val _selectedVideoClip = MutableStateFlow<VideoClipEntity?>(null)
    val selectedVideoClip: StateFlow<VideoClipEntity?> = _selectedVideoClip.asStateFlow()

    private val _projectDurationMs = MutableStateFlow(0L)
    val projectDurationMs: StateFlow<Long> = _projectDurationMs.asStateFlow()

    fun clearToastMessage() {
        _toastMessage.value = null
    }

    private var tracksCollectJob: Job? = null
    private var segmentsCollectJob: Job? = null
    private var videoTracksCollectJob: Job? = null
    private var videoClipsCollectJob: Job? = null
    private var mediaExtractJob: Job? = null
    private var countdownJob: Job? = null
    private val extractingClipIds = mutableSetOf<Long>()
    private var lastExtractedKey: String = ""
    private var activeRecordingStartTime: Long = 0L
    private var pendingReplaceSegmentId: Long? = null
    private var pendingRecordingTrackId: Long? = null

    init {
        val dao = AppDatabase.getDatabase(application).dubDao()
        repository = DubRepository(dao)
        allProjects = repository.allProjects
        // Auto-unpack any bundled .zip/.onnx models placed inside app/src/main/assets/rvc_models/
        viewModelScope.launch {
            val lang = _currentLanguage.value
            val unpacked = RvcModelStore.unpackBundledAssetsIfNeeded(
                context = application.applicationContext,
                onStatus = { fileName, _ ->
                    _rvcState.value = _rvcState.value.copy(
                        isImportingModel = true,
                        importStatusText = "${Strings.get("rvc_unpacking_status", lang)}: $fileName"
                    )
                }
            )
            if (unpacked.isNotEmpty()) {
                _voiceProcessingState.value = _voiceProcessingState.value.copy(
                    engineStatus = VoiceProcessor.currentEngineStatus(application)
                )
                _rvcState.value = _rvcState.value.copy(
                    inventory = rvcConverter.scanModels(),
                    isImportingModel = false,
                    importStatusText = null
                )
            } else if (_rvcState.value.isImportingModel && !_rvcState.value.isRunning) {
                _rvcState.value = _rvcState.value.copy(
                    isImportingModel = false,
                    importStatusText = null
                )
            }
        }
        // Lightweight silent check against public GitHub catalog & releases
        checkGitHubUpdates(silent = true)
    }

    fun setLanguage(lang: String) {
        _currentLanguage.value = lang
    }

    fun clearRecorderError() {
        audioRecorder.clearError()
    }

    fun togglePreRoll() {
        _usePreRoll.value = !_usePreRoll.value
    }

    fun setSelectedSegment(segment: DubSegmentEntity?) {
        _selectedSegment.value = segment
        if (segment != null) {
            _selectedVideoClip.value = null
        }
    }

    fun setSelectedVideoClip(clip: VideoClipEntity?) {
        _selectedVideoClip.value = clip
        if (clip != null) {
            _selectedSegment.value = null
        }
    }

    fun startMicMonitoring() {
        if (_studioState.value != StudioState.RECORDING) {
            audioRecorder.startMonitoring()
        }
    }

    fun stopMicMonitoring() {
        viewModelScope.launch {
            audioRecorder.stopMonitoring()
        }
    }

    fun createNewProject(title: String, videoUri: Uri, onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val ctx = getApplication<Application>().applicationContext
            val realDuration = VideoMediaUtils.extractDurationMs(ctx, videoUri)
            val project = DubProjectEntity(
                title = title,
                videoUri = videoUri.toString(),
                durationMs = realDuration,
                originalVolume = 0.8f,
                isOriginalMuted = false
            )
            val id = repository.insertProject(project)
            // Always create a default first voice track for new projects
            val defaultName = "${Strings.get("voice_default_prefix", _currentLanguage.value)} 1"
            repository.insertTrack(
                VoiceTrackEntity(
                    projectId = id,
                    name = defaultName,
                    presetType = "Normal",
                    isMuted = false,
                    gain = 1.0f,
                    colorHex = TRACK_COLOR_PALETTE[0],
                    sortOrder = 0
                )
            )
            // Always create main video track + initial video clip segment
            val mainVTrackId = repository.insertVideoTrack(
                VideoTrackEntity(
                    projectId = id,
                    name = "${Strings.get("main_video_default", _currentLanguage.value)} 1",
                    isMain = true,
                    isHidden = false,
                    isMuted = false,
                    sortOrder = 0
                )
            )
            if (realDuration > 0L) {
                repository.insertVideoClip(
                    VideoClipEntity(
                        projectId = id,
                        trackId = mainVTrackId,
                        sourceUri = videoUri.toString(),
                        rawDurationMs = realDuration.coerceAtLeast(200L),
                        startMs = 0L,
                        trimStartOffsetMs = 0L,
                        trimEndOffsetMs = 0L,
                        isMuted = false,
                        volume = 0.8f,
                        opacity = 1.0f,
                        scale = 1.0f,
                        positionX = 0.5f,
                        positionY = 0.5f
                    )
                )
            }
            onCreated(id)
        }
    }

    fun loadProject(projectId: Long) {
        if (_currentProject.value?.id == projectId && segmentsCollectJob?.isActive == true) {
            return
        }
        tracksCollectJob?.cancel()
        segmentsCollectJob?.cancel()
        videoTracksCollectJob?.cancel()
        videoClipsCollectJob?.cancel()
        mediaExtractJob?.cancel()
        extractingClipIds.clear()
        voiceoverPlayer.stop()
        _activePlayingSegmentIds.value = emptySet()
        _currentPlaybackPositionMs.value = 0L
        _studioState.value = StudioState.IDLE
        _selectedSegment.value = null
        _selectedVideoClip.value = null
        _activeRecordingStartMs.value = null
        _activeRecordingTrackId.value = null
        lastExtractedKey = ""
        _filmstripFrames.value = emptyList()
        _originalWaveform.value = emptyList()
        _clipFilmstrips.value = emptyMap()
        _videoTracks.value = emptyList()
        _videoClips.value = emptyList()

        viewModelScope.launch {
            val proj = repository.getProjectById(projectId) ?: return@launch
            _currentProject.value = proj
            _projectDurationMs.value = proj.durationMs
            val ctx = getApplication<Application>().applicationContext
            val savedCues = SubtitleStore.loadCues(ctx, proj.id)
            _subtitleState.value = SubtitleUiState(
                cues = savedCues,
                selectedSourceTrackId = 0L,
                selectedSourceLang = SubtitlePackManager.loadSourceLang(ctx),
                packStatus = SubtitlePackManager.getPackStatus(ctx)
            )
            _legacySubPackBytes.value = SubtitlePackManager.getLegacyPackBytes(ctx)

            // Guarantee at least one voice track exists for this project
            val existingTracks = repository.getTracksForProjectOnce(proj.id)
            if (existingTracks.isEmpty()) {
                val defaultTrackId = repository.insertTrack(
                    VoiceTrackEntity(
                        projectId = proj.id,
                        name = "${Strings.get("voice_default_prefix", _currentLanguage.value)} 1",
                        presetType = "Normal",
                        isMuted = false,
                        gain = 1.0f,
                        colorHex = TRACK_COLOR_PALETTE[0],
                        sortOrder = 0
                    )
                )
                _activeTrackId.value = defaultTrackId
            } else {
                _activeTrackId.value = existingTracks.first().id
                _selectedPreset.value = existingTracks.first().presetType
            }

            tracksCollectJob = viewModelScope.launch {
                repository.getTracksForProject(proj.id).collect { tracks ->
                    _voiceTracks.value = tracks
                    val activeId = _activeTrackId.value
                    val activeTrack = tracks.firstOrNull { it.id == activeId }
                    if (activeTrack == null && tracks.isNotEmpty()) {
                        _activeTrackId.value = tracks.first().id
                        _selectedPreset.value = tracks.first().presetType
                    } else if (activeTrack != null) {
                        _selectedPreset.value = activeTrack.presetType
                    }
                }
            }

            segmentsCollectJob = viewModelScope.launch {
                repository.getSegmentsForProject(proj.id).collect { segs ->
                    // Auto-attach any orphan segments (trackId == 0) to first track
                    val firstTrackId = _voiceTracks.value.firstOrNull()?.id ?: _activeTrackId.value
                    if (firstTrackId != null) {
                        segs.filter { it.trackId == 0L }.forEach { orphan ->
                            repository.updateSegment(orphan.copy(trackId = firstTrackId))
                        }
                    }
                    _segments.value = segs
                }
            }

            // Guarantee main video track + initial video clip for older projects
            val existingVTracks = repository.getVideoTracksForProjectOnce(proj.id)
            val mainVTrackId = if (existingVTracks.isEmpty()) {
                repository.insertVideoTrack(
                    VideoTrackEntity(
                        projectId = proj.id,
                        name = "${Strings.get("main_video_default", _currentLanguage.value)} 1",
                        isMain = true,
                        isHidden = false,
                        isMuted = proj.isOriginalMuted,
                        sortOrder = 0
                    )
                )
            } else {
                existingVTracks.firstOrNull { it.isMain }?.id ?: existingVTracks.first().id
            }

            val existingVClips = repository.getVideoClipsForProjectOnce(proj.id)
            if (existingVClips.isEmpty() && proj.videoUri.isNotBlank() && proj.durationMs > 0L) {
                repository.insertVideoClip(
                    VideoClipEntity(
                        projectId = proj.id,
                        trackId = mainVTrackId,
                        sourceUri = proj.videoUri,
                        rawDurationMs = proj.durationMs.coerceAtLeast(200L),
                        startMs = 0L,
                        trimStartOffsetMs = 0L,
                        trimEndOffsetMs = 0L,
                        isMuted = proj.isOriginalMuted,
                        volume = proj.originalVolume
                    )
                )
            }

            videoTracksCollectJob = viewModelScope.launch {
                repository.getVideoTracksForProject(proj.id).collect { vTracks ->
                    _videoTracks.value = vTracks
                    recomputeDynamicProjectDuration(vTracks, _videoClips.value)
                }
            }

            videoClipsCollectJob = viewModelScope.launch {
                repository.getVideoClipsForProject(proj.id).collect { vClips ->
                    _videoClips.value = vClips
                    // Keep selectedVideoClip reference up to date
                    val selId = _selectedVideoClip.value?.id
                    if (selId != null) {
                        _selectedVideoClip.value = vClips.firstOrNull { it.id == selId }
                    }
                    recomputeDynamicProjectDuration(_videoTracks.value, vClips)
                    vClips.forEach { clip -> ensureClipMediaExtracted(clip) }
                }
            }

            // Always verify real video duration (fixes older projects stuck at hardcoded 15s)
            val uri = try {
                Uri.parse(proj.videoUri)
            } catch (_: Exception) {
                null
            }
            if (uri != null) {
                val retrievedDuration = VideoMediaUtils.extractDurationMs(ctx, uri)
                val finalProject = if (retrievedDuration > 0L && retrievedDuration != proj.durationMs) {
                    val updated = proj.copy(durationMs = retrievedDuration)
                    repository.updateProject(updated)
                    _currentProject.value = updated
                    updated
                } else {
                    proj
                }
                if (finalProject.durationMs > 0L) {
                    extractVisualMedia(finalProject)
                }
            }
        }
    }

    private fun recomputeDynamicProjectDuration(
        vTracks: List<VideoTrackEntity>,
        vClips: List<VideoClipEntity>
    ) {
        val visibleTrackIds = vTracks.filter { !it.isHidden }.map { it.id }.toSet()
        val maxActiveEnd = vClips
            .filter { visibleTrackIds.isEmpty() || it.trackId in visibleTrackIds }
            .maxOfOrNull { it.endMs() }
        val fallbackAnyEnd = vClips.maxOfOrNull { it.endMs() }
        val baseFallback = _currentProject.value?.durationMs ?: 0L
        val computed = (maxActiveEnd ?: fallbackAnyEnd ?: baseFallback).coerceAtLeast(0L)
        if (computed > 0L) {
            _projectDurationMs.value = computed
        }
    }

    private fun ensureClipMediaExtracted(clip: VideoClipEntity) {
        if (clip.id in extractingClipIds) return
        val needsFrames = !_clipFilmstrips.value.containsKey(clip.id)
        val needsWaveform = clip.waveform.isBlank()
        if (!needsFrames && !needsWaveform) return

        extractingClipIds.add(clip.id)
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>().applicationContext
                val uri = Uri.parse(clip.sourceUri)
                val rawDur = clip.safeRawDurationMs()
                val durSec = (rawDur / 1000L).coerceAtLeast(1L)

                if (needsFrames) {
                    val frameCount = (durSec / 2L).toInt().coerceIn(6, 28)
                    val frames = VideoMediaUtils.extractFilmstripFrames(ctx, uri, rawDur, frameCount, targetHeightPx = 76)
                    if (frames.isNotEmpty()) {
                        _clipFilmstrips.value = _clipFilmstrips.value + (clip.id to frames)
                    }
                }
                if (needsWaveform) {
                    val barCount = (durSec * 2L).toInt().coerceIn(36, 180)
                    val peaks = VideoMediaUtils.extractOriginalWaveform(ctx, uri, rawDur, barCount)
                    if (peaks.isNotEmpty()) {
                        val encoded = VideoMediaUtils.encodeWaveform(peaks)
                        val latest = _videoClips.value.firstOrNull { it.id == clip.id } ?: clip
                        if (latest.waveform.isBlank()) {
                            repository.updateVideoClip(latest.copy(waveform = encoded))
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                extractingClipIds.remove(clip.id)
            }
        }
    }

    // --- Video Track & Clip Editing Actions ---

    fun addVideoToMainTrack(uri: Uri) {
        val proj = _currentProject.value ?: return
        viewModelScope.launch {
            _isLoadingMedia.value = true
            try {
                val ctx = getApplication<Application>().applicationContext
                val durMs = VideoMediaUtils.extractDurationMs(ctx, uri)
                if (durMs < 200L) {
                    _toastMessage.value = Strings.get("video_import_error", _currentLanguage.value)
                    return@launch
                }
                val vTracks = _videoTracks.value
                val mainTrack = vTracks.firstOrNull { it.isMain } ?: vTracks.firstOrNull()
                val mainTrackId = mainTrack?.id ?: repository.insertVideoTrack(
                    VideoTrackEntity(
                        projectId = proj.id,
                        name = "${Strings.get("main_video_default", _currentLanguage.value)} 1",
                        isMain = true,
                        sortOrder = 0
                    )
                )
                val appendStartMs = _videoClips.value
                    .filter { it.trackId == mainTrackId }
                    .maxOfOrNull { it.endMs() } ?: 0L

                val newClipId = repository.insertVideoClip(
                    VideoClipEntity(
                        projectId = proj.id,
                        trackId = mainTrackId,
                        sourceUri = uri.toString(),
                        rawDurationMs = durMs,
                        startMs = appendStartMs,
                        trimStartOffsetMs = 0L,
                        trimEndOffsetMs = 0L,
                        isMuted = mainTrack?.isMuted ?: false,
                        volume = proj.originalVolume
                    )
                )
                _selectedVideoClip.value = _videoClips.value.firstOrNull { it.id == newClipId }
                _toastMessage.value = Strings.get("video_added_main", _currentLanguage.value)
            } finally {
                _isLoadingMedia.value = false
            }
        }
    }

    fun addNewOverlayVideoTrack(uri: Uri) {
        val proj = _currentProject.value ?: return
        viewModelScope.launch {
            _isLoadingMedia.value = true
            try {
                val ctx = getApplication<Application>().applicationContext
                val durMs = VideoMediaUtils.extractDurationMs(ctx, uri)
                if (durMs < 200L) {
                    _toastMessage.value = Strings.get("video_import_error", _currentLanguage.value)
                    return@launch
                }
                val vTracks = _videoTracks.value
                val overlayCount = vTracks.count { !it.isMain }
                val nextSort = (vTracks.maxOfOrNull { it.sortOrder } ?: 0) + 1
                val name = "${Strings.get("overlay_video_default", _currentLanguage.value)} ${overlayCount + 1}"

                val trackId = repository.insertVideoTrack(
                    VideoTrackEntity(
                        projectId = proj.id,
                        name = name,
                        isMain = false,
                        isHidden = false,
                        isMuted = false,
                        sortOrder = nextSort
                    )
                )
                val insertAtMs = _currentPlaybackPositionMs.value.coerceAtLeast(0L)
                repository.insertVideoClip(
                    VideoClipEntity(
                        projectId = proj.id,
                        trackId = trackId,
                        sourceUri = uri.toString(),
                        rawDurationMs = durMs,
                        startMs = insertAtMs,
                        trimStartOffsetMs = 0L,
                        trimEndOffsetMs = 0L,
                        isMuted = false,
                        volume = 0.8f,
                        opacity = 1.0f,
                        scale = 0.55f,
                        positionX = 0.78f,
                        positionY = 0.28f
                    )
                )
                _toastMessage.value = Strings.get("video_added_overlay", _currentLanguage.value)
            } finally {
                _isLoadingMedia.value = false
            }
        }
    }

    fun toggleVideoTrackHidden(track: VideoTrackEntity) {
        viewModelScope.launch {
            repository.updateVideoTrack(track.copy(isHidden = !track.isHidden))
        }
    }

    fun toggleVideoTrackMute(track: VideoTrackEntity) {
        viewModelScope.launch {
            val nextMuted = !track.isMuted
            repository.updateVideoTrack(track.copy(isMuted = nextMuted))
            if (track.isMain) {
                val proj = _currentProject.value
                if (proj != null && proj.isOriginalMuted != nextMuted) {
                    val updatedProj = proj.copy(isOriginalMuted = nextMuted)
                    repository.updateProject(updatedProj)
                    _currentProject.value = updatedProj
                }
            }
        }
    }

    fun renameVideoTrack(track: VideoTrackEntity, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            viewModelScope.launch {
                repository.updateVideoTrack(track.copy(name = trimmed))
            }
        }
    }

    fun deleteVideoTrack(track: VideoTrackEntity) {
        if (track.isMain) return
        viewModelScope.launch {
            val clipsOnTrack = _videoClips.value.filter { it.trackId == track.id }.map { it.id }.toSet()
            if (_selectedVideoClip.value?.id in clipsOnTrack) {
                _selectedVideoClip.value = null
            }
            _clipFilmstrips.value = _clipFilmstrips.value.filterKeys { it !in clipsOnTrack }
            repository.deleteVideoClipsByTrackId(track.id)
            repository.deleteVideoTrackById(track.id)
        }
    }

    /**
     * Non-destructive video clip trim clamped strictly to [0..rawDurationMs],
     * minimum 200ms clip duration, and adjacent clips on the same video track.
     */
    fun trimVideoClip(clip: VideoClipEntity, newStartMs: Long, newEndMs: Long) {
        val rawStart = clip.rawTimelineStartMs()
        val rawDur = clip.safeRawDurationMs()
        val rawEnd = rawStart + rawDur
        val minDur = 200L

        val sameTrackOthers = _videoClips.value.filter { it.trackId == clip.trackId && it.id != clip.id }
        val prevLimit = sameTrackOthers
            .filter { it.endMs() <= clip.startMs + 5L }
            .maxOfOrNull { it.endMs() } ?: 0L
        val nextLimit = sameTrackOthers
            .filter { it.startMs >= clip.endMs() - 5L }
            .minOfOrNull { it.startMs } ?: Long.MAX_VALUE

        val allowedMinStart = max(0L, max(rawStart, prevLimit))
        val allowedMaxEnd = minOf(rawEnd, nextLimit)

        var clampedStart = newStartMs.coerceIn(allowedMinStart, (allowedMaxEnd - minDur).coerceAtLeast(allowedMinStart))
        var clampedEnd = newEndMs.coerceIn(clampedStart + minDur, max(clampedStart + minDur, allowedMaxEnd))
        clampedStart = clampedStart.coerceIn(max(0L, rawStart), rawEnd - minDur)
        clampedEnd = clampedEnd.coerceIn(clampedStart + minDur, rawEnd)

        val newTrimStartOffset = (clampedStart - rawStart).coerceAtLeast(0L)
        val newTrimEndOffset = (rawEnd - clampedEnd).coerceAtLeast(0L)

        viewModelScope.launch {
            val updated = clip.copy(
                startMs = clampedStart,
                trimStartOffsetMs = newTrimStartOffset,
                trimEndOffsetMs = newTrimEndOffset
            )
            repository.updateVideoClip(updated)
            if (_selectedVideoClip.value?.id == clip.id) {
                _selectedVideoClip.value = updated
            }
        }
    }

    /** Moves a video clip horizontally along its track without changing trim offsets or duration. */
    fun moveVideoClip(clip: VideoClipEntity, targetStartMs: Long) {
        val visibleDur = clip.visibleDurationMs()
        val sameTrackOthers = _videoClips.value.filter { it.trackId == clip.trackId && it.id != clip.id }
        val prevLimit = sameTrackOthers
            .filter { it.endMs() <= clip.startMs + 5L }
            .maxOfOrNull { it.endMs() } ?: 0L
        val nextLimit = sameTrackOthers
            .filter { it.startMs >= clip.endMs() - 5L }
            .minOfOrNull { it.startMs } ?: Long.MAX_VALUE

        val minAllowedStart = prevLimit.coerceAtLeast(0L)
        val maxAllowedStart = if (nextLimit == Long.MAX_VALUE) Long.MAX_VALUE else max(minAllowedStart, nextLimit - visibleDur)
        val newStart = targetStartMs.coerceIn(minAllowedStart, maxAllowedStart)

        viewModelScope.launch {
            val updated = clip.copy(startMs = newStart)
            repository.updateVideoClip(updated)
            if (_selectedVideoClip.value?.id == clip.id) {
                _selectedVideoClip.value = updated
            }
        }
    }

    /** Non-destructively splits a video clip into two linked clips at the playhead position. */
    fun splitVideoClipAtPlayhead(clip: VideoClipEntity, playheadMs: Long) {
        val minPart = 200L
        if (playheadMs <= clip.startMs + minPart || playheadMs >= clip.endMs() - minPart) {
            _toastMessage.value = Strings.get("split_hint_error", _currentLanguage.value)
            return
        }
        val leftVisibleDur = playheadMs - clip.startMs
        val rightVisibleDur = clip.endMs() - playheadMs
        val leftTrimEnd = (clip.safeRawDurationMs() - clip.safeTrimStartOffsetMs() - leftVisibleDur).coerceAtLeast(0L)
        val rightTrimStart = (clip.safeTrimStartOffsetMs() + leftVisibleDur).coerceAtLeast(0L)

        viewModelScope.launch {
            val leftUpdated = clip.copy(trimEndOffsetMs = leftTrimEnd)
            val rightNew = clip.copy(
                id = 0L,
                startMs = playheadMs,
                trimStartOffsetMs = rightTrimStart,
                trimEndOffsetMs = clip.safeTrimEndOffsetMs()
            )
            repository.updateVideoClip(leftUpdated)
            val rightId = repository.insertVideoClip(rightNew)
            // Share cached filmstrip frames instantaneously!
            _clipFilmstrips.value[clip.id]?.let { frames ->
                _clipFilmstrips.value = _clipFilmstrips.value + (rightId to frames)
            }
            if (rightVisibleDur >= minPart) {
                _selectedVideoClip.value = rightNew.copy(id = rightId)
            }
            _toastMessage.value = Strings.get("video_split_done", _currentLanguage.value)
        }
    }

    fun toggleVideoClipMute(clip: VideoClipEntity) {
        viewModelScope.launch {
            val updated = clip.copy(isMuted = !clip.isMuted)
            repository.updateVideoClip(updated)
            if (_selectedVideoClip.value?.id == clip.id) {
                _selectedVideoClip.value = updated
            }
        }
    }

    fun updateVideoClipProps(
        clip: VideoClipEntity,
        volume: Float = clip.volume,
        opacity: Float = clip.opacity,
        scale: Float = clip.scale,
        positionX: Float = clip.positionX,
        positionY: Float = clip.positionY
    ) {
        viewModelScope.launch {
            val updated = clip.copy(
                volume = volume.coerceIn(0f, 1.5f),
                opacity = opacity.coerceIn(0.1f, 1.0f),
                scale = scale.coerceIn(0.25f, 1.0f),
                positionX = positionX.coerceIn(0.1f, 0.9f),
                positionY = positionY.coerceIn(0.1f, 0.9f)
            )
            repository.updateVideoClip(updated)
            if (_selectedVideoClip.value?.id == clip.id) {
                _selectedVideoClip.value = updated
            }
        }
    }

    fun deleteVideoClip(clipId: Long) {
        viewModelScope.launch {
            repository.deleteVideoClipById(clipId)
            _clipFilmstrips.value = _clipFilmstrips.value - clipId
            if (_selectedVideoClip.value?.id == clipId) {
                _selectedVideoClip.value = null
            }
        }
    }

    fun selectActiveTrack(trackId: Long) {
        val track = _voiceTracks.value.firstOrNull { it.id == trackId } ?: return
        // Recording only targets voice tracks; tapping a music track leaves active voice target safe
        if (!track.isMusicTrack()) {
            _activeTrackId.value = track.id
            _selectedPreset.value = track.presetType
        }
    }

    fun addVoiceTrack() {
        val proj = _currentProject.value ?: return
        val current = _voiceTracks.value
        val voiceCount = current.count { !it.isMusicTrack() }
        if (voiceCount >= MAX_VOICE_TRACKS) return
        viewModelScope.launch {
            val nextIdx = (current.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val colorHex = TRACK_COLOR_PALETTE[voiceCount % TRACK_COLOR_PALETTE.size]
            val name = "${Strings.get("voice_default_prefix", _currentLanguage.value)} ${voiceCount + 1}"
            val newId = repository.insertTrack(
                VoiceTrackEntity(
                    projectId = proj.id,
                    name = name,
                    presetType = "Normal",
                    isMuted = false,
                    gain = 1.0f,
                    colorHex = colorHex,
                    sortOrder = nextIdx,
                    trackType = "voice",
                    duckOnSpeech = false
                )
            )
            _activeTrackId.value = newId
            _selectedPreset.value = "Normal"
        }
    }

    fun importMusicTrack(uri: Uri) {
        val proj = _currentProject.value ?: return
        viewModelScope.launch {
            _isLoadingMedia.value = true
            try {
                val ctx = getApplication<Application>().applicationContext
                val info = AudioImportUtils.importLocalAudio(ctx, proj.id, uri)
                if (info == null) {
                    _toastMessage.value = Strings.get("music_import_error", _currentLanguage.value)
                    return@launch
                }
                val current = _voiceTracks.value
                val musicCount = current.count { it.isMusicTrack() }
                val nextIdx = (current.maxOfOrNull { it.sortOrder } ?: -1) + 1
                val colorHex = MUSIC_COLOR_PALETTE[musicCount % MUSIC_COLOR_PALETTE.size]

                val trackId = repository.insertTrack(
                    VoiceTrackEntity(
                        projectId = proj.id,
                        name = info.displayName,
                        presetType = "Normal",
                        isMuted = false,
                        gain = 0.35f, // Comfortable background volume (35%) by default
                        colorHex = colorHex,
                        sortOrder = nextIdx,
                        trackType = "music",
                        duckOnSpeech = true
                    )
                )

                val rawDur = info.durationMs.coerceAtLeast(500L)
                val seg = DubSegmentEntity(
                    projectId = proj.id,
                    trackId = trackId,
                    startTimeMs = 0L,
                    endTimeMs = rawDur,
                    trimStartMs = 0L,
                    rawStartMs = 0L,
                    rawDurationMs = rawDur,
                    trimStartOffsetMs = 0L,
                    trimEndOffsetMs = 0L,
                    fadeInMs = 0L,
                    fadeOutMs = 0L,
                    audioFilePath = info.localFile.absolutePath,
                    presetType = "Normal",
                    isMuted = false,
                    gain = 1.0f,
                    waveform = VideoMediaUtils.encodeWaveform(info.waveformPeaks)
                )
                repository.insertSegment(seg)
                _toastMessage.value = Strings.get("music_imported_hint", _currentLanguage.value)
            } finally {
                _isLoadingMedia.value = false
            }
        }
    }

    fun toggleTrackDuckOnSpeech(track: VoiceTrackEntity) {
        updateTrack(track.copy(duckOnSpeech = !track.duckOnSpeech))
    }

    fun updateTrack(track: VoiceTrackEntity) {
        viewModelScope.launch {
            repository.updateTrack(track)
            if (_activeTrackId.value == track.id) {
                _selectedPreset.value = track.presetType
            }
        }
    }

    fun toggleTrackMute(track: VoiceTrackEntity) {
        updateTrack(track.copy(isMuted = !track.isMuted))
    }

    fun updateTrackPreset(track: VoiceTrackEntity, preset: String) {
        updateTrack(track.copy(presetType = preset))
    }

    fun renameVoiceTrack(track: VoiceTrackEntity, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            updateTrack(track.copy(name = trimmed))
        }
    }

    fun updateTrackGain(track: VoiceTrackEntity, gain: Float) {
        updateTrack(track.copy(gain = gain.coerceIn(0f, 1.5f)))
    }

    fun deleteVoiceTrack(track: VoiceTrackEntity) {
        val tracks = _voiceTracks.value
        if (tracks.size <= 1) return // Keep at least 1 voice track
        viewModelScope.launch {
            _segments.value.filter { it.trackId == track.id }.forEach { seg ->
                deleteSegmentFiles(seg)
            }
            repository.deleteSegmentsByTrackId(track.id)
            repository.deleteTrackById(track.id)
            if (_activeTrackId.value == track.id) {
                val fallback = tracks.firstOrNull { it.id != track.id }
                _activeTrackId.value = fallback?.id
                _selectedPreset.value = fallback?.presetType ?: "Normal"
            }
        }
    }

    fun syncProjectDurationFromPlayer(playerDurationMs: Long) {
        if (playerDurationMs <= 0L) return
        val proj = _currentProject.value ?: return
        if (kotlin.math.abs(proj.durationMs - playerDurationMs) > 250L) {
            viewModelScope.launch {
                val updated = proj.copy(durationMs = playerDurationMs)
                repository.updateProject(updated)
                _currentProject.value = updated
                extractVisualMedia(updated)
            }
        } else if (_filmstripFrames.value.isEmpty() && lastExtractedKey.isEmpty()) {
            extractVisualMedia(proj)
        }
    }

    private fun extractVisualMedia(proj: DubProjectEntity) {
        val key = "${proj.id}_${proj.videoUri}_${proj.durationMs}"
        if (key == lastExtractedKey || proj.durationMs <= 0L) return
        lastExtractedKey = key

        mediaExtractJob?.cancel()
        mediaExtractJob = viewModelScope.launch {
            _isLoadingMedia.value = true
            try {
                val ctx = getApplication<Application>().applicationContext
                val uri = Uri.parse(proj.videoUri)
                val durationSec = (proj.durationMs / 1000L).coerceAtLeast(1L)
                val frameCount = (durationSec / 2L).toInt().coerceIn(8, 36)
                val barCount = (durationSec * 2L).toInt().coerceIn(48, 220)

                val frames = VideoMediaUtils.extractFilmstripFrames(ctx, uri, proj.durationMs, frameCount)
                _filmstripFrames.value = frames

                val waveform = VideoMediaUtils.extractOriginalWaveform(ctx, uri, proj.durationMs, barCount)
                _originalWaveform.value = waveform
            } finally {
                _isLoadingMedia.value = false
            }
        }
    }

    fun updateProjectSettings(
        offsetMs: Int? = null,
        rollback: Boolean? = null,
        ducking: Boolean? = null,
        originalVolume: Float? = null,
        isOriginalMuted: Boolean? = null
    ) {
        val proj = _currentProject.value ?: return
        viewModelScope.launch {
            val updated = proj.copy(
                offsetMs = offsetMs ?: proj.offsetMs,
                rollbackOnPause = rollback ?: proj.rollbackOnPause,
                duckingEnabled = ducking ?: proj.duckingEnabled,
                originalVolume = (originalVolume ?: proj.originalVolume).coerceIn(0f, 1f),
                isOriginalMuted = isOriginalMuted ?: proj.isOriginalMuted
            )
            repository.updateProject(updated)
            _currentProject.value = updated
        }
    }

    fun toggleOriginalMute() {
        val proj = _currentProject.value ?: return
        val nextMuted = !proj.isOriginalMuted
        val nextVol = if (!nextMuted && proj.originalVolume <= 0.01f) 0.8f else proj.originalVolume
        updateProjectSettings(isOriginalMuted = nextMuted, originalVolume = nextVol)
    }

    fun setPlaybackPosition(posMs: Long, fromPlayer: Boolean = false) {
        val proj = _currentProject.value
        val videoDuration = _projectDurationMs.value.takeIf { it > 0L } ?: (proj?.durationMs ?: 0L)
        val maxTimeline = videoDuration + 5000L
        val clampedPos = posMs.coerceIn(0L, max(maxTimeline, 1000L))
        _currentPlaybackPositionMs.value = clampedPos

        when (_studioState.value) {
            StudioState.PREVIEW -> {
                val syncResult = voiceoverPlayer.sync(
                    positionMs = clampedPos,
                    segments = _segments.value,
                    tracks = _voiceTracks.value,
                    isPlaying = true,
                    offsetMs = proj?.offsetMs ?: 0,
                    playbackSpeed = _playbackSpeed.value,
                    videoDurationMs = videoDuration,
                    excludeTrackId = null,
                    isMicSpeechActive = false
                )
                _activePlayingSegmentIds.value = syncResult.soundingSegmentIds
                _isDuckingActive.value = syncResult.isVoiceSounding
            }
            StudioState.RECORDING -> {
                val recTrackId = _activeRecordingTrackId.value ?: _activeTrackId.value
                val micSpeaking = !_isMicMuted.value && (isSpeechDetected.value || micLevel.value > 0.22f)
                val syncResult = voiceoverPlayer.sync(
                    positionMs = clampedPos,
                    segments = _segments.value,
                    tracks = _voiceTracks.value,
                    isPlaying = true,
                    offsetMs = proj?.offsetMs ?: 0,
                    playbackSpeed = _playbackSpeed.value,
                    videoDurationMs = videoDuration,
                    excludeTrackId = recTrackId,
                    isMicSpeechActive = micSpeaking
                )
                _activePlayingSegmentIds.value = syncResult.soundingSegmentIds
                _isDuckingActive.value = syncResult.isVoiceSounding
            }
            else -> {
                _activePlayingSegmentIds.value = emptySet()
                _isDuckingActive.value = false
            }
        }

        // Auto-stop recording / preview exactly when reaching dynamic project end
        if (fromPlayer && videoDuration > 0L && clampedPos >= videoDuration) {
            if (_studioState.value == StudioState.RECORDING) {
                finalizeRecording(targetEndMs = videoDuration, targetState = StudioState.ENDED)
            } else if (_studioState.value == StudioState.PREVIEW) {
                voiceoverPlayer.stop()
                _activePlayingSegmentIds.value = emptySet()
                _isDuckingActive.value = false
                _studioState.value = StudioState.ENDED
            }
        }
    }

    fun onPlayerEnded() {
        val videoDuration = _projectDurationMs.value.takeIf { it > 0L }
            ?: (_currentProject.value?.durationMs ?: _currentPlaybackPositionMs.value)
        when (_studioState.value) {
            StudioState.RECORDING -> {
                _currentPlaybackPositionMs.value = videoDuration
                finalizeRecording(targetEndMs = videoDuration, targetState = StudioState.ENDED)
            }
            StudioState.PREVIEW -> {
                voiceoverPlayer.stop()
                _activePlayingSegmentIds.value = emptySet()
                _isDuckingActive.value = false
                _currentPlaybackPositionMs.value = videoDuration
                _studioState.value = StudioState.ENDED
            }
            else -> {}
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed.coerceIn(0.5f, 2.0f)
    }

    fun setMicMuted(muted: SplicedMicState = SplicedMicState.TOGGLE) {
        val newMuted = when (muted) {
            SplicedMicState.TOGGLE -> !_isMicMuted.value
            SplicedMicState.MUTED -> true
            SplicedMicState.UNMUTED -> false
        }
        _isMicMuted.value = newMuted
        audioRecorder.setMuted(newMuted)
    }

    enum class SplicedMicState { TOGGLE, MUTED, UNMUTED }

    fun setSelectedPreset(preset: String) {
        _selectedPreset.value = preset
        val activeId = _activeTrackId.value ?: return
        val activeTrack = _voiceTracks.value.firstOrNull { it.id == activeId } ?: return
        updateTrackPreset(activeTrack, preset)
    }

    fun togglePreviewMode() {
        if (_studioState.value == StudioState.PREVIEW) {
            voiceoverPlayer.stop()
            _activePlayingSegmentIds.value = emptySet()
            _isDuckingActive.value = false
            _studioState.value = StudioState.IDLE
            startMicMonitoring()
        } else {
            countdownJob?.cancel()
            viewModelScope.launch {
                if (_studioState.value == StudioState.RECORDING) {
                    finalizeRecording(targetEndMs = _currentPlaybackPositionMs.value, targetState = StudioState.IDLE)
                }
                audioRecorder.stopMonitoring()
                val proj = _currentProject.value
                val effectiveDur = _projectDurationMs.value.takeIf { it > 0L } ?: (proj?.durationMs ?: 0L)
                if (effectiveDur > 0L && _currentPlaybackPositionMs.value >= effectiveDur) {
                    _currentPlaybackPositionMs.value = 0L
                }
                _studioState.value = StudioState.PREVIEW
            }
        }
    }

    fun playFromSegment(segment: DubSegmentEntity) {
        _selectedSegment.value = segment
        _currentPlaybackPositionMs.value = segment.startTimeMs
        countdownJob?.cancel()
        viewModelScope.launch {
            if (_studioState.value == StudioState.RECORDING) {
                finalizeRecording(targetEndMs = _currentPlaybackPositionMs.value, targetState = StudioState.IDLE)
            }
            audioRecorder.stopMonitoring()
            _studioState.value = StudioState.PREVIEW
        }
    }

    fun rerecordSegment(segment: DubSegmentEntity) {
        _selectedSegment.value = segment
        _activeTrackId.value = segment.trackId
        pendingReplaceSegmentId = segment.id
        pendingRecordingTrackId = segment.trackId
        _currentPlaybackPositionMs.value = segment.startTimeMs
        voiceoverPlayer.stop()
        _activePlayingSegmentIds.value = emptySet()
        startCountdownAndRecord(_usePreRoll.value)
    }

    fun startCountdownAndRecord(useCountdown: Boolean) {
        val proj = _currentProject.value ?: return
        if (_studioState.value == StudioState.RECORDING || _studioState.value == StudioState.COUNTDOWN) return

        voiceoverPlayer.stop()
        _activePlayingSegmentIds.value = emptySet()

        val effectiveDur = _projectDurationMs.value.takeIf { it > 0L } ?: proj.durationMs
        if (effectiveDur > 0L && _currentPlaybackPositionMs.value >= effectiveDur) {
            _currentPlaybackPositionMs.value = 0L
        }

        // Capture target active track at the moment record is pressed
        val targetTrackId = pendingRecordingTrackId ?: _activeTrackId.value ?: _voiceTracks.value.firstOrNull()?.id
        pendingRecordingTrackId = targetTrackId

        countdownJob?.cancel()
        if (useCountdown) {
            _studioState.value = StudioState.COUNTDOWN
            countdownJob = viewModelScope.launch {
                for (i in 3 downTo 1) {
                    _countdownValue.value = i
                    delay(1000)
                }
                startActualRecording()
            }
        } else {
            viewModelScope.launch {
                startActualRecording()
            }
        }
    }

    private suspend fun startActualRecording() {
        val proj = _currentProject.value ?: return
        val targetTrackId = pendingRecordingTrackId ?: _activeTrackId.value ?: _voiceTracks.value.firstOrNull()?.id ?: 0L
        val targetTrack = _voiceTracks.value.firstOrNull { it.id == targetTrackId }
        val effectivePreset = targetTrack?.presetType ?: _selectedPreset.value

        val context = getApplication<Application>().applicationContext
        val outputDir = File(context.filesDir, "dubs_${proj.id}")
        if (!outputDir.exists()) outputDir.mkdirs()

        val audioFile = File(outputDir, "dub_t${targetTrackId}_${System.currentTimeMillis()}.wav")
        activeRecordingStartTime = _currentPlaybackPositionMs.value

        val success = audioRecorder.startRecording(audioFile, effectivePreset)
        if (success) {
            _activeRecordingTrackId.value = targetTrackId
            _activeRecordingStartMs.value = activeRecordingStartTime
            _studioState.value = StudioState.RECORDING
        } else {
            pendingReplaceSegmentId = null
            pendingRecordingTrackId = null
            _activeRecordingTrackId.value = null
            _activeRecordingStartMs.value = null
            _studioState.value = StudioState.IDLE
            startMicMonitoring()
        }
    }

    fun pauseRecording() {
        if (_studioState.value == StudioState.COUNTDOWN) {
            countdownJob?.cancel()
            pendingRecordingTrackId = null
            _studioState.value = StudioState.PAUSED
            startMicMonitoring()
            return
        }
        if (_studioState.value == StudioState.RECORDING) {
            val endPos = _currentPlaybackPositionMs.value
            val proj = _currentProject.value
            val rollbackTarget = if (proj != null && proj.rollbackOnPause) {
                (endPos - 2000L).coerceAtLeast(0L)
            } else {
                endPos
            }
            finalizeRecording(targetEndMs = endPos, targetState = StudioState.PAUSED, seekAfter = rollbackTarget)
        } else if (_studioState.value == StudioState.PREVIEW) {
            voiceoverPlayer.stop()
            _activePlayingSegmentIds.value = emptySet()
            _isDuckingActive.value = false
            _studioState.value = StudioState.PAUSED
            startMicMonitoring()
        }
    }

    fun stopRecording() {
        countdownJob?.cancel()
        when (_studioState.value) {
            StudioState.RECORDING -> {
                finalizeRecording(targetEndMs = _currentPlaybackPositionMs.value, targetState = StudioState.IDLE)
            }
            StudioState.PREVIEW -> {
                voiceoverPlayer.stop()
                _activePlayingSegmentIds.value = emptySet()
                _isDuckingActive.value = false
                _studioState.value = StudioState.IDLE
                startMicMonitoring()
            }
            StudioState.COUNTDOWN, StudioState.PAUSED, StudioState.ENDED -> {
                pendingReplaceSegmentId = null
                pendingRecordingTrackId = null
                _activeRecordingTrackId.value = null
                _activeRecordingStartMs.value = null
                _studioState.value = StudioState.IDLE
                startMicMonitoring()
            }
            StudioState.IDLE -> {}
        }
    }

    private fun finalizeRecording(
        targetEndMs: Long,
        targetState: StudioState,
        seekAfter: Long? = null
    ) {
        val proj = _currentProject.value
        val startMs = activeRecordingStartTime
        val replaceId = pendingReplaceSegmentId
        val targetTrackId = _activeRecordingTrackId.value ?: pendingRecordingTrackId ?: _activeTrackId.value ?: _voiceTracks.value.firstOrNull()?.id ?: 0L
        val targetPreset = _voiceTracks.value.firstOrNull { it.id == targetTrackId }?.presetType ?: _selectedPreset.value

        pendingReplaceSegmentId = null
        pendingRecordingTrackId = null
        _activeRecordingStartMs.value = null
        _activeRecordingTrackId.value = null
        voiceoverPlayer.stop()
        _activePlayingSegmentIds.value = emptySet()
        _studioState.value = targetState
        _isDuckingActive.value = false

        viewModelScope.launch {
            val result = audioRecorder.stopRecordingAndFinalize()
            if (proj != null && result != null) {
                val computedEnd = max(targetEndMs, startMs + result.actualDurationMs)
                val effectiveDur = _projectDurationMs.value.takeIf { it > 0L } ?: proj.durationMs
                val finalEnd = if (effectiveDur > 0L) computedEnd.coerceAtMost(effectiveDur + 5000L) else computedEnd
                val safeEnd = max(finalEnd, startMs + 100L)

                if (replaceId != null) {
                    repository.deleteSegmentById(replaceId)
                }

                val rawDurMs = max(200L, safeEnd - startMs)
                val segment = DubSegmentEntity(
                    projectId = proj.id,
                    trackId = targetTrackId,
                    startTimeMs = startMs,
                    endTimeMs = startMs + rawDurMs,
                    trimStartMs = 0L,
                    rawStartMs = startMs,
                    rawDurationMs = rawDurMs,
                    trimStartOffsetMs = 0L,
                    trimEndOffsetMs = 0L,
                    audioFilePath = result.file.absolutePath,
                    presetType = targetPreset,
                    isMuted = false,
                    gain = 1.0f,
                    waveform = VideoMediaUtils.encodeWaveform(result.waveformPeaks)
                )
                repository.insertSegment(segment)
            }
            if (seekAfter != null) {
                _currentPlaybackPositionMs.value = seekAfter
            }
            startMicMonitoring()
        }
    }

    fun toggleSegmentMute(segment: DubSegmentEntity) {
        viewModelScope.launch {
            val updated = segment.copy(isMuted = !segment.isMuted)
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
        }
    }

    fun updateSegmentGain(segment: DubSegmentEntity, gain: Float) {
        viewModelScope.launch {
            val updated = segment.copy(gain = gain.coerceIn(0f, 1.5f))
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
        }
    }

    /**
     * Non-destructive trim/extend clamped strictly to physical raw WAV bounds,
     * minimum 200ms segment length, and neighboring segments on the same track.
     */
    fun trimSegment(segment: DubSegmentEntity, newStartMs: Long, newEndMs: Long) {
        val rawStart = segment.effectiveRawStartMs()
        val rawDur = segment.effectiveRawDurationMs()
        val rawEnd = rawStart + rawDur
        val minDur = 200L

        val sameTrackOthers = _segments.value.filter { it.trackId == segment.trackId && it.id != segment.id }
        val prevLimit = sameTrackOthers
            .filter { it.endTimeMs <= segment.startTimeMs + 5L }
            .maxOfOrNull { it.endTimeMs } ?: 0L
        val nextLimit = sameTrackOthers
            .filter { it.startTimeMs >= segment.endTimeMs - 5L }
            .minOfOrNull { it.startTimeMs } ?: Long.MAX_VALUE

        val allowedMinStart = max(rawStart, prevLimit)
        val allowedMaxEnd = minOf(rawEnd, nextLimit)

        var clampedStart = newStartMs.coerceIn(allowedMinStart, (allowedMaxEnd - minDur).coerceAtLeast(allowedMinStart))
        var clampedEnd = newEndMs.coerceIn(clampedStart + minDur, max(clampedStart + minDur, allowedMaxEnd))
        // Ensure bounds stay strictly inside raw recording
        clampedStart = clampedStart.coerceIn(rawStart, rawEnd - minDur)
        clampedEnd = clampedEnd.coerceIn(clampedStart + minDur, rawEnd)

        val newTrimStartOffset = (clampedStart - rawStart).coerceAtLeast(0L)
        val newTrimEndOffset = (rawEnd - clampedEnd).coerceAtLeast(0L)

        viewModelScope.launch {
            val updated = segment.copy(
                startTimeMs = clampedStart,
                endTimeMs = clampedEnd,
                trimStartMs = newTrimStartOffset,
                rawStartMs = rawStart,
                rawDurationMs = rawDur,
                trimStartOffsetMs = newTrimStartOffset,
                trimEndOffsetMs = newTrimEndOffset
            )
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
        }
    }

    /**
     * Moves a segment horizontally along its track without changing its trimmed duration or internal trim offsets,
     * clamped >= 0 and prevented from overlapping neighboring segments on the same track.
     */
    fun moveSegment(segment: DubSegmentEntity, targetStartMs: Long) {
        val visibleDur = max(200L, segment.endTimeMs - segment.startTimeMs)
        val sameTrackOthers = _segments.value.filter { it.trackId == segment.trackId && it.id != segment.id }
        val prevLimit = sameTrackOthers
            .filter { it.endTimeMs <= segment.startTimeMs + 5L }
            .maxOfOrNull { it.endTimeMs } ?: 0L
        val nextLimit = sameTrackOthers
            .filter { it.startTimeMs >= segment.endTimeMs - 5L }
            .minOfOrNull { it.startTimeMs } ?: Long.MAX_VALUE

        val minAllowedStart = prevLimit.coerceAtLeast(0L)
        val maxAllowedStart = if (nextLimit == Long.MAX_VALUE) Long.MAX_VALUE else max(minAllowedStart, nextLimit - visibleDur)
        val newStart = targetStartMs.coerceIn(minAllowedStart, maxAllowedStart)
        val trimHead = segment.effectiveTrimStartOffsetMs()
        val rawDur = segment.effectiveRawDurationMs()
        val newRawStart = (newStart - trimHead).coerceAtLeast(0L)

        viewModelScope.launch {
            val updated = segment.copy(
                startTimeMs = newStart,
                endTimeMs = newStart + visibleDur,
                rawStartMs = newRawStart,
                rawDurationMs = rawDur,
                trimStartOffsetMs = trimHead,
                trimStartMs = trimHead
            )
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
        }
    }

    fun updateSegmentFades(segment: DubSegmentEntity, fadeInMs: Long, fadeOutMs: Long) {
        val maxFade = max(0L, (segment.endTimeMs - segment.startTimeMs) / 2L)
        val safeIn = fadeInMs.coerceIn(0L, minOf(5000L, maxFade))
        val safeOut = fadeOutMs.coerceIn(0L, minOf(5000L, maxFade))
        viewModelScope.launch {
            val updated = segment.copy(fadeInMs = safeIn, fadeOutMs = safeOut)
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
        }
    }

    private fun deleteSegmentFiles(seg: DubSegmentEntity) {
        setOf(seg.audioFilePath, seg.originalAudioFilePath, seg.processedAudioFilePath)
            .filter { it.isNotBlank() }
            .forEach { path ->
                try {
                    val f = File(path)
                    if (f.exists()) f.delete()
                } catch (_: Exception) {
                }
            }
    }

    fun deleteSegment(segmentId: Long) {
        viewModelScope.launch {
            val seg = _segments.value.firstOrNull { it.id == segmentId }
            if (seg != null) {
                deleteSegmentFiles(seg)
            }
            repository.deleteSegmentById(segmentId)
            if (_selectedSegment.value?.id == segmentId) {
                _selectedSegment.value = null
            }
        }
    }

    /**
     * Runs 100% offline async batch processing (RNNoise native or Fallback DSP + studio EQ/compressor presets)
     * strictly against the untouched original WAV file. Saves result beside original for instant A/B toggle.
     */
    fun processVoiceSegment(segment: DubSegmentEntity, config: VoiceProcessConfig) {
        if (_voiceProcessingState.value.isRunning) {
            voiceProcessingJob?.cancel()
        }
        val lang = _currentLanguage.value
        val originalPath = segment.effectiveOriginalAudioPath()
        val originalWf = segment.effectiveOriginalWaveform()
        val originalFile = File(originalPath)

        voiceProcessingJob = viewModelScope.launch {
            _voiceProcessingState.value = VoiceProcessingUiState(
                segmentId = segment.id,
                isRunning = true,
                progress = 0.02f,
                engineStatus = VoiceProcessor.currentEngineStatus(getApplication()),
                error = null
            )
            try {
                val result = VoiceProcessor.processClip(
                    context = getApplication<Application>().applicationContext,
                    segmentId = segment.id,
                    sourceOriginalFile = originalFile,
                    config = config,
                    onProgress = { progress, engine ->
                        _voiceProcessingState.value = VoiceProcessingUiState(
                            segmentId = segment.id,
                            isRunning = true,
                            progress = progress.coerceIn(0f, 1f),
                            engineStatus = engine,
                            error = null
                        )
                    }
                )
                val encodedWf = VideoMediaUtils.encodeWaveform(result.waveformPeaks)
                val oldProcessed = segment.processedAudioFilePath
                val latest = _segments.value.firstOrNull { it.id == segment.id } ?: segment
                val updated = latest.copy(
                    originalAudioFilePath = originalPath,
                    originalWaveform = originalWf,
                    processedAudioFilePath = result.outputFile.absolutePath,
                    processedWaveform = encodedWf,
                    audioFilePath = result.outputFile.absolutePath,
                    waveform = encodedWf,
                    denoiseEnabled = !config.bypass,
                    voicePreset = config.presetId ?: "custom",
                    presetIntensity = config.dryWetMix,
                    isProcessedActive = true,
                    processingEngine = result.engineUsed.badgeText
                )
                repository.updateSegment(updated)
                if (_selectedSegment.value?.id == segment.id) {
                    _selectedSegment.value = updated
                }
                if (oldProcessed.isNotBlank() && oldProcessed != result.outputFile.absolutePath && oldProcessed != originalPath) {
                    try {
                        val oldFile = File(oldProcessed)
                        if (oldFile.exists()) oldFile.delete()
                    } catch (_: Exception) {
                    }
                }
                _voiceProcessingState.value = VoiceProcessingUiState(
                    segmentId = segment.id,
                    isRunning = false,
                    progress = 1f,
                    engineStatus = result.engineUsed,
                    error = null
                )
                _toastMessage.value = "${Strings.get("vp_done", lang)} (${result.engineUsed.badgeText})"
            } catch (_: CancellationException) {
                _voiceProcessingState.value = VoiceProcessingUiState(
                    segmentId = null,
                    isRunning = false,
                    progress = 0f,
                    engineStatus = VoiceProcessor.currentEngineStatus(getApplication()),
                    error = null
                )
                _toastMessage.value = Strings.get("vp_cancelled", lang)
            } catch (e: Exception) {
                _voiceProcessingState.value = VoiceProcessingUiState(
                    segmentId = segment.id,
                    isRunning = false,
                    progress = 0f,
                    engineStatus = VoiceProcessor.currentEngineStatus(getApplication()),
                    error = e.message ?: Strings.get("vp_error", lang)
                )
                _toastMessage.value = "${Strings.get("vp_error", lang)}: ${e.message ?: ""}"
            }
        }
    }

    fun cancelVoiceProcessing() {
        voiceProcessingJob?.cancel()
        voiceProcessingJob = null
    }

    /** Instant non-destructive A/B toggle ("До" / "После") without re-rendering audio. */
    fun toggleSegmentProcessedAB(segment: DubSegmentEntity, useProcessed: Boolean) {
        if (useProcessed && !segment.hasProcessedVersion()) return
        viewModelScope.launch {
            val latest = _segments.value.firstOrNull { it.id == segment.id } ?: segment
            val origPath = latest.effectiveOriginalAudioPath()
            val origWf = latest.effectiveOriginalWaveform()
            val targetPath = if (useProcessed && latest.processedAudioFilePath.isNotBlank()) latest.processedAudioFilePath else origPath
            val targetWf = if (useProcessed && latest.processedWaveform.isNotBlank()) latest.processedWaveform else origWf
            val updated = latest.copy(
                originalAudioFilePath = origPath,
                originalWaveform = origWf,
                audioFilePath = targetPath,
                waveform = targetWf,
                isProcessedActive = useProcessed
            )
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
        }
    }

    /** Restores untouched original WAV and removes processed file. */
    fun resetSegmentProcessing(segment: DubSegmentEntity) {
        viewModelScope.launch {
            val latest = _segments.value.firstOrNull { it.id == segment.id } ?: segment
            val origPath = latest.effectiveOriginalAudioPath()
            val origWf = latest.effectiveOriginalWaveform()
            val procPath = latest.processedAudioFilePath
            val updated = latest.copy(
                originalAudioFilePath = origPath,
                originalWaveform = origWf,
                processedAudioFilePath = "",
                processedWaveform = "",
                audioFilePath = origPath,
                waveform = origWf,
                denoiseEnabled = false,
                voicePreset = "original",
                isProcessedActive = false,
                processingEngine = ""
            )
            repository.updateSegment(updated)
            if (_selectedSegment.value?.id == segment.id) {
                _selectedSegment.value = updated
            }
            if (procPath.isNotBlank() && procPath != origPath) {
                try {
                    val f = File(procPath)
                    if (f.exists()) f.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun refreshRvcModels(clearFeedback: Boolean = false) {
        val inv = rvcConverter.scanModels()
        _voiceProcessingState.update {
            it.copy(engineStatus = VoiceProcessor.currentEngineStatus(getApplication()))
        }
        _rvcState.update {
            it.copy(
                inventory = inv,
                error = if (clearFeedback) null else it.error,
                lastImportMessage = if (clearFeedback) null else it.lastImportMessage
            )
        }
    }

    fun reportRvcImportError(message: String) {
        _rvcState.update {
            it.copy(
                isImportingModel = false,
                importStatusText = null,
                lastImportMessage = null,
                error = message
            )
        }
        _toastMessage.value = message
    }

    fun importRvcModel(uri: Uri) = importRvcModels(listOf(uri))

    fun importRvcModels(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val lang = _currentLanguage.value
        viewModelScope.launch {
            _rvcState.update {
                it.copy(
                    isImportingModel = true,
                    importStatusText = Strings.get("rvc_importing", lang),
                    lastImportMessage = null,
                    error = null
                )
            }
            val allImported = mutableListOf<RvcModelInfo>()
            val errors = mutableListOf<String>()
            try {
                val appCtx = getApplication<Application>().applicationContext
                for ((idx, uri) in uris.withIndex()) {
                    try {
                        val importedList = RvcModelStore.importModelOrArchiveFromUri(
                            context = appCtx,
                            uri = uri,
                            lang = lang,
                            onProgress = { fileName, _ ->
                                val prefix = if (uris.size > 1) "(${idx + 1}/${uris.size}) " else ""
                                _rvcState.update {
                                    it.copy(
                                        isImportingModel = true,
                                        importStatusText = "$prefix${Strings.get("rvc_unpacking_status", lang)}: $fileName"
                                    )
                                }
                            }
                        )
                        allImported.addAll(importedList)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors.add(e.message ?: Strings.get("rvc_error_prefix", lang))
                    }
                }

                val inv = rvcConverter.scanModels()
                _voiceProcessingState.update {
                    it.copy(engineStatus = VoiceProcessor.currentEngineStatus(getApplication()))
                }

                val summary = if (allImported.isNotEmpty()) {
                    buildImportSummaryMessage(allImported, inv, lang)
                } else {
                    null
                }
                val errorText = errors.distinct().joinToString("\n").ifBlank { null }

                _rvcState.update {
                    it.copy(
                        inventory = inv,
                        isImportingModel = false,
                        importStatusText = null,
                        lastImportMessage = summary,
                        error = errorText
                    )
                }
                _toastMessage.value = summary ?: errorText
            } catch (e: CancellationException) {
                _rvcState.update {
                    it.copy(
                        isImportingModel = false,
                        importStatusText = null
                    )
                }
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: Strings.get("rvc_error_prefix", lang)
                _rvcState.update {
                    it.copy(
                        isImportingModel = false,
                        importStatusText = null,
                        error = msg
                    )
                }
                _toastMessage.value = msg
            }
        }
    }

    private fun buildImportSummaryMessage(
        imported: List<RvcModelInfo>,
        inv: com.example.audio.RvcModelInventory,
        lang: String
    ): String {
        val dtlnCount = imported.count { it.kind == RvcModelKind.DTLN }
        val names = imported.map { it.file.name }.distinct()
        return when {
            dtlnCount > 0 && inv.hasDtln && imported.size == dtlnCount -> {
                "${Strings.get("rvc_import_success_dtln", lang)} (${names.joinToString(", ")})"
            }
            dtlnCount > 0 && !inv.hasDtln && imported.size == dtlnCount -> {
                "${Strings.get("rvc_import_success_dtln_partial", lang)} (${names.joinToString(", ")})"
            }
            imported.size == 1 -> {
                "${Strings.get("rvc_model_imported", lang)}: ${imported.first().file.name}"
            }
            else -> {
                "${Strings.get("rvc_models_unpacked", lang)}: ${imported.size} (${names.take(4).joinToString(", ")})"
            }
        }
    }

    fun deleteRvcVoiceModel(model: RvcModelInfo) {
        viewModelScope.launch {
            RvcModelStore.deleteVoiceModel(model)
            val inv = rvcConverter.scanModels()
            _rvcState.value = _rvcState.value.copy(inventory = inv)
        }
    }

    fun convertSegmentVoiceRvc(
        segment: DubSegmentEntity,
        voiceModel: RvcModelInfo,
        pitchShiftSemitones: Int,
        chunkDurationSec: Float = 4.0f,
        matchLoudness: Boolean = true,
        preferNnapi: Boolean = false
    ) {
        val lang = _currentLanguage.value
        val encoder = _rvcState.value.inventory.encoder ?: rvcConverter.scanModels().encoder
        if (encoder == null) {
            val msg = Strings.get("rvc_encoder_missing", lang)
            _rvcState.value = _rvcState.value.copy(error = msg)
            _toastMessage.value = msg
            return
        }

        if (_rvcState.value.isRunning) {
            rvcJob?.cancel()
        }
        val originalPath = segment.effectiveOriginalAudioPath()
        val originalWf = segment.effectiveOriginalWaveform()
        val originalFile = File(originalPath)
        val rmvpeFile = _rvcState.value.inventory.rmvpe?.file

        rvcJob = viewModelScope.launch {
            _rvcState.value = _rvcState.value.copy(
                segmentId = segment.id,
                isRunning = true,
                progress = 0.02f,
                stage = RvcStage.PREPARING,
                chunkIndex = 0,
                totalChunks = 0,
                usedRmvpe = rmvpeFile != null,
                error = null
            )
            try {
                val result = rvcConverter.convertSegmentAudio(
                    segmentId = segment.id,
                    sourceOriginalWav = originalFile,
                    config = RvcConversionConfig(
                        voiceModelFile = voiceModel.file,
                        encoderModelFile = encoder.file,
                        rmvpeModelFile = rmvpeFile,
                        pitchShiftSemitones = pitchShiftSemitones.coerceIn(-12, 12),
                        chunkDurationSec = chunkDurationSec.coerceIn(3.0f, 5.0f),
                        overlapMs = 200,
                        matchLoudness = matchLoudness,
                        preferHardwareAccel = preferNnapi
                    ),
                    onProgress = { p ->
                        _rvcState.value = _rvcState.value.copy(
                            segmentId = segment.id,
                            isRunning = true,
                            progress = p.progress.coerceIn(0f, 1f),
                            stage = p.stage,
                            chunkIndex = p.chunkIndex,
                            totalChunks = p.totalChunks,
                            usedRmvpe = p.usedRmvpe,
                            error = null
                        )
                    }
                )
                val encodedWf = VideoMediaUtils.encodeWaveform(result.waveformPeaks)
                val oldProcessed = segment.processedAudioFilePath
                val latest = _segments.value.firstOrNull { it.id == segment.id } ?: segment
                val engineLabel = "RVC: ${result.voiceModelName}"
                val updated = latest.copy(
                    originalAudioFilePath = originalPath,
                    originalWaveform = originalWf,
                    processedAudioFilePath = result.outputFile.absolutePath,
                    processedWaveform = encodedWf,
                    audioFilePath = result.outputFile.absolutePath,
                    waveform = encodedWf,
                    isProcessedActive = true,
                    processingEngine = engineLabel
                )
                repository.updateSegment(updated)
                if (_selectedSegment.value?.id == segment.id) {
                    _selectedSegment.value = updated
                }
                if (oldProcessed.isNotBlank() && oldProcessed != result.outputFile.absolutePath && oldProcessed != originalPath) {
                    try {
                        val oldFile = File(oldProcessed)
                        if (oldFile.exists()) oldFile.delete()
                    } catch (_: Exception) {
                    }
                }
                _rvcState.value = _rvcState.value.copy(
                    segmentId = segment.id,
                    isRunning = false,
                    progress = 1f,
                    stage = RvcStage.STITCHING,
                    usedRmvpe = result.usedRmvpe,
                    error = null
                )
                _toastMessage.value = "${Strings.get("rvc_done", lang)} (${voiceModel.displayName})"
            } catch (_: CancellationException) {
                _rvcState.value = _rvcState.value.copy(
                    segmentId = null,
                    isRunning = false,
                    progress = 0f,
                    chunkIndex = 0,
                    totalChunks = 0,
                    error = null
                )
                _toastMessage.value = Strings.get("rvc_cancelled", lang)
            } catch (e: RvcConversionException) {
                val msg = e.message
                _rvcState.value = _rvcState.value.copy(
                    segmentId = segment.id,
                    isRunning = false,
                    progress = 0f,
                    error = msg
                )
                _toastMessage.value = "${Strings.get("rvc_error_prefix", lang)}: $msg"
            } catch (e: Exception) {
                val msg = e.message ?: "unknown"
                _rvcState.value = _rvcState.value.copy(
                    segmentId = segment.id,
                    isRunning = false,
                    progress = 0f,
                    error = msg
                )
                _toastMessage.value = "${Strings.get("rvc_error_prefix", lang)}: $msg"
            }
        }
    }

    fun cancelRvcConversion() {
        rvcJob?.cancel()
        rvcJob = null
    }

    fun exportProject() {
        val proj = _currentProject.value ?: return
        val tracks = _voiceTracks.value
        val segs = _segments.value
        val vTracks = _videoTracks.value
        val vClips = _videoClips.value
        val dynamicDur = _projectDurationMs.value.takeIf { it > 0L } ?: proj.durationMs
        val lang = _currentLanguage.value
        viewModelScope.launch {
            _exportStatus.value = "${Strings.get("exporting", lang)} (0%)"
            try {
                val savedPath = MultiTrackExporter.export(
                    context = getApplication<Application>().applicationContext,
                    project = proj.copy(durationMs = dynamicDur),
                    tracks = tracks,
                    segments = segs,
                    videoTracks = vTracks,
                    videoClips = vClips,
                    onProgress = { progress ->
                        val pct = (progress * 100).toInt().coerceIn(0, 100)
                        _exportStatus.value = "${Strings.get("exporting", lang)} ($pct%)"
                    }
                )
                _exportStatus.value = "${Strings.get("exported_to", lang)}$savedPath"
            } catch (e: Exception) {
                _exportStatus.value = "${Strings.get("export_error", lang)}${e.message ?: "unknown"}"
            }
        }
    }

    fun clearExportStatus() {
        _exportStatus.value = null
    }

    // --- Offline Subtitles Module (strictly isolated from timeline & dubbing logic) ---

    fun refreshSubtitleStatus() {
        val ctx = getApplication<Application>().applicationContext
        _subtitleState.update {
            it.copy(
                selectedSourceLang = SubtitlePackManager.loadSourceLang(ctx),
                packStatus = SubtitlePackManager.getPackStatus(ctx)
            )
        }
        _legacySubPackBytes.value = SubtitlePackManager.getLegacyPackBytes(ctx)
    }

    fun checkGitHubUpdates(silent: Boolean = false) {
        if (_updateState.value.isChecking) return
        val ctx = getApplication<Application>().applicationContext
        viewModelScope.launch {
            _updateState.update {
                it.copy(
                    isChecking = true,
                    catalogError = if (silent) it.catalogError else null,
                    releaseError = if (silent) it.releaseError else null
                )
            }

            var newCatalog = _updateState.value.catalog
            var catErr: String? = null
            try {
                newCatalog = GitHubUpdateManager.fetchAndCacheCatalog(ctx)
            } catch (e: Exception) {
                if (!silent) {
                    catErr = e.message ?: "нет сети"
                }
            }

            var newRelease = _updateState.value.release
            var relErr: String? = null
            try {
                newRelease = GitHubUpdateManager.fetchLatestRelease()
            } catch (e: Exception) {
                if (!silent) {
                    relErr = e.message ?: "нет сети"
                }
            }

            val now = System.currentTimeMillis()
            if (catErr == null || relErr == null) {
                GitHubUpdateManager.saveLastCheckedMs(ctx, now)
            }

            _updateState.update {
                it.copy(
                    isChecking = false,
                    catalog = newCatalog,
                    release = newRelease,
                    lastCheckedMs = if (catErr == null || relErr == null) now else it.lastCheckedMs,
                    catalogError = catErr,
                    releaseError = relErr
                )
            }
            // Re-evaluate installed packs against updated remote catalog versions
            _subtitleState.update {
                it.copy(packStatus = SubtitlePackManager.getPackStatus(ctx))
            }
        }
    }

    fun selectSubtitleSourceLang(lang: SubtitleSourceLang) {
        val ctx = getApplication<Application>().applicationContext
        SubtitlePackManager.saveSourceLang(ctx, lang)
        _subtitleState.update {
            it.copy(
                selectedSourceLang = lang,
                detectedLang = if (lang == SubtitleSourceLang.AUTO) null else lang
            )
        }
    }

    fun downloadSubtitlePack(kind: SubtitlePackKind) {
        if (_subtitleState.value.isRunning || _subtitleState.value.isImportingPack) return
        val ctx = getApplication<Application>().applicationContext
        val lang = _currentLanguage.value
        subtitleJob?.cancel()
        subtitleJob = viewModelScope.launch {
            _subtitleState.update {
                it.copy(
                    isImportingPack = true,
                    activePackDownload = kind,
                    packImportProgress = 0.01f,
                    packImportMessage = "${kind.displayLabel}: ${Strings.get("sub_pack_downloading", lang)}",
                    stage = SubtitlePipelineStage.IMPORTING_PACK,
                    errorMessage = null,
                    warningMessage = null,
                    statusMessage = null
                )
            }
            try {
                subtitlePipeline.releaseAll()
                val installed = SubtitlePackManager.downloadPack(ctx, kind) { progress, msg ->
                    _subtitleState.update { cur ->
                        cur.copy(
                            packImportProgress = progress,
                            packImportMessage = msg
                        )
                    }
                }
                _subtitleState.update {
                    it.copy(
                        packStatus = installed,
                        isImportingPack = false,
                        activePackDownload = null,
                        packImportProgress = 1f,
                        packImportMessage = null,
                        stage = SubtitlePipelineStage.DONE,
                        errorMessage = null,
                        statusMessage = "${kind.displayLabel}: ${Strings.get("sub_pack_ready_short", lang)}"
                    )
                }
            } catch (_: CancellationException) {
                _subtitleState.update {
                    it.copy(
                        isImportingPack = false,
                        activePackDownload = null,
                        packImportProgress = 0f,
                        packImportMessage = null,
                        stage = SubtitlePipelineStage.CANCELLED,
                        statusMessage = Strings.get("sub_cancelled", lang)
                    )
                }
            } catch (e: SubtitleEngineException) {
                _subtitleState.update {
                    it.copy(
                        isImportingPack = false,
                        activePackDownload = null,
                        packImportProgress = 0f,
                        packImportMessage = null,
                        stage = SubtitlePipelineStage.ERROR,
                        packStatus = SubtitlePackManager.getPackStatus(ctx),
                        errorMessage = e.message
                    )
                }
            } catch (e: Exception) {
                _subtitleState.update {
                    it.copy(
                        isImportingPack = false,
                        activePackDownload = null,
                        packImportProgress = 0f,
                        packImportMessage = null,
                        stage = SubtitlePipelineStage.ERROR,
                        packStatus = SubtitlePackManager.getPackStatus(ctx),
                        errorMessage = "${Strings.get("sub_pack_error", lang)}: ${e.message ?: "ошибка сети"}"
                    )
                }
            }
        }
    }

    fun deleteSubtitlePack(kind: SubtitlePackKind) {
        if (_subtitleState.value.isRunning || _subtitleState.value.isImportingPack) return
        val ctx = getApplication<Application>().applicationContext
        val lang = _currentLanguage.value
        viewModelScope.launch {
            subtitlePipeline.releaseAll()
            val status = SubtitlePackManager.deletePack(ctx, kind)
            _subtitleState.update {
                it.copy(
                    packStatus = status,
                    errorMessage = null,
                    warningMessage = null,
                    statusMessage = "${kind.displayLabel}: ${Strings.get("sub_pack_deleted_short", lang)}"
                )
            }
        }
    }

    fun deleteLegacySubtitlePack() {
        if (_subtitleState.value.isRunning || _subtitleState.value.isImportingPack) return
        val ctx = getApplication<Application>().applicationContext
        val lang = _currentLanguage.value
        viewModelScope.launch {
            SubtitlePackManager.deleteLegacyPack(ctx)
            _legacySubPackBytes.value = SubtitlePackManager.getLegacyPackBytes(ctx)
            _subtitleState.update {
                it.copy(statusMessage = Strings.get("sub_legacy_deleted", lang))
            }
        }
    }

    fun selectSubtitleSourceTrack(trackId: Long) {
        _subtitleState.update { it.copy(selectedSourceTrackId = trackId) }
    }

    fun runSubtitleStt() {
        val proj = _currentProject.value ?: return
        if (_subtitleState.value.isRunning) return
        val sourceTrackId = _subtitleState.value.selectedSourceTrackId
        val trackSegs = if (sourceTrackId != 0L) _segments.value.filter { it.trackId == sourceTrackId } else emptyList()
        val durationMs = _projectDurationMs.value.takeIf { it > 0L } ?: proj.durationMs
        val lang = _currentLanguage.value

        subtitleJob?.cancel()
        subtitleJob = viewModelScope.launch {
            _subtitleState.update {
                it.copy(
                    isRunning = true,
                    progress = 0.02f,
                    stepIndex = 1,
                    totalSteps = 1,
                    errorMessage = null,
                    warningMessage = null,
                    statusMessage = Strings.get("sub_btn_recognize", lang)
                )
            }
            try {
                val srcLang = _subtitleState.value.selectedSourceLang
                subtitlePipeline.runSttOnly(
                    projectId = proj.id,
                    videoUriString = proj.videoUri,
                    trackId = sourceTrackId,
                    trackSegments = trackSegs,
                    durationMs = durationMs,
                    sourceLang = srcLang,
                    onUpdate = { u ->
                        _subtitleState.update { cur ->
                            cur.copy(
                                stage = u.stage,
                                progress = u.progress,
                                stepIndex = u.stepIndex,
                                totalSteps = u.totalSteps,
                                statusMessage = u.statusMessage,
                                warningMessage = u.warningMessage ?: cur.warningMessage,
                                detectedLang = u.detectedLang ?: cur.detectedLang,
                                isSttLoaded = u.isSttLoaded,
                                isTranslatorLoaded = u.isTranslatorLoaded,
                                cues = u.cues ?: cur.cues
                            )
                        }
                    }
                )
                _subtitleState.update { it.copy(isRunning = false, isSttLoaded = false, isTranslatorLoaded = false) }
            } catch (_: CancellationException) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.CANCELLED,
                        progress = 0f,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        statusMessage = Strings.get("sub_cancelled", lang)
                    )
                }
            } catch (e: SubtitleEngineException) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.ERROR,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        errorMessage = e.message
                    )
                }
            } catch (e: Exception) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.ERROR,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        errorMessage = e.message ?: "Ошибка распознавания речи"
                    )
                }
            }
        }
    }

    fun runSubtitleTranslate() {
        val proj = _currentProject.value ?: return
        if (_subtitleState.value.isRunning) return
        val existing = _subtitleState.value.cues
        if (existing.isEmpty()) {
            _subtitleState.update { it.copy(errorMessage = "Нет строк для перевода. Сначала распознайте речь, импортируйте SRT или нажмите «+ Строка».") }
            return
        }
        val lang = _currentLanguage.value

        subtitleJob?.cancel()
        subtitleJob = viewModelScope.launch {
            _subtitleState.update {
                it.copy(
                    isRunning = true,
                    progress = 0.02f,
                    stepIndex = 1,
                    totalSteps = 1,
                    errorMessage = null,
                    warningMessage = null,
                    statusMessage = Strings.get("sub_btn_translate", lang)
                )
            }
            try {
                val trLang = if (_subtitleState.value.selectedSourceLang == SubtitleSourceLang.AUTO) {
                    _subtitleState.value.detectedLang ?: SubtitleSourceLang.AUTO
                } else {
                    _subtitleState.value.selectedSourceLang
                }
                subtitlePipeline.runTranslateOnly(
                    projectId = proj.id,
                    existingCues = existing,
                    sourceLang = trLang,
                    onUpdate = { u ->
                        _subtitleState.update { cur ->
                            cur.copy(
                                stage = u.stage,
                                progress = u.progress,
                                stepIndex = u.stepIndex,
                                totalSteps = u.totalSteps,
                                statusMessage = u.statusMessage,
                                warningMessage = u.warningMessage,
                                detectedLang = u.detectedLang ?: cur.detectedLang,
                                isSttLoaded = u.isSttLoaded,
                                isTranslatorLoaded = u.isTranslatorLoaded,
                                cues = u.cues ?: cur.cues
                            )
                        }
                    }
                )
                _subtitleState.update { it.copy(isRunning = false, isSttLoaded = false, isTranslatorLoaded = false) }
            } catch (_: CancellationException) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.CANCELLED,
                        progress = 0f,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        statusMessage = Strings.get("sub_cancelled", lang)
                    )
                }
            } catch (e: SubtitleEngineException) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.ERROR,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        errorMessage = e.message
                    )
                }
            } catch (e: Exception) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.ERROR,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        errorMessage = e.message ?: "Ошибка перевода"
                    )
                }
            }
        }
    }

    fun runSubtitleBothSteps() {
        val proj = _currentProject.value ?: return
        if (_subtitleState.value.isRunning) return
        val sourceTrackId = _subtitleState.value.selectedSourceTrackId
        val trackSegs = if (sourceTrackId != 0L) _segments.value.filter { it.trackId == sourceTrackId } else emptyList()
        val durationMs = _projectDurationMs.value.takeIf { it > 0L } ?: proj.durationMs
        val lang = _currentLanguage.value

        subtitleJob?.cancel()
        subtitleJob = viewModelScope.launch {
            _subtitleState.update {
                it.copy(
                    isRunning = true,
                    progress = 0.02f,
                    stepIndex = 1,
                    totalSteps = 2,
                    errorMessage = null,
                    warningMessage = null,
                    statusMessage = Strings.get("sub_btn_both", lang)
                )
            }
            try {
                val srcLang = _subtitleState.value.selectedSourceLang
                subtitlePipeline.runBothSteps(
                    projectId = proj.id,
                    videoUriString = proj.videoUri,
                    trackId = sourceTrackId,
                    trackSegments = trackSegs,
                    durationMs = durationMs,
                    sourceLang = srcLang,
                    onUpdate = { u ->
                        _subtitleState.update { cur ->
                            cur.copy(
                                stage = u.stage,
                                progress = u.progress,
                                stepIndex = u.stepIndex,
                                totalSteps = u.totalSteps,
                                statusMessage = u.statusMessage,
                                warningMessage = u.warningMessage ?: cur.warningMessage,
                                detectedLang = u.detectedLang ?: cur.detectedLang,
                                isSttLoaded = u.isSttLoaded,
                                isTranslatorLoaded = u.isTranslatorLoaded,
                                cues = u.cues ?: cur.cues
                            )
                        }
                    }
                )
                _subtitleState.update { it.copy(isRunning = false, isSttLoaded = false, isTranslatorLoaded = false) }
            } catch (_: CancellationException) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.CANCELLED,
                        progress = 0f,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        statusMessage = Strings.get("sub_cancelled", lang)
                    )
                }
            } catch (e: SubtitleEngineException) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.ERROR,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        errorMessage = e.message
                    )
                }
            } catch (e: Exception) {
                _subtitleState.update {
                    it.copy(
                        isRunning = false,
                        stage = SubtitlePipelineStage.ERROR,
                        isSttLoaded = false,
                        isTranslatorLoaded = false,
                        errorMessage = e.message ?: "Ошибка пайплайна субтитров"
                    )
                }
            }
        }
    }

    fun cancelSubtitleOperation() {
        subtitleJob?.cancel()
        subtitleJob = null
    }

    fun updateSubtitleSourceText(cueId: Long, newSourceText: String) {
        val proj = _currentProject.value ?: return
        val updated = _subtitleState.value.cues.map { cue ->
            if (cue.id == cueId) cue.copy(sourceText = newSourceText) else cue
        }
        _subtitleState.update { it.copy(cues = updated) }
        SubtitleStore.saveCues(getApplication<Application>().applicationContext, proj.id, updated)
    }

    fun updateSubtitleTranslation(cueId: Long, newTranslation: String) {
        val proj = _currentProject.value ?: return
        val updated = _subtitleState.value.cues.map { cue ->
            if (cue.id == cueId) cue.copy(translatedRu = newTranslation) else cue
        }
        _subtitleState.update { it.copy(cues = updated) }
        SubtitleStore.saveCues(getApplication<Application>().applicationContext, proj.id, updated)
    }

    fun addManualSubtitleCue(atMs: Long) {
        val proj = _currentProject.value ?: return
        val current = _subtitleState.value.cues
        val safeStart = atMs.coerceAtLeast(0L)
        val newCue = SubtitleCue(
            id = SubtitleStore.nextCueId(current),
            trackId = _subtitleState.value.selectedSourceTrackId,
            startMs = safeStart,
            endMs = safeStart + 2500L,
            sourceText = "",
            translatedRu = ""
        )
        val updated = (current + newCue).sortedWith(compareBy({ it.startMs }, { it.id }))
        _subtitleState.update { it.copy(cues = updated, errorMessage = null) }
        SubtitleStore.saveCues(getApplication<Application>().applicationContext, proj.id, updated)
    }

    fun deleteSubtitleCue(cueId: Long) {
        val proj = _currentProject.value ?: return
        val updated = _subtitleState.value.cues.filter { it.id != cueId }
        _subtitleState.update { it.copy(cues = updated) }
        SubtitleStore.saveCues(getApplication<Application>().applicationContext, proj.id, updated)
    }

    fun importSrtUri(uri: Uri) {
        val proj = _currentProject.value ?: return
        val ctx = getApplication<Application>().applicationContext
        val lang = _currentLanguage.value
        viewModelScope.launch {
            try {
                val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val parsed = SrtCodec.parseSrt(text, trackId = _subtitleState.value.selectedSourceTrackId)
                if (parsed.isEmpty()) {
                    _subtitleState.update { it.copy(errorMessage = Strings.get("sub_import_empty", lang)) }
                } else {
                    SubtitleStore.saveCues(ctx, proj.id, parsed)
                    _subtitleState.update {
                        it.copy(
                            cues = parsed,
                            errorMessage = null,
                            warningMessage = null,
                            statusMessage = "${Strings.get("sub_import_done", lang)}${parsed.size}"
                        )
                    }
                }
            } catch (e: Exception) {
                _subtitleState.update { it.copy(errorMessage = "Ошибка импорта SRT: ${e.message}") }
            }
        }
    }

    fun exportSubtitlesSrt(mode: SrtExportMode) {
        val proj = _currentProject.value ?: return
        val cues = _subtitleState.value.cues
        val ctx = getApplication<Application>().applicationContext
        val lang = _currentLanguage.value
        viewModelScope.launch {
            try {
                val path = SrtCodec.saveSrtToDownloads(ctx, proj.title, mode, cues)
                _subtitleState.update {
                    it.copy(
                        errorMessage = null,
                        statusMessage = "${Strings.get("sub_export_saved", lang)}$path"
                    )
                }
                _toastMessage.value = "${Strings.get("sub_export_saved", lang)}$path"
            } catch (e: Exception) {
                _subtitleState.update {
                    it.copy(errorMessage = "${Strings.get("sub_export_error", lang)}${e.message ?: "unknown"}")
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceProcessingJob?.cancel()
        rvcJob?.cancel()
        subtitleJob?.cancel()
        voiceoverPlayer.stop()
        audioRecorder.forceStop()
    }
}
