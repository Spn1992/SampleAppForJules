package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.GeneralSecurityException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1138SettingsSmsDiagnosisAsyncTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `diagnoseSmsOffline runs off caller thread on defaultDispatcher and returns exact extraction`() =
        runBlocking {
            val recordingDispatcher = RecordingBackgroundDispatcher(Dispatchers.Default)
            val engine = PassbookLedgerEngine()
            val viewModel =
                createSettingsViewModel(
                    engine = engine,
                    defaultDispatcher = recordingDispatcher,
                )
            val callerThread = Thread.currentThread().name
            val sender = "VM-HDFCBK-S"
            val body = "A/c xx9012 debited Rs 850.00 at Local Mart"

            val actual = viewModel.diagnoseSmsOffline(sender = sender, body = body)
            val expected =
                engine.diagnoseSms(
                    PassbookSmsRecord("settings_tester", sender, body, 1_700_000_000_000L),
                )

            assertTrue(recordingDispatcher.dispatchCount.get() >= 1)
            assertTrue(recordingDispatcher.workerThreads.isNotEmpty())
            assertNotEquals(callerThread, recordingDispatcher.workerThreads.last())
            assertTrue(actual.isCaptured)
            assertEquals(expected.matchSource, actual.matchSource)
            assertEquals(expected.transaction?.amountPaise, actual.transaction?.amountPaise)
            assertEquals("settings_tester", actual.transaction?.sourceSmsId)
        }

    @Test
    fun `diagnoseSmsOffline preserves settings_tester_locked fallback when finance is locked`() =
        runBlocking {
            val recordingDispatcher = RecordingBackgroundDispatcher(Dispatchers.Default)
            val failingPinStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord = throw GeneralSecurityException("locked")

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                }
            val lockedAuth =
                FinanceAuthSessionManager(
                    pinStore = failingPinStore,
                    pbkdf2Iterations = 10_000,
                )
            val viewModel =
                createSettingsViewModel(
                    engine = PassbookLedgerEngine(),
                    financeAuthSessionManager = lockedAuth,
                    defaultDispatcher = recordingDispatcher,
                )

            val result =
                viewModel.diagnoseSmsOffline(
                    sender = "VM-HDFCBK-S",
                    body = "A/c xx9012 debited Rs 850.00 at Local Mart",
                )

            assertTrue(recordingDispatcher.dispatchCount.get() >= 1)
            assertFalse(result.isCaptured)
            assertNull(result.transaction)
            assertEquals(ExtractionMatchSource.NONE, result.matchSource)
            assertEquals(SmsExtractionRejectionReason.EMPTY_BODY, result.rejectionReason)
        }

    @Test
    fun `rapid chip clicks use latest-wins cancellation and locking cancels in-flight diagnosis`() {
        val engine = PassbookLedgerEngine()
        val sms1 = PassbookSmsRecord("s1", "VM-HDFCBK-S", "A/c xx1111 debited Rs 100.00 at FirstShop", 1_700_000_000_000L)
        val sms2 = PassbookSmsRecord("s2", "VM-ICICIB-S", "A/c xx2222 debited Rs 999.00 at SecondShop", 1_700_000_100_000L)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val firstCancelled = AtomicInteger(0)
        var locked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = locked,
                    recentLocalSms = listOf(sms1, sms2),
                    onLoadRecentLocalSms = {},
                    onDiagnoseSms = { sender, body ->
                        try {
                            if (sender == sms1.senderAddress) firstGate.await() else secondGate.await()
                        } catch (ce: CancellationException) {
                            if (sender == sms1.senderAddress) firstCancelled.incrementAndGet()
                            throw ce
                        }
                        engine.diagnoseSms(PassbookSmsRecord("diag", sender, body, 1_700_000_100_000L))
                    },
                    onSaveCustomRule = { rule, cb -> cb(CustomSmsParserRuleSaveResult.Saved(rule)) },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.recentSmsChip("s1")).performClick()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.recentSmsChip("s2")).performClick()
        secondGate.complete(Unit)
        firstGate.complete(Unit)
        composeRule.waitForIdle()

        assertTrue("First in-flight diagnosis should be cancelled", firstCancelled.get() >= 1)
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("SecondShop", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("FirstShop", substring = true).assertDoesNotExist()

        composeRule.runOnUiThread { locked = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD).assertDoesNotExist()
    }

    private fun createSettingsViewModel(
        engine: PassbookLedgerEngine,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        defaultDispatcher: CoroutineDispatcher,
    ): SettingsViewModel {
        val fakeSmsRoleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms.offline"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
            }
        val fakeOnboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
            }
        val fakeInstallSourceDetector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = fakeInstallSourceDetector,
            smsRoleController = fakeSmsRoleController,
            backgroundInboxSorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = fakeOnboardingStore,
                    smsRoleController = fakeSmsRoleController,
                    accessGuard = TelephonyAccessGuard(fakeOnboardingStore, fakeSmsRoleController),
                    inboxCounter =
                        object : TelephonyInboxCounter {
                            override suspend fun countInboxMessagesReadOnly(): Int = 0
                        },
                    ioDispatcher = Dispatchers.Unconfined,
                ),
            financeAuthSessionManager = financeAuthSessionManager,
            passbookLedgerEngine = engine,
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = defaultDispatcher,
        )
    }

    private class RecordingBackgroundDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatchCount = AtomicInteger(0)
        val workerThreads = CopyOnWriteArrayList<String>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatchCount.incrementAndGet()
            delegate.dispatch(
                context,
                Runnable {
                    workerThreads.add(Thread.currentThread().name)
                    block.run()
                },
            )
        }
    }
}
