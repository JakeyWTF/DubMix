package com.example.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "video_tracks")
data class VideoTrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val projectId: Long,
    val name: String,
    val isMain: Boolean = false,
    val isHidden: Boolean = false,
    val isMuted: Boolean = false,
    val sortOrder: Int = 0
)
