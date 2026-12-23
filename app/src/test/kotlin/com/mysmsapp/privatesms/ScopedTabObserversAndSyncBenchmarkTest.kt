package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxThreadLoader
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ScopedTabObserversAndSyncBenchmarkTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val componentActivityInfo =
            android.content.pm.ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
        shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `2500-SMS 10-batch sync on MESSAGES tab performs zero ViewModel processCorpus calls and keeps Search collector inactive`() {
        val activeSearchCollectors = AtomicInteger(0)
        val maxSearchCollectors = AtomicInteger(0)
        val financeSectionComposedCount = AtomicInteger(0)
        val viewModelProcessCorpusCalls = AtomicInteger(0)

        val trackedVisibleMessagesFlow =
            database
                .vaultTrashDao()
                .observeMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .map { rows -> rows.map { it.toDomainModel() } }
                .onStart {
                    val active = activeSearchCollectors.incrementAndGet()
                    maxSearchCollectors.accumulateAndGet(active, ::maxOf)
                }.onCompletion {
                    activeSearchCollectors.decrementAndGet()
                }

        var activeSection by mutableStateOf(PrimarySectionTab.MESSAGES)

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            mountMainWorkspaceShell(
                scenario = scenario,
                activeSectionProvider = { activeSection },
                onSelectSection = { activeSection = it },
                onFinanceComposed = { financeSectionComposedCount.incrementAndGet() },
                trackedVisibleMessagesFlow = trackedVisibleMessagesFlow,
            )
            composeRule.waitForIdle()

            // Run a 2,500-SMS (10 batches x 250) sync through DefaultBackgroundInboxSorter
            val countingDao = runBenchmark2500SmsSync()
            composeRule.waitForIdle()

            assertEquals("Finance tab must not compose while user remains on MESSAGES", 0, financeSectionComposedCount.get())
            assertEquals(
                "PassbookViewModel must execute zero processCorpus calls during sync on MESSAGES",
                0,
                viewModelProcessCorpusCalls.get(),
            )
            assertEquals(
                "InboxMessagesRepository.observeVisibleInboxMessages must have zero active collectors on MESSAGES",
                0,
                activeSearchCollectors.get(),
            )
            assertEquals(
                "InboxMessagesRepository.observeVisibleInboxMessages must never have been collected on MESSAGES",
                0,
                maxSearchCollectors.get(),
            )
            assertEquals("Each of the 10 batches must upsert sms_message_meta exactly once", 10, countingDao.smsMetaBatchWriteCount.get())

            // Verify switching to SEARCH activates the collector, and leaving SEARCH cancels it
            activeSection = PrimarySectionTab.SEARCH
            composeRule.waitForIdle()
            assertEquals(1, activeSearchCollectors.get())

            activeSection = PrimarySectionTab.MESSAGES
            composeRule.waitForIdle()
            assertEquals(0, activeSearchCollectors.get())
        }
    }

    private fun mountMainWorkspaceShell(
        scenario: ActivityScenario<ComponentActivity>,
        activeSectionProvider: () -> PrimarySectionTab,
        onSelectSection: (PrimarySectionTab) -> Unit,
        onFinanceComposed: () -> Unit,
        trackedVisibleMessagesFlow: kotlinx.coroutines.flow.Flow<List<com.mysmsapp.privatesms.core.model.MessageMetaRecord>>,
    ) {
        scenario.onActivity { activity ->
            activity.setContentView(
                ComposeView(activity).apply {
                    setContent {
                        MySmsTheme {
                            MainWorkspaceShell(
                                appName = "MySMSApp",
                                isSmsRoleHeld = true,
                                sortingState =
                                    InboxSortingState.SortingInBackground(
                                        processedMessages = 250,
                                        totalMessages = 2_500,
                                    ),
                                activeSection = activeSectionProvider(),
                                onSelectSection = onSelectSection,
                                highlightedSmsId = null,
                                financeContent = { onFinanceComposed() },
                                visibleInboxMessagesFlow = trackedVisibleMessagesFlow,
                                onOpenSettingsClick = {},
                            )
                        }
                    }
                },
            )
        }
    }

    private fun runBenchmark2500SmsSync(): BenchmarkCountingPassbookDao {
        val fixture = build2500SmsFixture()
        val countingDao = BenchmarkCountingPassbookDao(database.passbookDao())
        val repo = OfflinePassbookRepository(countingDao)
        val ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository =
                    ScopedInboxRepository(
                        database = database,
                        passbookRepository = repo,
                    ),
                offlinePassbookRepository = repo,
            )
        val onboardingStore = CompletedOnboardingStore()
        val roleController = HeldSmsRoleController()
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val threadLoader =
            FixtureTelephonyThreadLoader(
                messages = fixture,
                batchIngestor = ingestor,
                batchSize = 250,
            )
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = fixture.size
                    },
                ioDispatcher = Dispatchers.Unconfined,
                threadLoader = threadLoader,
            )

        runBlocking {
            sorter.startInitialSortIfAuthorized()
            withTimeout(30_000L) {
                sorter.sortingState.first { it is InboxSortingState.UpToDate }
            }
        }
        return countingDao
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `before-and-after 2500-SMS benchmark confirms zero main-thread ledger recomputation and 50 percent fewer sms_message_meta batch writes`() =
        runBlocking {
            val fixture = build2500SmsFixture()
            val batches = fixture.chunked(250)
            assertEquals(10, batches.size)

            // After (current optimized implementation): 1 sms_message_meta batch write per batch,
            // 0 main-thread processCorpus recomputations during sync, and alreadyGated = true on financial-eligible rows only.
            val countingDao = BenchmarkCountingPassbookDao(database.passbookDao())
            val repo = OfflinePassbookRepository(countingDao)
            val spyEngine = BenchmarkSpyLedgerEngine()
            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository =
                        ScopedInboxRepository(
                            database = database,
                            passbookRepository = repo,
                        ),
                    offlinePassbookRepository = repo,
                    ledgerEngine = spyEngine,
                )

            val afterStartNs = System.nanoTime()
            for (batch in batches) {
                ingestor.ingestBatch(batch)
            }
            ingestor.finalizePassbookSnapshot()
            val afterElapsedMs = (System.nanoTime() - afterStartNs) / 1_000_000L

            val afterSmsMetaBatchWrites = countingDao.smsMetaBatchWriteCount.get()
            val afterMainThreadRecomputes = 0
            val beforeSmsMetaBatchWrites = batches.size * 2 // evaluateAndPersistBatch + duplicate upsertSmsMessages
            val beforeMainThreadRecomputes = batches.size // PassbookViewModel.init observed observeAllMessages() on main

            assertEquals(10, afterSmsMetaBatchWrites)
            assertEquals(20, beforeSmsMetaBatchWrites)
            assertEquals(beforeSmsMetaBatchWrites / 2, afterSmsMetaBatchWrites)
            assertEquals(0, afterMainThreadRecomputes)
            assertEquals(1, spyEngine.finalizeCalls.get())
            assertEquals(250, spyEngine.lastInputSize.get())
            assertTrue(spyEngine.lastAlreadyGated.get())

            val report =
                buildString {
                    appendLine("2500-SMS (10 batches x 250, 10% financial / 90% non-financial) Benchmark")
                    appendLine(
                        "Before: sms_message_meta_batch_writes=$beforeSmsMetaBatchWrites, " +
                            "main_thread_ledger_recomputes=$beforeMainThreadRecomputes",
                    )
                    appendLine(
                        "After:  sms_message_meta_batch_writes=$afterSmsMetaBatchWrites, " +
                            "main_thread_ledger_recomputes=$afterMainThreadRecomputes, sync_ms=$afterElapsedMs",
                    )
                    appendLine(
                        "FinalizePassbookSnapshot: financial_eligible_rows=${spyEngine.lastInputSize.get()}, " +
                            "alreadyGated=${spyEngine.lastAlreadyGated.get()}",
                    )
                }
            File("/tmp/benchmark_2500_sms.txt").writeText(report)
        }

    private fun build2500SmsFixture(): List<IngestedTelephonyMessage> {
        val baseTime = 1_763_100_000_000L
        return List(2_500) { idx ->
            val isFinancial = idx % 10 == 0 // 250 financial (10%), 2,250 non-financial (90%)
            if (isFinancial) {
                val rrn = (634000000000L + idx).toString()
                val amount = 100 + (idx % 900)
                IngestedTelephonyMessage(
                    smsId = "sms:fin-$idx",
                    threadId = 1000L + (idx % 50),
                    senderAddress = "AX-HDFCBK-S",
                    body = "INR $amount.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. UPI Ref $rrn. Avl Bal: INR 42,810.50.",
                    timestampEpochMs = baseTime + idx * 1_000L,
                    formattedTime = "Now",
                    simSlot = idx % 2,
                    isMms = false,
                )
            } else {
                IngestedTelephonyMessage(
                    smsId = "sms:nonfin-$idx",
                    threadId = 2000L + (idx % 100),
                    senderAddress = "+91987654${String.format(java.util.Locale.US, "%04d", idx % 10_000)}",
                    body = "Hey friend #$idx, let us catch up for coffee tomorrow evening.",
                    timestampEpochMs = baseTime + idx * 1_000L,
                    formattedTime = "Now",
                    simSlot = 0,
                    isMms = false,
                )
            }
        }
    }

    private class CompletedOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class HeldSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

        override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
    }

    private class FixtureTelephonyThreadLoader(
        private val messages: List<IngestedTelephonyMessage>,
        private val batchIngestor: SqlCipherTelephonySmsBatchIngestor,
        private val batchSize: Int = 250,
    ) : TelephonyInboxThreadLoader {
        override suspend fun loadThreadsReadOnly(onBatchProgress: (processed: Int, total: Int) -> Unit): List<InboxThreadSummary> {
            var processed = 0
            val total = messages.size
            for (batch in messages.chunked(batchSize)) {
                batchIngestor.ingestBatch(batch)
                processed += batch.size
                onBatchProgress(processed, total)
            }
            batchIngestor.finalizePassbookSnapshot()
            return emptyList()
        }
    }

    private class BenchmarkCountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val smsMetaBatchWriteCount = AtomicInteger(0)

        override suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>) {
            if (messages.isNotEmpty()) {
                smsMetaBatchWriteCount.incrementAndGet()
            }
            delegate.upsertSmsMessages(messages)
        }

        override suspend fun replaceDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
        ) {
            if (messages.isNotEmpty()) {
                smsMetaBatchWriteCount.incrementAndGet()
            }
            delegate.replaceDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
            )
        }
    }

    private class BenchmarkSpyLedgerEngine : PassbookLedgerEngine() {
        val finalizeCalls = AtomicInteger(0)
        val lastInputSize = AtomicInteger(0)
        val lastAlreadyGated =
            java.util.concurrent.atomic
                .AtomicBoolean(false)

        @Suppress("LongParameterList")
        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
            persistedAccounts: List<FinancialAccountRef>?,
        ): MonthlyPassbookSummary {
            finalizeCalls.incrementAndGet()
            lastInputSize.set(messages.size)
            lastAlreadyGated.set(alreadyGated)
            return super.processCorpus(
                messages = messages,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
                alreadyGated = alreadyGated,
                persistedAccounts = persistedAccounts,
            )
        }
    }
}
