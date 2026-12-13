package com.horchestra.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNode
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

    private fun openDrawer() {
        composeRule.onNodeWithText("☰").performClick()
    }

    @Test
    fun helpButtonOpensAboutDialogWithVersion() {
        openDrawer()
        composeRule.onNodeWithTag("drawer-help-button").performClick()
        composeRule.onNodeWithText("О программе").assertIsDisplayed()
        composeRule.onNodeWithTag("about-version").assertIsDisplayed()
        composeRule.onNodeWithTag("about-version").assertIsDisplayed()
        composeRule.onNodeWithText("Закрыть").performClick()
    }

    @Test
    fun selectingConcreteChatUpdatesSelectionAndWritesUserEvent() {
        openDrawer()
        composeRule.onNodeWithTag("drawer-new-chat-button").performClick()

        // Creating a chat intentionally closes the drawer; reopen it before querying drawer rows.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("☰").assertIsDisplayed() }.isSuccess
        }
        openDrawer()

        // Wait for the Room-backed conversation flow to publish the newly created row.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNode(hasText("Новый диалог") and isSelected()).assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("chat-row-Новый диалог").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-row-Новый диалог").performClick()

        // Selecting a conversation closes the drawer; reopen it to verify selected semantics.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("☰").assertIsDisplayed() }.isSuccess
        }
        openDrawer()
        composeRule.onNodeWithTag("chat-row-Новый диалог").assertIsSelected()

        // The diagnostics screen reads persisted LogEntry rows from the same error-log store.
        composeRule.onNodeWithText("Диагностика").performClick()
        composeRule.onNodeWithText("Обновить").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeRule.onNodeWithText("Выбран чат").assertIsDisplayed() }.isSuccess
        }
        composeRule.onNodeWithText("Выбран чат").assertIsDisplayed()
    }
}
