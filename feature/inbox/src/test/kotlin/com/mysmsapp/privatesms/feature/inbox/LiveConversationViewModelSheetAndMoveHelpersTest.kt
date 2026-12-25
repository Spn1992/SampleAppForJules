package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveConversationViewModelSheetAndMoveHelpersTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(records: List<ThreadSmsRecord>): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = repository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(records),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            ioDispatcher = testDispatcher,
            appContext = context,
        )

    private fun sampleRecords(): List<ThreadSmsRecord> =
        listOf(
            ThreadSmsRecord(
                providerId = 1L,
                threadId = 42L,
                address = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902.",
                timestampEpochMs = 1_764_920_040_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = -1,
                isRead = true,
            ),
            ThreadSmsRecord(
                providerId = 2L,
                threadId = 42L,
                address = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 3,00,000 on A/c XX1902.",
                timestampEpochMs = 1_764_925_320_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = -1,
                isRead = true,
            ),
        )

    @Test
    fun `openMessageActionBar openMessageActions and selectMessageForMove share identical state setup`() =
        runTest(testDispatcher) {
            val vm = createViewModel(sampleRecords())
            vm.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 42L)
            advanceUntilIdle()

            // First create a scoped rule with ALL_NON_OTP scope and a custom folder so all fields are non-default
            vm.selectMessageForMove("sms:1")
            vm.selectScope(RuleScope.ALL_NON_OTP)
            vm.selectCustomFolder("Loan Offers")
            vm.applyScopedMove()
            advanceUntilIdle()

            vm.openMessageActionBar("sms:1")
            val actionBarState = vm.uiState.value
            assertEquals(ActiveSheetMode.MESSAGE_ACTION_BAR, actionBarState.activeSheetMode)

            vm.openMessageActions("sms:1")
            val actionsState = vm.uiState.value
            assertEquals(ActiveSheetMode.MESSAGE_ACTIONS, actionsState.activeSheetMode)

            vm.selectMessageForMove("sms:1")
            val moveState = vm.uiState.value
            assertEquals(ActiveSheetMode.MOVE_AND_SET_RULE, moveState.activeSheetMode)

            assertEquals(
                actionBarState.copy(activeSheetMode = ActiveSheetMode.NONE),
                actionsState.copy(activeSheetMode = ActiveSheetMode.NONE),
            )
            assertEquals(
                actionBarState.copy(activeSheetMode = ActiveSheetMode.NONE),
                moveState.copy(activeSheetMode = ActiveSheetMode.NONE),
            )
            assertEquals("sms:1", moveState.selectedMessageId)
            assertEquals(SmsCategory.CUSTOM_FOLDER, moveState.selectedDestination)
            assertEquals(RuleScope.ALL_NON_OTP, moveState.selectedScope)
            assertEquals("Loan Offers", moveState.selectedCustomFolderName)
        }

    @Test
    fun `applyScopedMove and applyJustThisMessageMove return early when selectedItem is null`() =
        runTest(testDispatcher) {
            val vm = createViewModel(emptyList())
            vm.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 42L)
            advanceUntilIdle()
            assertEquals(null, vm.uiState.value.selectedItem)

            var callbacks = 0
            vm.applyScopedMove { callbacks += 1 }
            vm.applyJustThisMessageMove { callbacks += 1 }
            advanceUntilIdle()

            assertEquals(0, callbacks)
            assertFalse(vm.uiState.value.showCustomFolderDialog)
        }

    @Test
    fun `applyScopedMove and applyJustThisMessageMove open custom folder dialog when folder name is blank`() =
        runTest(testDispatcher) {
            val vm = createViewModel(sampleRecords())
            vm.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 42L)
            advanceUntilIdle()

            var callbacks = 0
            vm.selectMessageForMove("sms:1")
            vm.selectDestination(SmsCategory.CUSTOM_FOLDER)
            vm.dismissCustomFolderDialog()
            assertFalse(vm.uiState.value.showCustomFolderDialog)

            vm.applyScopedMove { callbacks += 1 }
            advanceUntilIdle()
            assertTrue(vm.uiState.value.showCustomFolderDialog)
            assertEquals(0, callbacks)

            vm.dismissCustomFolderDialog()
            assertFalse(vm.uiState.value.showCustomFolderDialog)

            vm.applyJustThisMessageMove { callbacks += 1 }
            advanceUntilIdle()
            assertTrue(vm.uiState.value.showCustomFolderDialog)
            assertEquals(0, callbacks)
        }

    @Test
    fun `applyScopedMove updates existing rule while applyJustThisMessageMove preserves rule and merges custom folders`() =
        runTest(testDispatcher) {
            val vm = createViewModel(sampleRecords())
            vm.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 42L)
            advanceUntilIdle()

            var callbackCount = 0
            vm.selectMessageForMove("sms:1")
            vm.selectDestination(SmsCategory.PROMOTIONS)
            vm.selectScope(RuleScope.ALL_NON_OTP)
            vm.applyScopedMove { callbackCount += 1 }
            advanceUntilIdle()

            assertEquals(1, callbackCount)
            val initialRuleId =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:1" }
                    .decision
                    .whyIsThisHere
                    .appliedScopedRule
                    ?.ruleId
            assertNotNull(initialRuleId)

            // Re-apply scoped move with a new destination -> should update the same ruleId
            vm.selectMessageForMove("sms:1")
            vm.selectDestination(SmsCategory.PERSONAL)
            vm.selectScope(RuleScope.ALL_NON_OTP)
            vm.applyScopedMove { callbackCount += 1 }
            advanceUntilIdle()

            assertEquals(2, callbackCount)
            val updatedRuleId =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:1" }
                    .decision
                    .whyIsThisHere
                    .appliedScopedRule
                    ?.ruleId
            assertEquals(initialRuleId, updatedRuleId)

            // Now applyJustThisMessageMove to a custom folder on sms:1 -> should NOT overwrite the scoped rule for sms:2
            // and should deduplicate customFolders case-insensitively via mergeCustomFolderName
            vm.selectMessageForMove("sms:1")
            vm.selectCustomFolder("Receipts")
            vm.applyJustThisMessageMove { callbackCount += 1 }
            advanceUntilIdle()

            assertEquals(3, callbackCount)
            assertEquals(ActiveSheetMode.NONE, vm.uiState.value.activeSheetMode)
            assertFalse(vm.uiState.value.showCustomFolderDialog)
            assertEquals(
                1,
                vm.uiState.value.customFolders
                    .count { it.equals("Receipts", ignoreCase = true) },
            )

            val sms1 =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:1" }
            val sms2 =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:2" }
            assertEquals(SmsCategory.CUSTOM_FOLDER, sms1.decision.category)
            assertEquals(SmsCategory.PERSONAL, sms2.decision.category)
            assertEquals(
                initialRuleId,
                sms2.decision.whyIsThisHere.appliedScopedRule
                    ?.ruleId,
            )
        }
}
