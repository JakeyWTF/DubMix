package com.example.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class DubProjectEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val videoUri: String,
    val durationMs: Long,
    val offsetMs: Int = 0,
    val rollbackOnPause: Boolean = true,
    val duckingEnabled: Boolean = true,
    val originalVolume: Float = 0.8f,
    val isOriginalMuted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)
