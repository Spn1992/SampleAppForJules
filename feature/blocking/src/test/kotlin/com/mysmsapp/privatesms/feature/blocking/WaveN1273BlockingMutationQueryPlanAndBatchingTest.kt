package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1273BlockingMutationQueryPlanAndBatchingTest {
    private lateinit var database: PrivateSmsDatabase
    private val now = 1_765_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun removeTrustedSendersMatchingKeys_performsSingleReadAndChunkedBatchDeleteForDaoAndLegacy() =
        runBlocking {
            val initial = (1..620).map { index -> trustedEntity("t-$index", "SENDER$index") }
            val dao = CountingTrustedSenderDao(initial)
            val store = TrustedSenderAllowlistStore(InMemoryAppMetadataDao(), dao)
            val keysToRemove = (1..550).map { index -> "SENDER$index" }.toSet()

            val removed = store.removeTrustedSendersMatchingKeys(keysToRemove, nowEpochMillis = now)

            assertEquals(550, removed.size)
            assertEquals(1, dao.getAllCalls)
            assertEquals(2, dao.deleteByIdsChunkCalls)
            assertEquals(listOf(500, 50), dao.deleteChunkSizes)
            assertEquals(70, dao.currentRows().size)

            // Legacy metadata fallback (trustedSenderDao == null) must read once and write once.
            val metadataDao = InMemoryAppMetadataDao()
            val legacyStore = TrustedSenderAllowlistStore(metadataDao)
            legacyStore.addTrustedSender("ALPHA", nowEpochMillis = now)
            legacyStore.addTrustedSender("BETA", nowEpochMillis = now + 1L)
            legacyStore.addTrustedSender("GAMMA", nowEpochMillis = now + 2L)
            val writesBefore = metadataDao.upsertCalls

            val legacyRemoved =
                legacyStore.removeTrustedSendersMatchingKeys(
                    candidateKeys = setOf("ALPHA", "GAMMA"),
                    nowEpochMillis = now + 10L,
                )

            assertEquals(listOf("ALPHA", "GAMMA"), legacyRemoved)
            assertEquals(writesBefore + 1, metadataDao.upsertCalls)
            assertEquals(listOf("BETA"), legacyStore.getTrustedSenders())
        }

    @Test
    fun blockQuarantinedSenders_reconcilesOverlappingTrustedSendersWithSingleDaoRead() =
        runBlocking {
            val countingTrustedDao =
                CountingTrustedSenderDao(
                    initial = (1..20).map { index -> trustedEntity("t-$index", "AD-SPAM$index-P") },
                )
            val repository =
                BlockingRepository(
                    blockRuleDao = database.blockRuleDao(),
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    appMetadataDao = database.appMetadataDao(),
                    trustedSenderDao = countingTrustedDao,
                    database = database,
                    extractedOfferDao = database.extractedOfferDao(),
                )
            // Prime one-time legacy migration flag before measuring mutation query counts.
            repository.getTrustedSenders()
            val readsBefore = countingTrustedDao.getAllCalls
            val chunksBefore = countingTrustedDao.deleteByIdsChunkCalls

            val sendersToBlock = (1..15).map { index -> "AD-SPAM$index-P" }
            val result = repository.blockQuarantinedSenders(sendersToBlock, nowEpochMillis = now)

            assertEquals(15, result.blockedCount)
            assertEquals(15, result.removedTrustedSenders.size)
            assertEquals(readsBefore + 1, countingTrustedDao.getAllCalls)
            assertEquals(chunksBefore + 1, countingTrustedDao.deleteByIdsChunkCalls)
            assertEquals(5, countingTrustedDao.currentRows().size)
        }

    @Test
    fun getOfferMatchCandidates_filtersActiveNonExpiredOffersAndUsesCompositeIndex() =
        runBlocking {
            seedOffer("sms:1", "AD-PROMO-P", ExtractedOfferStatus.ACTIVE, expiryEpochMillis = now + 60_000L)
            seedOffer("sms:2", "AD-PROMO-P", ExtractedOfferStatus.ACTIVE, expiryEpochMillis = null)
            seedOffer("sms:3", "AD-PROMO-P", ExtractedOfferStatus.ACTIVE, expiryEpochMillis = now - 1_000L)
            seedOffer("sms:4", "AD-PROMO-P", ExtractedOfferStatus.DISMISSED, expiryEpochMillis = now + 60_000L)
            seedOffer("sms:5", "AD-PROMO-P", ExtractedOfferStatus.USED, expiryEpochMillis = now + 60_000L)
            seedOffer("sms:6", "AD-OTHER-P", ExtractedOfferStatus.ACTIVE, expiryEpochMillis = now + 60_000L)

            // Wave N1319 returns all statuses (ACTIVE, expired, DISMISSED, USED) for redemption reconciliation and full purging.
            val candidates = database.extractedOfferDao().getOfferMatchCandidates(now)
            assertEquals(setOf("sms:1", "sms:2", "sms:3", "sms:4", "sms:5", "sms:6"), candidates.map { it.sourceSmsId }.toSet())

            val plan =
                explainQueryPlan(
                    """
                    SELECT source_sms_id, sender_address, source_body_preview
                    FROM extracted_offers
                    WHERE status = 'ACTIVE' AND expiry_epoch_millis IS NULL
                    UNION ALL
                    SELECT source_sms_id, sender_address, source_body_preview
                    FROM extracted_offers
                    WHERE status = 'ACTIVE' AND expiry_epoch_millis > $now
                    """.trimIndent(),
                )
            assertTrue(
                "Expected index_extracted_offers_status_expiry_epoch_millis in plan: $plan",
                plan.any { it.contains("index_extracted_offers_status_expiry_epoch_millis") },
            )
            assertFalse("Expected no full table scan in plan: $plan", plan.any { it.contains("SCAN extracted_offers") })

            // Blocking the sender should prune all matching offers for that sender across statuses while leaving other senders untouched.
            val repository =
                BlockingRepository(
                    blockRuleDao = database.blockRuleDao(),
                    passbookDao = database.passbookDao(),
                    singleMessageOverrideDao = database.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                    appMetadataDao = database.appMetadataDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    database = database,
                    extractedOfferDao = database.extractedOfferDao(),
                )
            repository.addRule(BlockingRuleKind.SENDER, "AD-PROMO-P", nowEpochMillis = now)
            val remainingIds =
                database
                    .extractedOfferDao()
                    .getAllOffersSnapshot()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(setOf("sms:6"), remainingIds)
            val remainingCandidateIds =
                database
                    .extractedOfferDao()
                    .getOfferMatchCandidates(now)
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(setOf("sms:6"), remainingCandidateIds)
        }

    @Test
    fun getRulesByTypeUnordered_avoidsTempBTreeOrderByInExplainQueryPlan() =
        runBlocking {
            database.blockRuleDao().upsertRules(
                listOf(
                    BlockRuleEntity(
                        ruleId = "r1",
                        ruleType = BlockingRuleKind.SENDER.storageType,
                        pattern = "AD-ONE-P",
                        normalizedPattern = "ad-one-p",
                        createdAtEpochMillis = 100L,
                        updatedAtEpochMillis = 100L,
                    ),
                    BlockRuleEntity(
                        ruleId = "r2",
                        ruleType = BlockingRuleKind.KEYWORD.storageType,
                        pattern = "loan",
                        normalizedPattern = "loan",
                        createdAtEpochMillis = 200L,
                        updatedAtEpochMillis = 200L,
                    ),
                ),
            )

            val senderRules = database.blockRuleDao().getRulesByTypeUnordered(BlockingRuleKind.SENDER.storageType)
            assertEquals(listOf("r1"), senderRules.map { it.ruleId })

            val plan = explainQueryPlan("SELECT * FROM block_rules WHERE rule_type = 'SENDER'")
            assertTrue(
                "Expected index_block_rules_rule_type_normalized_pattern in plan: $plan",
                plan.any { it.contains("index_block_rules_rule_type_normalized_pattern") },
            )
            assertFalse(
                "Expected no USE TEMP B-TREE FOR ORDER BY in plan: $plan",
                plan.any { it.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true) },
            )
        }

    private fun explainQueryPlan(sql: String): List<String> {
        val db = database.openHelper.readableDatabase
        val rows = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(cursor.getString(cursor.columnCount - 1))
            }
        }
        return rows
    }

    private suspend fun seedOffer(
        smsId: String,
        sender: String,
        status: String,
        expiryEpochMillis: Long?,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = "Promo code SAVE50",
                    timestampEpochMillis = now,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
        database.extractedOfferDao().upsertAll(
            listOf(
                ExtractedOfferEntity(
                    offerId = "offer-$smsId",
                    sourceSmsId = smsId,
                    senderAddress = sender,
                    merchantNormalized = sender.lowercase(),
                    merchantDisplayName = sender,
                    couponCode = "SAVE50",
                    discountSummary = "50% off",
                    expiryEpochMillis = expiryEpochMillis,
                    confidence = 0.9f,
                    status = status,
                    sourceBodyPreview = "Promo code SAVE50",
                    receivedAtEpochMillis = now,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
    }

    private fun trustedEntity(
        id: String,
        display: String,
    ): TrustedSenderEntity =
        TrustedSenderEntity(
            trustedId = id,
            displayAddress = display,
            normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(display),
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())
        var upsertCalls = 0

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            upsertCalls++
            state.value = state.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }

    private class CountingTrustedSenderDao(
        initial: List<TrustedSenderEntity>,
    ) : TrustedSenderDao {
        private val state = MutableStateFlow(initial)
        var getAllCalls = 0
        var deleteByIdsChunkCalls = 0
        val deleteChunkSizes = mutableListOf<Int>()

        fun currentRows(): List<TrustedSenderEntity> = state.value

        override fun observeAll(): Flow<List<TrustedSenderEntity>> = state

        override suspend fun getAll(): List<TrustedSenderEntity> {
            getAllCalls++
            return state.value
        }

        override suspend fun upsert(entity: TrustedSenderEntity) {
            state.value = state.value.filterNot { it.trustedId == entity.trustedId } + entity
        }

        override suspend fun upsertAll(entities: List<TrustedSenderEntity>) {
            val ids = entities.mapTo(HashSet()) { it.trustedId }
            state.value = state.value.filterNot { it.trustedId in ids } + entities
        }

        override suspend fun deleteById(trustedId: String): Int {
            val before = state.value.size
            state.value = state.value.filterNot { it.trustedId == trustedId }
            return before - state.value.size
        }

        override suspend fun deleteByIdsChunk(trustedIds: List<String>): Int {
            deleteByIdsChunkCalls++
            deleteChunkSizes.add(trustedIds.size)
            val ids = trustedIds.toSet()
            val before = state.value.size
            state.value = state.value.filterNot { it.trustedId in ids }
            return before - state.value.size
        }

        override suspend fun deleteAll(): Int {
            val before = state.value.size
            state.value = emptyList()
            return before
        }

        override suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean =
            state.value.any { it.normalizedAddress == normalizedAddress }
    }
}
