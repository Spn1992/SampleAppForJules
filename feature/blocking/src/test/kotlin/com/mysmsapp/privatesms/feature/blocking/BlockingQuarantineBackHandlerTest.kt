package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class BlockingQuarantineBackHandlerTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val sampleQuarantined =
        listOf(
            QuarantinedMessageItem(
                smsId = "sms_1",
                senderAddress = "+15551234567",
                body = "Win a free prize now",
                timestampEpochMillis = 1_730_000_000_000L,
                reason = QuarantineReason.Spam,
            ),
            QuarantinedMessageItem(
                smsId = "sms_2",
                senderAddress = "+15559876543",
                body = "Unknown sender alert",
                timestampEpochMillis = 1_730_000_050_000L,
                reason = QuarantineReason.UnknownSender,
            ),
        )

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun systemBackOnQuarantineTabWithSelection_clearsSelectionBeforeExitingScreen() {
        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Empty,
                selectedTab = BlockingTab.QUARANTINED,
                quarantinedState = QuarantinedContentState.Populated(sampleQuarantined),
                selectedQuarantinedIds = setOf("sms_1"),
                totalQuarantinedCount = sampleQuarantined.size,
            ),
        )
        val clearSelectionCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                BlockingScreen(
                    state = uiState,
                    onClearQuarantinedSelection = {
                        clearSelectionCount.incrementAndGet()
                        uiState = uiState.copy(selectedQuarantinedIds = emptySet())
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_quarantined_list").assertIsDisplayed()

        // First system Back clears Quarantine selection and stays on screen
        triggerSystemBack()
        assertEquals(1, clearSelectionCount.get())
        assertTrue(uiState.selectedQuarantinedIds.isEmpty())
        assertEquals(0, parentBackCount.get())

        // Second system Back is not intercepted and delegates to parent back handler
        triggerSystemBack()
        assertEquals(1, clearSelectionCount.get())
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBackOnBlockRulesTab_isNotIntercepted() {
        val uiState =
            BlockingUiState(
                contentState = BlockingContentState.Empty,
                selectedTab = BlockingTab.BLOCK_RULES,
                quarantinedState = QuarantinedContentState.Populated(sampleQuarantined),
                selectedQuarantinedIds = setOf("sms_1"),
                totalQuarantinedCount = sampleQuarantined.size,
            )
        val clearSelectionCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                BlockingScreen(
                    state = uiState,
                    onClearQuarantinedSelection = { clearSelectionCount.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(0, clearSelectionCount.get())
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBackOnQuarantineTabWithEmptySelectionMode_exitsSelectionModeBeforeExitingScreen() {
        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Empty,
                selectedTab = BlockingTab.QUARANTINED,
                quarantinedState = QuarantinedContentState.Populated(sampleQuarantined),
                selectedQuarantinedIds = emptySet(),
                isQuarantineSelectionMode = true,
                totalQuarantinedCount = sampleQuarantined.size,
            ),
        )
        val clearSelectionCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                BlockingScreen(
                    state = uiState,
                    onClearQuarantinedSelection = {
                        clearSelectionCount.incrementAndGet()
                        uiState =
                            uiState.copy(
                                selectedQuarantinedIds = emptySet(),
                                isQuarantineSelectionMode = false,
                            )
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertIsDisplayed()

        // First system Back exits empty selection mode and hides QuarantineSelectionBar
        triggerSystemBack()
        assertEquals(1, clearSelectionCount.get())
        assertTrue(!uiState.isQuarantineSelectionMode)
        assertEquals(0, parentBackCount.get())
        composeRule.onNodeWithTag("blocking_quarantine_selection_bar").assertDoesNotExist()

        // Second system Back delegates to parent back handler
        triggerSystemBack()
        assertEquals(1, clearSelectionCount.get())
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBackOnQuarantineTab_clearsSelectionThenSearchQueryThenReasonFilterBeforeExiting() {
        var uiState by mutableStateOf(
            BlockingUiState(
                contentState = BlockingContentState.Empty,
                selectedTab = BlockingTab.QUARANTINED,
                quarantinedState = QuarantinedContentState.Populated(sampleQuarantined),
                quarantineSearchQuery = "prize",
                selectedQuarantineReasonFilter = QuarantineReasonFilter.SPAM,
                selectedQuarantinedIds = setOf("sms_1"),
                totalQuarantinedCount = sampleQuarantined.size,
            ),
        )
        val clearSelectionCount = AtomicInteger(0)
        val clearQueryCount = AtomicInteger(0)
        val clearFilterCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                BlockingScreen(
                    state = uiState,
                    onQuarantineSearchQueryChange = { updated ->
                        if (updated.isEmpty()) clearQueryCount.incrementAndGet()
                        uiState = uiState.copy(quarantineSearchQuery = updated)
                    },
                    onSelectQuarantineReasonFilter = { updated ->
                        if (updated == QuarantineReasonFilter.ALL) clearFilterCount.incrementAndGet()
                        uiState = uiState.copy(selectedQuarantineReasonFilter = updated)
                    },
                    onClearQuarantinedSelection = {
                        clearSelectionCount.incrementAndGet()
                        uiState = uiState.copy(selectedQuarantinedIds = emptySet())
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Back #1: clears multi-selection first
        triggerSystemBack()
        assertEquals(1, clearSelectionCount.get())
        assertTrue(uiState.selectedQuarantinedIds.isEmpty())
        assertEquals("prize", uiState.quarantineSearchQuery)
        assertEquals(QuarantineReasonFilter.SPAM, uiState.selectedQuarantineReasonFilter)
        assertEquals(0, parentBackCount.get())

        // Back #2: clears search query while preserving reason filter
        triggerSystemBack()
        assertEquals(1, clearQueryCount.get())
        assertEquals("", uiState.quarantineSearchQuery)
        assertEquals(QuarantineReasonFilter.SPAM, uiState.selectedQuarantineReasonFilter)
        assertEquals(0, parentBackCount.get())

        // Back #3: clears reason filter back to ALL
        triggerSystemBack()
        assertEquals(1, clearFilterCount.get())
        assertEquals(QuarantineReasonFilter.ALL, uiState.selectedQuarantineReasonFilter)
        assertEquals(0, parentBackCount.get())

        // Back #4: delegates to parent back handler
        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }
}
