package com.horchestra.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.dao.ChatProjectDao
import com.horchestra.data.dao.ConversationDao
import com.horchestra.data.dao.ConversationMessageDao
import com.horchestra.data.dao.ChatAttachmentDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatProjectLifecycleTest {
    private lateinit var database: AppDatabase
    private lateinit var projects: ChatProjectDao
    private lateinit var conversations: ConversationDao
    private lateinit var messages: ConversationMessageDao
    private lateinit var attachments: ChatAttachmentDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        projects = database.chatProjectDao()
        conversations = database.conversationDao()
        messages = database.conversationMessageDao()
        attachments = database.chatAttachmentDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun renameProjectPersistsNewName() = runBlocking {
        projects.insert(ChatProjectEntity(id = "project-1", name = "Initial", createdAt = 1L))

        projects.rename("project-1", "Renamed")

        assertEquals("Renamed", projects.observeAll().first().single().name)
    }

    @Test
    fun deletingProjectDetachesButPreservesConversation() = runBlocking {
        projects.insert(ChatProjectEntity(id = "project-1", name = "Project", createdAt = 1L))
        conversations.insert(
            ConversationEntity(
                id = "chat-1",
                createdAt = 2L,
                title = "Important conversation",
                projectId = "project-1"
            )
        )

        assertEquals(1, projects.deleteAndDetachConversations("project-1"))

        assertEquals(emptyList<ChatProjectEntity>(), projects.observeAll().first())
        val preservedChat = conversations.getById("chat-1")
        assertNotNull(preservedChat)
        assertEquals(null, preservedChat?.projectId)
        assertEquals("Important conversation", preservedChat?.title)
    }
    @Test
    fun deletingProjectPreservesMessagesAndAttachmentsAfterDatabaseReopen(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database.close()
        context.deleteDatabase("project-lifecycle-persistent.db")
        database = Room.databaseBuilder(context, AppDatabase::class.java, "project-lifecycle-persistent.db")
            .allowMainThreadQueries().build()
        projects = database.chatProjectDao()
        conversations = database.conversationDao()
        messages = database.conversationMessageDao()
        attachments = database.chatAttachmentDao()

        projects.insert(ChatProjectEntity("project-persist", "Persistent", 1L))
        conversations.insert(ConversationEntity("chat-persist", 2L, "History", projectId = "project-persist"))
        messages.insert(ConversationMessageEntity("message-persist", "chat-persist", null, "user", "Keep this message", 3L))
        attachments.insert(ChatAttachmentEntity(
            id = "attachment-persist", conversationId = "chat-persist", displayName = "notes.txt",
            mimeType = "text/plain", storedPath = "/not-a-real-file/notes.txt", sizeBytes = 10L,
            extractedText = "Keep this attachment", addedAt = 4L
        ))

        assertEquals(1, projects.deleteAndDetachConversations("project-persist"))
        database.close()

        database = Room.databaseBuilder(context, AppDatabase::class.java, "project-lifecycle-persistent.db")
            .allowMainThreadQueries().build()
        projects = database.chatProjectDao()
        conversations = database.conversationDao()
        messages = database.conversationMessageDao()
        attachments = database.chatAttachmentDao()

        assertEquals(emptyList<ChatProjectEntity>(), projects.observeAll().first())
        assertEquals(null, conversations.getById("chat-persist")?.projectId)
        assertEquals("Keep this message", messages.getForConversation("chat-persist").single().content)
        assertEquals("Keep this attachment", attachments.getForConversation("chat-persist").single().extractedText)
        database.close()
        context.deleteDatabase("project-lifecycle-persistent.db")
        Unit
    }
}
