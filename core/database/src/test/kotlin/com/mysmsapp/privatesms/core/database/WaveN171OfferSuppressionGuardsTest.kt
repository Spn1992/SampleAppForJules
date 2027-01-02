package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN171OfferSuppressionGuardsTest {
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
    @Suppress("LongMethod")
    fun `all ExtractedOfferDao read queries exclude vaulted, trashed, and non-PROVIDER_BACKED source SMS`() =
        runTest {
            val smsIds = listOf("sms:101", "sms:102", "sms:103", "sms:104", "105", "sms:v-non-numeric")
            seedPromoSmsRows(smsIds)

            val offers =
                listOf(
                    sampleOffer("off-active", "sms:101", expiry = nowMillis + 50_000L, isSaved = true),
                    sampleOffer("off-vault-tombstone", "sms:102", expiry = nowMillis + 60_000L, isSaved = true),
                    sampleOffer("off-trash-tombstone", "sms:103", expiry = null, isSaved = true),
                    sampleOffer("off-meta-hidden", "sms:104", expiry = nowMillis + 70_000L, isSaved = true),
                    sampleOffer("off-bare-numeric-suppressed", "105", expiry = nowMillis + 80_000L, isSaved = true),
                    sampleOffer("off-non-numeric", "sms:v-non-numeric", expiry = null, isSaved = true),
                )
            db.extractedOfferDao().upsertAll(offers)

            // Active PROVIDER_BACKED row for sms:101
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    providerId = 101L,
                    state = MessageStorageState.PROVIDER_BACKED,
                ),
            )

            // VAULT_OWNED tombstone for sms:102
            val vaultMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.VAULT_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 102L,
                    suppressedProviderUri = "content://sms/102",
                    envelopeFingerprint = "fp-102",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            // TRASH_OWNED tombstone for sms:103
            val trashMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.TRASH_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 103L,
                    suppressedProviderUri = "content://sms/103",
                    envelopeFingerprint = "fp-103",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            // Non-PROVIDER_BACKED message_meta without tombstone for sms:104
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(providerId = 104L, state = MessageStorageState.VAULT_OWNED),
            )

            // VAULT_OWNED tombstone for bare numeric "105"
            val bareMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.VAULT_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = bareMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 105L,
                    suppressedProviderUri = "content://sms/105",
                    envelopeFingerprint = "fp-105",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            // Also seed a tombstone with providerId = 0 to ensure CAST('v-non-numeric' AS INTEGER) = 0 does NOT falsely suppress it
            val zeroMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.VAULT_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = zeroMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 0L,
                    suppressedProviderUri = "content://sms/0",
                    envelopeFingerprint = "fp-0",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            val expectedVisibleIds = listOf("off-active", "off-non-numeric")
            val dao = db.extractedOfferDao()

            assertEquals(expectedVisibleIds, dao.observeVisibleOffers(nowMillis = nowMillis, limit = 50).first().map { it.offerId })
            assertEquals(expectedVisibleIds, dao.observeOffers(limit = 50).first().map { it.offerId })
            assertEquals(expectedVisibleIds, dao.getAllOffersSnapshot().map { it.offerId })
            assertEquals(expectedVisibleIds, dao.getSavedOffersSnapshot().map { it.offerId })

            assertNotNull(dao.getById("off-active"))
            assertNotNull(dao.getById("off-non-numeric"))
            assertNull(dao.getById("off-vault-tombstone"))
            assertNull(dao.getById("off-trash-tombstone"))
            assertNull(dao.getById("off-meta-hidden"))
            assertNull(dao.getById("off-bare-numeric-suppressed"))

            val suppressedIds = dao.getSuppressedSourceSmsIds().toSet()
            assertTrue("sms:102" in suppressedIds)
            assertTrue("sms:103" in suppressedIds)
            assertTrue("sms:104" in suppressedIds)
            assertTrue("sms:105" in suppressedIds)
            assertFalse("sms:101" in suppressedIds)
        }

    @Test
    fun `concurrent ingestion race hides offer immediately once suppression tombstone is committed`() =
        runTest {
            seedPromoSmsRows(listOf("sms:701"))
            val dao = db.extractedOfferDao()
            val offer = sampleOffer("off-race-701", "sms:701", expiry = nowMillis + 10_000L, isSaved = true)

            // Simulate ingestion persisting the offer right as a hide transition commits the tombstone
            dao.upsertAll(listOf(offer))
            assertEquals(listOf("off-race-701"), dao.observeVisibleOffers(nowMillis = nowMillis, limit = 20).first().map { it.offerId })

            val metaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = null, state = MessageStorageState.VAULT_OWNED),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 701L,
                    suppressedProviderUri = "content://sms/701",
                    envelopeFingerprint = "fp-701",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = nowMillis,
                ),
            )

            // Even before OfferCleanupHook deletes the row, all read paths exclude it
            assertEquals(1, dao.countAll())
            assertTrue(dao.observeVisibleOffers(nowMillis = nowMillis, limit = 20).first().isEmpty())
            assertTrue(dao.observeOffers(limit = 20).first().isEmpty())
            assertTrue(dao.getAllOffersSnapshot().isEmpty())
            assertTrue(dao.getSavedOffersSnapshot().isEmpty())
            assertNull(dao.getById("off-race-701"))
        }

    @Test
    fun `deleteBySourceSmsIdsChunked deletes more than 300 offer rows cleanly across chunks`() =
        runTest {
            val total = 320
            val smsIds = (1..total).map { "sms:$it" }
            seedPromoSmsRows(smsIds)
            db.extractedOfferDao().upsertAll(
                smsIds.mapIndexed { idx, smsId ->
                    sampleOffer("off-chunk-$idx", smsId, expiry = nowMillis + 10_000L + idx)
                },
            )
            assertEquals(total, db.extractedOfferDao().countAll())

            val deleted = db.extractedOfferDao().deleteBySourceSmsIdsChunked(smsIds + smsIds.take(10))
            assertEquals(total, deleted)
            assertEquals(0, db.extractedOfferDao().countAll())
        }

    @Test
    @Suppress("LongMethod")
    fun `ExtractedOfferDao read queries use covering suppression indexes without full table scans`() {
        val sqliteDb = db.openHelper.writableDatabase
        val suppressionPredicateSql =
            """
            NOT EXISTS (
                SELECT 1 FROM suppression_tombstone st
                WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                  AND st.protocol = CASE
                      WHEN eo.source_sms_id LIKE 'mms:%' THEN 'MMS'
                      ELSE 'SMS'
                  END
                  AND st.suppressed_provider_id = CASE
                      WHEN eo.source_sms_id LIKE 'sms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                      WHEN eo.source_sms_id LIKE 'mms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                      ELSE CAST(eo.source_sms_id AS INTEGER)
                  END
                  AND (
                      (st.protocol = 'SMS' AND (eo.source_sms_id = 'sms:' || st.suppressed_provider_id OR eo.source_sms_id = CAST(st.suppressed_provider_id AS TEXT)))
                      OR (st.protocol = 'MMS' AND eo.source_sms_id = 'mms:' || st.suppressed_provider_id)
                  )
            )
            AND NOT EXISTS (
                SELECT 1 FROM message_meta mm
                WHERE mm.protocol = CASE
                      WHEN eo.source_sms_id LIKE 'mms:%' THEN 'MMS'
                      ELSE 'SMS'
                  END
                  AND mm.provider_message_id = CASE
                      WHEN eo.source_sms_id LIKE 'sms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                      WHEN eo.source_sms_id LIKE 'mms:%' THEN CAST(SUBSTR(eo.source_sms_id, 5) AS INTEGER)
                      ELSE CAST(eo.source_sms_id AS INTEGER)
                  END
                  AND mm.storage_state != 'PROVIDER_BACKED'
                  AND (
                      (mm.protocol = 'SMS' AND (eo.source_sms_id = 'sms:' || mm.provider_message_id OR eo.source_sms_id = CAST(mm.provider_message_id AS TEXT)))
                      OR (mm.protocol = 'MMS' AND eo.source_sms_id = 'mms:' || mm.provider_message_id)
                  )
            )
            """.trimIndent()

        val observeOffersPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.expiry_epoch_millis IS NOT NULL
                      AND $suppressionPredicateSql
                    ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                UNION ALL
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.expiry_epoch_millis IS NULL
                      AND $suppressionPredicateSql
                    ORDER BY eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                LIMIT 500
                """.trimIndent(),
            )
        assertSuppressionIndexesUsed("observeOffers", observeOffersPlan)
        assertTrue(
            "Expected expiry/received index on observeOffers, got: $observeOffersPlan",
            observeOffersPlan.contains("index_extracted_offers_expiry_epoch_millis_received_at_epoch_millis"),
        )
        assertFalse(
            "Unexpected temp B-tree sort in observeOffers: $observeOffersPlan",
            observeOffersPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
        )

        val offerNotSuppressedSql = SuppressionSqlPredicates.OFFER_NOT_SUPPRESSED_SQL
        val observeVisiblePlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.status = 'ACTIVE'
                      AND eo.expiry_epoch_millis IS NOT NULL
                      AND eo.expiry_epoch_millis > $nowMillis
                      AND $offerNotSuppressedSql
                    ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                UNION ALL
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.status = 'ACTIVE'
                      AND eo.expiry_epoch_millis IS NULL
                      AND $offerNotSuppressedSql
                    ORDER BY eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                UNION ALL
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.status = 'USED'
                      AND eo.expiry_epoch_millis IS NOT NULL
                      AND $offerNotSuppressedSql
                    ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                UNION ALL
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.status = 'USED'
                      AND eo.expiry_epoch_millis IS NULL
                      AND $offerNotSuppressedSql
                    ORDER BY eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                UNION ALL
                SELECT * FROM (
                    SELECT eo.* FROM extracted_offers eo
                    WHERE eo.status = 'ACTIVE'
                      AND eo.expiry_epoch_millis IS NOT NULL
                      AND eo.expiry_epoch_millis <= $nowMillis
                      AND $offerNotSuppressedSql
                    ORDER BY eo.expiry_epoch_millis ASC, eo.received_at_epoch_millis DESC
                    LIMIT 500
                )
                LIMIT 500
                """.trimIndent(),
            )
        assertSuppressionIndexesUsed("observeVisibleOffers", observeVisiblePlan)
        assertTrue(
            "Expected status/expiry/received composite index on observeVisibleOffers, got: $observeVisiblePlan",
            observeVisiblePlan.contains("index_extracted_offers_status_expiry_epoch_millis_received_at_epoch_millis"),
        )
        assertFalse(
            "Must not SCAN extracted_offers in observeVisibleOffers, got: $observeVisiblePlan",
            observeVisiblePlan.contains("SCAN eo"),
        )
        assertFalse(
            "Unexpected temp B-tree sort in observeVisibleOffers: $observeVisiblePlan",
            observeVisiblePlan.contains("USE TEMP B-TREE"),
        )
        assertVisibleOfferFingerprintQueryPlans(sqliteDb)

        val savedPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT * FROM extracted_offers
                WHERE is_saved = 1
                  AND ${suppressionPredicateSql.replace("eo.", "extracted_offers.")}
                ORDER BY
                    CASE WHEN expiry_epoch_millis IS NULL THEN 1 ELSE 0 END ASC,
                    expiry_epoch_millis ASC,
                    received_at_epoch_millis DESC
                """.trimIndent(),
            )
        assertSuppressionIndexesUsed("getSavedOffersSnapshot", savedPlan)
        assertTrue(
            "Expected is_saved index on getSavedOffersSnapshot, got: $savedPlan",
            savedPlan.contains("index_extracted_offers_is_saved_saved_at_epoch_millis"),
        )

        val getByIdPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT eo.* FROM extracted_offers eo
                WHERE eo.offer_id = 'off-1'
                  AND $suppressionPredicateSql
                LIMIT 1
                """.trimIndent(),
            )
        assertSuppressionIndexesUsed("getById", getByIdPlan)
        assertTrue(
            "Expected primary key index seek on getById, got: $getByIdPlan",
            getByIdPlan.contains("sqlite_autoindex_extracted_offers_1"),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Suppress("LongMethod")
    fun `observeVisibleOffers skips reruns on noisy writes and reloads on suppression or in-place offer updates`() =
        runTest {
            val smsIds = listOf("sms:901", "sms:902", "sms:903", "sms:904")
            seedPromoSmsRows(smsIds)
            val offer1 = sampleOffer("off-gate-1", "sms:901", expiry = nowMillis + 10_000L, isSaved = false)
            val offer2 = sampleOffer("off-gate-2", "sms:902", expiry = nowMillis + 20_000L, isSaved = false)
            val offer3 = sampleOffer("off-gate-3", "sms:903", expiry = null, isSaved = false)
            val dao = db.extractedOfferDao()
            dao.upsertAll(listOf(offer1, offer2, offer3))

            val providerMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(providerId = 901L, state = MessageStorageState.PROVIDER_BACKED),
                )

            val emissions = mutableListOf<List<ExtractedOfferEntity>>()
            val job =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    dao.observeVisibleOffers(nowMillis = nowMillis, limit = 50).collect { rows ->
                        emissions += rows
                    }
                }
            advanceUntilIdle()
            assertEquals(1, emissions.size)
            assertEquals(listOf("off-gate-1", "off-gate-2", "off-gate-3"), emissions.last().map { it.offerId })

            // 1. Noisy PROVIDER_BACKED message_meta read-state update must NOT rerun observeVisibleOffers
            db.vaultTrashDao().updateProviderBackedReadStateByProviderIds(
                protocol = MessageProtocol.SMS,
                providerMessageIds = listOf(901L),
                isRead = false,
                updatedAtMillis = nowMillis + 50L,
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(
                "PROVIDER_BACKED read-state update should not rerun observeVisibleOffers",
                1,
                emissions.size,
            )

            // 2. Noisy non-SPAM classification_audit_records insert must NOT rerun observeVisibleOffers
            db.classificationAuditDao().upsertAll(
                listOf(sampleAuditRecord(messageId = "sms:904", category = "Promotions")),
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(
                "Non-SPAM classification audit insert should not rerun observeVisibleOffers",
                1,
                emissions.size,
            )

            // 3. In-place extracted_offers status update MUST reload observeVisibleOffers
            dao.updateStatus(
                offerId = "off-gate-1",
                status = ExtractedOfferStatus.USED,
                updatedAtEpochMillis = nowMillis + 100L,
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(2, emissions.size)
            assertEquals(
                ExtractedOfferStatus.USED,
                emissions.last().first { it.offerId == "off-gate-1" }.status,
            )

            // 4. In-place extracted_offers bookmark update MUST reload observeVisibleOffers
            dao.upsertAll(
                listOf(
                    offer1.copy(
                        status = ExtractedOfferStatus.USED,
                        isSaved = true,
                        savedAtEpochMillis = nowMillis + 200L,
                        updatedAtEpochMillis = nowMillis + 200L,
                    ),
                ),
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(3, emissions.size)
            assertTrue(emissions.last().first { it.offerId == "off-gate-1" }.isSaved)

            // 5. Transitioning source SMS to VAULT_OWNED in message_meta MUST immediately hide offer1
            db.vaultTrashDao().updateMessageMeta(
                sampleMeta(providerId = 901L, state = MessageStorageState.VAULT_OWNED)
                    .copy(messageMetaId = providerMetaId),
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(4, emissions.size)
            assertEquals(listOf("off-gate-2", "off-gate-3"), emissions.last().map { it.offerId })

            // 6. Marking source SMS TRASH_OWNED in message_meta MUST immediately hide offer2
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(providerId = 902L, state = MessageStorageState.TRASH_OWNED),
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(5, emissions.size)
            assertEquals(listOf("off-gate-3"), emissions.last().map { it.offerId })

            // 7. Marking source SMS SPAM in classification_audit_records MUST immediately hide offer3
            db.classificationAuditDao().upsertAll(
                listOf(sampleAuditRecord(messageId = "sms:903", category = "SPAM")),
            )
            db.invalidationTracker.refreshVersionsSync()
            advanceUntilIdle()
            assertEquals(6, emissions.size)
            assertTrue(emissions.last().isEmpty())

            job.cancel()
        }

    private suspend fun seedPromoSmsRows(smsIds: List<String>) {
        db.passbookDao().upsertSmsMessages(
            smsIds.mapIndexed { idx, id ->
                SmsMessageMetaEntity(
                    smsId = id,
                    senderAddress = "VM-SWIGGY-P",
                    previewBody = "Promo SMS #$idx with code SAVE50",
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
        providerId: Long?,
        state: MessageStorageState,
    ): MessageMetaEntity = sampleOfferTestMeta(nowMillis = nowMillis, providerId = providerId, state = state)

    private fun sampleAuditRecord(
        messageId: String,
        category: String,
    ): ClassificationAuditEntity = sampleOfferTestAuditRecord(nowMillis = nowMillis, messageId = messageId, category = category)

    private fun sampleOffer(
        offerId: String,
        sourceSmsId: String,
        expiry: Long?,
        isSaved: Boolean = false,
    ): ExtractedOfferEntity =
        sampleOfferTestEntity(
            nowMillis = nowMillis,
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            expiry = expiry,
            isSaved = isSaved,
        )
}

private fun assertVisibleOfferFingerprintQueryPlans(sqliteDb: SupportSQLiteDatabase) {
    val messageMetaFingerprintPlan =
        explainQueryPlan(
            sqliteDb,
            """
            SELECT
                COUNT(*) AS row_count,
                COALESCE(MAX(message_meta_id), 0) AS max_id,
                COALESCE(SUM(message_meta_id), 0) AS sum_id
            FROM message_meta
            WHERE storage_state < 'PROVIDER_BACKED' OR storage_state > 'PROVIDER_BACKED'
            """.trimIndent(),
        )
    assertTrue(
        "Expected covering index on message_meta fingerprint query, got: $messageMetaFingerprintPlan",
        messageMetaFingerprintPlan.contains(
            "USING COVERING INDEX index_message_meta_storage_state_",
        ),
    )
    assertFalse(
        "Must not SCAN message_meta in fingerprint query, got: $messageMetaFingerprintPlan",
        messageMetaFingerprintPlan.contains("SCAN message_meta"),
    )
    assertFalse(
        "Unexpected temp B-tree in message_meta fingerprint query: $messageMetaFingerprintPlan",
        messageMetaFingerprintPlan.contains("USE TEMP B-TREE"),
    )

    val spamAuditFingerprintPlan =
        explainQueryPlan(
            sqliteDb,
            """
            SELECT
                COUNT(*) AS row_count,
                COALESCE(MAX(rowid), 0) AS max_id,
                COALESCE(SUM(rowid), 0) AS sum_id
            FROM classification_audit_records
            WHERE category = 'SPAM'
            """.trimIndent(),
        )
    assertTrue(
        "Expected covering index on classification_audit_records fingerprint query, got: $spamAuditFingerprintPlan",
        spamAuditFingerprintPlan.contains(
            "USING COVERING INDEX index_classification_audit_records_category",
        ),
    )
    assertFalse(
        "Must not SCAN classification_audit_records in fingerprint query, got: $spamAuditFingerprintPlan",
        spamAuditFingerprintPlan.contains("SCAN classification_audit_records"),
    )
    assertFalse(
        "Unexpected temp B-tree in classification_audit_records fingerprint query: $spamAuditFingerprintPlan",
        spamAuditFingerprintPlan.contains("USE TEMP B-TREE"),
    )
}

private fun assertSuppressionIndexesUsed(
    queryName: String,
    plan: String,
) {
    assertTrue(
        "Expected covering index on suppression_tombstone in $queryName, got: $plan",
        plan.contains("USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id"),
    )
    assertTrue(
        "Expected covering index on message_meta in $queryName, got: $plan",
        plan.contains("USING COVERING INDEX index_message_meta_protocol_provider_message_id_storage_state"),
    )
    assertFalse(
        "Must not SCAN suppression_tombstone in $queryName, got: $plan",
        plan.contains("SCAN suppression_tombstone"),
    )
    assertFalse(
        "Must not SCAN message_meta in $queryName, got: $plan",
        plan.contains("SCAN message_meta"),
    )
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

private fun sampleOfferTestMeta(
    nowMillis: Long,
    providerId: Long?,
    state: MessageStorageState,
): MessageMetaEntity =
    MessageMetaEntity(
        threadId = 10L,
        address = "VM-SWIGGY-P",
        protocol = MessageProtocol.SMS,
        providerMessageId = providerId,
        storageState = state,
        timestampMillis = nowMillis,
        isRead = true,
        displayTitle = "Swiggy",
        previewSummary = "Secret promo body",
        createdAtMillis = nowMillis,
        updatedAtMillis = nowMillis,
    )

private fun sampleOfferTestAuditRecord(
    nowMillis: Long,
    messageId: String,
    category: String,
): ClassificationAuditEntity =
    ClassificationAuditEntity(
        messageId = messageId,
        category = category,
        customFolderName = null,
        labelsCsv = "",
        transactionScore = 0.0,
        promotionScore = 0.9,
        confidence = 0.95,
        traiSuffix = "P",
        traiPriorWeight = 0.5,
        winningRuleId = "rule-promo",
        rulePackVersion = "v1",
        normalizedTemplateHash = "hash-$messageId",
        phishingFlagged = false,
        passbookEligible = false,
        visibleInAllMessages = true,
        evaluatedAtEpochMs = nowMillis,
    )

private fun sampleOfferTestEntity(
    nowMillis: Long,
    offerId: String,
    sourceSmsId: String,
    expiry: Long?,
    isSaved: Boolean,
): ExtractedOfferEntity =
    ExtractedOfferEntity(
        offerId = offerId,
        sourceSmsId = sourceSmsId,
        senderAddress = "VM-SWIGGY-P",
        merchantNormalized = "swiggy",
        merchantDisplayName = "Swiggy",
        couponCode = "SAVE50",
        discountSummary = "Flat Rs.50 off",
        expiryEpochMillis = expiry,
        confidence = 0.95f,
        status = ExtractedOfferStatus.ACTIVE,
        sourceBodyPreview = "Secret promo body for $sourceSmsId",
        receivedAtEpochMillis = nowMillis,
        createdAtEpochMillis = nowMillis,
        updatedAtEpochMillis = nowMillis,
        category = ExtractedOfferCategory.FOOD,
        isSaved = isSaved,
        savedAtEpochMillis = if (isSaved) nowMillis else null,
        dealUrl = "https://swiggy.com/deal/$offerId",
    )
