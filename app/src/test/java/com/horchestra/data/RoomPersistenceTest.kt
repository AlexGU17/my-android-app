package com.horchestra.data

import android.app.Application
import com.horchestra.BoundedTest
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.repository.RoomConversationRepository
import com.horchestra.data.ChatProjectEntity
import com.horchestra.data.ChatAttachmentEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room persistence tests using Robolectric's Android runtime and SQLite shadow.
 * The same on-disk database is closed and reopened to verify durable state
 * without depending on a booted Android emulator in CI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RoomTestApplication::class)
class RoomPersistenceTest : BoundedTest() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "room-persistence-test.db"
    private lateinit var db: AppDatabase
    private lateinit var conversations: RoomConversationRepository

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        db = openDatabase()
        conversations = RoomConversationRepository(db.conversationDao(), db.conversationMessageDao())
    }

    @After
    fun tearDown() {
        if (::db.isInitialized && db.isOpen) db.close()
        context.deleteDatabase(databaseName)
    }

    private fun openDatabase(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    @Test
    fun conversationAndMessagesSurviveDatabaseReopen() = runBlocking {
        val chat = conversations.createConversation("Persistent chat", 100L)
        conversations.appendMessage(chat.id, null, "user", "Hello", 110L)
        conversations.appendMessage(chat.id, null, "assistant", "Hi", 120L)

        db.close()
        db = openDatabase()
        conversations = RoomConversationRepository(db.conversationDao(), db.conversationMessageDao())

        val restoredChat = conversations.getConversation(chat.id)
        val restoredMessages = conversations.getMessages(chat.id)

        assertNotNull(restoredChat)
        assertEquals("Persistent chat", restoredChat?.title)
        assertEquals(listOf("user", "assistant"), restoredMessages.map { it.role })
        assertEquals(listOf("Hello", "Hi"), restoredMessages.map { it.content })
    }

    @Test
    fun archiveAndRestoreMoveConversationBetweenLists() = runBlocking {
        val chat = conversations.createConversation("Archive me", 100L)
        conversations.archiveConversation(chat.id, 200L)

        assertTrue(conversations.observeActive().first().none { it.id == chat.id })
        assertEquals(chat.id, conversations.observeArchived().first().single().id)
        assertEquals(200L, conversations.getConversation(chat.id)?.archivedAt)

        conversations.restoreConversation(chat.id)

        assertTrue(conversations.observeArchived().first().none { it.id == chat.id })
        assertTrue(conversations.observeActive().first().any { it.id == chat.id })
        assertFalse(conversations.getConversation(chat.id)?.archived ?: true)
        assertNull(conversations.getConversation(chat.id)?.archivedAt)
    }

    @Test
    fun deleteConversationRemovesChatAndVisibleMessages() = runBlocking {
        val chat = conversations.createConversation("Delete me", 100L)
        conversations.appendMessage(chat.id, null, "user", "Temporary", 110L)

        conversations.deleteConversation(chat.id)

        assertNull(conversations.getConversation(chat.id))
        assertTrue(conversations.getMessages(chat.id).isEmpty())
    }

    @Test
    fun chatRenameAndMoveBetweenProjectsPersist() = runBlocking {
        val chat = conversations.createConversation("Original title", 100L)
        val firstProject = ChatProjectEntity("project-a", "Project A", 90L)
        val secondProject = ChatProjectEntity("project-b", "Project B", 91L)
        db.chatProjectDao().insert(firstProject)
        db.chatProjectDao().insert(secondProject)

        conversations.renameConversation(chat.id, "Renamed title")
        conversations.moveToProject(chat.id, firstProject.id)
        assertEquals("Renamed title", conversations.getConversation(chat.id)?.title)
        assertEquals(firstProject.id, conversations.getConversation(chat.id)?.projectId)

        conversations.moveToProject(chat.id, secondProject.id)
        assertEquals(secondProject.id, conversations.getConversation(chat.id)?.projectId)
        conversations.moveToProject(chat.id, null)
        assertNull(conversations.getConversation(chat.id)?.projectId)
    }

    @Test
    fun editUserMessagePersistsAndDoesNotAllowEditingAssistantMessages() = runBlocking {
        val chat = conversations.createConversation("Editable chat", 100L)
        conversations.appendMessage(chat.id, null, "user", "Original question", 110L)
        conversations.appendMessage(chat.id, null, "assistant", "Original answer", 120L)
        val messages = conversations.getMessages(chat.id)

        conversations.editUserMessage(messages.first { it.role == "user" }.id, "Updated question")

        assertEquals("Updated question", conversations.getMessages(chat.id).first { it.role == "user" }.content)
        val assistantId = messages.first { it.role == "assistant" }.id
        assertTrue(runCatching { conversations.editUserMessage(assistantId, "Changed answer") }.isFailure)
        assertEquals("Original answer", conversations.getMessages(chat.id).first { it.role == "assistant" }.content)
        assertTrue(runCatching { conversations.editUserMessage(messages.first().id, "   ") }.isFailure)
    }

    @Test
    fun projectRenameAndDeleteDetachChatsWithoutDeletingThem() = runBlocking {
        val chat = conversations.createConversation("Keep this chat", 100L)
        val project = ChatProjectEntity("project-1", "Old name", 90L)
        db.chatProjectDao().insert(project)
        conversations.moveToProject(chat.id, project.id)

        db.chatProjectDao().rename(project.id, "New name")
        assertEquals("New name", db.chatProjectDao().observeAll().first().single().name)

        db.chatProjectDao().detachConversations(project.id)
        db.chatProjectDao().delete(project.id)

        assertTrue(db.chatProjectDao().observeAll().first().isEmpty())
        assertNotNull(conversations.getConversation(chat.id))
        assertNull(conversations.getConversation(chat.id)?.projectId)
    }

    @Test
    fun deletingChatAttachmentsDoesNotDeleteAttachmentsFromOtherChats() = runBlocking {
        val first = conversations.createConversation("First", 100L)
        val second = conversations.createConversation("Second", 101L)
        db.chatAttachmentDao().insert(ChatAttachmentEntity(
            "attachment-1", first.id, "one.txt", "text/plain", "/tmp/one.txt", 3L, "one", 110L
        ))
        db.chatAttachmentDao().insert(ChatAttachmentEntity(
            "attachment-2", second.id, "two.txt", "text/plain", "/tmp/two.txt", 3L, "two", 111L
        ))

        db.chatAttachmentDao().deleteForConversation(first.id)

        assertTrue(db.chatAttachmentDao().getForConversation(first.id).isEmpty())
        assertEquals("attachment-2", db.chatAttachmentDao().getForConversation(second.id).single().id)
        assertNotNull(conversations.getConversation(second.id))
    }

    @Test
    fun globalSearchFindsMessagesAndExtractedAttachmentTextAcrossChats() = runBlocking {
        val chat = conversations.createConversation("Searchable chat", 100L)
        conversations.appendMessage(chat.id, null, "user", "UniqueProjectTerm in history", 110L)
        db.chatAttachmentDao().insert(ChatAttachmentEntity(
            "search-attachment", chat.id, "notes.txt", "text/plain", "/tmp/notes.txt", 4L, "UniqueFileTerm", 120L
        ))

        assertEquals("UniqueProjectTerm in history", db.conversationMessageDao()
            .searchAllConversations("UniqueProjectTerm").single().content)
        assertEquals("UniqueFileTerm", db.chatAttachmentDao()
            .searchAllAttachments("UniqueFileTerm").single().extractedText)
    }

    @Test
    fun providerAndModelMetadataSurviveDatabaseReopen() = runBlocking {
        db.providerDao().upsert(
            ProviderEntity(
                providerId = "test-provider",
                displayName = "Test Provider",
                endpoint = "https://api.example.test/v1",
                authType = "API_KEY",
                connectionState = "UNKNOWN"
            )
        )
        db.modelDao().upsertAll(
            listOf(ModelEntity("test-provider:model-a", "test-provider", "model-a", "Model A"))
        )

        db.close()
        db = openDatabase()

        val provider = db.providerDao().getById("test-provider")
        val models = db.modelDao().getForProvider("test-provider")

        assertNotNull(provider)
        assertEquals("Test Provider", provider?.displayName)
        assertEquals("https://api.example.test/v1", provider?.endpoint)
        assertEquals(listOf("model-a"), models.map { it.modelId })
    }
}


/** Isolated test Application: production WorkManager scheduling is not part of Room DAO tests. */
class RoomTestApplication : Application()
