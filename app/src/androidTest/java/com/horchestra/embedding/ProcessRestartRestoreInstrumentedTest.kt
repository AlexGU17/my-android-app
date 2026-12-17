package com.horchestra.embedding

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.data.AppDatabase
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.presentation.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking

/**
 * Runs in a fresh app process after CI has force-stopped app.horchestra.
 * The seed and restore phases are deliberately separate instrumentation invocations:
 * the runner must never force-stop the package in which it is executing.
 */
@RunWith(AndroidJUnit4::class)
class ProcessRestartSeedInstrumentedTest {
    @Test
    fun persistSelectedConversationAndMessageBeforeForceStop() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db").build()
        try {
            val chatId = "ci-process-restart-chat"
            val messageId = "ci-process-restart-message"
            database.conversationDao().insert(
                ConversationEntity(chatId, System.currentTimeMillis(), "CI process restart chat")
            )
            database.conversationMessageDao().insert(
                ConversationMessageEntity(
                    messageId, chatId, null, "user",
                    "CI message must survive a real app process restart", System.currentTimeMillis()
                )
            )
            assertTrue(
                "Selected chat preference was not committed",
                context.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE)
                    .edit().putString("selected_conversation_id", chatId).commit()
            )
            assertNotNull(database.conversationDao().getById(chatId))
            assertEquals(1, database.conversationMessageDao().getForConversation(chatId).size)
        } finally {
            database.close()
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ChatWorkspaceProcessRestartRestoreInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun selectedConversationAndMessageRestoreInNewAppProcess(): Unit {
        runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val previousPid = InstrumentationRegistry.getArguments().getString("previousPid")?.toIntOrNull()
        assertNotNull("CI must pass the PID captured before force-stop", previousPid)
        assertTrue(
            "Restore instrumentation is not running in a new app process: previousPid=$previousPid currentPid=${android.os.Process.myPid()}",
            previousPid != android.os.Process.myPid()
        )

        val chatId = "ci-process-restart-chat"
        val messageId = "ci-process-restart-message"
        val database = Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db").build()
        try {
            assertNotNull("Conversation row was lost after force-stop", database.conversationDao().getById(chatId))
            val messages = database.conversationMessageDao().getForConversation(chatId)
            assertEquals(1, messages.count { it.id == messageId })
            assertEquals(
                "CI message must survive a real app process restart",
                messages.single { it.id == messageId }.content
            )
            assertEquals(
                "Selected conversation ID was lost after force-stop",
                chatId,
                context.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE)
                    .getString("selected_conversation_id", null)
            )
        } finally {
            database.close()
        }

        // MainActivity is created by the Compose rule in this newly started process.
        // Verify that the production ViewModel consumes the persisted selection.
        composeRule.waitUntil(timeoutMillis = 15_000) {
            runCatching {
                composeRule.onNodeWithTag("selected-chat-title")
                    .assertIsDisplayed()
                    .assertTextEquals("CI process restart chat")
            }.isSuccess
        }
        composeRule.onNodeWithTag("selected-chat-title")
            .assertIsDisplayed()
            .assertTextEquals("CI process restart chat")
        }
    }
}
