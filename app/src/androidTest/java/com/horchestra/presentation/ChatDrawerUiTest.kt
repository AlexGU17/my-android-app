package com.horchestra.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.runBlocking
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
                    composeRule.onNodeWithText("Записей:", substring = true)
                        .performScrollTo()
                        .assertIsDisplayed()
                }.isSuccess
            }
            composeRule.onNodeWithTag("diagnostics-entries-list")
                .performScrollTo()
                .performScrollToNode(hasTestTag(entryTag))
            composeRule.onNodeWithTag(entryTag).assertIsDisplayed()
            // The tagged row is the exact persisted entry. A global text query is
            // ambiguous because the workspace header shows the same message too.
            composeRule.onNodeWithTag(entryTag).assertIsDisplayed()
        } finally {
            testDatabase.close()
        }
    }
}
