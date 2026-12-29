package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.feature.offers.OffersDestination
import com.mysmsapp.privatesms.feature.offers.OffersScreen
import com.mysmsapp.privatesms.feature.offers.OffersUiState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w412dp-h915dp-xhdpi")
class ConversationArchiveUndoRoutingTest {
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
    fun `deliverConversationArchivedExit falls back to Inbox only when previousBackStackEntry is null`() {
        val inboxHandle = SavedStateHandle()
        val inboxEntry = mockk<NavBackStackEntry> { every { savedStateHandle } returns inboxHandle }
        val navController =
            mockk<NavController> {
                every { previousBackStackEntry } returns null
                every { getBackStackEntry<AppRoutes.Inbox>() } returns inboxEntry
            }

        deliverConversationArchivedExit(
            navController = navController,
            threadId = 88L,
            senderAddress = " +919820144510 ",
        )

        assertEquals(88L, inboxHandle.get<Long>(CONVERSATION_ARCHIVED_THREAD_ID_KEY))
        assertEquals("+919820144510", inboxHandle.get<String>(CONVERSATION_ARCHIVED_SENDER_KEY))
        assertNotNull(inboxHandle.get<Long>(CONVERSATION_ARCHIVED_NONCE_KEY))
    }

    @Test
    fun `archiving from Offers shows Undo snackbar on Offers restores Room state and leaves Inbox clean`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val sorter = RecordingInboxSorter()
        var inboxConsumedCount = 0
        try {
            val threadKey =
                SenderAddressNormalizer.DEFAULT
                    .buildCandidateThreadKeys(threadId = 55L, senderAddress = "AX-SWIGGY")
                    .first()
            runBlocking {
                db.threadTriageStateDao().upsert(
                    ThreadTriageStateEntity(threadKey = threadKey, isArchived = true, updatedAtMillis = 1_000L),
                )
            }
            composeRule.setContent {
                MySmsTheme(darkTheme = false) {
                    OffersArchiveNavHost(
                        db = db,
                        sorter = sorter,
                        onInboxArchivedConsumed = { inboxConsumedCount += 1 },
                    )
                }
            }
            composeRule.onNodeWithTag("open_offers_button").performClick()
            composeRule.onNodeWithTag("open_source_sms_button").performClick()
            composeRule.onNodeWithTag("archive_conversation_button").performClick()
            composeRule.waitForIdle()

            val expectedArchivedMessage =
                context.resources.getQuantityString(R.plurals.inbox_feedback_archived_conversations, 1, 1)
            composeRule.onNodeWithText(expectedArchivedMessage).assertIsDisplayed()
            composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            val restoredState = runBlocking { db.threadTriageStateDao().getByThreadKey(threadKey) }
            assertFalse(restoredState?.isArchived == true)
            assertEquals(1, sorter.refreshCalls)

            composeRule.onNodeWithTag("offers_back_button").performClick()
            composeRule.waitForIdle()
            assertEquals(0, inboxConsumedCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun `archiving chained conversation shows Undo snackbar on prior conversation without polluting Inbox`() {
        var inboxConsumedCount = 0
        val undoneTargets = mutableListOf<Pair<Long, String>>()
        var priorConversationHandle: SavedStateHandle? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ChainedConversationArchiveNavHost(
                    onPriorHandleReady = { priorConversationHandle = it },
                    onInboxArchivedConsumed = { inboxConsumedCount += 1 },
                    onUndoArchive = { threadId, sender ->
                        undoneTargets += threadId to sender
                        true
                    },
                )
            }
        }

        composeRule.onNodeWithTag("open_first_chat_button").performClick()
        composeRule.onNodeWithTag("open_participant_chat_button").performClick()
        composeRule.onNodeWithTag("archive_conversation_button").performClick()
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedArchivedMessage =
            context.resources.getQuantityString(R.plurals.inbox_feedback_archived_conversations, 1, 1)
        composeRule.onNodeWithText(expectedArchivedMessage).assertIsDisplayed()
        assertNull(priorConversationHandle?.get<Long>(CONVERSATION_ARCHIVED_NONCE_KEY))
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(99L to "+919820100099"), undoneTargets)
        assertEquals(0, inboxConsumedCount)
    }
}

