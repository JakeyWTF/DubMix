package com.example.data.repository

import com.example.data.data.dao.DubDao
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import com.example.data.entity.VideoClipEntity
import com.example.data.entity.VideoTrackEntity
import com.example.data.entity.VoiceTrackEntity
import kotlinx.coroutines.flow.Flow

class DubRepository(private val dubDao: DubDao) {
    val allProjects: Flow<List<DubProjectEntity>> = dubDao.getAllProjects()

    suspend fun getProjectById(id: Long): DubProjectEntity? = dubDao.getProjectById(id)

    suspend fun insertProject(project: DubProjectEntity): Long = dubDao.insertProject(project)

    suspend fun updateProject(project: DubProjectEntity) = dubDao.updateProject(project)

    suspend fun deleteProject(project: DubProjectEntity) = dubDao.deleteProject(project)

    fun getTracksForProject(projectId: Long): Flow<List<VoiceTrackEntity>> = dubDao.getTracksForProject(projectId)

    suspend fun getTracksForProjectOnce(projectId: Long): List<VoiceTrackEntity> = dubDao.getTracksForProjectOnce(projectId)

    suspend fun insertTrack(track: VoiceTrackEntity): Long = dubDao.insertTrack(track)

    suspend fun updateTrack(track: VoiceTrackEntity) = dubDao.updateTrack(track)

    suspend fun deleteTrackById(trackId: Long) = dubDao.deleteTrackById(trackId)

    fun getSegmentsForProject(projectId: Long): Flow<List<DubSegmentEntity>> = dubDao.getSegmentsForProject(projectId)

    suspend fun insertSegment(segment: DubSegmentEntity): Long = dubDao.insertSegment(segment)

    suspend fun updateSegment(segment: DubSegmentEntity) = dubDao.updateSegment(segment)

    suspend fun deleteSegment(segment: DubSegmentEntity) = dubDao.deleteSegment(segment)

    suspend fun deleteSegmentById(segmentId: Long) = dubDao.deleteSegmentById(segmentId)

    suspend fun deleteSegmentsByTrackId(trackId: Long) = dubDao.deleteSegmentsByTrackId(trackId)

    fun getVideoTracksForProject(projectId: Long): Flow<List<VideoTrackEntity>> = dubDao.getVideoTracksForProject(projectId)

    suspend fun getVideoTracksForProjectOnce(projectId: Long): List<VideoTrackEntity> = dubDao.getVideoTracksForProjectOnce(projectId)

    suspend fun insertVideoTrack(track: VideoTrackEntity): Long = dubDao.insertVideoTrack(track)

    suspend fun updateVideoTrack(track: VideoTrackEntity) = dubDao.updateVideoTrack(track)

    suspend fun deleteVideoTrackById(trackId: Long) = dubDao.deleteVideoTrackById(trackId)

    fun getVideoClipsForProject(projectId: Long): Flow<List<VideoClipEntity>> = dubDao.getVideoClipsForProject(projectId)

    suspend fun getVideoClipsForProjectOnce(projectId: Long): List<VideoClipEntity> = dubDao.getVideoClipsForProjectOnce(projectId)

    suspend fun insertVideoClip(clip: VideoClipEntity): Long = dubDao.insertVideoClip(clip)

    suspend fun updateVideoClip(clip: VideoClipEntity) = dubDao.updateVideoClip(clip)

    suspend fun deleteVideoClipById(clipId: Long) = dubDao.deleteVideoClipById(clipId)

    suspend fun deleteVideoClipsByTrackId(trackId: Long) = dubDao.deleteVideoClipsByTrackId(trackId)
}
