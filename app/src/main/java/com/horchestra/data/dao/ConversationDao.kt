package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.horchestra.data.ConversationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(conversation: ConversationEntity)

    @Update
    suspend fun update(conversation: ConversationEntity)

    @Query("SELECT * FROM conversations WHERE archived = 0 ORDER BY is_pinned DESC, created_at DESC")
    fun observeActive(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE archived = 1 ORDER BY archived_at DESC")
    fun observeArchived(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getById(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<ConversationEntity>

    @Query("UPDATE conversations SET title = :title WHERE id = :id")
    suspend fun rename(id: String, title: String)

    @Query("UPDATE conversations SET is_pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE conversations SET project_id = :projectId WHERE id = :id")
    suspend fun setProject(id: String, projectId: String?)

    @Query("UPDATE conversations SET archived = 1, archived_at = :archivedAt WHERE id = :id")
    suspend fun archive(id: String, archivedAt: Long)

    @Query("UPDATE conversations SET archived = 0, archived_at = NULL WHERE id = :id")
    suspend fun restore(id: String)

    /**
     * Удаляет только сам диалог и его отображаемую историю (conversation_messages
     * через ConversationMessageDao, вызывается отдельно — Room не делает
     * каскадное удаление без явного FK ON DELETE CASCADE, который сюда намеренно
     * не добавлен). Глубокие таблицы анализа (requests/model_responses/...)
     * этим НЕ затрагиваются — их жизненный цикл управляется RetentionManager
     * по возрасту (§24), а не явным удалением чата пользователем, чтобы не
     * создавать два конкурирующих пути удаления одних и тех же данных.
     */
    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: String)
}
