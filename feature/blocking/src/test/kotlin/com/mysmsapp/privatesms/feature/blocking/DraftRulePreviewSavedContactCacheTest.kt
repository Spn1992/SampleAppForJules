package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftRulePreviewSavedContactCacheTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    private suspend fun seedSampleMessages() {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "saved-1",
                    senderAddress = SAVED_SENDER,
                    previewBody = "Instant loan approval from family",
                    timestampEpochMillis = 2_000L,
                    simSlot = 0,
                    category = SmsCategory.PERSONAL.name,
                    createdAt = 2_000L,
                    updatedAt = 2_000L,
                ),
                SmsMessageMetaEntity(
                    smsId = "unsaved-1",
                    senderAddress = UNSAVED_SENDER,
                    previewBody = "Instant loan offer expires tonight",
                    timestampEpochMillis = 1_000L,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                ),
            ),
        )
    }

    private fun createCountingContactsResolver(
        batchCalls: AtomicInteger,
        shouldThrow: AtomicBoolean = AtomicBoolean(false),
    ): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                if (address == SAVED_SENDER) ContactSummary("Saved", address) else null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

            override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                batchCalls.incrementAndGet()
                if (shouldThrow.get()) {
                    throw IllegalStateException("Transient contacts provider failure")
                }
                return addresses.distinct().associateWith { it == SAVED_SENDER }
            }
        }

    private fun createRepository(contactsResolver: ContactsResolver): BlockingRepository =
        BlockingRepository(
            blockRuleDao = database.blockRuleDao(),
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
            appMetadataDao = database.appMetadataDao(),
            database = database,
            contactsResolver = contactsResolver,
            scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
        )

    private fun createViewModel(repository: BlockingRepository): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            previewDebounceMillis = 250L,
        )

    @Test
    fun debouncedKeywordAndRegexEdits_resolveSavedContactsOnceUntilRetryOrDismiss() =
        runTest(testDispatcher) {
            seedSampleMessages()
            val batchCalls = AtomicInteger(0)
            val repository = createRepository(createCountingContactsResolver(batchCalls))
            val viewModel = createViewModel(repository)
            try {
                advanceUntilIdle()
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD)
                viewModel.onDraftPatternChanged("instant")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(1, batchCalls.get())

                viewModel.onDraftPatternChanged("instant loan")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(1, batchCalls.get())

                viewModel.onDraftRuleKindSelected(BlockingRuleKind.REGEX)
                viewModel.onDraftPatternChanged("loan.*offer")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(1, batchCalls.get())

                viewModel.retryDraftRulePreview()
                advanceUntilIdle()
                assertEquals(2, batchCalls.get())

                viewModel.dismissAddRuleOverlay()
                viewModel.openAddRuleOverlay(BlockingRuleKind.KEYWORD)
                viewModel.onDraftPatternChanged("instant")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(3, batchCalls.get())
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
            }
        }

    @Test
    fun senderPreviewSkipsContactsAndSwitchingToKeywordResolvesOnceWithoutCachingFailures() =
        runTest(testDispatcher) {
            seedSampleMessages()
            val batchCalls = AtomicInteger(0)
            val shouldThrow = AtomicBoolean(true)
            val repository = createRepository(createCountingContactsResolver(batchCalls, shouldThrow))
            val viewModel = createViewModel(repository)
            try {
                advanceUntilIdle()
                viewModel.openAddRuleOverlay(BlockingRuleKind.SENDER)
                viewModel.onDraftPatternChanged(SAVED_SENDER)
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(0, batchCalls.get())

                viewModel.onDraftRuleKindSelected(BlockingRuleKind.KEYWORD)
                viewModel.onDraftPatternChanged("instant")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(1, batchCalls.get())
                val failedMatches =
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState as DraftRulePreviewState.Matches
                assertEquals(2, failedMatches.totalMatchCount)

                shouldThrow.set(false)
                viewModel.onDraftPatternChanged("instant loan")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(2, batchCalls.get())
                val cachedMatches =
                    (viewModel.uiState.value.activeOverlay as BlockingOverlayState.AddRule).previewState as DraftRulePreviewState.Matches
                assertEquals(1, cachedMatches.totalMatchCount)

                viewModel.onDraftPatternChanged("loan")
                advanceTimeBy(300L)
                advanceUntilIdle()
                assertEquals(2, batchCalls.get())
            } finally {
                viewModel.viewModelScope.cancel()
                advanceUntilIdle()
            }
        }

    @Test
    fun observeQuarantinedMessages_unifiesBatchLookupWithBodyRulesAndAvoidsPartialSnapshotWithoutBodyRules() =
        runTest(testDispatcher) {
            seedSampleMessages()
            val batchCalls = AtomicInteger(0)
            val repository = createRepository(createCountingContactsResolver(batchCalls))
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)

            val withoutBodyRules = repository.observeQuarantinedMessages().first()
            assertEquals(listOf("unsaved-1"), withoutBodyRules.map { it.smsId })
            assertEquals(1, batchCalls.get())
            assertNull(repository.loadDraftRulePreviewSnapshot().savedContactStatusBySender)

            repository.addRule(BlockingRuleKind.KEYWORD, "instant loan")
            batchCalls.set(0)
            val withBodyRules = repository.observeQuarantinedMessages().first()
            assertEquals(listOf("unsaved-1"), withBodyRules.map { it.smsId })
            assertEquals(1, batchCalls.get())
        }

    companion object {
        private const val SAVED_SENDER = "+919876543210"
        private const val UNSAVED_SENDER = "+18005550199"
    }
}
