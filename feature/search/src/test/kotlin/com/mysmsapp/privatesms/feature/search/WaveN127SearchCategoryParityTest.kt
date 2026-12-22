package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN127SearchCategoryParityTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var boundedRepo: MessageSearchRepository
    private lateinit var unboundedRepo: MessageSearchRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        boundedRepo =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                boundedQueryDao = db.boundedMessageQueryDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
                starredMessageDao = db.starredMessageDao(),
                contactsResolver = EmptyContactsResolver,
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
            )
        unboundedRepo =
            MessageSearchRepository(
                dao = db.vaultTrashDao(),
                recentSearchQueryDao = db.recentSearchQueryDao(),
                classificationAuditDao = db.classificationAuditDao(),
                activeSimProvider = EmptyActiveSimProvider,
                starredMessageDao = db.starredMessageDao(),
                contactsResolver = EmptyContactsResolver,
                singleMessageOverrideDao = db.singleMessageOverrideDao(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedProviderBackedSms(
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long,
        initialAuditCategory: SmsCategory? = null,
    ): Long {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = sender,
                    previewSummary = body,
                    createdAtMillis = timestampMillis,
                    updatedAtMillis = timestampMillis,
                ),
            )
        db.vaultTrashDao().upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = sender,
                displayTitle = sender,
                searchableBody = body,
            ),
        )
        if (initialAuditCategory != null) {
            db.classificationAuditDao().upsertAll(listOf(auditEntity(providerId, initialAuditCategory, timestampMillis)))
        }
        return metaId
    }

    private fun auditEntity(
        providerId: Long,
        category: SmsCategory,
        timestampMillis: Long,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = "sms:$providerId",
            category = category.name,
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.1,
            promotionScore = 0.8,
            confidence = 0.9,
            traiSuffix = "S",
            traiPriorWeight = 0.2,
            winningRuleId = "seed",
            rulePackVersion = "v1",
            normalizedTemplateHash = "hash-$providerId",
            phishingFlagged = false,
            passbookEligible = false,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = timestampMillis,
        )

    @Test
    @Suppress("LongMethod")
    fun `bounded and unbounded search return identical categories and badges for single-message override zero-lag guard`() =
        runTest {
            val now = 1_767_000_000_000L
            val metaId =
                seedProviderBackedSms(
                    providerId = 1001L,
                    sender = "AX-SHOP-S",
                    body = "Receipt Rs. 450 available at https://shop.example.com",
                    timestampMillis = now,
                    initialAuditCategory = SmsCategory.PROMOTIONS,
                )
            db.starredMessageDao().star(StarredMessageEntity(messageId = "sms:1001", starredAtEpochMillis = now))

            // Write override only (leaving audit stale as PROMOTIONS) to verify COALESCE + loadCategoriesByMetaId guard
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:1001",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = now + 1_000L,
                ),
            )

            val queries =
                listOf(
                    "" to SearchFilterCriteria(category = SmsCategory.PERSONAL),
                    "Receipt" to SearchFilterCriteria(category = SmsCategory.PERSONAL),
                    "Receipt" to SearchFilterCriteria(category = SmsCategory.PERSONAL, amountOnly = true),
                    "" to SearchFilterCriteria(category = SmsCategory.PERSONAL, linksOnly = true),
                    "" to SearchFilterCriteria(category = SmsCategory.PERSONAL, starredOnly = true),
                )
            for ((query, criteria) in queries) {
                val bounded = boundedRepo.searchFilteredInboxMessagesWithMetadata(query, criteria, nowMillis = now)
                val unbounded = unboundedRepo.searchFilteredInboxMessagesWithMetadata(query, criteria, nowMillis = now)
                assertEquals(listOf(metaId), bounded.records.map { it.messageMetaId })
                assertEquals(listOf(metaId), unbounded.records.map { it.messageMetaId })
                assertEquals(SmsCategory.PERSONAL, bounded.categoriesByMetaId[metaId])
                assertEquals(SmsCategory.PERSONAL, unbounded.categoriesByMetaId[metaId])
            }

            // Must be excluded from old category PROMOTIONS in both bounded and unbounded paths
            val oldBounded =
                boundedRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Receipt",
                    filters = SearchFilterCriteria(category = SmsCategory.PROMOTIONS),
                    nowMillis = now,
                )
            val oldUnbounded =
                unboundedRepo.searchFilteredInboxMessagesWithMetadata(
                    rawQuery = "Receipt",
                    filters = SearchFilterCriteria(category = SmsCategory.PROMOTIONS),
                    nowMillis = now,
                )
            assertTrue(oldBounded.records.isEmpty())
            assertTrue(oldUnbounded.records.isEmpty())
        }

    @Test
    fun `override without audit row and materialized audit transition stay consistent across bounded and unbounded search`() =
        runTest {
            val now = 1_767_100_000_000L
            val metaId =
                seedProviderBackedSms(
                    providerId = 2001L,
                    sender = "AX-CLUB-S",
                    body = "Your membership card dispatch update is ready.",
                    timestampMillis = now - 2_000L,
                    initialAuditCategory = null,
                )

            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:2001",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = now,
                ),
            )

            assertBoundedAndUnboundedMatch("membership", SmsCategory.PERSONAL, metaId, now)

            db.singleMessageOverrideDao().deleteByMessageId("sms:2001")
            db.classificationAuditDao().upsertAll(listOf(auditEntity(2001L, SmsCategory.TRANSACTIONS, now + 1_000L)))

            assertBoundedAndUnboundedMatch("membership", SmsCategory.TRANSACTIONS, metaId, now + 1_000L)
        }

    private suspend fun assertBoundedAndUnboundedMatch(
        query: String,
        expectedCategory: SmsCategory,
        expectedMetaId: Long,
        nowMillis: Long,
    ) {
        val criteria = SearchFilterCriteria(category = expectedCategory)
        val bounded = boundedRepo.searchFilteredInboxMessagesWithMetadata(query, criteria, nowMillis = nowMillis)
        val unbounded = unboundedRepo.searchFilteredInboxMessagesWithMetadata(query, criteria, nowMillis = nowMillis)
        assertEquals(listOf(expectedMetaId), bounded.records.map { it.messageMetaId })
        assertEquals(listOf(expectedMetaId), unbounded.records.map { it.messageMetaId })
        assertEquals(expectedCategory, bounded.categoriesByMetaId[expectedMetaId])
        assertEquals(expectedCategory, unbounded.categoriesByMetaId[expectedMetaId])
    }
}
