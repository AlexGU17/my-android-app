package com.horchestra.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.dao.ChatProjectDao
import com.horchestra.data.dao.ConversationDao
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

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        projects = database.chatProjectDao()
        conversations = database.conversationDao()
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

        projects.detachConversations("project-1")
        projects.delete("project-1")

        assertEquals(emptyList<ChatProjectEntity>(), projects.observeAll().first())
        val preservedChat = conversations.getById("chat-1")
        assertNotNull(preservedChat)
        assertEquals(null, preservedChat?.projectId)
        assertEquals("Important conversation", preservedChat?.title)
    }
}
