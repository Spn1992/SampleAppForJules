package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AsyncKeywordRematerializationViewModelTest {
    private lateinit var database: PrivateSmsDatabase
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    @Suppress("LongMethod")
    fun `onSaveKeywordRule and onToggleKeywordRuleEnabled update uiState and snackbar before background rematerialization finishes`() =
        runTest(mainDispatcher) {
            val backgroundDispatcher = StandardTestDispatcher(testScheduler)
            val repo = ScopedInboxRepository(database, ioDispatcher = backgroundDispatcher)
            val store =
                KeywordSortingRulesStore(
                    appMetadataDao = database.appMetadataDao(),
                    keywordSortingRuleDao = database.keywordSortingRuleDao(),
                    scopedInboxRepository = repo,
                )
            val sorter = RecordingInboxSorter()
            val now = 1_767_300_000_000L

            // Seed one message using an unconfined repo so baseline audit exists immediately
            ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined).evaluateAndPersistBatch(
                messages =
                    listOf(
                        IncomingSms(
                            messageId = "sms:501",
                            sender = "AX-CLOUD-S",
                            body = "Your monthly cloud invoice is ready to download.",
                            timestampEpochMs = now,
                        ),
                    ),
                nowEpochMs = now,
            )
            val baselineCategory = database.classificationAuditDao().getByMessageId("sms:501")!!.category

            val viewModel =
                SettingsViewModel(
                    context = ApplicationProvider.getApplicationContext(),
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeSmsRoleController(),
                    backgroundInboxSorter = sorter,
                    keywordSortingRulesStore = store,
                    ioDispatcher = backgroundDispatcher,
                )

            // 1. Save rule -> UI state & snackbar update immediately BEFORE background rematerialization runs
            viewModel.onSaveKeywordRule(
                ruleId = "kw-invoice",
                keyword = "invoice",
                matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                destinationCategory = SmsCategory.PERSONAL,
                customFolderName = "Invoices",
            )
            assertEquals(1, viewModel.uiState.value.savedKeywordRules.size)
            assertNotNull(viewModel.uiState.value.snackbarEvent)
            assertEquals(
                "Background rematerialization should not have run before ioDispatcher advances",
                null,
                database.classificationAuditDao().getByMessageId("sms:501")?.customFolderName,
            )
            assertEquals(0, sorter.invalidateCalls.get())

            // Advance background dispatcher -> rematerialization completes & refreshes inbox
            backgroundDispatcher.scheduler.advanceUntilIdle()
            viewModel.awaitPendingKeywordRematerialization()

            assertEquals("Invoices", database.classificationAuditDao().getByMessageId("sms:501")?.customFolderName)
            assertEquals(1, sorter.invalidateCalls.get())

            // 2. Toggle rule disabled -> UI state & snackbar update immediately BEFORE background rematerialization runs
            viewModel.onToggleKeywordRuleEnabled(ruleId = "kw-invoice", isEnabled = false)
            assertEquals(
                false,
                viewModel.uiState.value.savedKeywordRules
                    .first()
                    .isEnabled,
            )
            assertEquals("Invoices", database.classificationAuditDao().getByMessageId("sms:501")?.customFolderName)
            assertEquals(1, sorter.invalidateCalls.get())

            // Advance background dispatcher -> audit reverts & inbox refreshes
            backgroundDispatcher.scheduler.advanceUntilIdle()
            viewModel.awaitPendingKeywordRematerialization()

            assertEquals(baselineCategory, database.classificationAuditDao().getByMessageId("sms:501")?.category)
            assertNull(database.classificationAuditDao().getByMessageId("sms:501")?.customFolderName)
            assertEquals(2, sorter.invalidateCalls.get())
        }

    @Test
    @Suppress("LongMethod")
    fun `rapid edits and toggles cancel stale rematerialization and leave database consistent with final rule set`() =
        runTest(mainDispatcher) {
            val backgroundDispatcher = StandardTestDispatcher(testScheduler)
            val repo = ScopedInboxRepository(database, ioDispatcher = backgroundDispatcher)
            val store =
                KeywordSortingRulesStore(
                    appMetadataDao = database.appMetadataDao(),
                    keywordSortingRuleDao = database.keywordSortingRuleDao(),
                    scopedInboxRepository = repo,
                )
            val sorter = RecordingInboxSorter()
            val now = 1_767_400_000_000L

            ScopedInboxRepository(database, ioDispatcher = Dispatchers.Unconfined).evaluateAndPersistBatch(
                messages =
                    listOf(
                        IncomingSms("sms:601", "AX-SHOP-S", "Your cloud invoice is ready.", now - 3_000L),
                        IncomingSms("sms:602", "AX-SHOP-S", "Your payment receipt is attached.", now - 2_000L),
                        IncomingSms("sms:603", "AX-AIR-S", "Your flight boarding pass is ready.", now - 1_000L),
                    ),
                nowEpochMs = now,
            )

            val viewModel =
                SettingsViewModel(
                    context = ApplicationProvider.getApplicationContext(),
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeSmsRoleController(),
                    backgroundInboxSorter = sorter,
                    keywordSortingRulesStore = store,
                    ioDispatcher = backgroundDispatcher,
                )

            // Rapid burst of 4 mutations before background rematerialization finishes
            viewModel.onSaveKeywordRule(
                ruleId = "kw-a",
                keyword = "invoice",
                matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                destinationCategory = SmsCategory.PERSONAL,
                customFolderName = "Billing",
            )
            viewModel.onSaveKeywordRule(
                ruleId = "kw-b",
                keyword = "flight",
                matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                destinationCategory = SmsCategory.PERSONAL,
                customFolderName = "Travel",
            )
            // Edit kw-a from "invoice" -> "receipt" and disable kw-b
            viewModel.onSaveKeywordRule(
                ruleId = "kw-a",
                keyword = "receipt",
                matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                destinationCategory = SmsCategory.PERSONAL,
                customFolderName = "Billing",
            )
            viewModel.onToggleKeywordRuleEnabled(ruleId = "kw-b", isEnabled = false)

            // Superseded jobs were cancelled; inbox refresh has not fired yet
            assertEquals(0, sorter.invalidateCalls.get())

            // Let the final coalesced job run to completion
            backgroundDispatcher.scheduler.advanceUntilIdle()
            viewModel.awaitPendingKeywordRematerialization()

            // Exactly ONE coalesced inbox refresh after all 4 rapid mutations
            assertEquals(1, sorter.invalidateCalls.get())
            // Final database state matches final rule set (kw-a = "receipt" enabled, kw-b disabled)
            assertNull(database.classificationAuditDao().getByMessageId("sms:601")?.customFolderName)
            assertEquals("Billing", database.classificationAuditDao().getByMessageId("sms:602")?.customFolderName)
            assertNull(database.classificationAuditDao().getByMessageId("sms:603")?.customFolderName)
        }

    @Test
    fun `setRuleEnabled false evaluates only messages with winningRuleId equal to disabled ruleId`() =
        runTest(mainDispatcher) {
            val countingScam = CountingScamDetector()
            val repo =
                ScopedInboxRepository(
                    database = database,
                    ioDispatcher = Dispatchers.Unconfined,
                    scamDetector = countingScam,
                )
            val store =
                KeywordSortingRulesStore(
                    appMetadataDao = database.appMetadataDao(),
                    keywordSortingRuleDao = database.keywordSortingRuleDao(),
                    scopedInboxRepository = repo,
                )
            val now = 1_767_500_000_000L
            val messages =
                (1..203).map { idx ->
                    val body =
                        if (idx <= 3) {
                            "Special coupon #$idx unlocked for your account."
                        } else {
                            "Ordinary unrelated message #$idx."
                        }
                    IncomingSms("sms:$idx", "AX-MSG-S", body, now - idx * 1_000L)
                }
            repo.evaluateAndPersistBatch(messages, nowEpochMs = now)

            val rule =
                SavedKeywordRuleSummary(
                    ruleId = "kw-coupon",
                    keyword = "coupon",
                    matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                    destinationCategory = SmsCategory.PROMOTIONS,
                    customFolderName = "Coupons",
                    isEnabled = true,
                )
            store.upsertRule(rule, nowMillis = now + 1_000L)
            assertEquals("Coupons", database.classificationAuditDao().getByMessageId("sms:1")?.customFolderName)

            countingScam.evalCount.set(0)
            store.setRuleEnabled("kw-coupon", isEnabled = false, nowMillis = now + 2_000L)

            assertEquals(3, countingScam.evalCount.get())
            assertTrue(
                (1..3).all { idx ->
                    database.classificationAuditDao().getByMessageId("sms:$idx")?.customFolderName == null
                },
            )
        }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        val invalidateCalls = AtomicInteger(0)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun invalidateAndRefreshIfAuthorized() {
            invalidateCalls.incrementAndGet()
        }
    }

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

    private class CountingScamDetector(
        private val delegate: ScamSignalBoundary = DeterministicScamDetector(),
    ) : ScamSignalBoundary {
        val evalCount = AtomicInteger(0)

        override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult {
            evalCount.incrementAndGet()
            return delegate.evaluate(input)
        }
    }
}
