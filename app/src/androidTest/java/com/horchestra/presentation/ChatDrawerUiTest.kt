package com.horchestra.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        chatRows[selectedRowIndex].performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { chatRows[selectedRowIndex].assertIsSelected() }.isSuccess
        }
        chatRows[selectedRowIndex].assertIsSelected()
        waitForDrawerClosed()

        // Verify the same selection emitted a persisted user event by opening Diagnostics.
        openDrawer()
        composeRule.onNodeWithTag("drawer-destination-Диагностика").performScrollTo().assertIsDisplayed().performClick()
        waitForDrawerClosed()
        composeRule.onNodeWithTag("drawer-page-title").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Обновить").performScrollTo().assertIsDisplayed() }.isSuccess
        }

        // Log writes are persisted asynchronously. Refresh and wait for the
        // event to arrive instead of issuing several refreshes in one UI frame.
        var eventVisible = false
        repeat(10) {
            if (!eventVisible) {
                composeRule.onNodeWithText("Обновить").performScrollTo().performClick()
                runCatching {
                    composeRule.waitUntil(timeoutMillis = 1_000) {
                        composeRule.onAllNodesWithText("Выбран чат")
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    composeRule.onNodeWithTag("diagnostics-entries-list")
                        .performScrollToNode(hasText("Выбран чат"))
                    val matchingEvents = composeRule.onAllNodesWithText("Выбран чат")
                    eventVisible = matchingEvents.fetchSemanticsNodes().indices.any { index ->
                        runCatching { matchingEvents[index].assertIsDisplayed() }.isSuccess
                    }
                }
            }
        }
        assert(eventVisible) { "Persisted chat-selection event was not visible in Diagnostics after refresh." }
    }
}
