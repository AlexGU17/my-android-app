package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.RequestEntity

@Dao
interface RequestDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(request: RequestEntity)

    @Query("SELECT * FROM requests WHERE id = :id")
    suspend fun getById(id: String): RequestEntity?

    @Query("SELECT * FROM requests WHERE conversation_id = :conversationId ORDER BY created_at ASC")
    suspend fun getForConversation(conversationId: String): List<RequestEntity>
}
