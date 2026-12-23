package com.example.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VoiceTrackEntity
import java.io.File
import kotlin.math.abs
import kotlin.math.min

data class PlaybackSyncResult(
    val soundingSegmentIds: Set<Long>,
    val isVoiceSounding: Boolean
)

/**
 * Plays back multiple voiceover WAV segments AND imported external music/SFX segments
 * simultaneously across multiple tracks, synchronized with the video timeline.
 *
 * Features:
 * - Supports overlapping multi-voice dialogue and background music/SFX
 * - Respects non-destructive trim bounds [startTimeMs..endTimeMs] + trimStartMs
 * - Applies smooth Fade In / Fade Out envelopes per segment
 * - Smoothly ducks music tracks where track.duckOnSpeech == true whenever any voice speaks
 * - Cuts off music playback automatically at video end
 * - Plays all other unmuted voice + music tracks during RECORDING for accurate timing
 */
class VoiceoverPlayer {
    private val activePlayers = mutableMapOf<Long, MediaPlayer>()
    private val activePlayerPaths = mutableMapOf<Long, String>()
    private val smoothedDuckGain = mutableMapOf<Long, Float>()

    fun sync(
        positionMs: Long,
        segments: List<DubSegmentEntity>,
        tracks: List<VoiceTrackEntity>,
        isPlaying: Boolean,
        offsetMs: Int,
        playbackSpeed: Float,
        videoDurationMs: Long = 0L,
        excludeTrackId: Long? = null,
        isMicSpeechActive: Boolean = false
    ): PlaybackSyncResult {
        if (!isPlaying) {
            stop()
            return PlaybackSyncResult(emptySet(), false)
        }

        val trackMap = tracks.associateBy { it.id }
        val adjustedPos = positionMs - offsetMs

        // First determine which eligible voice & music segments are under the playhead
        val activeVoice = mutableListOf<Triple<DubSegmentEntity, VoiceTrackEntity?, Float>>()
        val activeMusic = mutableListOf<Triple<DubSegmentEntity, VoiceTrackEntity, Float>>()

        for (seg in segments) {
            if (seg.isMuted) continue
            val track = trackMap[seg.trackId]
            if (track != null && track.isMuted) continue

            val isMusic = track?.isMusicTrack() == true
            val segEffectiveEnd = if (isMusic && videoDurationMs > 0L) {
                min(seg.endTimeMs, videoDurationMs)
            } else {
                seg.endTimeMs
            }
            val posToCheck = if (isMusic) positionMs else adjustedPos

            if (posToCheck !in seg.startTimeMs until segEffectiveEnd) continue

            if (!isMusic && excludeTrackId != null && seg.trackId == excludeTrackId) continue

            val baseVol = (seg.gain * (track?.gain ?: 1f)).coerceIn(0f, 1.5f)
            if (baseVol <= 0.005f) continue

            if (isMusic && track != null) {
                activeMusic.add(Triple(seg, track, baseVol))
            } else {
                activeVoice.add(Triple(seg, track, baseVol))
            }
        }

        val isAnyVoiceSounding = activeVoice.isNotEmpty() || isMicSpeechActive
        val targetMap = mutableMapOf<Long, Triple<DubSegmentEntity, Float, Long>>()

        // Voice segments play without ducking (just gain + fade in/out)
        for ((seg, _, baseVol) in activeVoice) {
            val fadeFactor = computeFadeFactor(seg, adjustedPos, seg.endTimeMs)
            val vol = (baseVol * fadeFactor).coerceIn(0f, 1f)
            targetMap[seg.id] = Triple(seg, vol, adjustedPos)
        }

        // Music segments respect per-track smooth ducking when any voice is active + fade in/out
        for ((seg, track, baseVol) in activeMusic) {
            val effectiveEnd = if (videoDurationMs > 0L) min(seg.endTimeMs, videoDurationMs) else seg.endTimeMs
            val fadeFactor = computeFadeFactor(seg, positionMs, effectiveEnd)
            val targetDuck = if (track.duckOnSpeech && isAnyVoiceSounding) 0.20f else 1.0f
            val prevDuck = smoothedDuckGain[seg.id] ?: targetDuck
            val nextDuck = if (targetDuck < prevDuck) {
                prevDuck + (targetDuck - prevDuck) * 0.45f // fast attack on speech
            } else {
                prevDuck + (targetDuck - prevDuck) * 0.20f // smooth release in pauses
            }
            smoothedDuckGain[seg.id] = nextDuck
            val vol = (baseVol * fadeFactor * nextDuck).coerceIn(0f, 1f)
            targetMap[seg.id] = Triple(seg, vol, positionMs)
        }

        // Release inactive players
        val toRemove = activePlayers.keys.filter { it !in targetMap.keys }
        for (segId in toRemove) {
            releasePlayer(segId)
        }

        // Start or sync every currently active segment
        val soundingIds = mutableSetOf<Long>()
        for ((segId, entry) in targetMap) {
            val (seg, vol, posForSeg) = entry
            val activePath = seg.effectiveAudioFilePath()
            val file = File(activePath)
            if (!file.exists() || file.length() <= 44L) {
                releasePlayer(segId)
                continue
            }

            // Reload immediately if user toggled A/B ("До / После") version on this segment
            if (activePlayerPaths[segId] != null && activePlayerPaths[segId] != activePath) {
                releasePlayer(segId)
            }

            val offsetIntoFile = (seg.effectiveTrimStartOffsetMs() + (posForSeg - seg.startTimeMs)).coerceAtLeast(0L).toInt()
            val existing = activePlayers[segId]
            if (existing == null) {
                try {
                    val mp = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        setDataSource(file.absolutePath)
                        prepare()
                        setVolume(vol, vol)
                        if (offsetIntoFile in 0 until duration) {
                            seekTo(offsetIntoFile)
                        }
                        try {
                            playbackParams = playbackParams.setSpeed(playbackSpeed.coerceIn(0.5f, 2f))
                        } catch (_: Exception) {
                        }
                        start()
                    }
                    activePlayers[segId] = mp
                    activePlayerPaths[segId] = activePath
                    soundingIds.add(segId)
                } catch (e: Exception) {
                    Log.e("VoiceoverPlayer", "Failed to start segment $segId", e)
                    releasePlayer(segId)
                }
            } else {
                try {
                    existing.setVolume(vol, vol)
                    val drift = abs(existing.currentPosition - offsetIntoFile)
                    if (drift > 350 && offsetIntoFile < existing.duration) {
                        existing.seekTo(offsetIntoFile)
                    }
                    if (!existing.isPlaying) {
                        existing.start()
                    }
                    soundingIds.add(segId)
                } catch (_: Exception) {
                    releasePlayer(segId)
                }
            }
        }

