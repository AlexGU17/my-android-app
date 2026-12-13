package com.horchestra.presentation

import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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

    @Test
    fun helpButtonOpensAboutDialogWithVersion() {
        composeRule.onNodeWithText("☰").performClick()
        composeRule.onNodeWithText("?").assertExists().performClick()
        composeRule.onNodeWithText("О программе").assertExists()
        composeRule.onNodeWithText("Версия 2.7 (1)").assertExists()
    }

    @Test
    fun chatDrawerShowsChatSectionAndEmptyStateOrChatRows() {
        composeRule.onNodeWithText("☰").performClick()
        composeRule.onNodeWithText("Чаты").assertExists()
        composeRule.onNodeWithText("Новый чат").assertExists()
    }
}