@Composable
private fun OffersArchiveNavHost(
    db: PrivateSmsDatabase,
    sorter: BackgroundInboxSorter,
    onInboxArchivedConsumed: () -> Unit,
) {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = AppRoutes.Inbox) {
        composable<AppRoutes.Inbox> { inboxEntry ->
            ConsumeConversationArchivedExitEffect(
                backStackEntry = inboxEntry,
                onArchived = { _, _ -> onInboxArchivedConsumed() },
            )
            TextButton(
                onClick = { navController.navigate(OffersDestination) },
                modifier = Modifier.testTag("open_offers_button"),
            ) {
                Text("Open Offers")
            }
        }
        composable<OffersDestination> { offersEntry ->
            val offersSnackbarHostState = remember { SnackbarHostState() }
            ConsumeConversationArchivedExitSnackbarEffect(
                backStackEntry = offersEntry,
                snackbarHostState = offersSnackbarHostState,
                onUndoArchive = { threadId, sender ->
                    unarchiveConversationThread(
                        threadId = threadId,
                        senderAddress = sender,
                        privateSmsDatabase = db,
                        backgroundInboxSorter = sorter,
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                },
            )
            Column {
                TextButton(
                    onClick = { navController.navigate(AppRoutes.conversationRoute("AX-SWIGGY", threadId = 55L)) },
                    modifier = Modifier.testTag("open_source_sms_button"),
                ) {
                    Text("Open Source SMS")
                }
                OffersScreen(
                    state = OffersUiState(),
                    onBackClick = { navController.popBackStack() },
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    snackbarHostState = offersSnackbarHostState,
                )
            }
        }
        composable<AppRoutes.Conversation> { entry ->
            val route = entry.toRoute<AppRoutes.Conversation>()
            TextButton(
                onClick = {
                    deliverConversationArchivedExit(navController, route.threadId, route.senderAddress)
                    navController.popBackStack()
                },
                modifier = Modifier.testTag("archive_conversation_button"),
            ) {
                Text("Archive Chat")
            }
        }
    }
}

@Composable
private fun ChainedConversationArchiveNavHost(
    onPriorHandleReady: (SavedStateHandle) -> Unit,
    onInboxArchivedConsumed: () -> Unit,
    onUndoArchive: suspend (Long, String) -> Boolean,
) {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = AppRoutes.Inbox) {
        composable<AppRoutes.Inbox> { inboxEntry ->
            ConsumeConversationArchivedExitEffect(
                backStackEntry = inboxEntry,
                onArchived = { _, _ -> onInboxArchivedConsumed() },
            )
            TextButton(
                onClick = { navController.navigate(AppRoutes.conversationRoute("AX-GROUP", threadId = 10L)) },
                modifier = Modifier.testTag("open_first_chat_button"),
            ) {
                Text("Open First Chat")
            }
        }
        composable<AppRoutes.Conversation> { entry ->
            val route = entry.toRoute<AppRoutes.Conversation>()
            val snackbarHostState = remember { SnackbarHostState() }
            if (route.threadId == 10L) {
                onPriorHandleReady(entry.savedStateHandle)
            }
            ConsumeConversationArchivedExitSnackbarEffect(
                backStackEntry = entry,
                snackbarHostState = snackbarHostState,
                onUndoArchive = onUndoArchive,
            )
            Scaffold(snackbarHost = { SnackbarHost(hostState = snackbarHostState) }) { padding ->
                Column(modifier = Modifier.padding(padding)) {
                    if (route.threadId == 10L) {
                        TextButton(
                            onClick = {
                                navController.navigate(
                                    AppRoutes.conversationRoute("+919820100099", threadId = 99L),
                                )
                            },
                            modifier = Modifier.testTag("open_participant_chat_button"),
                        ) {
                            Text("Message Participant")
                        }
                    } else {
                        TextButton(
                            onClick = {
                                deliverConversationArchivedExit(navController, route.threadId, route.senderAddress)
                                navController.popBackStack()
                            },
                            modifier = Modifier.testTag("archive_conversation_button"),
                        ) {
                            Text("Archive Chat")
                        }
                    }
                }
            }
        }
    }
}

private class RecordingInboxSorter : BackgroundInboxSorter {
    var refreshCalls: Int = 0
        private set

    override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

    override fun syncAuthorizationState() = Unit

    override fun startInitialSortIfAuthorized() = Unit

    override fun refreshInboxIfAuthorized() {
        refreshCalls += 1
    }
}
