package com.example.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "segments")
data class DubSegmentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val projectId: Long,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val audioFilePath: String,
    val presetType: String = "Normal" // Normal, Low, High, WalkieTalkie
)
