package com.horchestra.data.repository

import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.data.dao.ConversationDao
import com.horchestra.data.dao.ConversationMessageDao
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Управление отдельными чатами: список, архивация/восстановление, переименование,
 * удаление, доступ к истории сообщений для UI и экспорта (§39.6-подобная ручная
 * выгрузка, но для переписки, а не журнала ошибок — функциональность добавлена
 * по явному запросу пользователя, вне исходного перечня §23/§36).
 */
interface ConversationRepository {
    fun observeActive(): Flow<List<ConversationEntity>>
    fun observeArchived(): Flow<List<ConversationEntity>>
    suspend fun getConversation(id: String): ConversationEntity?
    suspend fun getConversations(ids: List<String>): List<ConversationEntity>

    suspend fun createConversation(title: String? = null, createdAt: Long = System.currentTimeMillis()): ConversationEntity
    suspend fun renameConversation(id: String, title: String)
    suspend fun setPinned(id: String, pinned: Boolean)
    suspend fun moveToProject(id: String, projectId: String?)
    suspend fun archiveConversation(id: String, archivedAt: Long = System.currentTimeMillis())
    suspend fun restoreConversation(id: String)

    /** Удаляет чат и его отображаемую историю сообщений. Глубокие таблицы анализа
     * (requests/model_responses/...) не трогает — см. KDoc [ConversationDao.delete]. */
    suspend fun deleteConversation(id: String)

    fun observeMessages(conversationId: String): Flow<List<ConversationMessageEntity>>
    suspend fun getMessages(conversationId: String): List<ConversationMessageEntity>
    suspend fun searchAllConversations(query: String): List<ConversationMessageEntity>
    suspend fun editUserMessage(messageId: String, content: String)

    /** Вызывается Orchestrator'ом по ходу обработки запроса (§11) — см. OrchestrationRepository. */
    suspend fun appendMessage(conversationId: String, requestId: String?, role: String, content: String, createdAt: Long)
}

class RoomConversationRepository(
    private val conversationDao: ConversationDao,
    private val messageDao: ConversationMessageDao
) : ConversationRepository {

    override fun observeActive(): Flow<List<ConversationEntity>> = conversationDao.observeActive()
    override fun observeArchived(): Flow<List<ConversationEntity>> = conversationDao.observeArchived()
    override suspend fun getConversation(id: String): ConversationEntity? = conversationDao.getById(id)
    override suspend fun getConversations(ids: List<String>): List<ConversationEntity> = conversationDao.getByIds(ids)

    override suspend fun createConversation(title: String?, createdAt: Long): ConversationEntity {
        val conversation = ConversationEntity(
            id = UUID.randomUUID().toString(),
            createdAt = createdAt,
            title = title,
            archived = false,
            archivedAt = null
        )
        conversationDao.insert(conversation)
        return conversation
    }

    override suspend fun renameConversation(id: String, title: String) = conversationDao.rename(id, title)
    override suspend fun setPinned(id: String, pinned: Boolean) = conversationDao.setPinned(id, pinned)
    override suspend fun moveToProject(id: String, projectId: String?) = conversationDao.setProject(id, projectId)
    override suspend fun archiveConversation(id: String, archivedAt: Long) = conversationDao.archive(id, archivedAt)
    override suspend fun restoreConversation(id: String) = conversationDao.restore(id)

    override suspend fun deleteConversation(id: String) {
        messageDao.deleteForConversation(id) // сначала история сообщений — нет FK CASCADE
        conversationDao.delete(id)
    }

    override fun observeMessages(conversationId: String): Flow<List<ConversationMessageEntity>> =
        messageDao.observeForConversation(conversationId)

    override suspend fun getMessages(conversationId: String): List<ConversationMessageEntity> =
        messageDao.getForConversation(conversationId)

    override suspend fun searchAllConversations(query: String): List<ConversationMessageEntity> =
        messageDao.searchAllConversations(query)

    override suspend fun editUserMessage(messageId: String, content: String) {
        require(content.isNotBlank()) { "Сообщение не может быть пустым." }
        val changed = messageDao.updateUserMessage(messageId, content.trim())
        check(changed == 1) { "Сообщение не найдено или его нельзя редактировать." }
    }

    override suspend fun appendMessage(conversationId: String, requestId: String?, role: String, content: String, createdAt: Long) {
        messageDao.insert(
            ConversationMessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = conversationId,
                requestId = requestId,
                role = role,
                content = content,
                createdAt = createdAt
            )
        )
    }
}
