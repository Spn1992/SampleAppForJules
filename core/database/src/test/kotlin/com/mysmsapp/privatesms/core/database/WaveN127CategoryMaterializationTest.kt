package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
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
class WaveN127CategoryMaterializationTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `applyMoveDecision and applyMoveDecisions with JUST_THIS_MESSAGE materialize audit rows and preserve TRAI -P cap`() =
        runTest {
            val nowMs = 1_766_100_000_000L
            val regularSms =
                IncomingSms(
                    messageId = "sms:101",
                    sender = "AX-NOTICE-S",
                    body = "Your monthly service summary is ready for review.",
                    timestampEpochMs = nowMs - 2_000L,
                )
            val promoCappedSms =
                IncomingSms(
                    messageId = "sms:102",
                    sender = "VM-MEGAOFFER-P",
                    body = "Mega festive discount 60 percent off today only!",
                    timestampEpochMs = nowMs - 1_000L,
                )

            repository.applyMoveDecision(
                anchorSms = regularSms,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = "VIP",
                nowEpochMs = nowMs,
            )
            val regularAudit = db.classificationAuditDao().getByMessageId("sms:101")
            assertNotNull(regularAudit)
            assertEquals(SmsCategory.PERSONAL.name, regularAudit?.category)
            assertEquals("VIP", regularAudit?.customFolderName)
            assertFalse(regularAudit.toString().contains("monthly service summary"))

            repository.applyMoveDecisions(
                anchorMessages = listOf(promoCappedSms),
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = nowMs + 1_000L,
            )
            val promoAudit = db.classificationAuditDao().getByMessageId("sms:102")
            assertNotNull(promoAudit)
            assertEquals(SmsCategory.PROMOTIONS.name, promoAudit?.category)
            assertEquals(
                SmsCategory.PROMOTIONS.name,
                db.singleMessageOverrideDao().getByMessageId("sms:102")?.targetCategory,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `scoped rule create and delete rematerialize existing sender messages while preserving transactional safety guards`() =
        runTest {
            val nowMs = 1_766_200_000_000L
            val anchorUpdate =
                IncomingSms(
                    messageId = "sms:201",
                    sender = "AX-HDFCBK-S",
                    body = "Your e-statement email preference has been updated.",
                    timestampEpochMs = nowMs - 3_000L,
                )
            val siblingUpdate =
                IncomingSms(
                    messageId = "sms:202",
                    sender = "AX-HDFCBK-S",
                    body = "Your branch holiday schedule has been updated.",
                    timestampEpochMs = nowMs - 2_000L,
                )
            val protectedDebit =
                IncomingSms(
                    messageId = "sms:203",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 used for INR 4,200.00 at SWIGGY on 05-Dec-2026.",
                    timestampEpochMs = nowMs - 1_000L,
                )

            repository.evaluateAndPersistBatch(
                messages = listOf(anchorUpdate, siblingUpdate, protectedDebit),
                nowEpochMs = nowMs,
            )
            val initialSiblingCategory = db.classificationAuditDao().getByMessageId("sms:202")!!.category

            val rule =
                repository.applyMoveDecision(
                    anchorSms = anchorUpdate,
                    targetCategory = SmsCategory.PROMOTIONS,
                    scope = RuleScope.ALL_NON_OTP,
                    nowEpochMs = nowMs + 1_000L,
                )
            assertNotNull(rule)

            assertEquals(
                SmsCategory.PROMOTIONS.name,
                db.classificationAuditDao().getByMessageId("sms:201")?.category,
            )
            assertEquals(
                SmsCategory.PROMOTIONS.name,
                db.classificationAuditDao().getByMessageId("sms:202")?.category,
            )
            assertEquals(
                SmsCategory.TRANSACTIONS.name,
                db.classificationAuditDao().getByMessageId("sms:203")?.category,
            )

            repository.deleteScopedRule(rule!!.ruleId, nowEpochMs = nowMs + 2_000L)
            assertEquals(
                initialSiblingCategory,
                db.classificationAuditDao().getByMessageId("sms:202")?.category,
            )
        }

    @Test
    fun `custom folder rename and delete rematerialize dependent classification audit rows`() =
        runTest {
            val nowMs = 1_766_300_000_000L
            val folder =
                CustomFolderEntity(
                    folderId = "folder-receipts",
                    displayName = "Receipts",
                    normalizedName = "receipts",
                    createdAtEpochMillis = nowMs,
                    updatedAtEpochMillis = nowMs,
                )
            db.customFolderDao().upsertFolder(folder)

            val sms =
                IncomingSms(
                    messageId = "sms:301",
                    sender = "AX-STORE-S",
                    body = "Thank you for your order receipt #9012.",
                    timestampEpochMs = nowMs - 1_000L,
                )
            repository.evaluateAndPersistBatch(listOf(sms), nowEpochMs = nowMs)
            repository.applyMoveDecision(
                anchorSms = sms,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = "Receipts",
                nowEpochMs = nowMs + 1_000L,
            )
            assertEquals("Receipts", db.classificationAuditDao().getByMessageId("sms:301")?.customFolderName)

            val renamed =
                repository.renameCustomFolderAndRules(
                    folder = folder,
                    newDisplayName = "Tax Receipts",
                    nowEpochMs = nowMs + 2_000L,
                )
            assertEquals("Tax Receipts", db.classificationAuditDao().getByMessageId("sms:301")?.customFolderName)

            repository.deleteCustomFolderAndRules(
                folderId = renamed.folderId,
                folderDisplayName = renamed.displayName,
                nowEpochMs = nowMs + 3_000L,
            )
            assertNull(db.classificationAuditDao().getByMessageId("sms:301")?.customFolderName)
        }

    @Test
    fun `evaluateBatchWithPersistedRules upserts audit rows on category or customFolder delta without enrichment delta`() =
        runTest {
            val nowMs = 1_766_400_000_000L
            val sms =
                IncomingSms(
                    messageId = "sms:401",
                    sender = "AX-CLUB-S",
                    body = "Your membership renewal reminder is scheduled next week.",
                    timestampEpochMs = nowMs - 1_000L,
                )
            repository.evaluateAndPersistBatch(listOf(sms), nowEpochMs = nowMs)
            val originalCategory = db.classificationAuditDao().getByMessageId("sms:401")!!.category
            assertFalse(originalCategory == SmsCategory.PERSONAL.name)

            // Write override directly without updating audit row to simulate pre-existing drift
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:401",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = "Club",
                    updatedAtEpochMs = nowMs + 1_000L,
                ),
            )

            repository.evaluateBatchWithPersistedRules(
                messages = listOf(sms),
                nowEpochMs = nowMs + 2_000L,
            )
            val updatedAudit = db.classificationAuditDao().getByMessageId("sms:401")
            assertEquals(SmsCategory.PERSONAL.name, updatedAudit?.category)
            assertEquals("Club", updatedAudit?.customFolderName)
        }

    @Test
    @Suppress("LongMethod")
    fun `all four bounded SQL queries prefer single_message_overrides via COALESCE and preserve index plans`() =
        runTest {
            val now = 1_766_500_000_000L
            val body = "Invoice Rs. 500 paid at https://shop.example.com"
            val rowId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "AX-SHOP-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 501L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now,
                        isRead = true,
                        displayTitle = "Shop",
                        previewSummary = body,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            db.vaultTrashDao().upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = rowId,
                    senderAddress = "AX-SHOP-S",
                    displayTitle = "Shop",
                    searchableBody = body,
                ),
            )
            // Seed stale PROMOTIONS audit row + PERSONAL single-message override (zero-lag guard test)
            db.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = "sms:501",
                        category = SmsCategory.PROMOTIONS.name,
                        customFolderName = null,
                        labelsCsv = "",
                        transactionScore = 0.1,
                        promotionScore = 0.9,
                        confidence = 0.9,
                        traiSuffix = "S",
                        traiPriorWeight = 0.2,
                        winningRuleId = "baseline",
                        rulePackVersion = "v1",
                        normalizedTemplateHash = "hash-501",
                        phishingFlagged = false,
                        passbookEligible = false,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = now,
                    ),
                ),
            )
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:501",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = now + 1_000L,
                ),
            )

            val dao = db.boundedMessageQueryDao()
            assertEquals(
                listOf(501L),
                dao.searchProviderBackedFtsPage(ftsQuery = "Invoice*", category = SmsCategory.PERSONAL.name).map { it.providerMessageId },
            )
            assertTrue(
                dao.searchProviderBackedFtsPage(ftsQuery = "Invoice*", category = SmsCategory.PROMOTIONS.name).isEmpty(),
            )
            assertEquals(
                listOf(501L),
                dao.queryProviderBackedFilteredPage(category = SmsCategory.PERSONAL.name).map { it.providerMessageId },
            )
            assertTrue(
                dao.queryProviderBackedFilteredPage(category = SmsCategory.PROMOTIONS.name).isEmpty(),
            )
            assertEquals(
                listOf(501L),
                dao
                    .searchProviderBackedFtsWithBodyPage(
                        ftsQuery = "Invoice*",
                        amountOnly = true,
                        category = SmsCategory.PERSONAL.name,
                    ).map { it.meta.providerMessageId },
            )
            assertTrue(
                dao
                    .searchProviderBackedFtsWithBodyPage(
                        ftsQuery = "Invoice*",
                        amountOnly = true,
                        category = SmsCategory.PROMOTIONS.name,
                    ).isEmpty(),
            )
            assertEquals(
                listOf(501L),
                dao
                    .queryProviderBackedFilteredWithBodyPage(
                        linksOnly = true,
                        category = SmsCategory.PERSONAL.name,
                    ).map { it.meta.providerMessageId },
            )
            assertTrue(
                dao
                    .queryProviderBackedFilteredWithBodyPage(
                        linksOnly = true,
                        category = SmsCategory.PROMOTIONS.name,
                    ).isEmpty(),
            )

            // Verify SQLite query plan still uses primary key / index seeks when :category is active
            val explainSql =
                "EXPLAIN QUERY PLAN " +
                    BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_FILTERED_PAGE_SQL
                        .replace(":minTimestampMillis", "NULL")
                        .replace(":maxTimestampMillis", "NULL")
                        .replace(":simSlot", "NULL")
                        .replace(":hasFallbackSubIds", "0")
                        .replace(":fallbackSubIds", "-1")
                        .replace(":attachmentsOnly", "0")
                        .replace(":imagesOnly", "0")
                        .replace(":unreadOnly", "0")
                        .replace(":contactFilterPattern", "NULL")
                        .replace(":category", "'PERSONAL'")
                        .replace(":starredOnly", "0")
                        .replace(":cursorTimestampMillis", "NULL")
                        .replace(":cursorMessageMetaId", Long.MAX_VALUE.toString())
                        .replace(":limit", "50")
            val planDetails = mutableListOf<String>()
            db.openHelper.readableDatabase.query(SimpleSQLiteQuery(explainSql)).use { cursor ->
                val idx = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    planDetails += cursor.getString(idx)
                }
            }
            assertTrue(
                "Expected message_meta index seek in query plan, got: $planDetails",
                planDetails.any { it.contains("index_message_meta_storage_state_timestamp_millis", ignoreCase = true) },
            )
        }
}
