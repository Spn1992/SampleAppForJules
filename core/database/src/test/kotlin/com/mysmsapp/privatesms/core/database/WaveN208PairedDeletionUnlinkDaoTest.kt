package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveN208PairedDeletionUnlinkDaoTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var passbookDao: PassbookDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookDao = database.passbookDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `deleteMessagesAndDerivedByIds on paired credit unlinks surviving debit and preserves overrides and reminders`() =
        runTest {
            val now = 1_764_000_000_000L
            seedMessagesAndAccounts(now, listOf("sms:101", "sms:102", "sms:201", "sms:202"))

            val nonOverriddenDebit =
                pairedBankDebitEntity(
                    id = "txn-non-overridden",
                    sourceSmsId = "sms:101",
                    pairedSourceSmsId = "sms:102",
                    userOverridden = false,
                    now = now,
                )
            val overriddenDebit =
                pairedBankDebitEntity(
                    id = "txn-overridden",
                    sourceSmsId = "sms:201",
                    pairedSourceSmsId = "sms:202",
                    userOverridden = true,
                    now = now,
                )
            passbookDao.upsertTransactions(listOf(nonOverriddenDebit, overriddenDebit))
            passbookDao.upsertUserOverride(
                UserTransactionOverrideEntity(
                    transactionId = overriddenDebit.id,
                    overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                    overriddenMerchantName = "Keep Transfer",
                    updatedAtEpochMillis = now,
                ),
            )
            passbookDao.upsertReminders(
                listOf(
                    SmartReminderEntity(
                        reminderId = "rem-1",
                        sourceSmsId = "sms:101",
                        linkedTransactionId = nonOverriddenDebit.id,
                        title = "Reminder",
                        provider = "HDFC Bank",
                        amountPaise = 150_000L,
                        dueAtEpochMillis = now + 86_400_000L,
                        umnOrMandateRef = null,
                        accountLast4 = "1234",
                        state = ReminderLifecycleState.ACTIVE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )

            passbookDao.deleteMessagesAndDerivedByIds(listOf("sms:102", "sms:202"))

            val survivingNonOverridden = passbookDao.getTransactionById(nonOverriddenDebit.id)
            assertNotNull("Surviving non-overridden debit must not be deleted", survivingNonOverridden)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, survivingNonOverridden!!.state)
            assertEquals(TransactionDirection.DEBIT, survivingNonOverridden.direction)
            assertNull(survivingNonOverridden.pairedSourceSmsId)
            assertNull(survivingNonOverridden.counterpartyAccountId)
            assertNull(survivingNonOverridden.counterpartyLast4)

            val survivingOverridden = passbookDao.getTransactionById(overriddenDebit.id)
            assertNotNull("Surviving overridden debit must not be deleted", survivingOverridden)
            assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, survivingOverridden!!.state)
            assertEquals(TransactionDirection.NEUTRAL, survivingOverridden.direction)
            assertNull(survivingOverridden.pairedSourceSmsId)
            assertNull(survivingOverridden.counterpartyAccountId)
            assertNull(survivingOverridden.counterpartyLast4)

            assertEquals(1, passbookDao.countOverrides())
            assertEquals(1, passbookDao.countReminders())
            assertNull(passbookDao.getSmsById("sms:102"))
            assertNull(passbookDao.getSmsById("sms:202"))
            assertNotNull(passbookDao.getSmsById("sms:101"))
            assertNotNull(passbookDao.getSmsById("sms:201"))
        }

    @Test
    fun `deleteMessagesAndDerivedWithoutOrphanCleanup unlinks surviving debit without deleting it`() =
        runTest {
            val now = 1_764_000_000_000L
            seedMessagesAndAccounts(now, listOf("sms:301", "sms:302"))
            val debit =
                pairedBankDebitEntity(
                    id = "txn-without-orphan",
                    sourceSmsId = "sms:301",
                    pairedSourceSmsId = "sms:302",
                    userOverridden = false,
                    now = now,
                )
            passbookDao.upsertTransactions(listOf(debit))

            passbookDao.deleteMessagesAndDerivedWithoutOrphanCleanup(listOf("sms:302"))

            val surviving = passbookDao.getTransactionById(debit.id)
            assertNotNull(surviving)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, surviving!!.state)
            assertEquals(TransactionDirection.DEBIT, surviving.direction)
            assertNull(surviving.pairedSourceSmsId)
            assertNull(surviving.counterpartyAccountId)
            assertNull(surviving.counterpartyLast4)
        }

    @Test
    @Suppress("LongMethod")
    fun `suppression pruning and sync filtering unlink surviving debit when paired credit is vaulted`() =
        runTest {
            val now = 1_764_000_000_000L
            seedMessagesAndAccounts(now, listOf("sms:401", "sms:402"))
            val debit =
                pairedBankDebitEntity(
                    id = "txn-vault-pair",
                    sourceSmsId = "sms:401",
                    pairedSourceSmsId = "sms:402",
                    userOverridden = false,
                    now = now,
                )
            passbookDao.upsertTransactions(listOf(debit))

            val metaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 402L,
                        address = "VM-SBIINB-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = now,
                        isRead = true,
                        displayTitle = "VM-SBIINB-T",
                        previewSummary = "Vaulted credit",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 402L,
                    suppressedProviderUri = "content://sms/402",
                    envelopeFingerprint = "fp-402",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )

            passbookDao.pruneHiddenSuppressedMessages()

            val afterPrune = passbookDao.getTransactionById(debit.id)
            assertNotNull("Vaulting paired credit must keep surviving debit", afterPrune)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, afterPrune!!.state)
            assertEquals(TransactionDirection.DEBIT, afterPrune.direction)
            assertNull(afterPrune.pairedSourceSmsId)

            // Syncing delta with stale pairedSourceSmsId pointing to vaulted credit must keep and unlink it
            passbookDao.syncDerivedDelta(
                transactions = listOf(debit),
                pruneHiddenSuppressed = true,
            )
            val afterDelta = passbookDao.getTransactionById(debit.id)
            assertNotNull(afterDelta)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, afterDelta!!.state)
            assertEquals(TransactionDirection.DEBIT, afterDelta.direction)
            assertNull(afterDelta.pairedSourceSmsId)
        }

    private suspend fun seedMessagesAndAccounts(
        now: Long,
        smsIds: List<String>,
    ) {
        passbookDao.upsertSmsMessages(
            smsIds.mapIndexed { idx, smsId ->
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "Body $smsId",
                    timestampEpochMillis = now + idx * 1_000L,
                    simSlot = 0,
                    category = "TRANSACTIONS",
                    createdAt = now,
                    updatedAt = now,
                )
            },
        )
        passbookDao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "bank:hdfc:1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank XX1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 5_000_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = now,
                    lastSmsId = smsIds.first(),
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }

    private fun pairedBankDebitEntity(
        id: String,
        sourceSmsId: String,
        pairedSourceSmsId: String,
        userOverridden: Boolean,
        now: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = sourceSmsId,
            pairedSourceSmsId = pairedSourceSmsId,
            accountId = "bank:hdfc:1234",
            counterpartyAccountId = "bank:sbi:5678",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = "5678",
            state = FinancialTransactionState.INTERNAL_TRANSFER,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = "631500112233",
            merchantRaw = "SBI Self",
            merchantNormalized = "sbi self",
            merchantDisplayName = "SBI Self",
            amountPaise = 150_000L,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = now,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.NEUTRAL,
            reportedBalanceAfterPaise = 5_000_000L,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = userOverridden,
            createdAt = now,
            updatedAt = now,
            currencyCode = "INR",
        )
}
