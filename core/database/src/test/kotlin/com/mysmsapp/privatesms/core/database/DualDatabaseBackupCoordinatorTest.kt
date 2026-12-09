package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DualDatabaseBackupCoordinatorTest {

    private lateinit var context: Context
    private lateinit var privateSmsDb: PrivateSmsDatabase
    private lateinit var passbookDb: PassbookDatabase
    private lateinit var coordinator: DualDatabaseBackupCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        privateSmsDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookDb = PassbookDatabase.buildInMemoryForTest(context)
        coordinator = DualDatabaseBackupCoordinator(
            privateSmsDatabase = privateSmsDb,
            passbookDatabase = passbookDb,
            logger = PrivacySafeLogger(),
        )
    }

    @After
    fun tearDown() {
        privateSmsDb.close()
        passbookDb.close()
    }

    @Test
    fun `coordinated snapshot includes scoped rules from PrivateSmsDatabase and financial overrides from PassbookDatabase`() = runTest {
        val scopedRepo = ScopedInboxRepository(privateSmsDb)
        scopedRepo.applyMoveDecision(
            anchorSms = IncomingSms(
                messageId = "msg-promo-1",
                sender = "AX-HDFCBK-S",
                body = "Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902.",
                timestampEpochMs = 1_764_925_000_000L,
            ),
            targetCategory = SmsCategory.PROMOTIONS,
            scope = RuleScope.SIMILAR_MESSAGES,
            nowEpochMs = 1_764_925_000_000L,
        )

        val passbookRepo = OfflinePassbookRepository(passbookDb.passbookDao())
        val sms = PassbookSmsRecord(
            smsId = "SMS-11",
            senderAddress = "AD-HDFCBK-T",
            body = "INR 1,000.00 debited from A/c XX1234 to Paytm Wallet.",
            timestampEpochMillis = 1_764_925_100_000L,
        )
        val account = FinancialAccountRef(
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 4_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_764_925_100_000L,
            lastSmsId = "SMS-11",
        )
        val txn = FinancialTransaction(
            id = "txn_SMS-11",
            sourceSmsId = "SMS-11",
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.INTERNAL_TRANSFER,
            mandateStatus = MandateLifecycleStatus.NONE,
            merchantRaw = "Paytm Wallet",
            merchantNormalized = "paytmwallet",
            merchantDisplayName = "Paytm Wallet",
            amountPaise = 100_000L,
            occurredAtEpochMillis = 1_764_925_100_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.NEUTRAL,
        )
        val summary = MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 100_000L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = listOf(account),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(txn),
            allTransactions = listOf(txn),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
        passbookRepo.persistComputedLedger(listOf(sms), summary, nowMillis = 1_764_925_100_000L)
        passbookRepo.saveUserOverride(
            transactionId = "txn_SMS-11",
            newState = FinancialTransactionState.POSTED_EXPENSE,
            newMerchantName = "Paytm Spend",
            nowMillis = 1_764_925_200_000L,
        )

        val snapshot = coordinator.captureCoordinatedSnapshot(nowEpochMs = 1_764_925_300_000L)
        assertEquals(1, snapshot.senderRules.size)
        assertEquals(1, snapshot.messages.size)
        assertEquals(1, snapshot.financeTransactions.size)
        assertEquals(1, snapshot.transactionOverrides.size)
        assertEquals("txn_SMS-11", snapshot.transactionOverrides.single().transactionId)
        assertEquals("POSTED_EXPENSE", snapshot.transactionOverrides.single().overriddenState)
        assertEquals("Paytm Spend", snapshot.transactionOverrides.single().overriddenMerchantName)

        // Restore overrides into a fresh PassbookDatabase and verify preservation
        val freshPassbookDb = PassbookDatabase.buildInMemoryForTest(context)
        try {
            val freshCoordinator = DualDatabaseBackupCoordinator(
                privateSmsDatabase = privateSmsDb,
                passbookDatabase = freshPassbookDb,
                logger = PrivacySafeLogger(),
            )
            freshCoordinator.restoreFinancialOverrides(snapshot.transactionOverrides)
            val restored = freshPassbookDb.passbookDao().getOverridesSnapshot()
            assertEquals(1, restored.size)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, restored.single().overriddenState)
            assertEquals("Paytm Spend", restored.single().overriddenMerchantName)
        } finally {
            freshPassbookDb.close()
        }
    }

    @Test
    fun `PrivateSmsDatabase MIGRATION_1_2 preserves v1 app_metadata and creates v2 tables and indices`() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                "CREATE TABLE IF NOT EXISTS `app_metadata` (`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, `created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, PRIMARY KEY(`metadata_key`))",
                            )
                            db.execSQL(
                                "INSERT INTO `app_metadata` VALUES ('bootstrap', 'v1', 1000, 1000)",
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        helper.use {
            val db = it.writableDatabase
            DatabaseMigrations.MIGRATION_1_2.migrate(db)

            val tables = mutableSetOf<String>()
            db.query("SELECT name FROM sqlite_master WHERE type='table'").use { cursor ->
                while (cursor.moveToNext()) {
                    tables += cursor.getString(0)
                }
            }
            assertTrue("app_metadata" in tables)
            assertTrue("scoped_move_rules" in tables)
            assertTrue("single_message_overrides" in tables)
            assertTrue("classification_audit_records" in tables)

            db.query("SELECT metadata_value FROM app_metadata WHERE metadata_key = 'bootstrap'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("v1", cursor.getString(0))
            }
        }
    }
}
