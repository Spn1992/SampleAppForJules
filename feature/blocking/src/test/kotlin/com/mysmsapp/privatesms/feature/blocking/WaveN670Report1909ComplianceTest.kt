package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN670Report1909ComplianceTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `buildComplaintPayload formats 3 comma-delimited fields in Asia Kolkata and strips commas and newlines`() {
        // 2026-12-25T19:00:00Z is 2026-12-26T00:30:00+05:30 in Asia/Kolkata -> 26/12/26
        val utcEpochMillis = Instant.parse("2026-12-25T19:00:00Z").toEpochMilli()
        val draft =
            Report1909Draft(
                senderAddress = "VM-SPAM,CO\n1\r  ",
                messageExcerpt = "Win Rs 10,000,\nclick   now\r\nlimited offer",
                incidentTimestampEpochMillis = utcEpochMillis,
                subscriptionId = 22,
            )

        val payload = draft.buildComplaintPayload()

        assertEquals("Win Rs 10 000 click now limited offer, VM-SPAM CO 1, 26/12/26", payload)
        assertEquals(2, payload.count { it == ',' })
        assertFalse(payload.contains('\n'))
        assertFalse(payload.contains('\r'))
    }

    @Test
    fun `reportQuarantinedMessageTo1909 forwards timestamp and resolved subscriptionId from simSlot`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1")
                val sim2 = ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2")
                val activeSimProvider = FakeActiveSimProvider(permissionGranted = true, activeSims = listOf(sim1, sim2))
                val dispatched = mutableListOf<Pair<String, Int>>()

                val repository =
                    BlockingRepository(
                        blockRuleDao = db.blockRuleDao(),
                        passbookDao = db.passbookDao(),
                        singleMessageOverrideDao = db.singleMessageOverrideDao(),
                        blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                        database = db,
                        activeSimProvider = activeSimProvider,
                    )
                val viewModel =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher =
                            Report1909Dispatcher { payload, subId ->
                                dispatched += payload to subId
                                Report1909DispatchResult.Queued
                            },
                        ioDispatcher = testDispatcher,
                        computeDispatcher = testDispatcher,
                    )
                advanceUntilIdle()

                val incidentEpochMillis = Instant.parse("2026-12-20T10:00:00Z").toEpochMilli()
                db.passbookDao().upsertSmsMessages(
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms:501",
                            senderAddress = "AD-LOAN,SP",
                            previewBody = "Get instant loan,\napply now",
                            timestampEpochMillis = incidentEpochMillis,
                            simSlot = 2,
                            category = SmsCategory.SPAM.name,
                            createdAt = incidentEpochMillis,
                            updatedAt = incidentEpochMillis,
                        ),
                    ),
                )

                val quarantined = repository.observeQuarantinedMessages().first { it.isNotEmpty() }
                assertEquals(2, quarantined.single().simSlot)

                viewModel.reportQuarantinedMessageTo1909(quarantined.single())
                val overlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
                assertEquals(incidentEpochMillis, overlay.draft.incidentTimestampEpochMillis)
                assertEquals(22, overlay.draft.subscriptionId)

                viewModel.confirmSendReport1909()
                advanceUntilIdle()

                assertEquals(1, dispatched.size)
                assertEquals("Get instant loan apply now, AD-LOAN SP, 20/12/26", dispatched.single().first)
                assertEquals(22, dispatched.single().second)
            } finally {
                db.close()
            }
        }

    @Test
    fun `applyInitialContext forwards conversation timestamp and subscriptionId`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                val conversationTimestamp = Instant.parse("2026-12-18T14:30:00Z").toEpochMilli()
                val dispatched = mutableListOf<Pair<String, Int>>()
                val viewModel = createTestViewModel(db, dispatched)
                advanceUntilIdle()

                viewModel.applyInitialContext(
                    sender = "VM-PROMO-P",
                    reportBody = "Offer, valid\ntoday",
                    openReport = true,
                    incidentTimestampEpochMillis = conversationTimestamp,
                    subscriptionId = 33,
                )
                val handoffOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
                assertEquals(conversationTimestamp, handoffOverlay.draft.incidentTimestampEpochMillis)
                assertEquals(33, handoffOverlay.draft.subscriptionId)

                viewModel.confirmSendReport1909()
                advanceUntilIdle()
                assertEquals("Offer valid today, VM-PROMO-P, 18/12/26" to 33, dispatched.single())
            } finally {
                db.close()
            }
        }

    @Test
    fun `manual openReport1909Dialog and missing phone state permission default safely`() =
        runTest(testDispatcher) {
            val db = PrivateSmsDatabase.buildInMemoryForTest(ApplicationProvider.getApplicationContext<Context>())
            try {
                val fixedClockMillis = Instant.parse("2026-12-24T06:00:00Z").toEpochMilli()
                val conversationTimestamp = Instant.parse("2026-12-18T14:30:00Z").toEpochMilli()
                val dispatched = mutableListOf<Pair<String, Int>>()
                val viewModel = createTestViewModel(db, dispatched, nowMillisProvider = { fixedClockMillis })
                advanceUntilIdle()

                viewModel.openReport1909Dialog(
                    senderAddress = "9876543210",
                    messageExcerpt = "Spam call",
                )
                val manualOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
                assertEquals(fixedClockMillis, manualOverlay.draft.incidentTimestampEpochMillis)
                assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, manualOverlay.draft.subscriptionId)

                viewModel.confirmSendReport1909()
                advanceUntilIdle()
                assertEquals(
                    "Spam call, 9876543210, 24/12/26" to SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                    dispatched.single(),
                )

                val noPermItem =
                    QuarantinedMessageItem(
                        smsId = "sms:502",
                        senderAddress = "VM-SPAM-P",
                        body = "Spam body",
                        timestampEpochMillis = conversationTimestamp,
                        reason = QuarantineReason.Spam,
                        simSlot = 2,
                    )
                viewModel.reportQuarantinedMessageTo1909(noPermItem)
                val fallbackOverlay = viewModel.uiState.value.activeOverlay as BlockingOverlayState.Report1909
                assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, fallbackOverlay.draft.subscriptionId)
            } finally {
                db.close()
            }
        }

    private fun createTestViewModel(
        db: PrivateSmsDatabase,
        dispatched: MutableList<Pair<String, Int>>,
        nowMillisProvider: () -> Long = System::currentTimeMillis,
    ): BlockingViewModel {
        val repository =
            BlockingRepository(
                blockRuleDao = db.blockRuleDao(),
                passbookDao = db.passbookDao(),
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                database = db,
                activeSimProvider = FakeActiveSimProvider(permissionGranted = false, activeSims = emptyList()),
            )
        return BlockingViewModel(
            repository = repository,
            report1909Dispatcher =
                Report1909Dispatcher { payload, subId ->
                    dispatched += payload to subId
                    Report1909DispatchResult.Queued
                },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            nowMillisProvider = nowMillisProvider,
        )
    }

    private class FakeActiveSimProvider(
        private val permissionGranted: Boolean,
        private val activeSims: List<ActiveSimSlot>,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = permissionGranted

        override fun getActiveSims(): List<ActiveSimSlot> = if (permissionGranted) activeSims else emptyList()

        override fun getDefaultSmsSubscriptionId(): Int =
            activeSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }
}
