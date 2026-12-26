package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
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
class WaveN718OfferRestoreIndexedQueriesTest {
    private lateinit var db: PrivateSmsDatabase
    private val nowMillis = 1_765_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `chunk-scoped suppression query uses covering indexes with no SCAN and no TEMP B-TREE`() {
        val sqliteDb = db.openHelper.writableDatabase
        val plan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT suppressed_provider_id
                FROM suppression_tombstone
                WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                  AND protocol = 'SMS'
                  AND suppressed_provider_id IN (101, 102, 103)
                UNION ALL
                SELECT provider_message_id
                FROM message_meta
                WHERE protocol = 'SMS'
                  AND provider_message_id IN (101, 102, 103)
                  AND storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                """.trimIndent(),
            )

        assertTrue(
            "Expected covering-index SEARCH on suppression_tombstone, got:\n$plan",
            plan.contains("USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id"),
        )
        assertTrue(
            "Expected covering-index SEARCH on message_meta, got:\n$plan",
            plan.contains("USING COVERING INDEX index_message_meta_protocol_provider_message_id_storage_state"),
        )
        assertFalse("Unexpected SCAN in chunk-scoped suppression plan:\n$plan", plan.contains("SCAN "))
        assertFalse("Unexpected TEMP B-TREE in chunk-scoped suppression plan:\n$plan", plan.contains("TEMP B-TREE"))
    }

    @Test
    fun `chunk-scoped offer timestamp lookup uses primary key index with no SCAN and no TEMP B-TREE`() {
        val sqliteDb = db.openHelper.writableDatabase
        val plan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT offer_id, updated_at_epoch_millis
                FROM extracted_offers
                WHERE offer_id IN ('off-1', 'off-2', 'off-3')
                """.trimIndent(),
            )

        assertTrue(
            "Expected primary-key SEARCH on extracted_offers, got:\n$plan",
            plan.contains("sqlite_autoindex_extracted_offers_1"),
        )
        assertFalse("Unexpected SCAN in offer timestamp plan:\n$plan", plan.contains("SCAN "))
        assertFalse("Unexpected TEMP B-TREE in offer timestamp plan:\n$plan", plan.contains("TEMP B-TREE"))
    }

    @Test
    fun `rewritten getSuppressedSourceSmsIds avoids SCAN message_meta`() {
        val sqliteDb = db.openHelper.writableDatabase
        val plan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT CASE protocol
                    WHEN 'SMS' THEN 'sms:' || suppressed_provider_id
                    WHEN 'MMS' THEN 'mms:' || suppressed_provider_id
                END
                FROM suppression_tombstone
                WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                UNION
                SELECT CASE protocol
                    WHEN 'SMS' THEN 'sms:' || provider_message_id
                    WHEN 'MMS' THEN 'mms:' || provider_message_id
                END
                FROM message_meta
                WHERE storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                  AND provider_message_id IS NOT NULL
                """.trimIndent(),
            )

        assertFalse(
            "getSuppressedSourceSmsIds must not SCAN message_meta, got:\n$plan",
            plan.contains("SCAN message_meta") || plan.contains("SCAN TABLE message_meta"),
        )
        assertFalse(
            "getSuppressedSourceSmsIds must not SCAN suppression_tombstone, got:\n$plan",
            plan.contains("SCAN suppression_tombstone") || plan.contains("SCAN TABLE suppression_tombstone"),
        )
    }

    @Test
    fun `getSuppressedProviderIdsForProtocol scopes by protocol and chunks past 200 ids`() =
        runTest {
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(protocol = MessageProtocol.SMS, providerId = 1L, state = MessageStorageState.PROVIDER_BACKED),
            )
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(protocol = MessageProtocol.SMS, providerId = 250L, state = MessageStorageState.VAULT_OWNED),
            )
            val trashMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(protocol = MessageProtocol.MMS, providerId = null, state = MessageStorageState.TRASH_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashMetaId,
                    protocol = MessageProtocol.MMS,
                    suppressedProviderId = 250L,
                    suppressedProviderUri = "content://mms/250",
                    envelopeFingerprint = "fp-mms-250",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(protocol = MessageProtocol.MMS, providerId = 310L, state = MessageStorageState.TRASH_OWNED),
            )

            val candidateIds = (1L..320L).toList()
            val dao = db.extractedOfferDao()
            val suppressedSms = dao.getSuppressedProviderIdsForProtocol("SMS", candidateIds).toSet()
            val suppressedMms = dao.getSuppressedProviderIdsForProtocol("MMS", candidateIds).toSet()

            assertEquals(setOf(250L), suppressedSms)
            assertEquals(setOf(250L, 310L), suppressedMms)
            assertTrue(dao.getSuppressedProviderIdsForProtocol("SMS", emptyList()).isEmpty())
        }

    @Test
    fun `getOfferUpdatedAtByIds finds offers beyond 500 row snapshot cap`() =
        runTest {
            val totalOffers = 560
            val smsIds = (1..totalOffers).map { "sms:$it" }
            seedPromoSmsRows(smsIds)
            db.extractedOfferDao().upsertAll(
                (1..totalOffers).map { idx ->
                    sampleOffer(
                        offerId = "off-$idx",
                        sourceSmsId = "sms:$idx",
                        updatedAt = nowMillis + idx * 1_000L,
                    )
                },
            )

            val requestedIds = listOf("off-1", "off-501", "off-560", "off-missing")
            val results = db.extractedOfferDao().getOfferUpdatedAtByIds(requestedIds).associate { it.offerId to it.updatedAtEpochMillis }

            assertEquals(3, results.size)
            assertEquals(nowMillis + 1_000L, results["off-1"])
            assertEquals(nowMillis + 501_000L, results["off-501"])
            assertEquals(nowMillis + 560_000L, results["off-560"])
        }

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            while (cursor.moveToNext()) {
                val detailIdx = cursor.getColumnIndex("detail")
                lines += if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1)
            }
        }
        return lines.joinToString("\n")
    }

    private suspend fun seedPromoSmsRows(smsIds: List<String>) {
        db.passbookDao().upsertSmsMessages(
            smsIds.mapIndexed { idx, id ->
                SmsMessageMetaEntity(
                    smsId = id,
                    senderAddress = "VM-SWIGGY-P",
                    previewBody = "Promo SMS #$idx",
                    timestampEpochMillis = nowMillis + idx,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                )
            },
        )
    }

    private fun sampleMeta(
        protocol: MessageProtocol,
        providerId: Long?,
        state: MessageStorageState,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 10L,
            address = "VM-SWIGGY-P",
            protocol = protocol,
            providerMessageId = providerId,
            storageState = state,
            timestampMillis = nowMillis,
            isRead = true,
            displayTitle = "Swiggy",
            previewSummary = "Promo body",
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )

    private fun sampleOffer(
        offerId: String,
        sourceSmsId: String,
        updatedAt: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            couponCode = "SAVE50",
            discountSummary = "Flat Rs.50 off",
            expiryEpochMillis = nowMillis + 100_000L,
            confidence = 0.95f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "Promo body $offerId",
            receivedAtEpochMillis = nowMillis,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = updatedAt,
            category = ExtractedOfferCategory.FOOD,
            isSaved = true,
            savedAtEpochMillis = updatedAt,
        )
}
