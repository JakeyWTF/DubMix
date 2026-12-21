package com.example.data.repository

import com.example.data.data.dao.DubDao
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
import kotlinx.coroutines.flow.Flow

class DubRepository(private val dubDao: DubDao) {
    val allProjects: Flow<List<DubProjectEntity>> = dubDao.getAllProjects()

    suspend fun getProjectById(id: Long): DubProjectEntity? = dubDao.getProjectById(id)

    suspend fun insertProject(project: DubProjectEntity): Long = dubDao.insertProject(project)

    suspend fun updateProject(project: DubProjectEntity) = dubDao.updateProject(project)

    suspend fun deleteProject(project: DubProjectEntity) = dubDao.deleteProject(project)

    fun getSegmentsForProject(projectId: Long): Flow<List<DubSegmentEntity>> = dubDao.getSegmentsForProject(projectId)

    suspend fun insertSegment(segment: DubSegmentEntity): Long = dubDao.insertSegment(segment)

    suspend fun deleteSegment(segment: DubSegmentEntity) = dubDao.deleteSegment(segment)

    suspend fun deleteSegmentById(segmentId: Long) = dubDao.deleteSegmentById(segmentId)
}