        return PlaybackSyncResult(
            soundingSegmentIds = soundingIds,
            isVoiceSounding = isAnyVoiceSounding
        )
    }

    private fun computeFadeFactor(seg: DubSegmentEntity, currentPosMs: Long, effectiveEndMs: Long): Float {
        var factor = 1.0f
        if (seg.fadeInMs > 0L) {
            val elapsed = (currentPosMs - seg.startTimeMs).coerceAtLeast(0L)
            if (elapsed < seg.fadeInMs) {
                factor = min(factor, elapsed.toFloat() / seg.fadeInMs.toFloat())
            }
        }
        if (seg.fadeOutMs > 0L) {
            val remaining = (effectiveEndMs - currentPosMs).coerceAtLeast(0L)
            if (remaining < seg.fadeOutMs) {
                factor = min(factor, remaining.toFloat() / seg.fadeOutMs.toFloat())
            }
        }
        return factor.coerceIn(0f, 1f)
    }

    private fun releasePlayer(segId: Long) {
        smoothedDuckGain.remove(segId)
        activePlayerPaths.remove(segId)
        val mp = activePlayers.remove(segId) ?: return
        try {
            mp.stop()
        } catch (_: Exception) {
        }
        try {
            mp.release()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        val ids = activePlayers.keys.toList()
        for (id in ids) {
            releasePlayer(id)
        }
        activePlayers.clear()
        activePlayerPaths.clear()
        smoothedDuckGain.clear()
    }
}
