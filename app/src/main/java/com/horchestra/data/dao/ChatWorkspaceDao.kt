package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.horchestra.data.ChatAttachmentEntity
import com.horchestra.data.ChatProjectEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatProjectDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(project: ChatProjectEntity)

    @Query("SELECT * FROM chat_projects ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<ChatProjectEntity>>

    @Query("UPDATE chat_projects SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String): Int

    /** Detach conversations before deleting a project; chat records and history remain intact. */
    @Query("UPDATE conversations SET project_id = NULL WHERE project_id = :id")
    suspend fun detachConversations(id: String): Int

    @Query("DELETE FROM chat_projects WHERE id = :id")
    suspend fun delete(id: String): Int

    /** Detach all chats and delete the project atomically; messages and attachments are untouched. */
    @Transaction
    suspend fun deleteAndDetachConversations(id: String): Int {
        detachConversations(id)
        return delete(id)
    }
}

@Dao
interface ChatAttachmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(attachment: ChatAttachmentEntity)

    @Query("SELECT * FROM chat_attachments ORDER BY added_at DESC")
    fun observeLibrary(): Flow<List<ChatAttachmentEntity>>

    @Query("SELECT * FROM chat_attachments WHERE conversation_id = :conversationId ORDER BY added_at")
    fun observeForConversation(conversationId: String): Flow<List<ChatAttachmentEntity>>

    @Query("SELECT * FROM chat_attachments WHERE conversation_id = :conversationId ORDER BY added_at")
    suspend fun getForConversation(conversationId: String): List<ChatAttachmentEntity>

    @Query("SELECT * FROM chat_attachments WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ChatAttachmentEntity?

    @Query("SELECT * FROM chat_attachments WHERE extracted_text LIKE '%' || :query || '%' ORDER BY added_at DESC LIMIT 30")
    suspend fun searchAllAttachments(query: String): List<ChatAttachmentEntity>

    @Query("DELETE FROM chat_attachments WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM chat_attachments WHERE conversation_id = :conversationId")
    suspend fun deleteForConversation(conversationId: String): Int
}
