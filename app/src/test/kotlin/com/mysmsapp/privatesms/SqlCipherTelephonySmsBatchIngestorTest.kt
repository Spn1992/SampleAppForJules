package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SqlCipherTelephonySmsBatchIngestorTest {
    private lateinit var passbookDb: PrivateSmsDatabase
    private lateinit var countingDao: CountingPassbookDao
    private lateinit var spyLedgerEngine: RecordingPassbookLedgerEngine
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        passbookDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        countingDao = CountingPassbookDao(passbookDb.passbookDao())
        spyLedgerEngine = RecordingPassbookLedgerEngine()
        offlinePassbookRepository = OfflinePassbookRepository(countingDao)
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository =
                    ScopedInboxRepository(
                        database = passbookDb,
                        passbookRepository = offlinePassbookRepository,
                    ),
                offlinePassbookRepository = offlinePassbookRepository,
                ledgerEngine = spyLedgerEngine,
            )
    }

    @After
    fun tearDown() {
        passbookDb.close()
    }

    @Test
    fun `ingestBatch upserts sms_message_meta once per batch with simSlot and finalizePassbookSnapshot gates financial-eligible rows`() =
        runTest {
            val nowMs = 1_763_100_000_000L

            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:fin-1",
                        threadId = 20L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                                "UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
                        timestampEpochMs = nowMs - 10_000L,
                        formattedTime = "Now",
                        simSlot = 1,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:personal-1",
                        threadId = 21L,
                        senderAddress = "+919876543210",
                        body = "See you at dinner tonight!",
                        timestampEpochMs = nowMs - 20_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:phish-1",
                        threadId = 22L,
                        senderAddress = "JD-FAKEBK-P",
                        body = "URGENT: Your bank KYC expired! Verify at bit.ly/kyc-now or INR 5000 debited.",
                        timestampEpochMs = nowMs - 30_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )

            // Single sms_message_meta upsert for the entire batch (no duplicate upsertSmsMessages call)
            assertEquals(1, countingDao.smsMetaBatchWriteCount.get())
            assertEquals(1, offlinePassbookRepository.getSmsById("sms:fin-1")?.simSlot)
            assertEquals(0, offlinePassbookRepository.getSmsById("sms:personal-1")?.simSlot)

            ingestor.finalizePassbookSnapshot()

            // finalizePassbookSnapshot writes zero sms_message_meta rows and invokes processCorpus
            // with alreadyGated = true on only the financial-eligible row.
            assertEquals(1, countingDao.smsMetaBatchWriteCount.get())
            assertEquals(1, spyLedgerEngine.calls.size)
            val call = spyLedgerEngine.calls.single()
            assertTrue("finalizePassbookSnapshot must call processCorpus with alreadyGated = true", call.alreadyGated)
            assertEquals(listOf("sms:fin-1"), call.messageIds)
            assertEquals(1, passbookDb.passbookDao().getTransactionsSnapshot().size)
        }

    @Test
    fun `non-financial SMS skips Passbook recomputation while financial SMS and financial deletions recompute derived tables`() =
        runTest {
            val nowMs = 1_763_100_000_000L

            // 1. Ingest personal non-financial SMS -> finalizePassbookSnapshot should skip recompute
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:1",
                        threadId = 10L,
                        senderAddress = "+919876543210",
                        body = "Hey, are we still on for lunch?",
                        timestampEpochMs = nowMs - 20_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, offlinePassbookRepository.getAllMessagesSnapshot().size)
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())

            // 2. Ingest financial SMS -> marks Passbook dirty and populates transactions + accounts
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:2",
                        threadId = 20L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                                "UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
                        timestampEpochMs = nowMs - 10_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, passbookDb.passbookDao().getTransactionsSnapshot().size)
            assertEquals(1, passbookDb.passbookDao().getAccountsSnapshot().size)

            // 3. Reconcile external deletion of sms:2 -> clears transactions & orphaned accounts
            val pruned =
                ingestor.reconcileDeletedTelephonyIds(pageSize = 250) { chunk ->
                    chunk.filter { it == "sms:1" }.toSet()
                }
            assertEquals(1, pruned)
            ingestor.finalizePassbookSnapshot()

            assertEquals(listOf("sms:1"), offlinePassbookRepository.getAllMessagesSnapshot().map { it.smsId })
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getRemindersSnapshot().isEmpty())
        }

    @Test
    fun `vault lock and permanent purge leave zero Passbook leakage and suppress re-ingestion on sync`() =
        runTest {
            val nowMs = 1_763_100_000_000L
            val sender = "AX-HDFCBK-S"
            val canaryMarker = "CANARY-E2E-7741"
            val body = "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. UPI Ref 634011223344. $canaryMarker"
            val providerId = 420L
            val threadId = 88L
            val vaultDao = passbookDb.vaultTrashDao()
            val provider = SingleSmsMemoryProvider(providerId, threadId, sender, body, nowMs)
            val tempDir =
                java.nio.file.Files
                    .createTempDirectory("vault_e2e_test")
                    .toFile()
            try {
                val crypto =
                    com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto(
                        tempDir,
                        com.mysmsapp.privatesms.core.security
                            .EphemeralAesGcmKeyWrapper(),
                    )
                val stateMachine =
                    com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine(
                        dao = vaultDao,
                        providerGateway = provider,
                        attachmentCrypto = crypto,
                        passbookCleanupHook = { ids -> offlinePassbookRepository.deleteMessagesByIds(ids) },
                    )
                val reconciler =
                    com.mysmsapp.privatesms.core.telephony
                        .TelephonySyncReconciler(vaultDao, provider, stateMachine)

                reconciler.reconcileWithProvider()
                val meta = vaultDao.findByProviderMessage(com.mysmsapp.privatesms.core.model.MessageProtocol.SMS, providerId)!!
                val ingestedMsg = IngestedTelephonyMessage("sms:$providerId", threadId, sender, body, nowMs, "11 Dec", 0, false)
                ingestor.ingestBatch(listOf(ingestedMsg))
                ingestor.finalizePassbookSnapshot()
                assertEquals(1, offlinePassbookRepository.getTransactionsSnapshot().size)

                stateMachine.lockToVault(listOf(meta.messageMetaId))
                assertTrue(offlinePassbookRepository.observeMessagesBySender(sender).first().none { it.body.contains(canaryMarker) })
                assertTrue(offlinePassbookRepository.searchMessages(canaryMarker).first().none { it.body.contains(canaryMarker) })
                assertTrue(offlinePassbookRepository.getTransactionsSnapshot().none { it.sourceSmsId == "sms:$providerId" })

                ingestor.ingestBatch(listOf(ingestedMsg))
                ingestor.finalizePassbookSnapshot()
                assertTrue(offlinePassbookRepository.getAllMessagesSnapshot().none { it.body.contains(canaryMarker) })

                stateMachine.purgeVaultMessagesPermanently(listOf(meta.messageMetaId))
                assertTrue(offlinePassbookRepository.getAllMessagesSnapshot().none { it.body.contains(canaryMarker) })
                assertTrue(offlinePassbookRepository.getTransactionsSnapshot().none { it.sourceSmsId == "sms:$providerId" })
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `ingestBatch extracts high-confidence ACTIVE and medium-confidence SUGGESTED reminders while skipping TRAI -P`() =
        runTest {
            val (indexStore, coordinator) = buildReminderTestCoordinator()
            val smartIngestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = ScopedInboxRepository(database = passbookDb, passbookRepository = offlinePassbookRepository),
                    offlinePassbookRepository = offlinePassbookRepository,
                    ledgerEngine = spyLedgerEngine,
                    scheduleCoordinator = coordinator,
                )
            val anchorMs =
                java.time.LocalDate
                    .of(2026, 12, 10)
                    .atTime(10, 0)
                    .atZone(java.time.ZoneId.of("Asia/Kolkata"))
                    .toInstant()
                    .toEpochMilli()

            smartIngestor.ingestBatch(sampleSmartReminderBatch(anchorMs))

            val allReminders = passbookDb.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(2, allReminders.size)

            val activeTrain = allReminders.first { it.reminder.sourceMessageId == 501L }
            assertEquals(com.mysmsapp.privatesms.core.model.ReminderStatus.ACTIVE.name, activeTrain.reminder.status)
            assertTrue(activeTrain.schedules.size >= 2)

            val suggestedFlight = allReminders.first { it.reminder.sourceMessageId == 502L }
            assertEquals(com.mysmsapp.privatesms.core.model.ReminderStatus.SUGGESTED.name, suggestedFlight.reminder.status)
            assertTrue("TRAI -P promotional SMS must never create a reminder", allReminders.none { it.reminder.sourceMessageId == 503L })

            val entriesBeforeConfirm = indexStore.readEntries()
            assertEquals(activeTrain.schedules.size, entriesBeforeConfirm.size)

            coordinator.confirmSuggestedReminder(suggestedFlight.reminder.reminderId, nowEpochMillis = anchorMs)
            val confirmed = passbookDb.reminderScheduleDao().getReminderWithSchedules(suggestedFlight.reminder.reminderId)!!
            assertEquals(com.mysmsapp.privatesms.core.model.ReminderStatus.ACTIVE.name, confirmed.reminder.status)
            assertTrue(indexStore.readEntries().size > entriesBeforeConfirm.size)
        }

    private fun buildReminderTestCoordinator(): Pair<
        com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore,
        com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator,
    > {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wrappingKey =
            javax.crypto.KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        val indexStore =
            com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): javax.crypto.SecretKey = wrappingKey
                    },
            )
        val coordinator =
            com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper =
                    com.mysmsapp.privatesms.core.notifications
                        .ScheduleNotificationHelper(context),
                exactAlarmCapability =
                    object : com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability {
                        override fun canScheduleExactAlarms(): Boolean = true

                        override fun createRequestExactAlarmIntent(): android.content.Intent = android.content.Intent()
                    },
                userUnlockedChecker =
                    object : com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = javax.inject.Provider { passbookDb.reminderScheduleDao() },
                ledgerDaoProvider = javax.inject.Provider { passbookDb.scheduledMessageLedgerDao() },
                radioDispatcherProvider = javax.inject.Provider { error("Not used in reminder test") },
            )
        return indexStore to coordinator
    }

    private fun sampleSmartReminderBatch(anchorMs: Long): List<IngestedTelephonyMessage> =
        listOf(
            IngestedTelephonyMessage(
                smsId = "sms:501",
                threadId = 51L,
                senderAddress = "AD-IRCTCi-T",
                body =
                    "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express from Mumbai to Ahmedabad " +
                        "DOJ 16-Dec-2026 06:20 Coach C4 Seat 21 Confirmed.",
                timestampEpochMs = anchorMs,
                formattedTime = "10 Dec",
                simSlot = 0,
                isMms = false,
            ),
            IngestedTelephonyMessage(
                smsId = "sms:502",
                threadId = 52L,
                senderAddress = "AX-AIRIND-S",
                body = "Air India flight update for your BOM to DEL travel on 20 Dec 2026 at 09:30 AM.",
                timestampEpochMs = anchorMs,
                formattedTime = "10 Dec",
                simSlot = 0,
                isMms = false,
            ),
            IngestedTelephonyMessage(
                smsId = "sms:503",
                threadId = 53L,
                senderAddress = "GJ-PROMO-P",
                body = "BESCOM Electricity Bill Rs 1,840 due on 15-Dec-2026 - get 10% cashback!",
                timestampEpochMs = anchorMs,
                formattedTime = "10 Dec",
                simSlot = 0,
                isMms = false,
            ),
        )

    private class SingleSmsMemoryProvider(
        private val providerId: Long,
        private val threadId: Long,
        private val sender: String,
        private val body: String,
        private val timestamp: Long,
    ) : com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway {
        private var present = true

        private fun envelope() =
            com.mysmsapp.privatesms.core.model.SmsEnvelope(
                originalProviderId = providerId,
                originalThreadId = threadId,
                address = sender,
                body = body,
                dateMillis = timestamp,
                dateSentMillis = timestamp,
                smsType = 1,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = 0,
                replyPathPresent = false,
                locked = false,
                subId = 0,
                errorCode = 0,
                creator = null,
                person = null,
            )

        override fun readSmsEnvelope(providerSmsId: Long) = if (present && providerSmsId == providerId) envelope() else null

        override fun readMmsRecord(providerPduId: Long) = null

        override fun openMmsPartInputStream(partId: Long) = throw UnsupportedOperationException()

        override fun listAllSmsEnvelopes() = if (present) listOf(envelope()) else emptyList()

        override fun listAllMmsRecords() = emptyList<com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord>()

        override fun deleteSms(providerSmsId: Long): Boolean {
            if (!present || providerSmsId != providerId) return false
            present = false
            return true
        }

        override fun deleteMms(providerPduId: Long) = false

        override fun insertSms(envelope: com.mysmsapp.privatesms.core.model.SmsEnvelope) =
            com.mysmsapp.privatesms.core.telephony
                .InsertedProviderMessage(providerId, threadId, "content://sms/$providerId")

        override fun insertMms(
            envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
            writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, java.io.OutputStream) -> Unit,
        ) = throw UnsupportedOperationException()

        override fun canonicalUri(
            protocol: com.mysmsapp.privatesms.core.model.MessageProtocol,
            providerId: Long,
        ) = "content://sms/$providerId"
    }

    private data class ProcessCorpusInvocation(
        val messageIds: List<String>,
        val alreadyGated: Boolean,
    )

    private class RecordingPassbookLedgerEngine : PassbookLedgerEngine() {
        val calls = mutableListOf<ProcessCorpusInvocation>()

        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
        ): MonthlyPassbookSummary {
            calls.add(
                ProcessCorpusInvocation(
                    messageIds = messages.map { it.smsId },
                    alreadyGated = alreadyGated,
                ),
            )
            return super.processCorpus(
                messages = messages,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
                alreadyGated = alreadyGated,
            )
        }
    }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val smsMetaBatchWriteCount = AtomicInteger(0)

        override suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>) {
            if (messages.isNotEmpty()) {
                smsMetaBatchWriteCount.incrementAndGet()
            }
            delegate.upsertSmsMessages(messages)
        }

        override suspend fun replaceDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
        ) {
            if (messages.isNotEmpty()) {
                smsMetaBatchWriteCount.incrementAndGet()
            }
            delegate.replaceDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
            )
        }
    }
}
