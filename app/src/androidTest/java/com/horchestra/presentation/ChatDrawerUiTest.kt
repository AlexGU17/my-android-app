package com.horchestra.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.waitUntil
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
        composeRule.onAllNodesWithText("?").onFirst().performClick()
        composeRule.onNodeWithText("О программе").assertIsDisplayed()
        composeRule.onNodeWithText("Версия 2.7 (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Закрыть").performClick()
    }

    @Test
    fun selectingConcreteChatUpdatesSelectionAndWritesUserEvent() {
        openDrawer()
        composeRule.onNodeWithText("Новый чат").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Новый диалог").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("chat-row-Новый диалог").assertIsDisplayed()
        composeRule.onNodeWithTag("chat-row-Новый диалог").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onNodeWithText("☰").fetchSemanticsNodes().isNotEmpty()
        }

        openDrawer()
        composeRule.onNodeWithTag("chat-row-Новый диалог").assertIsSelected()
        composeRule.onNodeWithText("Диагностика").performClick()
        composeRule.onNodeWithText("Обновить").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("Выбран чат").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Выбран чат").assertIsDisplayed()
    }
}
