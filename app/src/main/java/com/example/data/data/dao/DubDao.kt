package com.example.data.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DubDao {
    @Query("SELECT * FROM projects ORDER BY createdAt DESC")
    fun getAllProjects(): Flow<List<DubProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :projectId")
    suspend fun getProjectById(projectId: Long): DubProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProject(project: DubProjectEntity): Long

    @Update
    suspend fun updateProject(project: DubProjectEntity)

    @Delete
    suspend fun deleteProject(project: DubProjectEntity)

    @Query("SELECT * FROM voice_tracks WHERE projectId = :projectId ORDER BY sortOrder ASC, id ASC")
    fun getTracksForProject(projectId: Long): Flow<List<VoiceTrackEntity>>

    @Query("SELECT * FROM voice_tracks WHERE projectId = :projectId ORDER BY sortOrder ASC, id ASC")
    suspend fun getTracksForProjectOnce(projectId: Long): List<VoiceTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrack(track: VoiceTrackEntity): Long

    @Update
    suspend fun updateTrack(track: VoiceTrackEntity)

    @Query("DELETE FROM voice_tracks WHERE id = :trackId")
    suspend fun deleteTrackById(trackId: Long)

    @Query("SELECT * FROM segments WHERE projectId = :projectId ORDER BY startTimeMs ASC")
    fun getSegmentsForProject(projectId: Long): Flow<List<DubSegmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegment(segment: DubSegmentEntity): Long

    @Update
    suspend fun updateSegment(segment: DubSegmentEntity)

    @Delete
    suspend fun deleteSegment(segment: DubSegmentEntity)

    @Query("DELETE FROM segments WHERE id = :segmentId")
    suspend fun deleteSegmentById(segmentId: Long)

    @Query("DELETE FROM segments WHERE trackId = :trackId")
    suspend fun deleteSegmentsByTrackId(trackId: Long)

    // --- Video tracks & clips ---

    @Query("SELECT * FROM video_tracks WHERE projectId = :projectId ORDER BY isMain DESC, sortOrder ASC, id ASC")
    fun getVideoTracksForProject(projectId: Long): Flow<List<VideoTrackEntity>>

    @Query("SELECT * FROM video_tracks WHERE projectId = :projectId ORDER BY isMain DESC, sortOrder ASC, id ASC")
    suspend fun getVideoTracksForProjectOnce(projectId: Long): List<VideoTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVideoTrack(track: VideoTrackEntity): Long

    @Update
    suspend fun updateVideoTrack(track: VideoTrackEntity)

    @Query("DELETE FROM video_tracks WHERE id = :trackId")
    suspend fun deleteVideoTrackById(trackId: Long)

    @Query("SELECT * FROM video_clips WHERE projectId = :projectId ORDER BY startMs ASC, id ASC")
    fun getVideoClipsForProject(projectId: Long): Flow<List<VideoClipEntity>>

    @Query("SELECT * FROM video_clips WHERE projectId = :projectId ORDER BY startMs ASC, id ASC")
    suspend fun getVideoClipsForProjectOnce(projectId: Long): List<VideoClipEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVideoClip(clip: VideoClipEntity): Long

    @Update
    suspend fun updateVideoClip(clip: VideoClipEntity)

    @Query("DELETE FROM video_clips WHERE id = :clipId")
    suspend fun deleteVideoClipById(clipId: Long)

    @Query("DELETE FROM video_clips WHERE trackId = :trackId")
    suspend fun deleteVideoClipsByTrackId(trackId: Long)
}
