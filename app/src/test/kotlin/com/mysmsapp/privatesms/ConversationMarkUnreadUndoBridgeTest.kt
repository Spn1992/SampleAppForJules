package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationMarkUnreadUndoBridgeTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `conversation mark unread exit displays inbox banner once and Undo targets single thread`() {
        val undoneTargets = mutableListOf<Pair<Long, String>>()
        var consumedCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                TestConversationMarkUnreadNavHost(
                    onConsumed = { consumedCount += 1 },
                    onUndoTarget = { threadId, senderAddress ->
                        undoneTargets += threadId to senderAddress
                    },
                )
            }
        }

        composeRule.onNodeWithTag("open_conversation_button").performClick()
        composeRule.onNodeWithTag("confirm_mark_unread_exit_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Marked 1 conversation as unread.").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, consumedCount)
        assertEquals(listOf(42L to "+919820144510"), undoneTargets)
    }
}

@Composable
private fun TestConversationMarkUnreadNavHost(
    onConsumed: () -> Unit,
    onUndoTarget: (Long, String) -> Unit,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    NavHost(
        navController = navController,
        startDestination = AppRoutes.Inbox,
    ) {
        composable<AppRoutes.Inbox> { inboxBackStackEntry ->
            var statusBanner by remember { mutableStateOf<String?>(null) }
            var undoAction by remember { mutableStateOf<(() -> Unit)?>(null) }
            ConsumeConversationMarkedUnreadExitEffect(
                backStackEntry = inboxBackStackEntry,
                onMarkedUnread = { threadId, senderAddress ->
                    onConsumed()
                    statusBanner =
                        context.resources.getQuantityString(
                            R.plurals.inbox_feedback_marked_unread,
                            1,
                            1,
                        )
                    undoAction = { onUndoTarget(threadId, senderAddress) }
                },
            )
            Column {
                TextButton(
                    onClick = {
                        navController.navigate(
                            AppRoutes.conversationRoute(
                                senderAddress = "+919820144510",
                                threadId = 42L,
                            ),
                        )
                    },
                    modifier = Modifier.testTag("open_conversation_button"),
                ) {
                    Text("Open Conversation")
                }
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                    threads = emptyList(),
                    vaultTrashInventory = emptyVaultTrashInventory(),
                    statusBannerMessage = statusBanner,
                    onUndoStatusBanner = undoAction,
                    onDismissStatusBanner = {
                        statusBanner = null
                        undoAction = null
                    },
                    onOpenSettingsClick = {},
                    onOpenComposeClick = {},
                    onOpenVaultAndRecycleBinClick = {},
                )
            }
        }
        composable<AppRoutes.Conversation> {
            TextButton(
                onClick = {
                    deliverConversationMarkedUnreadExit(
                        navController = navController,
                        threadId = 42L,
                        senderAddress = "+919820144510",
                    )
                    navController.popBackStack()
                },
                modifier = Modifier.testTag("confirm_mark_unread_exit_button"),
            ) {
                Text("Mark Unread Exit")
            }
        }
    }
}

private fun emptyVaultTrashInventory(): VaultTrashInventory =
    VaultTrashInventory(
        vaultConversationCount = 0,
        vaultMessageCount = 0,
        vaultMmsPhotoCount = 0,
        isVaultBiometricLocked = true,
        recycleBinMessageCount = 0,
        recycleBinMmsCount = 0,
        recycleBinLeadItemTitle = null,
        hiddenThreads = emptyList(),
    )
