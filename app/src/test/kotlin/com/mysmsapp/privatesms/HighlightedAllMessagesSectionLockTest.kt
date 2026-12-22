package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.inbox.AllMessagesScreen
import com.mysmsapp.privatesms.feature.inbox.InboxPreviewDensity
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class HighlightedAllMessagesSectionLockTest {
    private lateinit var database: PrivateSmsDatabase

    @get:Rule(order = 0)
    val dbAndActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
                database = PrivateSmsDatabase.buildInMemoryForTest(context)
            }

            override fun after() {
                database.close()
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun highlightedAllMessagesSection_blocksSourceSmsWhileLocked_andRelocksWhenSessionLocks() {
        val (financeAuth, viewModel) = createSeededLockedViewModel()
        var backToInboxClicks = 0

        composeRule.setContent {
            MySmsTheme {
                HighlightedAllMessagesSection(
                    highlightedSmsId = "sms-fin-1",
                    onBackToInbox = { backToInboxClicks++ },
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("highlighted_all_messages_locked_state").assertIsDisplayed()
        composeRule.onNodeWithText("Finance Passbook is locked").assertIsDisplayed()
        composeRule.onNodeWithText("AX-HDFCBK-S").assertDoesNotExist()
        assertTrue(
            viewModel.uiState.value.messages
                .isEmpty(),
        )

        composeRule.onNodeWithText("Return to Inbox").performClick()
        assertEquals(1, backToInboxClicks)

        // Unlocking loads and renders the source SMS; locking again clears it and restores locked state
        financeAuth.unlockWithBiometricSuccess()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AX-HDFCBK-S").assertIsDisplayed()

        financeAuth.lockSession()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("highlighted_all_messages_locked_state").assertIsDisplayed()
        composeRule.onNodeWithText("AX-HDFCBK-S").assertDoesNotExist()
        assertTrue(
            viewModel.uiState.value.messages
                .isEmpty(),
        )
    }

    @Test
    fun highlightedAllMessagesSection_wiresDualSimFilterBadgesAndPreviewDensity() {
        val now = 1_736_935_200_000L
        val messages = sampleDualSimMessages(now)
        val viewModel = createSeededUnlockedViewModel(messages, now)

        composeRule.setContent {
            MySmsTheme {
                HighlightedAllMessagesSection(
                    highlightedSmsId = messages.first().smsId,
                    onBackToInbox = {},
                    availableSims = dualActiveSims(),
                    previewDensity = InboxPreviewDensity.COMPACT,
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_sim_filter_row").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_sim_badge_sms-sim-1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_sim_badge_sms-sim-2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_sim_badge_sms-unmapped", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_sms-unmapped").assertIsDisplayed()
        assertEquals(InboxPreviewDensity.COMPACT.maxLines, readBodyMaxLines("all_messages_body_sms-sim-1"))

        composeRule.onNodeWithTag("all_messages_sim_filter_11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_card_sms-sim-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-sim-2").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_sms-unmapped").assertDoesNotExist()

        composeRule.onNodeWithTag("all_messages_sim_filter_22").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_card_sms-sim-2").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-sim-1").assertDoesNotExist()

        composeRule.onNodeWithTag("all_messages_sim_filter_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_card_sms-sim-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-sim-2").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-unmapped").assertIsDisplayed()
    }

    private fun sampleDualSimMessages(now: Long): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "sms-sim-1",
                senderAddress = "AX-HDFCBK-S",
                body = "Rs 450.00 debited from A/c XX4821 on SIM 1 for groceries at FreshMart.",
                timestampEpochMillis = now - 60_000L,
                simSlot = 1,
            ),
            PassbookSmsRecord(
                smsId = "sms-sim-2",
                senderAddress = "VK-ICICIB-S",
                body = "Rs 920.00 debited from A/c XX7319 on SIM 2 for fuel at CityStation.",
                timestampEpochMillis = now - 120_000L,
                simSlot = 2,
            ),
            PassbookSmsRecord(
                smsId = "sms-unmapped",
                senderAddress = "JD-NOTICE-S",
                body = "Legacy alert without SIM slot mapping remains visible under All SIMs.",
                timestampEpochMillis = now - 180_000L,
                simSlot = 0,
            ),
        )

    @Test
    fun allMessagesScreen_hidesDualSimFilterAndResetsSelectionWhenMappingBecomesEmpty() {
        val now = 1_736_935_200_000L
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "SIM 1 message body",
                    timestampEpochMillis = now - 60_000L,
                    simSlot = 1,
                ),
                PassbookSmsRecord(
                    smsId = "sms-2",
                    senderAddress = "VK-ICICIB-S",
                    body = "SIM 2 message body",
                    timestampEpochMillis = now - 120_000L,
                    simSlot = 2,
                ),
            )
        var mapping by mutableStateOf(mapOf("sms-1" to 11, "sms-2" to 22))

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = messages,
                    highlightedSmsId = null,
                    availableSims = dualActiveSims(),
                    messageSubIdBySmsId = mapping,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("all_messages_sim_filter_11").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-2").assertDoesNotExist()

        // Clearing the SIM map hides the filter row and resets local selection so messages stay visible
        mapping = emptyMap()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("all_messages_sim_filter_row").assertDoesNotExist()
        composeRule.onNodeWithTag("all_messages_card_sms-1").assertIsDisplayed()
        composeRule.onNodeWithTag("all_messages_card_sms-2").assertIsDisplayed()
    }

    @Test
    fun buildAllMessagesSubIdBySmsId_mapsActiveSlotsAndOmitsUnmappedOrRemovedSlots() {
        val records =
            listOf(
                PassbookSmsRecord("sms-1", "A", "body", 1_000L, simSlot = 1),
                PassbookSmsRecord("sms-2", "B", "body", 2_000L, simSlot = 2),
                PassbookSmsRecord("sms-zero", "C", "body", 3_000L, simSlot = 0),
                PassbookSmsRecord("sms-neg", "D", "body", 4_000L, simSlot = -1),
                PassbookSmsRecord("sms-removed", "E", "body", 5_000L, simSlot = 3),
            )
        val mapped = buildAllMessagesSubIdBySmsId(records, dualActiveSims())

        assertEquals(mapOf("sms-1" to 11, "sms-2" to 22), mapped)
    }

    private fun dualActiveSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(
                subscriptionId = 11,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                isDefaultSms = true,
            ),
            ActiveSimSlot(
                subscriptionId = 22,
                simSlotIndex = 1,
                carrierName = "Jio",
                displayName = "Jio",
                isDefaultSms = false,
            ),
        )

    private fun readBodyMaxLines(tag: String): Int {
        val layoutResults = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layoutResults)
        assertTrue("Expected TextLayoutResult for $tag", layoutResults.isNotEmpty())
        return layoutResults.first().layoutInput.maxLines
    }

    private fun createSeededUnlockedViewModel(
        messages: List<PassbookSmsRecord>,
        now: Long,
    ): PassbookViewModel {
        val financeAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                setFinanceLockEnabled(enabled = false, unlockCurrentSession = true)
            }
        return PassbookViewModel(
            initialReferenceTimeMillis = now,
            repository = null,
            financeAuthSessionManager = financeAuth,
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        ).also { viewModel ->
            runBlocking {
                viewModel.ingestMessages(messages = messages, referenceTimeMillis = now)
            }
        }
    }

    private fun createSeededLockedViewModel(): Pair<FinanceAuthSessionManager, PassbookViewModel> {
        val now = 1_736_935_200_000L
        val repository = OfflinePassbookRepository(database.passbookDao())
        val sms =
            PassbookSmsRecord(
                smsId = "sms-fin-1",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "Rs 450.00 debited from A/c XX4821 on 15-01-25 to VPA swiggy@okaxis " +
                        "(UPI Ref No 501512345678). Avl Bal Rs 18,550.00.",
                timestampEpochMillis = now - 60_000L,
            )
        val summary = PassbookLedgerEngine().processCorpus(messages = listOf(sms), referenceTimeEpochMillis = now)
        runBlocking {
            repository.persistComputedLedger(messages = listOf(sms), summary = summary, nowMillis = now)
        }

        val financeAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                lockSession()
            }
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                repository = repository,
                financeAuthSessionManager = financeAuth,
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        return financeAuth to viewModel
    }
}
