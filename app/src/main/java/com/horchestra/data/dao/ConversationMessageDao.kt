package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ConversationMessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationMessageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ConversationMessageEntity)

    @Query("SELECT * FROM conversation_messages WHERE conversation_id = :conversationId ORDER BY created_at ASC")
    fun observeForConversation(conversationId: String): Flow<List<ConversationMessageEntity>>

    @Query("SELECT * FROM conversation_messages WHERE conversation_id = :conversationId ORDER BY created_at ASC")
    suspend fun getForConversation(conversationId: String): List<ConversationMessageEntity>

    @Query("SELECT * FROM conversation_messages WHERE content LIKE '%' || :query || '%' ORDER BY created_at DESC LIMIT 30")
    suspend fun searchAllConversations(query: String): List<ConversationMessageEntity>

    @Query("SELECT COUNT(*) FROM conversation_messages WHERE conversation_id = :conversationId")
    suspend fun countForConversation(conversationId: String): Int

    @Query("UPDATE conversation_messages SET content = :content WHERE id = :messageId AND role = 'user'")
    suspend fun updateUserMessage(messageId: String, content: String): Int

    @Query("DELETE FROM conversation_messages WHERE conversation_id = :conversationId")
    suspend fun deleteForConversation(conversationId: String)
}
