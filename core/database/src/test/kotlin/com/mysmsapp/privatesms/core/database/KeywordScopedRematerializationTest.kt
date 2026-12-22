package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeywordScopedRematerializationTest {
    private lateinit var scopedDb: PrivateSmsDatabase
    private lateinit var fullScanDb: PrivateSmsDatabase

    @Before
    fun setUp() {
        scopedDb = createInMemoryDb()
        fullScanDb = createInMemoryDb()
    }

    @After
    fun tearDown() {
        scopedDb.close()
        fullScanDb.close()
    }

    @Test
    fun `buildFtsWholeWordQuery uses FTS only for ASCII alphanumeric WHOLE_WORD tokens`() {
        assertEquals(
            "\"invoice\"",
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r1", "  Invoice ", KeywordRematerializationMatchMode.WHOLE_WORD),
            ),
        )
        assertEquals(
            "\"credit card\"",
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r2", "Credit Card", KeywordRematerializationMatchMode.WHOLE_WORD),
            ),
        )
        assertNull(
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r3", "invoice", KeywordRematerializationMatchMode.CONTAINS),
            ),
        )
        assertNull(
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r4", "order_id", KeywordRematerializationMatchMode.WHOLE_WORD),
            ),
        )
        assertNull(
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r5", "e-mail", KeywordRematerializationMatchMode.WHOLE_WORD),
            ),
        )
        assertNull(
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r6", "50%", KeywordRematerializationMatchMode.WHOLE_WORD),
            ),
        )
        assertNull(
            ScopedInboxRepository.buildFtsWholeWordQuery(
                KeywordRematerializationSpec("r7", "credit  card", KeywordRematerializationMatchMode.WHOLE_WORD),
            ),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `scoped rematerialization matches full scan parity across modes, punctuation, edits, disables, and precedence`() =
        runTest {
            val now = 1_767_000_000_000L
            val scopedRepo = ScopedInboxRepository(scopedDb, ioDispatcher = Dispatchers.Unconfined)
            val fullRepo = ScopedInboxRepository(fullScanDb, ioDispatcher = Dispatchers.Unconfined)

            seedParityCorpus(scopedDb, scopedRepo, now)
            seedParityCorpus(fullScanDb, fullRepo, now)

            // 1. Add WHOLE_WORD rule ("invoice") -> FTS on provider-backed, LIKE on passbook
            val ruleInvoice =
                keywordRuleEntity(
                    ruleId = "kw-invoice",
                    keyword = "invoice",
                    matchMode = "WHOLE_WORD",
                    targetCategory = SmsCategory.PERSONAL,
                    customFolderName = "Invoices",
                    priority = 10,
                    now = now + 1_000L,
                )
            scopedDb.keywordSortingRuleDao().upsert(ruleInvoice)
            fullScanDb.keywordSortingRuleDao().upsert(ruleInvoice)
            scopedRepo.rematerializeEffectiveCategories(
                targetWinningRuleId = ruleInvoice.ruleId,
                targetKeywordSpecs =
                    listOf(
                        KeywordRematerializationSpec(
                            ruleId = ruleInvoice.ruleId,
                            keyword = ruleInvoice.keyword,
                            matchMode = KeywordRematerializationMatchMode.WHOLE_WORD,
                        ),
                    ),
                nowEpochMs = now + 1_000L,
            )
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 1_000L)
            assertAuditParity(scopedDb, fullScanDb)

            // 2. Edit keyword from "invoice" to "receipt" -> releases old "invoice" matches via winningRuleId & old spec
            val ruleReceipt = ruleInvoice.copy(keyword = "receipt", updatedAtEpochMs = now + 2_000L)
            scopedDb.keywordSortingRuleDao().upsert(ruleReceipt)
            fullScanDb.keywordSortingRuleDao().upsert(ruleReceipt)
            scopedRepo.rematerializeEffectiveCategories(
                targetWinningRuleId = ruleReceipt.ruleId,
                targetKeywordSpecs =
                    listOf(
                        KeywordRematerializationSpec(
                            ruleId = ruleReceipt.ruleId,
                            keyword = ruleReceipt.keyword,
                            matchMode = KeywordRematerializationMatchMode.WHOLE_WORD,
                        ),
                        KeywordRematerializationSpec(
                            ruleId = ruleInvoice.ruleId,
                            keyword = ruleInvoice.keyword,
                            matchMode = KeywordRematerializationMatchMode.WHOLE_WORD,
                        ),
                    ),
                nowEpochMs = now + 2_000L,
            )
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 2_000L)
            assertAuditParity(scopedDb, fullScanDb)

            // 3. Add CONTAINS mid-word & punctuation rules ("sale", "50%", "order_id", "e-mail", "₹500")
            val extraRules =
                listOf(
                    keywordRuleEntity("kw-sale", "sale", "CONTAINS", SmsCategory.PROMOTIONS, "Deals", 5, now + 3_000L),
                    keywordRuleEntity("kw-pct", "50%", "CONTAINS", SmsCategory.PROMOTIONS, "HalfOff", 6, now + 3_000L),
                    keywordRuleEntity("kw-under", "order_id", "WHOLE_WORD", SmsCategory.PERSONAL, "Orders", 7, now + 3_000L),
                    keywordRuleEntity("kw-hyphen", "e-mail", "WHOLE_WORD", SmsCategory.PERSONAL, "Mail", 8, now + 3_000L),
                    keywordRuleEntity("kw-rupee", "₹500", "CONTAINS", SmsCategory.PROMOTIONS, "Cashback", 9, now + 3_000L),
                    keywordRuleEntity("kw-multi", "credit card", "WHOLE_WORD", SmsCategory.PERSONAL, "Cards", 11, now + 3_000L),
                )
            for (rule in extraRules) {
                scopedDb.keywordSortingRuleDao().upsert(rule)
                fullScanDb.keywordSortingRuleDao().upsert(rule)
                val mode =
                    if (rule.matchMode == "WHOLE_WORD") {
                        KeywordRematerializationMatchMode.WHOLE_WORD
                    } else {
                        KeywordRematerializationMatchMode.CONTAINS
                    }
                scopedRepo.rematerializeEffectiveCategories(
                    targetWinningRuleId = rule.ruleId,
                    targetKeywordSpecs = listOf(KeywordRematerializationSpec(rule.ruleId, rule.keyword, mode)),
                    nowEpochMs = now + 3_000L,
                )
                fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 3_000L)
                assertAuditParity(scopedDb, fullScanDb)
            }

            // 4. Disable "kw-pct" -> scoped to winningRuleId only, falls back to lower-priority rules identically
            scopedDb.keywordSortingRuleDao().setEnabled("kw-pct", isEnabled = false, updatedAtEpochMs = now + 4_000L)
            fullScanDb.keywordSortingRuleDao().setEnabled("kw-pct", isEnabled = false, updatedAtEpochMs = now + 4_000L)
            scopedRepo.rematerializeEffectiveCategories(
                targetWinningRuleId = "kw-pct",
                nowEpochMs = now + 4_000L,
            )
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 4_000L)
            assertAuditParity(scopedDb, fullScanDb)
        }

    @Test
    fun `cross-table deduplication processes each canonical message ID at most once`() =
        runTest {
            val now = 1_767_100_000_000L
            val countingScam = CountingScamDetector()
            val repo =
                ScopedInboxRepository(
                    database = scopedDb,
                    ioDispatcher = Dispatchers.Unconfined,
                    scamDetector = countingScam,
                )

            val sharedMessages =
                (1L..10L).map { idx ->
                    IncomingSms(
                        messageId = "sms:$idx",
                        sender = "AX-SHOP-S",
                        body = "Your order invoice #$idx is ready for download.",
                        timestampEpochMs = now - idx * 1_000L,
                    )
                }
            repo.evaluateAndPersistBatch(sharedMessages, nowEpochMs = now)
            // Mirror the same canonical SMS IDs in message_meta + FTS, plus 5 provider-only messages
            for (idx in 1L..15L) {
                insertProviderBackedSms(
                    db = scopedDb,
                    providerId = idx,
                    sender = "AX-SHOP-S",
                    body = "Your order invoice #$idx is ready for download.",
                    timestampMillis = now - idx * 1_000L,
                )
            }

            val rule = keywordRuleEntity("kw-dedup", "invoice", "WHOLE_WORD", SmsCategory.PERSONAL, "Invoices", 5, now + 1_000L)
            scopedDb.keywordSortingRuleDao().upsert(rule)

            // Scoped keyword rematerialization: each of the 15 canonical IDs evaluated at most once
            countingScam.reset()
            repo.rematerializeEffectiveCategories(
                targetWinningRuleId = rule.ruleId,
                targetKeywordSpecs =
                    listOf(KeywordRematerializationSpec(rule.ruleId, "invoice", KeywordRematerializationMatchMode.WHOLE_WORD)),
                nowEpochMs = now + 1_000L,
            )
            assertEquals(15, countingScam.totalCalls.get())
            assertTrue(countingScam.callsPerBody.values.all { it == 1 })

            // Broad rematerialization also deduplicates via SQL NOT EXISTS without corpus-sized HashSet
            countingScam.reset()
            repo.rematerializeEffectiveCategories(nowEpochMs = now + 2_000L)
            assertEquals(15, countingScam.totalCalls.get())
            assertTrue(countingScam.callsPerBody.values.all { it == 1 })
        }

    @Test
    @Suppress("LongMethod")
    fun `benchmark scoped keyword rematerialization vs full scan on 2000-message inbox`() =
        runTest {
            val now = 1_767_200_000_000L
            val countingScam = CountingScamDetector()
            val scopedRepo =
                ScopedInboxRepository(
                    database = scopedDb,
                    ioDispatcher = Dispatchers.Unconfined,
                    scamDetector = countingScam,
                )
            val fullRepo = ScopedInboxRepository(fullScanDb, ioDispatcher = Dispatchers.Unconfined)

            val passbookBatch = ArrayList<IncomingSms>(1_000)
            for (i in 1..1_000) {
                val body =
                    when {
                        i <= 5 -> "Extended warranty certificate #$i attached for your appliance."
                        i in 6..10 -> "Redeem your gift voucher code VCH$i before Sunday."
                        else -> "Routine status update message number $i from delivery partner."
                    }
                passbookBatch +=
                    IncomingSms(
                        messageId = "sms:$i",
                        sender = "AX-INFO-S",
                        body = body,
                        timestampEpochMs = now - i * 1_000L,
                    )
            }
            scopedRepo.evaluateAndPersistBatch(passbookBatch, nowEpochMs = now)
            fullRepo.evaluateAndPersistBatch(passbookBatch, nowEpochMs = now)

            for (i in 1_001L..2_000L) {
                val body =
                    when {
                        i <= 1_005L -> "Your product warranty period #$i has been activated."
                        i in 1_006L..1_010L -> "Enjoy an extra e-voucher bonus #$i on checkout."
                        else -> "General service notification number $i with no special terms."
                    }
                insertProviderBackedSms(scopedDb, i, "AX-INFO-S", body, now - i * 1_000L)
                insertProviderBackedSms(fullScanDb, i, "AX-INFO-S", body, now - i * 1_000L)
            }
            // Baseline materialization so both databases start with identical authoritative audits
            scopedRepo.rematerializeEffectiveCategories(nowEpochMs = now)
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now)

            // 1. WHOLE_WORD enable ("warranty") -> 10 matches out of 2,000 messages
            val warrantyRule =
                keywordRuleEntity("kw-warranty", "warranty", "WHOLE_WORD", SmsCategory.PERSONAL, "Warranty", 10, now + 1_000L)
            scopedDb.keywordSortingRuleDao().upsert(warrantyRule)
            fullScanDb.keywordSortingRuleDao().upsert(warrantyRule)

            countingScam.reset()
            val wholeWordUpdated =
                scopedRepo.rematerializeEffectiveCategories(
                    targetWinningRuleId = warrantyRule.ruleId,
                    targetKeywordSpecs =
                        listOf(
                            KeywordRematerializationSpec(
                                ruleId = warrantyRule.ruleId,
                                keyword = "warranty",
                                matchMode = KeywordRematerializationMatchMode.WHOLE_WORD,
                            ),
                        ),
                    nowEpochMs = now + 1_000L,
                )
            val wholeWordEvalCalls = countingScam.totalCalls.get()
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 1_000L)

            assertEquals(10, wholeWordUpdated)
            assertTrue(
                "Expected WHOLE_WORD scoped rematerialization to evaluate <= 20 rows (got $wholeWordEvalCalls / 2000)",
                wholeWordEvalCalls <= 20,
            )
            assertAuditParity(scopedDb, fullScanDb)

            // 2. CONTAINS enable ("voucher") -> 10 matches out of 2,000 messages
            val voucherRule = keywordRuleEntity("kw-voucher", "voucher", "CONTAINS", SmsCategory.PROMOTIONS, "Vouchers", 10, now + 2_000L)
            scopedDb.keywordSortingRuleDao().upsert(voucherRule)
            fullScanDb.keywordSortingRuleDao().upsert(voucherRule)

            countingScam.reset()
            val containsUpdated =
                scopedRepo.rematerializeEffectiveCategories(
                    targetWinningRuleId = voucherRule.ruleId,
                    targetKeywordSpecs =
                        listOf(
                            KeywordRematerializationSpec(
                                ruleId = voucherRule.ruleId,
                                keyword = "voucher",
                                matchMode = KeywordRematerializationMatchMode.CONTAINS,
                            ),
                        ),
                    nowEpochMs = now + 2_000L,
                )
            val containsEvalCalls = countingScam.totalCalls.get()
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 2_000L)

            assertEquals(10, containsUpdated)
            assertTrue(
                "Expected CONTAINS scoped rematerialization to evaluate <= 20 rows (got $containsEvalCalls / 2000)",
                containsEvalCalls <= 20,
            )
            assertAuditParity(scopedDb, fullScanDb)

            // 3. Disable "kw-warranty" -> evaluates ONLY the 10 messages with winningRuleId == "kw-warranty"
            scopedDb.keywordSortingRuleDao().setEnabled("kw-warranty", isEnabled = false, updatedAtEpochMs = now + 3_000L)
            fullScanDb.keywordSortingRuleDao().setEnabled("kw-warranty", isEnabled = false, updatedAtEpochMs = now + 3_000L)

            countingScam.reset()
            val disableUpdated =
                scopedRepo.rematerializeEffectiveCategories(
                    targetWinningRuleId = "kw-warranty",
                    nowEpochMs = now + 3_000L,
                )
            val disableEvalCalls = countingScam.totalCalls.get()
            fullRepo.rematerializeEffectiveCategories(nowEpochMs = now + 3_000L)

            assertEquals(10, disableUpdated)
            assertEquals("Disabling a rule must evaluate only rows with winningRuleId == ruleId", 10, disableEvalCalls)
            assertAuditParity(scopedDb, fullScanDb)

            // 4. Compare against a full broad scan to confirm 2,000 evaluations vs 10
            countingScam.reset()
            scopedRepo.rematerializeEffectiveCategories(nowEpochMs = now + 4_000L)
            val fullScanEvalCalls = countingScam.totalCalls.get()
            assertEquals(2_000, fullScanEvalCalls)
            assertTrue(wholeWordEvalCalls * 50 < fullScanEvalCalls)
            assertTrue(containsEvalCalls * 50 < fullScanEvalCalls)
            assertTrue(disableEvalCalls * 50 < fullScanEvalCalls)
        }

    private suspend fun seedParityCorpus(
        db: PrivateSmsDatabase,
        repo: ScopedInboxRepository,
        now: Long,
    ) {
        val passbookMessages =
            listOf(
                IncomingSms("sms:101", "AX-CLOUD-S", "Your monthly invoice is due tomorrow.", now - 10_000L),
                IncomingSms("sms:102", "AX-CLOUD-S", "Your invoices are archived in portal.", now - 9_000L),
                IncomingSms("sms:103", "AX-CLOUD-S", "Ref my_invoice_01 has been logged.", now - 8_000L),
                IncomingSms("sms:104", "AX-SHOP-S", "Download your payment receipt today.", now - 7_000L),
                IncomingSms("sms:105", "AX-SHOP-S", "Wholesale clearance at 50% off now!", now - 6_000L),
                IncomingSms("sms:106", "AX-SHOP-S", "Track order_id 7788 in the app.", now - 5_000L),
                IncomingSms("sms:107", "AX-MAIL-S", "Confirm your e-mail address soon.", now - 4_000L),
                IncomingSms("sms:108", "AX-PAY-S", "Get ₹500 cashback on your next order.", now - 3_000L),
                IncomingSms("sms:109", "AX-BANK-S", "Your credit card statement is ready.", now - 2_000L),
                IncomingSms("sms:110", "AX-BANK-S", "Apply for a credit-card upgrade.", now - 1_500L),
                IncomingSms(
                    "sms:111",
                    "AX-HDFCBK-S",
                    "HDFC Bank Credit Card XX4821 used for INR 1,500.00 for cloud invoice on 05-Dec-2026.",
                    now - 1_000L,
                ),
                IncomingSms("sms:112", "AX-VIP-S", "Your VIP invoice summary is attached.", now - 500L),
            )
        repo.evaluateAndPersistBatch(passbookMessages, nowEpochMs = now)

        // Add single-message override on sms:112 and sender-scoped rule on AX-MAIL-S
        repo.applyMoveDecision(
            anchorSms = passbookMessages.last(),
            targetCategory = SmsCategory.PROMOTIONS,
            scope = RuleScope.JUST_THIS_MESSAGE,
            customFolderName = "PinnedOverride",
            nowEpochMs = now,
        )
        repo.applyMoveDecision(
            anchorSms = passbookMessages[6],
            targetCategory = SmsCategory.PROMOTIONS,
            scope = RuleScope.ALL_NON_OTP,
            customFolderName = "SenderRuleFolder",
            existingRuleIdToUpdate = "sender-rule-mail",
            nowEpochMs = now,
        )

        // Add PROVIDER_BACKED-only messages (not in sms_message_meta) with FTS entries
        val providerOnly =
            listOf(
                201L to "Provider INVOICE! ready for pickup.",
                202L to "Provider invoices plural should not match whole word.",
                203L to "Provider my_invoice_99 should not match whole word.",
                204L to "Provider receipt confirmed for booking.",
                205L to "Provider resale 50% weekend offer.",
                206L to "Provider order_id 9911 dispatched.",
                207L to "Provider e-mail verification sent.",
                208L to "Provider ₹500 reward unlocked.",
                209L to "Provider credit card perks active.",
                210L to "Provider credit-card hyphenated text.",
                211L to "Unrelated provider message with no rule words.",
            )
        for ((providerId, body) in providerOnly) {
            insertProviderBackedSms(db, providerId, "AX-PROV-S", body, now - providerId)
        }
        // Baseline full-scan materialization so provider-backed rows start with identical audits
        repo.rematerializeEffectiveCategories(nowEpochMs = now)
    }

    private suspend fun insertProviderBackedSms(
        db: PrivateSmsDatabase,
        providerId: Long,
        sender: String,
        body: String,
        timestampMillis: Long,
    ) {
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
                    previewSummary = body.take(80),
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
    }

    private suspend fun assertAuditParity(
        scopedDb: PrivateSmsDatabase,
        fullScanDb: PrivateSmsDatabase,
    ) {
        val scopedAudits =
            scopedDb
                .classificationAuditDao()
                .getAllReachableInAllMessages()
                .associate { it.messageId to it.toComparableTuple() }
        val fullAudits =
            fullScanDb
                .classificationAuditDao()
                .getAllReachableInAllMessages()
                .associate { it.messageId to it.toComparableTuple() }
        assertEquals(fullAudits, scopedAudits)
    }

    private fun ClassificationAuditEntity.toComparableTuple(): List<Any?> =
        listOf(category, customFolderName, winningRuleId, phishingFlagged, passbookEligible)

    @Suppress("LongParameterList")
    private fun keywordRuleEntity(
        ruleId: String,
        keyword: String,
        matchMode: String,
        targetCategory: SmsCategory,
        customFolderName: String?,
        priority: Int,
        now: Long,
    ): KeywordSortingRuleEntity =
        KeywordSortingRuleEntity(
            ruleId = ruleId,
            keyword = keyword,
            targetCategory = targetCategory.name,
            customFolderName = customFolderName,
            matchMode = matchMode,
            isEnabled = true,
            priority = priority,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )

    private fun createInMemoryDb(): PrivateSmsDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
    }

    private class CountingScamDetector(
        private val delegate: ScamSignalBoundary = DeterministicScamDetector(),
    ) : ScamSignalBoundary {
        val totalCalls = AtomicInteger(0)
        val callsPerBody = ConcurrentHashMap<String, Int>()
        val seenBodies: MutableList<String> = Collections.synchronizedList(ArrayList())

        override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult {
            totalCalls.incrementAndGet()
            seenBodies.add(input.body)
            callsPerBody.merge(input.body, 1, Int::plus)
            return delegate.evaluate(input)
        }

        fun reset() {
            totalCalls.set(0)
            callsPerBody.clear()
            seenBodies.clear()
        }
    }
}
