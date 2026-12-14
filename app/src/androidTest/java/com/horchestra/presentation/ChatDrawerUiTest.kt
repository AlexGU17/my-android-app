package com.horchestra.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatDrawerUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun waitForDrawerState(expected: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                val node = composeRule.onNodeWithTag("drawer-state-probe", useUnmergedTree = true).fetchSemanticsNode()
                node.config[SemanticsProperties.StateDescription] == expected
            }.getOrDefault(false)
        }
        composeRule.waitForIdle()
    }

    private fun waitForDrawerOpen() {
        // Assert the real DrawerState transition, then separately verify visible content.
        waitForDrawerState("Open:Open")
        composeRule.onNodeWithTag("drawer-help-button").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer-new-chat-button").assertIsDisplayed()
    }

    private fun waitForDrawerClosed() {
        // Drawer content may remain composed off-screen; current/target state is authoritative.
        try {
            waitForDrawerState("Closed:Closed")
        } catch (failure: Throwable) {
            val actual = runCatching {
                composeRule.onNodeWithTag("drawer-state-probe", useUnmergedTree = true)
                    .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
            }.getOrNull()
            throw AssertionError("Drawer did not close; actual DrawerState=$actual", failure)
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
        chatRows[selectedRowIndex].performScrollTo().assertIsDisplayed().performClick()

        // Confirm the selection callback updated the selected state before testing
        // the independent DrawerState close transition.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { chatRows[selectedRowIndex].assertIsSelected() }.isSuccess
        }
        chatRows[selectedRowIndex].assertIsSelected()

        // Selection closes the drawer; reopen only after its content has left the semantics tree.
        waitForDrawerClosed()
        openDrawer()
        val selectedChatRows = composeRule.onAllNodes(hasContentDescription("Новый диалог"))
        val selectedChatRowIndex = selectedChatRows.fetchSemanticsNodes().lastIndex
        selectedChatRows[selectedChatRowIndex].assertIsSelected()

        // The drawer is open for the selection assertion. Dismiss it through the same
        // back-dispatch path used by Android, then wait for the real DrawerState to settle
        // before interacting with the diagnostics destination in the main content.
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        // Back dismisses the modal drawer but does not change the current destination.
        waitForDrawerClosed()

        // Navigate to Diagnostics through the drawer item; this changes the destination
        // and closes the drawer through the app's onNavigate handler.
        openDrawer()
        composeRule.onNodeWithText("Диагностика").assertIsDisplayed().performClick()
        waitForDrawerClosed()
        composeRule.onNodeWithText("Диагностика").assertIsDisplayed()

        // Selecting a chat emits chat_selected / "Выбран чат" to the persistent Room log.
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
