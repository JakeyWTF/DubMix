package com.example.data.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.entity.DubProjectEntity
import com.example.data.entity.DubSegmentEntity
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

    @Query("SELECT * FROM segments WHERE projectId = :projectId ORDER BY startTimeMs ASC")
    fun getSegmentsForProject(projectId: Long): Flow<List<DubSegmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegment(segment: DubSegmentEntity): Long

    @Delete
    suspend fun deleteSegment(segment: DubSegmentEntity)

    @Query("DELETE FROM segments WHERE id = :segmentId")
    suspend fun deleteSegmentById(segmentId: Long)
}
