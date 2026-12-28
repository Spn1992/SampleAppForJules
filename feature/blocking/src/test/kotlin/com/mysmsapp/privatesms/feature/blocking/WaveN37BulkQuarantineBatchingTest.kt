package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.PassbookCleanupHook
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN37BulkQuarantineBatchingTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        var singleGetSmsByIdCalls: Int = 0
        var batchGetSmsByIdsChunkCalls: Int = 0
        var upsertSmsMessagesCalls: Int = 0

        override suspend fun getSmsById(smsId: String): SmsMessageMetaEntity? {
            singleGetSmsByIdCalls++
            return delegate.getSmsById(smsId)
        }

        override suspend fun getSmsByIdsChunk(smsIds: List<String>): List<SmsMessageMetaEntity> {
            batchGetSmsByIdsChunkCalls++
            return delegate.getSmsByIdsChunk(smsIds)
        }

        override suspend fun getSmsByIds(smsIds: List<String>): List<SmsMessageMetaEntity> {
            if (smsIds.isEmpty()) return emptyList()
            val distinctIds = smsIds.distinct()
            return distinctIds.chunked(500).flatMap { chunk -> getSmsByIdsChunk(chunk) }
        }

        override suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>) {
            upsertSmsMessagesCalls++
            delegate.upsertSmsMessages(messages)
        }
    }

    private class CountingBlockRuleDao(
        private val delegate: BlockRuleDao,
        private val failOnDeleteRulesByIds: Boolean = false,
    ) : BlockRuleDao by delegate {
        var singleGetRuleByIdCalls: Int = 0
        var batchGetRulesByIdsChunkCalls: Int = 0
        var singleUpdateRuleEnabledCalls: Int = 0
        var batchUpdateRulesEnabledChunkCalls: Int = 0
        var singleUpsertRuleCalls: Int = 0
        var batchUpsertRulesCalls: Int = 0
        var singleDeleteRuleByIdCalls: Int = 0
        var batchDeleteRulesByIdsChunkCalls: Int = 0

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? {
            singleGetRuleByIdCalls++
            return delegate.getRuleById(ruleId)
        }

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> {
            batchGetRulesByIdsChunkCalls++
            return delegate.getRulesByIdsChunk(ruleIds)
        }

        override suspend fun getRulesByIds(ruleIds: List<String>): List<BlockRuleEntity> {
            if (ruleIds.isEmpty()) return emptyList()
            return ruleIds.distinct().chunked(500).flatMap { chunk -> getRulesByIdsChunk(chunk) }
        }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            singleUpdateRuleEnabledCalls++
            return delegate.updateRuleEnabled(ruleId, isEnabled, updatedAtEpochMillis)
        }

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            batchUpdateRulesEnabledChunkCalls++
            return delegate.updateRulesEnabledChunk(ruleIds, isEnabled, updatedAtEpochMillis)
        }

        override suspend fun updateRulesEnabled(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            if (ruleIds.isEmpty()) return 0
            return ruleIds.distinct().chunked(500).sumOf { chunk ->
                updateRulesEnabledChunk(chunk, isEnabled, updatedAtEpochMillis)
            }
        }

        override suspend fun upsertRule(entity: BlockRuleEntity) {
            singleUpsertRuleCalls++
            delegate.upsertRule(entity)
        }

        override suspend fun upsertRules(entities: List<BlockRuleEntity>) {
            batchUpsertRulesCalls++
            delegate.upsertRules(entities)
        }

        override suspend fun deleteRuleById(ruleId: String) {
            singleDeleteRuleByIdCalls++
            delegate.deleteRuleById(ruleId)
        }

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int {
            batchDeleteRulesByIdsChunkCalls++
            if (failOnDeleteRulesByIds) {
                error("Simulated mid-batch rule deletion failure")
            }
            return delegate.deleteRulesByIdsChunk(ruleIds)
        }

        override suspend fun deleteRulesByIds(ruleIds: List<String>): Int {
            if (ruleIds.isEmpty()) return 0
            val distinctIds = ruleIds.distinct()
            return distinctIds.chunked(500).sumOf { chunk -> deleteRulesByIdsChunk(chunk) }
        }
    }

    private class CountingSingleMessageOverrideDao(
        private val delegate: SingleMessageOverrideDao,
    ) : SingleMessageOverrideDao by delegate {
        var upsertOverridesInTransactionCalls: Int = 0

        override suspend fun upsertOverridesInTransaction(entities: List<SingleMessageOverrideEntity>) {
            upsertOverridesInTransactionCalls++
            delegate.upsertOverridesInTransaction(entities)
        }
    }

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        var singleFindByProviderMessageCalls: Int = 0
        var singleFindTombstoneByProviderIdCalls: Int = 0
        var singleGetMessageMetaByIdCalls: Int = 0
        var batchFindByProviderMessagesChunkCalls: Int = 0
        var batchFindTombstonesByProviderIdsChunkCalls: Int = 0
        var batchGetMessageMetasByIdsChunkCalls: Int = 0

        override suspend fun findByProviderMessage(
            protocol: MessageProtocol,
            providerMessageId: Long,
        ): MessageMetaEntity? {
            singleFindByProviderMessageCalls++
            return delegate.findByProviderMessage(protocol, providerMessageId)
        }

        override suspend fun findTombstoneByProviderId(
            protocol: MessageProtocol,
            providerId: Long,
        ): SuppressionTombstoneEntity? {
            singleFindTombstoneByProviderIdCalls++
            return delegate.findTombstoneByProviderId(protocol, providerId)
        }

        override suspend fun getMessageMetaById(messageMetaId: Long): MessageMetaEntity? {
            singleGetMessageMetaByIdCalls++
            return delegate.getMessageMetaById(messageMetaId)
        }

        override suspend fun findByProviderMessagesChunk(
            protocol: MessageProtocol,
            providerMessageIds: List<Long>,
        ): List<MessageMetaEntity> {
            batchFindByProviderMessagesChunkCalls++
            return delegate.findByProviderMessagesChunk(protocol, providerMessageIds)
        }

        override suspend fun findByProviderMessages(
            protocol: MessageProtocol,
            providerMessageIds: List<Long>,
        ): List<MessageMetaEntity> {
            if (providerMessageIds.isEmpty()) return emptyList()
            return providerMessageIds.distinct().chunked(500).flatMap { chunk ->
                findByProviderMessagesChunk(protocol, chunk)
            }
        }

        override suspend fun findTombstonesByProviderIdsChunk(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<SuppressionTombstoneEntity> {
            batchFindTombstonesByProviderIdsChunkCalls++
            return delegate.findTombstonesByProviderIdsChunk(protocol, providerIds)
        }

        override suspend fun findTombstonesByProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<SuppressionTombstoneEntity> {
            if (providerIds.isEmpty()) return emptyList()
            return providerIds.distinct().chunked(500).flatMap { chunk ->
                findTombstonesByProviderIdsChunk(protocol, chunk)
            }
        }

        override suspend fun getMessageMetasByIdsChunk(ids: List<Long>): List<MessageMetaEntity> {
            batchGetMessageMetasByIdsChunkCalls++
            return delegate.getMessageMetasByIdsChunk(ids)
        }

        override suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> {
            if (ids.isEmpty()) return emptyList()
            return ids.distinct().chunked(500).flatMap { chunk ->
                getMessageMetasByIdsChunk(chunk)
            }
        }
    }

    private class FakeProviderGateway : TelephonyProviderGateway {
        val smsMap = LinkedHashMap<Long, SmsEnvelope>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsMap[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsMap.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean = smsMap.remove(providerSmsId) != null

        override fun deleteMms(providerPduId: Long): Boolean = true

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            smsMap[envelope.originalProviderId] = envelope
            return InsertedProviderMessage(
                providerId = envelope.originalProviderId,
                threadId = envelope.originalThreadId,
                providerUri = canonicalUri(MessageProtocol.SMS, envelope.originalProviderId),
            )
        }

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = throw UnsupportedOperationException("Not used in test")

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$providerId"
                MessageProtocol.MMS -> "content://mms/$providerId"
            }
    }

    @Test
    @Suppress("LongMethod")
    fun `bulk restore on 200 quarantined messages uses bounded chunked queries inside a single transaction`() =
        runTest {
            val countingPassbookDao = CountingPassbookDao(database.passbookDao())
            val countingBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao())
            val countingOverrideDao = CountingSingleMessageOverrideDao(database.singleMessageOverrideDao())
            val repository =
                BlockingRepository(
                    blockRuleDao = countingBlockRuleDao,
                    passbookDao = countingPassbookDao,
                    singleMessageOverrideDao = countingOverrideDao,
                    blockRuleMatcher = BlockRuleMatcher(countingBlockRuleDao),
                    database = database,
                )

            val smsEntities =
                (1..200).map { i ->
                    SmsMessageMetaEntity(
                        smsId = if (i <= 150) "sms:$i" else "mms:$i",
                        senderAddress = "+1555000${i.toString().padStart(4, '0')}",
                        previewBody = "Quarantined promo $i",
                        timestampEpochMillis = 1_700_000_000_000L + i,
                        simSlot = 0,
                        category = SmsCategory.SPAM.name,
                        createdAt = 1_000L,
                        updatedAt = 1_000L,
                    )
                }
            database.passbookDao().upsertSmsMessages(smsEntities)

            val senderRules =
                (1..60).map { i ->
                    BlockRuleEntity(
                        ruleId = "sender-rule-$i",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+1555000${i.toString().padStart(4, '0')}",
                        normalizedPattern = "+1555000${i.toString().padStart(4, '0')}",
                        createdAtEpochMillis = 1_000L + i,
                        updatedAtEpochMillis = 1_000L + i,
                    )
                }
            val keywordRule =
                BlockRuleEntity(
                    ruleId = "keyword-rule-1",
                    ruleType = BlockRuleType.KEYWORD.name,
                    pattern = "promo",
                    normalizedPattern = "promo",
                    createdAtEpochMillis = 2_000L,
                    updatedAtEpochMillis = 2_000L,
                )
            database.blockRuleDao().upsertRules(senderRules + keywordRule)

            val items =
                smsEntities.mapIndexed { index, entity ->
                    val number = index + 1
                    val reason =
                        when {
                            number <= 60 ->
                                QuarantineReason.BlockedRule(
                                    ruleId = "sender-rule-$number",
                                    ruleType = BlockRuleType.SENDER,
                                    pattern = entity.senderAddress,
                                    ruleKind = BlockingRuleKind.SENDER,
                                )

                            number <= 120 ->
                                QuarantineReason.BlockedRule(
                                    ruleId = "keyword-rule-1",
                                    ruleType = BlockRuleType.KEYWORD,
                                    pattern = "promo",
                                    ruleKind = BlockingRuleKind.KEYWORD,
                                )

                            else -> QuarantineReason.Spam
                        }
                    QuarantinedMessageItem(
                        smsId = entity.smsId,
                        senderAddress = entity.senderAddress,
                        body = entity.previewBody,
                        timestampEpochMillis = entity.timestampEpochMillis,
                        reason = reason,
                    )
                }

            val result = repository.restoreQuarantinedMessages(items, nowEpochMillis = 9_999L)

            assertEquals(200, result.restoredCount)
            assertEquals(setOf(BlockingRuleKind.KEYWORD), result.preservedBroadRuleKinds)

            // Guard against reintroducing per-message / per-rule loops.
            assertEquals(0, countingPassbookDao.singleGetSmsByIdCalls)
            assertEquals(0, countingBlockRuleDao.singleGetRuleByIdCalls)
            assertEquals(0, countingBlockRuleDao.singleDeleteRuleByIdCalls)
            assertEquals(1, countingPassbookDao.batchGetSmsByIdsChunkCalls)
            assertEquals(1, countingPassbookDao.upsertSmsMessagesCalls)
            assertEquals(1, countingOverrideDao.upsertOverridesInTransactionCalls)
            assertEquals(1, countingBlockRuleDao.batchGetRulesByIdsChunkCalls)
            assertEquals(1, countingBlockRuleDao.batchDeleteRulesByIdsChunkCalls)

            // Verify persisted database state.
            val remainingRules = database.blockRuleDao().getAllRules()
            assertEquals(listOf("keyword-rule-1"), remainingRules.map { it.ruleId })
            val overrides = database.singleMessageOverrideDao().getAllOverrides()
            assertEquals(200, overrides.size)
            val updatedSms = database.passbookDao().getSmsByIds(smsEntities.map { it.smsId })
            assertEquals(200, updatedSms.size)
            assertTrue(updatedSms.all { it.category == SmsCategory.PERSONAL.name && it.updatedAt == 9_999L })
        }

    @Test
    @Suppress("LongMethod")
    fun `bulk restore rolls back overrides and sms categories atomically when rule deletion fails`() =
        runTest {
            val failingBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao(), failOnDeleteRulesByIds = true)
            val repository =
                BlockingRepository(
                    blockRuleDao = failingBlockRuleDao,
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(failingBlockRuleDao),
                    database = database,
                )

            val smsEntity =
                SmsMessageMetaEntity(
                    smsId = "sms:501",
                    senderAddress = "+15559990501",
                    previewBody = "Blocked message",
                    timestampEpochMillis = 1_700_000_000_501L,
                    simSlot = 0,
                    category = SmsCategory.SPAM.name,
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                )
            database.passbookDao().upsertSmsMessages(listOf(smsEntity))
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "sender-rule-501",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = "+15559990501",
                    normalizedPattern = "+15559990501",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            try {
                repository.restoreQuarantinedMessages(
                    items =
                        listOf(
                            QuarantinedMessageItem(
                                smsId = "sms:501",
                                senderAddress = "+15559990501",
                                body = "Blocked message",
                                timestampEpochMillis = 1_700_000_000_501L,
                                reason =
                                    QuarantineReason.BlockedRule(
                                        ruleId = "sender-rule-501",
                                        ruleType = BlockRuleType.SENDER,
                                        pattern = "+15559990501",
                                        ruleKind = BlockingRuleKind.SENDER,
                                    ),
                            ),
                        ),
                    nowEpochMillis = 8_888L,
                )
                fail("Expected restoreQuarantinedMessages to throw on simulated rule deletion failure")
            } catch (_: IllegalStateException) {
                // Expected
            }

            // Room transaction must have rolled back overrides, sms_message_meta, and block_rules.
            assertEquals(0, database.singleMessageOverrideDao().getAllOverrides().size)
            val persistedSms = database.passbookDao().getSmsById("sms:501")
            assertEquals(SmsCategory.SPAM.name, persistedSms?.category)
            assertEquals(1_000L, persistedSms?.updatedAt)
            assertEquals(listOf("sender-rule-501"), database.blockRuleDao().getAllRules().map { it.ruleId })
        }

    @Test
    @Suppress("LongMethod")
    fun `bulk delete on 200 mixed SMS MMS and tombstone messages uses at most 6 chunked lookup queries`() =
        runTest {
            val countingVaultDao = CountingVaultTrashDao(database.vaultTrashDao())
            val gateway = FakeProviderGateway()
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = gateway,
                    attachmentCrypto = mockk<TinkStreamingAttachmentCrypto>(relaxed = true),
                    passbookCleanupHook =
                        PassbookCleanupHook { ids ->
                            database.passbookDao().deleteMessagesAndDerivedByIds(ids)
                        },
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = database.blockRuleDao(),
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    vaultTrashDao = countingVaultDao,
                    vaultTrashStateMachine = stateMachine,
                    database = database,
                )

            val smsIdsToDelete = mutableListOf<String>()

            // 1..100: Direct SMS TRASH_OWNED rows (no provider I/O needed for MOVE_TO_RECYCLE_BIN)
            for (i in 1..100) {
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "+1555100$i",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 1_000L + i,
                        isRead = true,
                        displayTitle = "SMS $i",
                        previewSummary = "Body $i",
                        createdAtMillis = 1_000L,
                        updatedAtMillis = 1_000L,
                    ),
                )
                smsIdsToDelete += "sms:$i"
            }

            // 101..150: Direct MMS TRASH_OWNED rows
            for (i in 101..150) {
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "+1555100$i",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = 1_000L + i,
                        isRead = true,
                        displayTitle = "MMS $i",
                        previewSummary = "Photo $i",
                        createdAtMillis = 1_000L,
                        updatedAtMillis = 1_000L,
                    ),
                )
                smsIdsToDelete += "mms:$i"
            }

            // 151..190: Tombstone-only SMS & MMS rows (providerMessageId = null on message_meta)
            for (i in 151..190) {
                val protocol = if (i <= 170) MessageProtocol.SMS else MessageProtocol.MMS
                val metaId =
                    database.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = i.toLong(),
                            address = "+1555100$i",
                            protocol = protocol,
                            providerMessageId = null,
                            storageState = MessageStorageState.TRASH_OWNED,
                            timestampMillis = 1_000L + i,
                            isRead = true,
                            displayTitle = "Tombstone $i",
                            previewSummary = "Hidden $i",
                            createdAtMillis = 1_000L,
                            updatedAtMillis = 1_000L,
                        ),
                    )
                database.vaultTrashDao().upsertSuppressionTombstone(
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = protocol,
                        suppressedProviderId = i.toLong(),
                        suppressedProviderUri =
                            if (protocol == MessageProtocol.SMS) "content://sms/$i" else "content://mms/$i",
                        ownershipState = MessageStorageState.TRASH_OWNED,
                        envelopeFingerprint = "fp-$i",
                        createdAtMillis = 1_000L,
                    ),
                )
                smsIdsToDelete += if (protocol == MessageProtocol.SMS) "sms:$i" else "mms:$i"
            }

            // 191..200: Unparseable / missing IDs -> counted as orphaned
            for (i in 191..195) {
                smsIdsToDelete += "sms:$i"
            }
            for (i in 196..200) {
                smsIdsToDelete += "invalid-id-$i"
            }

            val result =
                repository.deleteQuarantinedMessages(
                    smsIds = smsIdsToDelete,
                    mode = QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN,
                )

            assertEquals(200, result.affectedCount)
            assertEquals(190, result.movedToRecycleBinCount)
            assertEquals(0, result.permanentlyDeletedCount)
            assertEquals(10, result.orphanedCount)

            // Guard against reintroducing per-message resolveVaultTrashMeta loops.
            assertEquals(0, countingVaultDao.singleFindByProviderMessageCalls)
            assertEquals(0, countingVaultDao.singleFindTombstoneByProviderIdCalls)
            assertEquals(0, countingVaultDao.singleGetMessageMetaByIdCalls)
            val totalBatchLookups =
                countingVaultDao.batchFindByProviderMessagesChunkCalls +
                    countingVaultDao.batchFindTombstonesByProviderIdsChunkCalls +
                    countingVaultDao.batchGetMessageMetasByIdsChunkCalls
            assertTrue(
                "Expected at most 6 chunked lookup queries for 200 mixed messages, got $totalBatchLookups",
                totalBatchLookups <= 6,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `bulk block and rollback of 50 numeric senders use chunked DAO queries without per-ID loops`() =
        runTest {
            val countingBlockRuleDao = CountingBlockRuleDao(database.blockRuleDao())
            val repository =
                BlockingRepository(
                    blockRuleDao = countingBlockRuleDao,
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(countingBlockRuleDao),
                    database = database,
                )

            // Seed 20 paused sender rules so bulk block exercises both re-enable and creation paths.
            val pausedRules =
                (1..20).map { i ->
                    val pattern = "+1555600${i.toString().padStart(4, '0')}"
                    BlockRuleEntity(
                        ruleId = "paused-rule-$i",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = pattern,
                        normalizedPattern = pattern,
                        createdAtEpochMillis = 1_000L + i,
                        updatedAtEpochMillis = 1_000L + i,
                        isEnabled = false,
                    )
                }
            database.blockRuleDao().upsertRules(pausedRules)

            val fiftySenders = (1..50).map { i -> "+1555600${i.toString().padStart(4, '0')}" }
            val blockResult = repository.blockQuarantinedSenders(fiftySenders, nowEpochMillis = 5_000L)

            assertEquals(30, blockResult.blockedCount)
            assertEquals(20, blockResult.reEnabledCount)
            assertEquals(0, countingBlockRuleDao.singleGetRuleByIdCalls)
            assertEquals(0, countingBlockRuleDao.singleUpsertRuleCalls)
            assertEquals(1, countingBlockRuleDao.batchUpsertRulesCalls)

            val rollbackResult =
                repository.rollbackBlockedSenders(
                    createdRuleIds = blockResult.createdRuleIds,
                    reEnabledRuleIds = blockResult.reEnabledRuleIds,
                    nowEpochMillis = 6_000L,
                )

            assertEquals(30, rollbackResult.deletedRuleCount)
            assertEquals(20, rollbackResult.disabledRuleCount)
            assertEquals(0, countingBlockRuleDao.singleGetRuleByIdCalls)
            assertEquals(0, countingBlockRuleDao.singleUpdateRuleEnabledCalls)
            assertEquals(0, countingBlockRuleDao.singleDeleteRuleByIdCalls)
            assertEquals(1, countingBlockRuleDao.batchGetRulesByIdsChunkCalls)
            assertEquals(1, countingBlockRuleDao.batchDeleteRulesByIdsChunkCalls)
            assertEquals(1, countingBlockRuleDao.batchUpdateRulesEnabledChunkCalls)

            val remainingRules = database.blockRuleDao().getAllRules()
            assertEquals(20, remainingRules.size)
            assertTrue(remainingRules.all { !it.isEnabled && it.updatedAtEpochMillis == 6_000L })
        }
}
