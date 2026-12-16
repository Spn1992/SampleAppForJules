package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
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
