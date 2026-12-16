package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.GitConnectionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GitConnectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(connection: GitConnectionEntity)

    @Query("SELECT * FROM git_connections WHERE id = :id")
    suspend fun getById(id: String): GitConnectionEntity?

    @Query("SELECT * FROM git_connections")
    fun observeAll(): Flow<List<GitConnectionEntity>>

    @Query("UPDATE git_connections SET connection_status = :status WHERE id = :id")
    suspend fun updateStatus(id: String, status: String)

    @Query("DELETE FROM git_connections WHERE id = :id")
    suspend fun delete(id: String)
}
