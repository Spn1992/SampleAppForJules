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
}
