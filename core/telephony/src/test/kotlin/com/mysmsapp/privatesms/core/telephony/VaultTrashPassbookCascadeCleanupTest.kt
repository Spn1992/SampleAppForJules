package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.VaultTrashTransition
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultTrashPassbookCascadeCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var passbookRepo: OfflinePassbookRepository
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private var currentClockMillis: Long = 1_763_100_000_000L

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
        vaultDao = database.vaultTrashDao()
        passbookRepo = OfflinePassbookRepository(database.passbookDao())
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        stateMachine =
            VaultTrashStateMachine(
                dao = vaultDao,
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { currentClockMillis },
                passbookCleanupHook = PassbookCleanupHook { ids -> passbookRepo.deleteMessagesByIds(ids) },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = vaultDao,
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { currentClockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `lockToVault and purgeVaultMessagesPermanently cascade-delete all Passbook tables`() =
        runTest {
            val sender = "AX-HDFCBK-S"
            val canary = "CANARY-VAULT-9911"
            val body = "INR 2,500.00 debited from HDFC Bank A/c XX4821 $canary"
            val providerId = provider.seedSms(address = sender, body = body)
            reconciler.reconcileWithProvider()
            val meta = vaultDao.findByProviderMessage(MessageProtocol.SMS, providerId)!!
            seedPassbookForSms(providerId = providerId, sender = sender, body = body)

            stateMachine.lockToVault(listOf(meta.messageMetaId))

            assertPassbookCleanForSms(providerId = providerId, sender = sender, canary = canary)

            stateMachine.purgeVaultMessagesPermanently(listOf(meta.messageMetaId))

            assertPassbookCleanForSms(providerId = providerId, sender = sender, canary = canary)
        }

    @Test
    fun `moveToTrash, emptyRecycleBin, and purgeExpiredTrash cascade-delete all Passbook tables`() =
        runTest {
            val sender = "AX-ICICIB-S"
            val canary1 = "CANARY-TRASH-1111"
            val canary2 = "CANARY-TRASH-2222"
            val p1 = provider.seedSms(address = sender, body = "INR 500 debited $canary1")
            val p2 = provider.seedSms(address = sender, body = "INR 600 debited $canary2")
            reconciler.reconcileWithProvider()
            val m1 = vaultDao.findByProviderMessage(MessageProtocol.SMS, p1)!!
            val m2 = vaultDao.findByProviderMessage(MessageProtocol.SMS, p2)!!
            seedPassbookForSms(providerId = p1, sender = sender, body = "INR 500 debited $canary1")
            seedPassbookForSms(providerId = p2, sender = sender, body = "INR 600 debited $canary2")

            stateMachine.moveToTrash(listOf(m1.messageMetaId, m2.messageMetaId))
            assertPassbookCleanForSms(providerId = p1, sender = sender, canary = canary1)
            assertPassbookCleanForSms(providerId = p2, sender = sender, canary = canary2)

            // Re-seed legacy Passbook rows directly to prove permanent purge also cleans up
            database.passbookDao().upsertSmsMessages(
                listOf(
                    com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity(
                        smsId = "sms:$p1",
                        senderAddress = sender,
                        previewBody = "Legacy $canary1",
                        timestampEpochMillis = currentClockMillis,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = currentClockMillis,
                        updatedAt = currentClockMillis,
                    ),
                    com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity(
                        smsId = "sms:$p2",
                        senderAddress = sender,
                        previewBody = "Legacy $canary2",
                        timestampEpochMillis = currentClockMillis,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = currentClockMillis,
                        updatedAt = currentClockMillis,
                    ),
                ),
            )

            assertEquals(1, stateMachine.emptyRecycleBin(listOf(m1.messageMetaId)))
            assertTrue(passbookRepo.getAllMessagesSnapshot().none { it.smsId == "sms:$p1" })

            currentClockMillis += VaultTrashTransition.RECYCLE_BIN_RETENTION_MILLIS + 1_000L
            assertEquals(1, stateMachine.purgeExpiredTrash(currentClockMillis))
            assertTrue(passbookRepo.getAllMessagesSnapshot().none { it.smsId == "sms:$p2" })
        }

    @Test
    fun `provider delete failure rolls back cleanly without deleting Passbook rows`() =
        runTest {
            val sender = "AX-HDFCBK-S"
            val body = "INR 999 debited KEEP-ON-ROLLBACK"
            val providerId = provider.seedSms(address = sender, body = body)
            reconciler.reconcileWithProvider()
            val meta = vaultDao.findByProviderMessage(MessageProtocol.SMS, providerId)!!
            seedPassbookForSms(providerId = providerId, sender = sender, body = body)

            provider.failDeletes = true
            assertThrows(VaultTrashTransitionException::class.java) {
                kotlinx.coroutines.runBlocking {
                    stateMachine.lockToVault(listOf(meta.messageMetaId))
                }
            }
            provider.failDeletes = false

            assertEquals(MessageStorageState.PROVIDER_BACKED, vaultDao.getMessageMetaById(meta.messageMetaId)?.storageState)
            assertEquals(1, passbookRepo.getAllMessagesSnapshot().count { it.smsId == "sms:$providerId" })
            assertEquals(1, passbookRepo.getTransactionsSnapshot().count { it.sourceSmsId == "sms:$providerId" })
        }

    @Test
    fun `unvaultToInbox allows clean re-ingestion into Passbook without stale rows`() =
        runTest {
            val sender = "AX-HDFCBK-S"
            val body = "INR 1,200 debited RESTORE-ME"
            val oldProviderId = provider.seedSms(address = sender, body = body)
            reconciler.reconcileWithProvider()
            val meta = vaultDao.findByProviderMessage(MessageProtocol.SMS, oldProviderId)!!
            seedPassbookForSms(providerId = oldProviderId, sender = sender, body = body)

            stateMachine.lockToVault(listOf(meta.messageMetaId))
            assertTrue(passbookRepo.getAllMessagesSnapshot().isEmpty())

            val restored = stateMachine.unvaultToInbox(listOf(meta.messageMetaId)).single()
            val newProviderId = restored.providerMessageId!!
            seedPassbookForSms(providerId = newProviderId, sender = sender, body = body)

            val allMessages = passbookRepo.getAllMessagesSnapshot()
            assertEquals(listOf("sms:$newProviderId"), allMessages.map { it.smsId })
            assertEquals(1, passbookRepo.getTransactionsSnapshot().size)
        }

    private suspend fun assertPassbookCleanForSms(
        providerId: Long,
        sender: String,
        canary: String,
    ) {
        val smsId = "sms:$providerId"
        assertTrue(passbookRepo.observeMessagesBySender(sender).first().none { it.body.contains(canary) })
        assertTrue(passbookRepo.searchMessages(canary).first().none { it.body.contains(canary) })
        assertTrue(passbookRepo.getAllMessagesSnapshot().none { it.smsId == smsId || it.body.contains(canary) })
        assertTrue(passbookRepo.getTransactionsSnapshot().none { it.sourceSmsId == smsId })
        assertTrue(passbookRepo.observeReminders().first().none { it.sourceSmsId == smsId })
        assertTrue(database.passbookDao().getOverridesSnapshot().none { it.transactionId == "txn_$providerId" })
    }

    private suspend fun seedPassbookForSms(
        providerId: Long,
        sender: String,
        body: String,
    ) {
        val smsId = "sms:$providerId"
        val accountId = "bank_hdfc_4821_$providerId"
        val txnId = "txn_$providerId"
        val sms = PassbookSmsRecord(smsId, sender, body, currentClockMillis, category = "TRANSACTIONS")
        val account =
            FinancialAccountRef(
                accountId = accountId,
                institution = "HDFC Bank",
                displayName = "HDFC Bank ··4821",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4821",
                reportedBalancePaise = 4_200_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = currentClockMillis,
                lastSmsId = smsId,
            )
        val txn =
            FinancialTransaction(
                id = txnId,
                sourceSmsId = smsId,
                accountId = accountId,
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4821",
                state = FinancialTransactionState.POSTED_EXPENSE,
                mandateStatus = MandateLifecycleStatus.NONE,
                merchantRaw = "Swiggy",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 250_000L,
                occurredAtEpochMillis = currentClockMillis,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        val reminder =
            SmartReminderItem(
                reminderId = "rem_$providerId",
                sourceSmsId = smsId,
                linkedTransactionId = txnId,
                title = "Swiggy",
                provider = "HDFC Bank ··4821",
                amountPaise = 250_000L,
                dueAtEpochMillis = currentClockMillis + 86_400_000L,
                umnOrMandateRef = null,
                accountLast4 = "4821",
                state = ReminderLifecycleState.ACTIVE,
            )
        val summary = buildPassbookSummary(account, txn, reminder)
        passbookRepo.persistComputedLedger(listOf(sms), summary, nowMillis = currentClockMillis)
        passbookRepo.saveUserOverride(txnId, FinancialTransactionState.POSTED_EXPENSE, "Swiggy", currentClockMillis)
    }

    private fun buildPassbookSummary(
        account: FinancialAccountRef,
        txn: FinancialTransaction,
        reminder: SmartReminderItem,
    ): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 250_000L,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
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
            syncedReminders = listOf(reminder),
            spendChartBuckets = emptyList(),
        )
}
