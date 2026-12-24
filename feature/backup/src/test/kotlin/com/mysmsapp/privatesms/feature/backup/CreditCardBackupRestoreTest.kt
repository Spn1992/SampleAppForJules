package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CreditCardBackupRestoreTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var store: PersistentSmsRestoreStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val roleController =
            object : SmsRoleController {
                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = false

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()

                override val packageName: String = context.packageName

                override val sdkInt: Int = android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            }
        store =
            PersistentSmsRestoreStore(
                context = context,
                databaseProvider = Provider { db },
                smsRoleController = roleController,
                logger = PrivacySafeLogger(),
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `credit card totalCreditLimitPaise, cycleTotalSpendPaise, and billingCycleDay round-trip through backup and restore`() =
        runTest {
            val now = 1_774_000_000_000L
            val cardAccount =
                FinancialAccountEntity(
                    accountId = "credit_card_hdfc_credit_card_4821",
                    institution = "HDFC Credit Card",
                    displayName = "HDFC Credit Card ··4821",
                    accountKind = AccountKind.CREDIT_CARD,
                    last4 = "4821",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 14_500_000L,
                    totalCreditLimitPaise = 15_000_000L,
                    cycleUpiSpendPaise = 0L,
                    cycleTotalSpendPaise = 500_000L,
                    billingCycleDay = 15,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "backup_cc_1001",
                    createdAt = now,
                    updatedAt = now,
                )
            val cardTxn =
                FinancialTransactionEntity(
                    id = "txn_cc_4821_1",
                    sourceSmsId = "backup_cc_1001",
                    pairedSourceSmsId = null,
                    accountId = cardAccount.accountId,
                    counterpartyAccountId = null,
                    institution = "HDFC Credit Card",
                    accountKind = AccountKind.CREDIT_CARD,
                    last4 = "4821",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = "640000009999",
                    merchantRaw = "AMAZON",
                    merchantNormalized = "amazon",
                    merchantDisplayName = "Amazon",
                    amountPaise = 500_000L,
                    direction = TransactionDirection.DEBIT,
                    paymentRail = PaymentRail.CARD,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = 14_500_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = now,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = now,
                    updatedAt = now,
                )

            val exported = cardTxn.toFinanceTransactionRecord(cardAccount)
            assertEquals(15_000_000L, exported.totalCreditLimitPaise)
            assertEquals(15, exported.billingCycleDay)
            assertEquals(AccountKind.CREDIT_CARD.name, exported.accountKind)

            store.replaceFinanceTransactions(listOf(exported))

            val restoredAccount =
                db.passbookDao().getAccountsSnapshot().firstOrNull {
                    it.institution == "HDFC Credit Card" && it.last4 == "4821"
                }
            assertNotNull(restoredAccount)
            assertEquals(AccountKind.CREDIT_CARD, restoredAccount!!.accountKind)
            assertEquals(15_000_000L, restoredAccount.totalCreditLimitPaise)
            assertEquals(14_500_000L, restoredAccount.availableCreditLimitPaise)
            assertEquals(500_000L, restoredAccount.cycleTotalSpendPaise)
            assertEquals(15, restoredAccount.billingCycleDay)
        }

    @Test
    @Suppress("LongMethod")
    fun `multi-month backup restore filters cycle spend to active cycle INR debits only`() =
        runTest {
            val jan10 = 1_768_020_600_000L // 2026-01-10 10:20 IST
            val mar10 = 1_773_121_200_000L // 2026-03-10 11:10 IST (before 15 Mar cycle start)
            val mar20 = 1_774_000_000_000L // 2026-03-20 (inside 15 Mar – 14 Apr cycle)
            val apr05 = 1_775_374_200_000L // 2026-04-05 (inside 15 Mar – 14 Apr cycle)
            val cardAccount =
                FinancialAccountEntity(
                    accountId = "rupay_credit_card_hdfc_credit_card_4821",
                    institution = "HDFC Credit Card",
                    displayName = "HDFC Credit Card ··4821",
                    accountKind = AccountKind.RUPAY_CREDIT_CARD,
                    last4 = "4821",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 14_200_000L,
                    totalCreditLimitPaise = 15_000_000L,
                    cycleUpiSpendPaise = 0L,
                    cycleTotalSpendPaise = 0L,
                    billingCycleDay = 15,
                    lastSmsTimestampMillis = apr05,
                    lastSmsId = "backup_cc_apr05",
                    createdAt = jan10,
                    updatedAt = apr05,
                )

            fun txn(
                id: String,
                smsId: String,
                amountPaise: Long,
                state: FinancialTransactionState,
                ts: Long,
                currency: String = "INR",
            ) = FinancialTransactionEntity(
                id = id,
                sourceSmsId = smsId,
                pairedSourceSmsId = null,
                accountId = cardAccount.accountId,
                counterpartyAccountId = null,
                institution = cardAccount.institution,
                accountKind = cardAccount.accountKind,
                last4 = cardAccount.last4,
                counterpartyLast4 = null,
                state = state,
                mandateStatus = MandateLifecycleStatus.NONE,
                supersededByTransactionId = null,
                matchedMandateId = null,
                umnOrMandateRef = null,
                rrn = null,
                merchantRaw = "MERCHANT",
                merchantNormalized = "merchant",
                merchantDisplayName = "Merchant",
                amountPaise = amountPaise,
                direction = TransactionDirection.DEBIT,
                paymentRail = PaymentRail.CARD,
                reportedBalanceAfterPaise = null,
                availableLimitAfterPaise = 14_200_000L,
                maxMandateCapPaise = null,
                scheduledDebitEpochMillis = null,
                occurredAtEpochMillis = ts,
                confidence = 0.95f,
                userOverridden = false,
                createdAt = ts,
                updatedAt = ts,
                currencyCode = currency,
            ).toFinanceTransactionRecord(cardAccount)

            val records =
                listOf(
                    txn("tx-jan", "sms-jan", 900_000L, FinancialTransactionState.POSTED_EXPENSE, jan10),
                    txn("tx-mar10", "sms-mar10", 400_000L, FinancialTransactionState.POSTED_EXPENSE, mar10),
                    txn("tx-mar20", "sms-mar20", 500_000L, FinancialTransactionState.POSTED_EXPENSE, mar20),
                    txn("tx-apr05-upi", "sms-apr05-upi", 125_000L, FinancialTransactionState.CREDIT_CARD_UPI_SPEND, apr05),
                    txn("tx-apr05-usd", "sms-apr05-usd", 300_000L, FinancialTransactionState.POSTED_EXPENSE, apr05, currency = "USD"),
                )

            store.replaceFinanceTransactions(records)

            val restoredAccount =
                db.passbookDao().getAccountsSnapshot().single {
                    it.institution == "HDFC Credit Card" && it.last4 == "4821"
                }
            // Active cycle 15 Mar – 14 Apr includes mar20 (500_000) + apr05-upi (125_000) = 625_000 INR only
            assertEquals(625_000L, restoredAccount.cycleTotalSpendPaise)
            assertEquals(125_000L, restoredAccount.cycleUpiSpendPaise)
            assertEquals(15_000_000L, restoredAccount.totalCreditLimitPaise)
            assertEquals(15, restoredAccount.billingCycleDay)
        }

    @Test
    @Suppress("LongMethod")
    fun `restore applies totalCreditLimitPaise and billingCycleDay even when all restored transactions already exist locally`() =
        runTest {
            val now = 1_774_000_000_000L
            val existingAccountWithoutConfig =
                FinancialAccountEntity(
                    accountId = "credit_card_hdfc_credit_card_4821",
                    institution = "HDFC Credit Card",
                    displayName = "HDFC Credit Card ··4821",
                    accountKind = AccountKind.CREDIT_CARD,
                    last4 = "4821",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 14_500_000L,
                    totalCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    cycleTotalSpendPaise = 500_000L,
                    billingCycleDay = null,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "backup_cc_existing_1",
                    createdAt = now,
                    updatedAt = now,
                )
            val existingTxn =
                FinancialTransactionEntity(
                    id = "txn_cc_existing_1",
                    sourceSmsId = "backup_cc_existing_1",
                    pairedSourceSmsId = null,
                    accountId = existingAccountWithoutConfig.accountId,
                    counterpartyAccountId = null,
                    institution = "HDFC Credit Card",
                    accountKind = AccountKind.CREDIT_CARD,
                    last4 = "4821",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = "640000009998",
                    merchantRaw = "AMAZON",
                    merchantNormalized = "amazon",
                    merchantDisplayName = "Amazon",
                    amountPaise = 500_000L,
                    direction = TransactionDirection.DEBIT,
                    paymentRail = PaymentRail.CARD,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = 14_500_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = now,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = now,
                    updatedAt = now,
                )

            // Seed local DB with the existing transaction and unconfigured account
            store.replaceFinanceTransactions(listOf(existingTxn.toFinanceTransactionRecord(existingAccountWithoutConfig)))
            val beforeConfigRestore = db.passbookDao().getAccountsSnapshot().single { it.last4 == "4821" }
            assertEquals(null, beforeConfigRestore.totalCreditLimitPaise)
            assertEquals(null, beforeConfigRestore.billingCycleDay)

            // Now restore a backup containing the exact same transaction (0 new transactions inserted)
            // but WITH totalCreditLimitPaise and billingCycleDay configured.
            val configuredAccount =
                existingAccountWithoutConfig.copy(
                    totalCreditLimitPaise = 22_000_000L,
                    billingCycleDay = 18,
                )
            val insertedCount =
                store.replaceFinanceTransactionsWithSourceLinks(
                    transactions = listOf(existingTxn.toFinanceTransactionRecord(configuredAccount)),
                    resolveSmsProviderId = { null },
                )
            assertEquals(0, insertedCount)

            val afterConfigRestore = db.passbookDao().getAccountsSnapshot().single { it.last4 == "4821" }
            assertEquals(22_000_000L, afterConfigRestore.totalCreditLimitPaise)
            assertEquals(18, afterConfigRestore.billingCycleDay)
        }
}
