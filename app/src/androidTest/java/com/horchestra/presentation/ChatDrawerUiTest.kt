package com.horchestra.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatDrawerUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun waitForDrawerOpen() {
        // The header action proves that the sheet itself is open.
        // The footer assertion separately verifies that short screens do not clip its actions.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("drawer-help-button").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drawer-new-chat-button").assertIsDisplayed()
    }

    private fun waitForDrawerClosed() {
        // Finish the close animation before asserting that drawer content has left semantics.
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("drawer-new-chat-button").assertDoesNotExist()
            }.isSuccess
        }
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

        // Wait for the drawer transition itself, not the always-visible menu icon underneath it.
        waitForDrawerClosed()
        openDrawer()

        // The row exposes its title and selected state on one merged semantics node.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasContentDescription("Новый диалог"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val chatRows = composeRule.onAllNodes(hasContentDescription("Новый диалог"))
        val selectedRowIndex = chatRows.fetchSemanticsNodes().lastIndex
        chatRows[selectedRowIndex].assertIsDisplayed().performClick()

        // Selection closes the drawer; reopen only after its content has left the semantics tree.
        waitForDrawerClosed()
        openDrawer()
        val selectedChatRows = composeRule.onAllNodes(hasContentDescription("Новый диалог"))
        val selectedChatRowIndex = selectedChatRows.fetchSemanticsNodes().lastIndex
        selectedChatRows[selectedChatRowIndex].assertIsSelected()

        // Selecting a chat emits chat_selected / "Выбран чат" to the persistent Room log.
        composeRule.onNodeWithText("Диагностика").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Обновить").assertIsDisplayed() }.isSuccess
        }

        // Log writes are asynchronous; refresh again if the first query races the writer coroutine.
        var eventVisible = false
        repeat(10) {
            if (!eventVisible) {
                composeRule.onNodeWithText("Обновить").performClick()
                eventVisible = runCatching {
                    composeRule.waitUntil(timeoutMillis = 1_000) {
                        runCatching {
                            composeRule.onNodeWithText("Выбран чат").assertIsDisplayed()
                        }.isSuccess
                    }
                }.isSuccess
            }
        }
        composeRule.onNodeWithText("Выбран чат").assertIsDisplayed()
    }
}
