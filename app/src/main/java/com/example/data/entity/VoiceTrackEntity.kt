package com.example.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "voice_tracks")
data class VoiceTrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val projectId: Long,
    val name: String,
    val presetType: String = "Normal",
    val isMuted: Boolean = false,
    val gain: Float = 1.0f,
    val colorHex: String = "#FF3B30",
    val sortOrder: Int = 0,
    val trackType: String = "voice", // "voice" or "music"
    val duckOnSpeech: Boolean = false
) {
    fun isMusicTrack(): Boolean = trackType == "music"
}
