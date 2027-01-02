package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1061SettingsParserTesterFinanceLockTest {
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
    fun `lockSession after loading parser tester data locks tester and clears cached SMS`() =
        runTest(testDispatcher) {
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("654321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            financeManager.flushPendingPersistence()

            val passbookRepository =
                OfflinePassbookRepository(
                    createSnapshotPassbookDao {
                        listOf(sampleSmsMeta(smsId = "sms-1", sender = "VM-HDFCBK-S", body = "Rs 1200 debited"))
                    },
                )
            val viewModel =
                createViewModel(
                    financeAuthSessionManager = financeManager,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isFinanceLockedForParserTester)

            viewModel.onLoadSmsParserTesterData()
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isFinanceLockedForParserTester)
            assertEquals(1, viewModel.uiState.value.recentLocalSmsForParserTester.size)
            assertEquals(
                "sms-1",
                viewModel.uiState.value.recentLocalSmsForParserTester
                    .first()
                    .smsId,
            )

            financeManager.lockSession()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isFinanceLockedForParserTester)
            assertTrue(
                viewModel.uiState.value.recentLocalSmsForParserTester
                    .isEmpty(),
            )
        }

    @Test
    fun `lockSession during in-flight parser tester load prevents cached SMS from appearing in uiState`() =
        runTest(testDispatcher) {
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("654321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            financeManager.flushPendingPersistence()

            val loadStarted = CompletableDeferred<Unit>()
            val releaseLoad = CompletableDeferred<List<SmsMessageMetaEntity>>()
            val passbookRepository =
                OfflinePassbookRepository(
                    createSnapshotPassbookDao {
                        loadStarted.complete(Unit)
                        releaseLoad.await()
                    },
                )
            val viewModel =
                createViewModel(
                    financeAuthSessionManager = financeManager,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            viewModel.onLoadSmsParserTesterData()
            runCurrent()
            assertTrue(loadStarted.isCompleted)

            // Lock while the DB snapshot read is still suspended in flight.
            financeManager.lockSession()
            releaseLoad.complete(
                listOf(sampleSmsMeta(smsId = "sms-race", sender = "VM-ICICIB-S", body = "Rs 5000 debited")),
            )
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isFinanceLockedForParserTester)
            assertTrue(
                viewModel.uiState.value.recentLocalSmsForParserTester
                    .isEmpty(),
            )
        }

    @Test
    fun `null financeAuthSessionManager keeps parser tester unlocked`() =
        runTest(testDispatcher) {
            val passbookRepository =
                OfflinePassbookRepository(
                    createSnapshotPassbookDao {
                        listOf(sampleSmsMeta(smsId = "sms-null-mgr", sender = "VM-SBIINB-S", body = "Rs 250 debited"))
                    },
                )
            val viewModel =
                createViewModel(
                    financeAuthSessionManager = null,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )

            assertFalse(viewModel.uiState.value.isFinanceLockedForParserTester)

            viewModel.onLoadSmsParserTesterData()
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isFinanceLockedForParserTester)
            assertEquals(1, viewModel.uiState.value.recentLocalSmsForParserTester.size)
        }

    @Test
    fun `hydration with finance lock disabled transitions parser tester from locked to unlocked`() =
        runTest(testDispatcher) {
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = testDispatcher,
                )
            assertFalse(financeManager.isAuthStateHydrated.value)

            val viewModel =
                createViewModel(
                    financeAuthSessionManager = financeManager,
                    ioDispatcher = testDispatcher,
                )

            // Fail-closed before FinanceAuthSessionManager hydrates.
            assertTrue(viewModel.uiState.value.isFinanceLockedForParserTester)

            financeManager.awaitHydration()
            advanceUntilIdle()

            assertTrue(financeManager.isAuthStateHydrated.value)
            assertFalse(financeManager.isFinanceLockEnabled.value)
            assertFalse(viewModel.uiState.value.isFinanceLockedForParserTester)
        }

    @Test
    fun `expired Finance session reports locked and blocks parser tester load without timer tick`() =
        runTest(testDispatcher) {
            var nowMillis = 200_000_000L
            val timeoutMillis = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    clockMillis = { nowMillis },
                    inactivityTimeoutMillis = timeoutMillis,
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("654321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            financeManager.flushPendingPersistence()

            var snapshotCalls = 0
            val passbookRepository =
                OfflinePassbookRepository(
                    createSnapshotPassbookDao {
                        snapshotCalls += 1
                        listOf(sampleSmsMeta(smsId = "sms-expired", sender = "VM-HDFCBK-S", body = "Rs 999 debited"))
                    },
                )
            val viewModel =
                createViewModel(
                    financeAuthSessionManager = financeManager,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isFinanceLockedForParserTester)

            // Expire session without invoking checkAutoLockOnTimeout() or any UI timer.
            nowMillis += timeoutMillis
            viewModel.onLoadSmsParserTesterData()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isFinanceLockedForParserTester)
            assertTrue(
                viewModel.uiState.value.recentLocalSmsForParserTester
                    .isEmpty(),
            )
            assertEquals(0, snapshotCalls)
            assertFalse(financeManager.isFinanceUnlocked.value)
        }

    private fun createViewModel(
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        passbookRepository: OfflinePassbookRepository? = null,
        ioDispatcher: CoroutineDispatcher = testDispatcher,
    ): SettingsViewModel {
        val roleController = FakeSmsRoleController()
        val onboardingStore = FakeOnboardingStore()
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = ioDispatcher,
            )
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            financeAuthSessionManager = financeAuthSessionManager,
            passbookRepository = passbookRepository,
            ioDispatcher = ioDispatcher,
        )
    }

    private fun createSnapshotPassbookDao(onGetAllMessagesSnapshot: suspend () -> List<SmsMessageMetaEntity>): PassbookDao {
        val unsupportedDelegate =
            Proxy.newProxyInstance(
                PassbookDao::class.java.classLoader,
                arrayOf(PassbookDao::class.java),
            ) { _, method, _ ->
                throw UnsupportedOperationException("Unexpected PassbookDao call: ${method.name}")
            } as PassbookDao

        return object : PassbookDao by unsupportedDelegate {
            override suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity> = onGetAllMessagesSnapshot()

            override suspend fun getRecentMessagesSnapshot(limit: Int): List<SmsMessageMetaEntity> =
                onGetAllMessagesSnapshot()
                    .sortedByDescending { it.timestampEpochMillis }
                    .take(limit)
        }
    }

    private fun sampleSmsMeta(
        smsId: String,
        sender: String,
        body: String,
        timestampEpochMillis: Long = 1_700_000_000_000L,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestampEpochMillis,
            simSlot = 0,
            category = "TRANSACTIONAL",
            createdAt = timestampEpochMillis,
            updatedAt = timestampEpochMillis,
        )

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() = Unit
    }
}
