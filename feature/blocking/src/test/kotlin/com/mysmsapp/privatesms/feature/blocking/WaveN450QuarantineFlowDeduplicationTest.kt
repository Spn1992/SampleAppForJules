package com.mysmsapp.privatesms.feature.blocking

import android.net.Uri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class WaveN450QuarantineFlowDeduplicationTest {
    @Test
    @Suppress("LongMethod")
    fun modeOff_neverCollectsOutboundParticipatedSenders_andIgnoresInboxSummaryWrites() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val blockRuleDao = ReplayBlockRuleDao()
            val metadataDao = InMemoryAppMetadataDao()
            val summaryDao = TrackingInboxThreadSummaryDao()
            val contactsResolver = CountingContactsResolver(initialPermission = true)
            val candidatesFlow =
                MutableSharedFlow<List<QuarantineCandidateMessageProjection>>(
                    replay = 1,
                    extraBufferCapacity = 128,
                )
            val evaluateCount = AtomicInteger(0)

            candidatesFlow.tryEmit(
                listOf(
                    QuarantineCandidateMessageProjection(
                        smsId = "sms:1",
                        senderAddress = "+919820144103",
                        previewBody = "Unsolicited message",
                        timestampEpochMillis = 1_765_700_001_000L,
                        category = SmsCategory.PERSONAL.name,
                    ),
                ),
            )
            summaryDao.emitSenders(listOf("+91 98201 44101"))

            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = fakePassbookDao(candidatesFlow),
                    singleMessageOverrideDao = fakeOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver = contactsResolver,
                    scanConfig =
                        QuarantinedScanConfig(
                            computeDispatcher = testDispatcher,
                            onCandidatesEvaluated = { evaluateCount.incrementAndGet() },
                        ),
                    inboxThreadSummaryDao = summaryDao,
                )

            val emissions = mutableListOf<List<QuarantinedMessageItem>>()
            val collectJob =
                launch(testDispatcher) {
                    repository.observeQuarantinedMessages().collect { emissions.add(it) }
                }
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            assertTrue(emissions.single().isEmpty())
            assertEquals(0, summaryDao.observeInvocationCount.get())
            assertEquals(0, summaryDao.activeCollectorCount.get())
            assertEquals(1, evaluateCount.get())
            assertEquals(0, contactsResolver.resolveSavedStatusCalls.get())

            repeat(50) { index ->
                summaryDao.emitSenders(listOf("+91982014410$index"))
                advanceUntilIdle()
            }

            assertEquals(0, summaryDao.observeInvocationCount.get())
            assertEquals(0, summaryDao.activeCollectorCount.get())
            assertEquals(1, evaluateCount.get())
            assertEquals(0, contactsResolver.resolveSavedStatusCalls.get())
            assertEquals(1, emissions.size)

            // Enabling unknown-sender quarantine subscribes to outbound senders and evaluates once.
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)
            advanceUntilIdle()

            assertEquals(1, summaryDao.observeInvocationCount.get())
            assertEquals(1, summaryDao.activeCollectorCount.get())
            assertEquals(2, evaluateCount.get())
            assertEquals(1, contactsResolver.resolveSavedStatusCalls.get())
            assertEquals(2, emissions.size)
            assertEquals(listOf("sms:1"), emissions.last().map { it.smsId })

            // Turning unknown-sender quarantine back off cancels the outbound sender observer.
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.OFF)
            advanceUntilIdle()

            assertEquals(0, summaryDao.activeCollectorCount.get())
            val evaluationsAfterOff = evaluateCount.get()
            val contactsCallsAfterOff = contactsResolver.resolveSavedStatusCalls.get()

            repeat(10) { index ->
                summaryDao.emitSenders(listOf("+91982015510$index"))
                advanceUntilIdle()
            }

            assertEquals(evaluationsAfterOff, evaluateCount.get())
            assertEquals(contactsCallsAfterOff, contactsResolver.resolveSavedStatusCalls.get())

            collectJob.cancel()
            advanceUntilIdle()
        }

    @Test
    @Suppress("LongMethod")
    fun modeEnabled_50UnchangedInboxSummaryAndCandidateEmissions_deduplicatesIpcEvaluationAndViewModel() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val blockRuleDao = ReplayBlockRuleDao()
                val metadataDao = InMemoryAppMetadataDao()
                val summaryDao = TrackingInboxThreadSummaryDao()
                val contactsResolver = CountingContactsResolver(initialPermission = true)
                val candidatesFlow =
                    MutableSharedFlow<List<QuarantineCandidateMessageProjection>>(
                        replay = 1,
                        extraBufferCapacity = 128,
                    )
                val evaluateCount = AtomicInteger(0)
                val filterDispatchCount = AtomicInteger(0)

                val initialCandidates =
                    listOf(
                        QuarantineCandidateMessageProjection(
                            smsId = "sms:1",
                            senderAddress = "+919820144101",
                            previewBody = "Reply from outbound-replied sender",
                            timestampEpochMillis = 1_765_700_001_000L,
                            category = SmsCategory.PERSONAL.name,
                        ),
                        QuarantineCandidateMessageProjection(
                            smsId = "sms:2",
                            senderAddress = "+919820144103",
                            previewBody = "Unsolicited message from unknown sender",
                            timestampEpochMillis = 1_765_700_002_000L,
                            category = SmsCategory.PERSONAL.name,
                        ),
                    )
                candidatesFlow.tryEmit(initialCandidates)
                summaryDao.emitSenders(listOf("+91 98201 44101"))

                val repository =
                    BlockingRepository(
                        blockRuleDao = blockRuleDao,
                        passbookDao = fakePassbookDao(candidatesFlow),
                        singleMessageOverrideDao = fakeOverrideDao(),
                        blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                        appMetadataDao = metadataDao,
                        contactsResolver = contactsResolver,
                        scanConfig =
                            QuarantinedScanConfig(
                                computeDispatcher = testDispatcher,
                                onCandidatesEvaluated = { evaluateCount.incrementAndGet() },
                            ),
                        inboxThreadSummaryDao = summaryDao,
                    )
                repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)

                val countingComputeDispatcher =
                    CountingDispatcher(
                        delegate = testDispatcher,
                        dispatchCount = filterDispatchCount,
                    )
                val viewModel =
                    BlockingViewModel(
                        repository = repository,
                        report1909Dispatcher = { _, _ -> Report1909DispatchResult.Queued },
                        ioDispatcher = testDispatcher,
                        computeDispatcher = countingComputeDispatcher,
                        quarantineSearchDebounceMillis = 0L,
                    )

                val populatedStates = mutableListOf<QuarantinedContentState.Populated>()
                val uiStateJob =
                    launch(testDispatcher) {
                        viewModel.uiState.collect { state ->
                            val populated = state.quarantinedState as? QuarantinedContentState.Populated
                            if (populated != null && populatedStates.lastOrNull() != populated) {
                                populatedStates.add(populated)
                            }
                        }
                    }

                advanceUntilIdle()

                assertEquals(1, contactsResolver.resolveSavedStatusCalls.get())
                assertEquals(1, evaluateCount.get())
                assertEquals(1L, viewModel.currentQuarantineDatasetGeneration)
                assertEquals(2, filterDispatchCount.get())
                assertEquals(1, populatedStates.size)
                assertEquals(listOf("sms:2"), populatedStates.single().messages.map { it.smsId })

                repeat(50) { index ->
                    // Alternate formatting and whitespace for the same normalized outbound sender.
                    val sendersSnapshot =
                        if (index % 2 == 0) {
                            listOf("+919820144101", "   ")
                        } else {
                            listOf("+91 98201 44101")
                        }
                    summaryDao.emitSenders(sendersSnapshot)
                    candidatesFlow.emit(initialCandidates.map { it.copy() })
                    blockRuleDao.emitRules(emptyList())
                    advanceUntilIdle()
                }

                assertEquals(1, contactsResolver.resolveSavedStatusCalls.get())
                assertEquals(1, evaluateCount.get())
                assertEquals(1L, viewModel.currentQuarantineDatasetGeneration)
                assertEquals(2, filterDispatchCount.get())
                assertEquals(1, populatedStates.size)

                uiStateJob.cancel()
                advanceUntilIdle()
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun permissionChangeAndRestore_stillReEvaluateAndEmitImmediately() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val blockRuleDao = ReplayBlockRuleDao()
            val metadataDao = InMemoryAppMetadataDao()
            val summaryDao = TrackingInboxThreadSummaryDao()
            val overrideDao = fakeOverrideDao()
            val contactsResolver = CountingContactsResolver(initialPermission = false)
            val candidatesFlow =
                MutableSharedFlow<List<QuarantineCandidateMessageProjection>>(
                    replay = 1,
                    extraBufferCapacity = 16,
                )

            candidatesFlow.tryEmit(
                listOf(
                    QuarantineCandidateMessageProjection(
                        smsId = "sms:unknown",
                        senderAddress = "+919820144109",
                        previewBody = "Message from unknown sender",
                        timestampEpochMillis = 1_765_700_009_000L,
                        category = SmsCategory.PERSONAL.name,
                    ),
                ),
            )
            summaryDao.emitSenders(emptyList())

            val repository =
                BlockingRepository(
                    blockRuleDao = blockRuleDao,
                    passbookDao = fakePassbookDao(candidatesFlow),
                    singleMessageOverrideDao = overrideDao,
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    appMetadataDao = metadataDao,
                    contactsResolver = contactsResolver,
                    scanConfig = QuarantinedScanConfig(computeDispatcher = testDispatcher),
                    inboxThreadSummaryDao = summaryDao,
                )
            repository.setUnknownSenderQuarantineMode(UnknownSenderQuarantineMode.ALL)

            val emissions = mutableListOf<List<QuarantinedMessageItem>>()
            val collectJob =
                launch(testDispatcher) {
                    repository.observeQuarantinedMessages().collect { emissions.add(it) }
                }
            advanceUntilIdle()

            assertEquals(1, emissions.size)
            assertTrue(emissions.last().isEmpty())

            // Granting Contacts permission and notifying triggers immediate re-evaluation.
            contactsResolver.setPermission(true)
            repository.notifyContactsPermissionChanged()
            advanceUntilIdle()

            assertEquals(2, emissions.size)
            val quarantined = emissions.last().single()
            assertEquals("sms:unknown", quarantined.smsId)
            assertEquals(QuarantineReason.UnknownSender, quarantined.reason)

            // Restoring the quarantined message triggers immediate re-evaluation and removal.
            repository.restoreQuarantinedMessage(quarantined)
            advanceUntilIdle()

            assertEquals(3, emissions.size)
            assertTrue(emissions.last().isEmpty())

            collectJob.cancel()
            advanceUntilIdle()
        }

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
        private val dispatchCount: AtomicInteger,
    ) : CoroutineDispatcher() {
        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatchCount.incrementAndGet()
            delegate.dispatch(context, block)
        }
    }

    private class CountingContactsResolver(
        initialPermission: Boolean,
    ) : ContactsResolver {
        private val permission = AtomicBoolean(initialPermission)
        val resolveSavedStatusCalls = AtomicInteger(0)

        fun setPermission(granted: Boolean) {
            permission.set(granted)
        }

        override fun hasReadContactsPermission(): Boolean = permission.get()

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
            resolveSavedStatusCalls.incrementAndGet()
            return addresses.associateWith { false }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private class ReplayBlockRuleDao : BlockRuleDao {
        private val rulesFlow =
            MutableSharedFlow<List<BlockRuleEntity>>(
                replay = 1,
                extraBufferCapacity = 128,
            ).apply { tryEmit(emptyList()) }
        private var currentRules: List<BlockRuleEntity> = emptyList()

        suspend fun emitRules(rules: List<BlockRuleEntity>) {
            currentRules = rules
            rulesFlow.emit(rules)
        }

        override fun observeAllRules(): Flow<List<BlockRuleEntity>> = rulesFlow

        override suspend fun getAllRules(): List<BlockRuleEntity> = currentRules

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = currentRules.filter { it.ruleType == ruleType }

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = getAllRules().firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun updateRulePattern(
            ruleId: String,
            ruleType: String,
            pattern: String,
            normalizedPattern: String,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun upsertRule(entity: BlockRuleEntity) {
            emitRules(currentRules.filterNot { it.ruleId == entity.ruleId } + entity)
        }

        override suspend fun deleteRuleById(ruleId: String) {
            emitRules(currentRules.filterNot { it.ruleId == ruleId })
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            val ids = ruleIds.toSet()
            return currentRules.filter { it.ruleId in ids }
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val ids = ruleIds.toSet()
            var updated = 0
            emitRules(
                currentRules.map { existing ->
                    if (existing.ruleId in ids) {
                        updated += 1
                        existing.copy(isEnabled = isEnabled, updatedAtEpochMillis = updatedAtEpochMillis)
                    } else {
                        existing
                    }
                },
            )
            return updated
        }

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int {
            val ids = ruleIds.toSet()
            val before = currentRules.size
            emitRules(currentRules.filterNot { it.ruleId in ids })
            return before - currentRules.size
        }

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) {
            emitRules(
                currentRules.filterNot {
                    it.ruleType == ruleType && it.normalizedPattern == normalizedPattern
                },
            )
        }
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class TrackingInboxThreadSummaryDao : InboxThreadSummaryDao {
        private val sendersFlow =
            MutableSharedFlow<List<String>>(
                replay = 1,
                extraBufferCapacity = 128,
            )
        val observeInvocationCount = AtomicInteger(0)
        val activeCollectorCount = AtomicInteger(0)

        fun emitSenders(senders: List<String>) {
            sendersFlow.tryEmit(senders)
        }

        override suspend fun getAll(): List<InboxThreadSummaryEntity> = emptyList()

        override suspend fun countAll(): Int = 0

        override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) = Unit

        override suspend fun updateUnreadCount(
            threadKey: String,
            unreadCount: Int,
            updatedAtEpochMs: Long,
        ) = Unit

        override suspend fun clearAll() = Unit

        override fun observeOutboundParticipatedSenderAddresses(): Flow<List<String>> {
            observeInvocationCount.incrementAndGet()
            return sendersFlow
                .onStart { activeCollectorCount.incrementAndGet() }
                .onCompletion { activeCollectorCount.decrementAndGet() }
        }
    }

    private fun fakeOverrideDao(): SingleMessageOverrideDao {
        val overrides = LinkedHashMap<String, SingleMessageOverrideEntity>()
        return Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertOverride" -> {
                    val entity = args[0] as SingleMessageOverrideEntity
                    overrides[entity.messageId] = entity
                    Unit
                }
                "getByMessageIdsChunked", "getByMessageIds" -> {
                    @Suppress("UNCHECKED_CAST")
                    val ids = args[0] as List<String>
                    ids.mapNotNull { overrides[it] }
                }
                else -> flowOf(emptyList<Any>())
            }
        } as SingleMessageOverrideDao
    }

    private fun fakePassbookDao(candidates: Flow<List<QuarantineCandidateMessageProjection>>): PassbookDao =
        Proxy.newProxyInstance(
            PassbookDao::class.java.classLoader,
            arrayOf(PassbookDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeRecentQuarantineCandidates" -> candidates
                "getSmsById" -> null
                "getSmsByIds" -> emptyList<Any>()
                "upsertSmsMessages" -> Unit
                else -> flowOf(emptyList<Any>())
            }
        } as PassbookDao
}
