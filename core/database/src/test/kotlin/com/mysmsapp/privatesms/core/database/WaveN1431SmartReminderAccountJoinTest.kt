package com.mysmsapp.privatesms.core.database

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1431SmartReminderAccountJoinTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `observeRemindersWithAccount joins accountId preserves null accountId and orders by dueAtEpochMillis ASC`() =
        runBlocking {
            val now = 1_800_000_000_000L
            val dao = database.passbookDao()

            dao.upsertSmsMessages(
                listOf(
                    sampleSms(smsId = "sms-txn-visible", now = now),
                    sampleSms(smsId = "sms-txn-hidden", now = now),
                ),
            )
            dao.upsertTransactions(
                listOf(
                    sampleTransaction(id = "txn-visible", accountId = "acct-visible", now = now),
                    sampleTransaction(id = "txn-hidden", accountId = "acct-hidden", now = now),
                ),
            )
            dao.upsertReminders(
                listOf(
                    sampleReminder(
                        reminderId = "rem-late",
                        linkedTransactionId = "txn-hidden",
                        dueAtEpochMillis = now + 300_000L,
                        now = now,
                    ),
                    sampleReminder(
                        reminderId = "rem-orphan",
                        linkedTransactionId = "txn-missing",
                        dueAtEpochMillis = now + 100_000L,
                        now = now,
                    ),
                    sampleReminder(
                        reminderId = "rem-early",
                        linkedTransactionId = "txn-visible",
                        dueAtEpochMillis = now + 200_000L,
                        now = now,
                    ),
                ),
            )

            val projections = dao.observeRemindersWithAccount().first()

            assertEquals(listOf("rem-orphan", "rem-early", "rem-late"), projections.map { it.reminder.reminderId })
            assertNull(projections[0].accountId)
            assertEquals("acct-visible", projections[1].accountId)
            assertEquals("acct-hidden", projections[2].accountId)
        }

    @Test
    fun `observeRemindersWithAccount query plan avoids temp B-tree sort`() {
        val sqliteDb = database.openHelper.readableDatabase
        val query =
            """
            EXPLAIN QUERY PLAN
            SELECT sr.*, ft.accountId AS accountId
            FROM smart_reminders AS sr
            LEFT JOIN financial_transactions AS ft
              ON ft.id = sr.linkedTransactionId
            ORDER BY sr.dueAtEpochMillis ASC
            """.trimIndent()
        val planLines =
            sqliteDb.query(query).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.getString(cursor.columnCount - 1))
                    }
                }
            }
        val planSummary = planLines.joinToString(" | ")
        assertFalse(
            "observeRemindersWithAccount must not use temp B-tree sort: $planSummary",
            planSummary.contains("USE TEMP B-TREE FOR ORDER BY", ignoreCase = true),
        )
    }

    private fun sampleSms(
        smsId: String,
        now: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = "AD-HDFCBK",
            previewBody = "AutoPay mandate scheduled",
            timestampEpochMillis = now,
            simSlot = 0,
            category = "FINANCE",
            createdAt = now,
            updatedAt = now,
        )

    private fun sampleTransaction(
        id: String,
        accountId: String,
        now: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = "sms-$id",
            pairedSourceSmsId = null,
            accountId = accountId,
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            counterpartyLast4 = null,
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = "UMN-$id",
            rrn = null,
            merchantRaw = "Netflix",
            merchantNormalized = "netflix",
            merchantDisplayName = "Netflix",
            amountPaise = 64_900L,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = now + 86_400_000L,
            occurredAtEpochMillis = now,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = now,
            updatedAt = now,
        )

    private fun sampleReminder(
        reminderId: String,
        linkedTransactionId: String,
        dueAtEpochMillis: Long,
        now: Long,
    ): SmartReminderEntity =
        SmartReminderEntity(
            reminderId = reminderId,
            sourceSmsId = "sms-$reminderId",
            linkedTransactionId = linkedTransactionId,
            title = "AutoPay $reminderId",
            provider = "Netflix",
            amountPaise = 64_900L,
            dueAtEpochMillis = dueAtEpochMillis,
            umnOrMandateRef = "UMN-$reminderId",
            accountLast4 = "4821",
            state = ReminderLifecycleState.ACTIVE,
            createdAt = now,
            updatedAt = now,
        )
}
