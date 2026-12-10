package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.DevelopmentProjectEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DevelopmentProjectDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: DevelopmentProjectEntity)

    @Query("SELECT * FROM development_projects WHERE id = :id")
    suspend fun getById(id: String): DevelopmentProjectEntity?

    @Query("SELECT * FROM development_projects ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<DevelopmentProjectEntity>>

    @Query("DELETE FROM development_projects WHERE id = :id")
    suspend fun delete(id: String)
}
