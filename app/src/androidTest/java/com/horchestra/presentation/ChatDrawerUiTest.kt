package com.horchestra.presentation

import android.content.Context

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.data.AppDatabase
import com.horchestra.data.ChatAttachmentEntity
import com.horchestra.data.ChatProjectEntity
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatDrawerUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun waitForDrawerOpen() {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("drawer-help-button").assertIsDisplayed()
                composeRule.onNodeWithTag("drawer-new-chat-button").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.waitForIdle()
    }

    private fun waitForDrawerClosed() {
        // Wait for DrawerState itself to settle at Closed. Sheet children can become
        // non-displayed before the closing animation has actually completed.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("main-drawer-closed").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.waitForIdle()
    }

    private fun openDrawer() {
        composeRule.onNodeWithTag("main-menu-button").assertIsDisplayed().performClick()
        waitForDrawerOpen()
    }

    @Test
    fun helpButtonOpensAboutDialogWithVersion() {
        openDrawer()
        composeRule.onNodeWithTag("drawer-help-button").performClick()
        composeRule.onNodeWithText("О программе").assertIsDisplayed()
        composeRule.onNodeWithTag("about-version").assertIsDisplayed()
        composeRule.onNodeWithText("Закрыть").performClick()
    }

    @Test
    fun selectingConcreteChatUpdatesSelectionAndWritesUserEvent() {
        openDrawer()
        composeRule.onNodeWithTag("drawer-new-chat-button").performClick()
        waitForDrawerClosed()

        openDrawer()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasContentDescription("Новый диалог"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // A chat row appears in both the pinned and all-chat sections when pinned.
        // Select the last visible matching row and verify its selected semantics state.
        val chatRows = composeRule.onAllNodes(hasContentDescription("Новый диалог"))
        val selectedRowIndex = chatRows.fetchSemanticsNodes().lastIndex
        val selectionStartedAt = System.currentTimeMillis()
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        // Open the same on-disk Room database used by the app. The androidTest
        // source set is not part of the production SingletonComponent graph.
        val testDatabase = Room.databaseBuilder(
            targetContext,
            AppDatabase::class.java,
            "h-orchestra.db"
        ).build()
        try {
            val errorLogDao = testDatabase.errorLogDao()
            // Selecting a chat closes the modal drawer immediately after the
            // selection event is committed. Do not poll a drawer row after it has
            // intentionally left the semantics tree; verify the selected chat in
            // the persistent workspace header instead.
            chatRows[selectedRowIndex].performScrollTo().assertIsDisplayed().performClick()
            waitForDrawerClosed()
            composeRule.onNodeWithTag("selected-chat-title")
                .assertIsDisplayed()
                .assertTextEquals("Новый диалог")

            // Stage 1: inspect the Room table with broad filters. This distinguishes a
            // missing write from a later DAO-filter or Compose rendering problem.
            val queryFrom = selectionStartedAt - 1_000L
            // The logger writes asynchronously; wait for persistence instead of
            // mistaking a scheduling race for a missing Room event.
            composeRule.waitUntil(timeoutMillis = 10_000) {
                runBlocking {
                    errorLogDao.getFiltered(
                        queryFrom, System.currentTimeMillis() + 10_000L,
                        LogLevel.values().map { it.name }, null, null
                    ).any {
                        it.operationStage == "chat_selected" &&
                            it.component == "ChatWorkspace" &&
                            it.message == "Выбран чат"
                    }
                }
        }
            val queryTo = System.currentTimeMillis() + 10_000L
            val roomRows = runBlocking {
                errorLogDao.getFiltered(
                    queryFrom, System.currentTimeMillis() + 10_000L,
                    LogLevel.values().map { it.name }, null, null
                )
        }
            val persistedEvent = roomRows.lastOrNull {
                it.operationStage == "chat_selected" &&
                    it.component == "ChatWorkspace" &&
                    it.message == "Выбран чат"
        } ?: throw AssertionError(
                "ROOM WRITE FAILED: no chat_selected row found. Total rows=${runBlocking { errorLogDao.countTotal() }}"
            )

            // Stage 2: repeat the Diagnostics level/component filters against the DAO.
            val diagnosticsRows = runBlocking {
                errorLogDao.getFiltered(
                    queryFrom, queryTo, listOf(LogLevel.INFO.name), "ChatWorkspace", null
                )
        }
            assert(
                diagnosticsRows.any { it.id == persistedEvent.id }
            ) { "DAO FILTER FAILED: Room contains event ${persistedEvent.id}, but Diagnostics filters excluded it." }

            // Stage 3: verify Compose renders the exact persisted row, not merely any
            // record with the same message.
            val entryTag = "diagnostics-entry-${persistedEvent.id}"

            // Verify the same selection emitted a persisted user event by opening Diagnostics.
            openDrawer()
            composeRule.onNodeWithTag("drawer-destination-Диагностика").performScrollTo().assertIsDisplayed().performClick()
            waitForDrawerClosed()
            composeRule.onNodeWithTag("drawer-page-title").assertIsDisplayed()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                runCatching { composeRule.onNodeWithText("Обновить").performScrollTo().assertIsDisplayed() }.isSuccess
        }

            composeRule.onNodeWithText("Обновить").performScrollTo().performClick()
            // Wait for the asynchronous ViewModel query to finish. LazyColumn
            // composes only visible rows, so an off-screen row is absent from
            // the semantics tree until the list is scrolled to it.
            composeRule.waitUntil(timeoutMillis = 10_000) {
                runCatching {
                    // Diagnostics is inside a vertically scrollable page. Scrolling
                    // the Refresh button into view can leave the status Text below
                    // the viewport; assertIsDisplayed() alone then times out even
                    // after the ViewModel has refreshed successfully.
                    composeRule.onNodeWithText("Ошибок:", substring = true)
                        .performScrollTo()
                        .assertIsDisplayed()
                }.isSuccess
            }
            composeRule.onNodeWithTag("diagnostics-entries-list")
                .performScrollTo()
                .performScrollToNode(hasTestTag(entryTag))
            // The same event is also rendered in the unified Core/HODS list, so
            // a global text matcher is ambiguous. The persisted Room row is already
            // located by its unique ID-based tag above.
            composeRule.onNodeWithTag(entryTag).assertIsDisplayed()
        } finally {
            testDatabase.close()
        }
    }
    @Test
    fun selectedConversationAndMessageSurviveDatabaseReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val chatId = "ui-database-reopen-chat"
        val messageId = "ui-database-reopen-message"
        val preferences = context.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE)
        val previousSelectedId = preferences.getString("selected_conversation_id", null)
        val database = Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db").build()
        try {
            database.conversationDao().insert(
                ConversationEntity(chatId, System.currentTimeMillis(), "Database reopen persistence chat")
            )
            database.conversationMessageDao().insert(
                ConversationMessageEntity(
                    messageId, chatId, null, "user",
                    "Message must remain after database reopen", System.currentTimeMillis()
                )
            )
            assertTrue(
                "Selected conversation preference must be committed",
                preferences.edit().putString("selected_conversation_id", chatId).commit()
            )
        } finally {
            database.close()
        }

        // Reopen Room in the same instrumentation process. A real app-process
        // restart is exercised separately by ProcessRestartRestoreInstrumentedTest;
        // force-stopping the target package from this test would kill its runner.
        val reopenedDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db").build()
        try {
            assertNotNull(reopenedDatabase.conversationDao().getById(chatId))
            assertEquals(
                "Message must remain after database reopen",
                reopenedDatabase.conversationMessageDao().getForConversation(chatId)
                    .single { it.id == messageId }.content
            )
            assertEquals(
                chatId,
                context.getSharedPreferences("chat_workspace_state", Context.MODE_PRIVATE)
                    .getString("selected_conversation_id", null)
            )
        } finally {
            reopenedDatabase.close()
            val cleanup = Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db").build()
            try {
                cleanup.conversationMessageDao().deleteForConversation(chatId)
                cleanup.conversationDao().delete(chatId)
            } finally {
                cleanup.close()
                val editor = preferences.edit()
                if (previousSelectedId == null) editor.remove("selected_conversation_id")
                else editor.putString("selected_conversation_id", previousSelectedId)
                editor.commit()
            }
        }
    }

    @Test
    fun projectRenameDeletePreservesChatAndChatAttachmentCanBeDeletedIndependently() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db")
            .enableMultiInstanceInvalidation()
            .build()
        val attachmentFile = File(context.filesDir, "ui-project-attachment.txt").apply { writeText("attachment content") }
        val otherAttachmentFile = File(context.filesDir, "ui-other-attachment.txt").apply { writeText("other content") }

        runBlocking {
            database.chatProjectDao().insert(ChatProjectEntity("ui-project-lifecycle", "Original project", System.currentTimeMillis()))
            database.conversationDao().insert(ConversationEntity("ui-project-chat", System.currentTimeMillis(), "Project lifecycle chat", projectId = "ui-project-lifecycle"))
            database.conversationMessageDao().insert(ConversationMessageEntity("ui-project-message", "ui-project-chat", null, "user", "History must survive project deletion", System.currentTimeMillis()))
            database.chatAttachmentDao().insert(ChatAttachmentEntity("ui-project-attachment", "ui-project-chat", "ui-project-attachment.txt", "text/plain", attachmentFile.absolutePath, attachmentFile.length(), "attachment content", System.currentTimeMillis()))
            database.conversationDao().insert(ConversationEntity("ui-other-chat", System.currentTimeMillis(), "Other chat"))
            database.chatAttachmentDao().insert(ChatAttachmentEntity("ui-other-attachment", "ui-other-chat", "other.txt", "text/plain", otherAttachmentFile.absolutePath, otherAttachmentFile.length(), "other attachment", System.currentTimeMillis()))
        }

        try {
            // Projects is a first-level destination in the application drawer.
            // Verify navigation by the destination's stable workspace test tag.
            openDrawer()
            composeRule.onNodeWithTag("drawer-destination-Проекты")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            waitForDrawerClosed()
            composeRule.onNodeWithTag("projects-workspace").assertIsDisplayed()
            composeRule.waitUntil(10_000) {
                runCatching {
                    composeRule.onNodeWithTag("projects-project-row-ui-project-lifecycle").assertIsDisplayed()
                }.isSuccess
            }

            composeRule.onNodeWithTag("projects-project-menu-ui-project-lifecycle")
                .performClick()
            composeRule.onNodeWithText("Переименовать").performClick()
            val renameField = composeRule.onNodeWithTag("projects-rename-field")
            renameField.performTextClearance()
            renameField.performTextInput("Renamed project")
            composeRule.onNodeWithText("Сохранить").performClick()
            composeRule.waitUntil(10_000) {
                runBlocking {
                    database.chatProjectDao().observeAll().first()
                        .any { it.id == "ui-project-lifecycle" && it.name == "Renamed project" }
                }
            }

            composeRule.onNodeWithTag("projects-project-menu-ui-project-lifecycle").performClick()
            composeRule.onNodeWithText("Удалить проект").performClick()
            composeRule.onNodeWithText("Удалить проект").performClick()
            composeRule.waitUntil(10_000) {
                runBlocking {
                    database.chatProjectDao().observeAll().first()
                        .none { it.id == "ui-project-lifecycle" }
                }
            }
            runBlocking {
                assertEquals(null, database.conversationDao().getById("ui-project-chat")?.projectId)
                assertEquals(
                    "History must survive project deletion",
                    database.conversationMessageDao().getForConversation("ui-project-chat").single().content
                )
                assertNotNull(database.chatAttachmentDao().getById("ui-project-attachment"))
            }

            // The first click on the preserved row switches the activity to Chats.
            // Reopen the drawer and select the chat from its visible chat list again.
            openDrawer()
            composeRule.onNodeWithTag("chat-row-ui-project-chat")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            waitForDrawerClosed()
            composeRule.waitUntil(10_000) {
                runCatching {
                    composeRule.onNodeWithTag("delete-chat-attachment-ui-project-attachment").assertIsDisplayed()
                }.isSuccess
            }
            composeRule.onNodeWithTag("delete-chat-attachment-ui-project-attachment").performClick()
            composeRule.onNodeWithText("Удалить", substring = false).performClick()
            composeRule.waitUntil(10_000) {
                runBlocking { database.chatAttachmentDao().getById("ui-project-attachment") == null }
            }
            assertEquals(false, attachmentFile.exists())
            runBlocking { assertNotNull(database.chatAttachmentDao().getById("ui-other-attachment")) }
            assertEquals(true, otherAttachmentFile.exists())
        } finally {
            runCatching {
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM chat_attachments WHERE id IN (?, ?)",
                    arrayOf("ui-project-attachment", "ui-other-attachment")
                )
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM conversation_messages WHERE conversation_id IN (?, ?)",
                    arrayOf("ui-project-chat", "ui-other-chat")
                )
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM conversations WHERE id IN (?, ?)",
                    arrayOf("ui-project-chat", "ui-other-chat")
                )
            }
            attachmentFile.delete()
            otherAttachmentFile.delete()
            database.close()
        }
    }

}
