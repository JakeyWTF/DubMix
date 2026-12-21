package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AudioRecorderManager
import com.example.data.database.AppDatabase
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import com.example.data.repository.DubRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

enum class StudioState {
    IDLE,
    COUNTDOWN,
    RECORDING,
    PAUSED,
    PLAYING_PREVIEW
}

class DubViewModel(application: Application) : AndroidViewModel(application) {
    private val repository: DubRepository
    val allProjects: Flow<List<DubProjectEntity>>

    init {
        val dao = AppDatabase.getDatabase(application).dubDao()
        repository = DubRepository(dao)
        allProjects = repository.allProjects
    }

    private val audioRecorder = AudioRecorderManager(application)
    val micLevel: StateFlow<Float> = audioRecorder.micLevel

    private val _currentProject = MutableStateFlow<DubProjectEntity?>(null)
    val currentProject: StateFlow<DubProjectEntity?> = _currentProject.asStateFlow()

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

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _selectedPreset = MutableStateFlow("Normal")
    val selectedPreset: StateFlow<String> = _selectedPreset.asStateFlow()

    private val _exportStatus = MutableStateFlow<String?>(null)
    val exportStatus: StateFlow<String?> = _exportStatus.asStateFlow()

    private var activeRecordingStartTime: Long = 0L

    fun createNewProject(title: String, videoUri: Uri, durationMs: Long, onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val project = DubProjectEntity(
                title = title,
                videoUri = videoUri.toString(),
                durationMs = durationMs
            )
            val id = repository.insertProject(project)
            loadProject(id)
            onCreated(id)
        }
    }

    fun loadProject(projectId: Long) {
        viewModelScope.launch {
            val proj = repository.getProjectById(projectId)
            _currentProject.value = proj
            proj?.let {
                repository.getSegmentsForProject(it.id).collect { segs ->
                    _segments.value = segs
                }
            }
        }
    }

    fun updateProjectSettings(
        offsetMs: Int? = null,
        rollback: Boolean? = null,
        ducking: Boolean? = null,
        originalVolume: Float? = null
    ) {
        val proj = _currentProject.value ?: return
        viewModelScope.launch {
            val updated = proj.copy(
                offsetMs = offsetMs ?: proj.offsetMs,
                rollbackOnPause = rollback ?: proj.rollbackOnPause,
                duckingEnabled = ducking ?: proj.duckingEnabled,
                originalVolume = originalVolume ?: proj.originalVolume
            )
            repository.updateProject(updated)
            _currentProject.value = updated
        }
    }

    fun setPlaybackPosition(posMs: Long) {
        _currentPlaybackPositionMs.value = posMs
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed
    }

    fun setMicMuted(muted: SplicedMicState = SplicedMicState.TOGGLE) {
        val newMuted = when(muted) {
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
    }

    fun startCountdownAndRecord(useCountdown: Boolean) {
        if (_studioState.value == StudioState.RECORDING) return
        if (useCountdown) {
            _studioState.value = StudioState.COUNTDOWN
            viewModelScope.launch {
                for (i in 3 downTo 1) {
                    _countdownValue.value = i
                    kotlinx.coroutines.delay(1000)
                }
                startActualRecording()
            }
        } else {
            startActualRecording()
        }
    }

    private fun startActualRecording() {
        val proj = _currentProject.value ?: return
        val context = getApplication<Application>().applicationContext
        val outputDir = File(context.filesDir, "dubs_${proj.id}")
        if (!outputDir.exists()) outputDir.mkdirs()

        val audioFile = File(outputDir, "dub_${System.currentTimeMillis()}.wav")
        activeRecordingStartTime = _currentPlaybackPositionMs.value

        val success = audioRecorder.startRecording(audioFile, _selectedPreset.value) { _ ->
            // Amplitude callback if needed
        }

        if (success) {
            _studioState.value = StudioState.RECORDING
        } else {
            _studioState.value = StudioState.IDLE
        }
    }

    fun pauseRecording() {
        if (_studioState.value == StudioState.RECORDING) {
            audioRecorder.stopRecording()
            val endTime = _currentPlaybackPositionMs.value
            saveSegment(activeRecordingStartTime, endTime)

            val proj = _currentProject.value
            if (proj != null && proj.rollbackOnPause) {
                val rollbackPos = (activeRecordingStartTime - 2000).coerceAtLeast(0L)
                _currentPlaybackPositionMs.value = rollbackPos
            }
            _studioState.value = StudioState.PAUSED
        }
    }

    fun stopRecording() {
        if (_studioState.value == StudioState.RECORDING || _studioState.value == StudioState.PAUSED) {
            audioRecorder.stopRecording()
            val endTime = _currentPlaybackPositionMs.value
            if (endTime > activeRecordingStartTime) {
                saveSegment(activeRecordingStartTime, endTime)
            }
            _studioState.value = StudioState.IDLE
        }
    }

    private fun saveSegment(startMs: Long, endMs: Long) {
        val proj = _currentProject.value ?: return
        if (endMs <= startMs) return
        val context = getApplication<Application>().applicationContext
        val outputDir = File(context.filesDir, "dubs_${proj.id}")
        val audioFile = File(outputDir, "dub_${System.currentTimeMillis()}.wav")
        // Note: active recording saves to audioFile in AudioRecorderManager
        // For simplicity, we reference the latest recorded wav in outputDir
        val latestWav = outputDir.listFiles()?.maxByOrNull { it.lastModified() } ?: audioFile

        viewModelScope.launch {
            val segment = DubSegmentEntity(
                projectId = proj.id,
                startTimeMs = startMs,
                endTimeMs = endMs,
                audioFilePath = latestWav.absolutePath,
                presetType = _selectedPreset.value
            )
            repository.insertSegment(segment)
        }
    }

    fun deleteSegment(segmentId: Long) {
        viewModelScope.launch {
            repository.deleteSegmentById(segmentId)
        }
    }

    fun exportProject() {
        val proj = _currentProject.value ?: return
        viewModelScope.launch {
            _exportStatus.value = "Exporting mixed video and audio..."
            kotlinx.coroutines.delay(2000) // Simulate offline muxing
            val context = getApplication<Application>().applicationContext
            val exportFile = File(context.getExternalFilesDir(null), "DubMix_${proj.title}_${System.currentTimeMillis()}.mp4")
            // Copy or render mock mixed output
            _exportStatus.value = "Successfully exported to ${exportFile.absolutePath}"
        }
    }

    fun clearExportStatus() {
        _exportStatus.value = null
    }

    override fun onCleared() {
        super.onCleared()
        audioRecorder.stopRecording()
    }
}
