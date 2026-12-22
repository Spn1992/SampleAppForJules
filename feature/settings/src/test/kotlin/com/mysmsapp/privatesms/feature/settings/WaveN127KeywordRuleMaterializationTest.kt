package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN127KeywordRuleMaterializationTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var store: KeywordSortingRulesStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        scopedInboxRepository = ScopedInboxRepository(database)
        store =
            KeywordSortingRulesStore(
                appMetadataDao = database.appMetadataDao(),
                keywordSortingRuleDao = database.keywordSortingRuleDao(),
                scopedInboxRepository = scopedInboxRepository,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `keyword rule upsert, toggle, folder rename, and delete rematerialize audit records while preserving safety guards`() =
        runTest {
            val now = 1_766_800_000_000L
            val invoiceSms =
                IncomingSms(
                    messageId = "sms:901",
                    sender = "AX-CLOUD-S",
                    body = "Your monthly cloud invoice is available to download.",
                    timestampEpochMs = now - 2_000L,
                )
            val protectedDebitSms =
                IncomingSms(
                    messageId = "sms:902",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank Credit Card XX4821 used for INR 1,500.00 for cloud invoice on 05-Dec-2026.",
                    timestampEpochMs = now - 1_000L,
                )
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(invoiceSms, protectedDebitSms),
                nowEpochMs = now,
            )
            val baselineInvoiceCategory = database.classificationAuditDao().getByMessageId("sms:901")!!.category

            val rule =
                SavedKeywordRuleSummary(
                    ruleId = "kw-invoice",
                    keyword = "invoice",
                    matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                    destinationCategory = SmsCategory.PERSONAL,
                    customFolderName = "Invoices",
                    isEnabled = true,
                )

            // 1. Upsert enabled rule -> rematerializes non-protected invoice SMS, keeps protected debit in TRANSACTIONS
            store.upsertRule(rule, nowMillis = now + 1_000L)
            assertEquals(
                SmsCategory.PERSONAL.name,
                database.classificationAuditDao().getByMessageId("sms:901")?.category,
            )
            assertEquals(
                "Invoices",
                database.classificationAuditDao().getByMessageId("sms:901")?.customFolderName,
            )
            assertEquals(
                SmsCategory.TRANSACTIONS.name,
                database.classificationAuditDao().getByMessageId("sms:902")?.category,
            )

            // 2. Rename custom folder -> updates customFolderName in audit record
            store.renameCustomFolder("Invoices", "Tax Invoices", nowMillis = now + 2_000L)
            assertEquals(
                "Tax Invoices",
                database.classificationAuditDao().getByMessageId("sms:901")?.customFolderName,
            )

            // 3. Disable rule -> reverts invoice SMS back to baseline
            store.setRuleEnabled("kw-invoice", isEnabled = false, nowMillis = now + 3_000L)
            assertEquals(
                baselineInvoiceCategory,
                database.classificationAuditDao().getByMessageId("sms:901")?.category,
            )
            assertNull(database.classificationAuditDao().getByMessageId("sms:901")?.customFolderName)

            // 4. Re-enable then delete rule -> applies then reverts cleanly
            store.setRuleEnabled("kw-invoice", isEnabled = true, nowMillis = now + 4_000L)
            assertEquals(
                SmsCategory.PERSONAL.name,
                database.classificationAuditDao().getByMessageId("sms:901")?.category,
            )

            store.deleteRule("kw-invoice", nowMillis = now + 5_000L)
            assertEquals(
                baselineInvoiceCategory,
                database.classificationAuditDao().getByMessageId("sms:901")?.category,
            )
            assertNull(database.classificationAuditDao().getByMessageId("sms:901")?.customFolderName)
        }
}
