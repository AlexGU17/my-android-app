package com.horchestra.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.horchestra.data.repository.RoomConversationRepository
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

/**
 * Instrumentation tests against a real SQLite file. Reopening the same file
 * verifies persistence across database instances (the closest deterministic
 * automated check to an application process restart).
 */
@RunWith(AndroidJUnit4::class)
class RoomPersistenceInstrumentedTest {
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
