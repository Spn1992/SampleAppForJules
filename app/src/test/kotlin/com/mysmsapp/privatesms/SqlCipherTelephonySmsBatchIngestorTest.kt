package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@Suppress("LargeClass")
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
    fun `reconcileDeletedTelephonyIdsDetailed sweeps bounded pages with resuming cursor and returns pruned IDs`() =
        runTest {
            val nowMs = System.currentTimeMillis()
            val boundedIngestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository =
                        ScopedInboxRepository(
                            database = passbookDb,
                            passbookRepository = offlinePassbookRepository,
                        ),
                    offlinePassbookRepository = offlinePassbookRepository,
                    pruneReconcileIntervalMs = 0L,
                    maxPrunePagesPerPass = 1,
                )
            boundedIngestor.ingestBatch(
                (1..4).map { i ->
                    IngestedTelephonyMessage(
                        smsId = "sms:0$i",
                        threadId = i.toLong(),
                        senderAddress = "+91980000000$i",
                        body = "Hello $i",
                        timestampEpochMs = nowMs - (10 - i) * 1000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    )
                },
            )

            // Pass 1 (pageSize=2, maxPrunePagesPerPass=1): probes sms:01, sms:02 and prunes sms:02
            val pass1Chunks = mutableListOf<List<String>>()
            val pass1 =
                boundedIngestor.reconcileDeletedTelephonyIdsDetailed(pageSize = 2) { chunk ->
                    pass1Chunks += chunk
                    chunk.filterNot { it == "sms:02" }.toSet()
                }
            assertEquals(listOf(listOf("sms:01", "sms:02")), pass1Chunks)
            assertEquals(1, pass1.prunedCount)
            assertEquals(setOf("sms:02"), pass1.prunedIds)

            // Pass 2 resumes after sms:02 -> probes sms:03, sms:04 and prunes sms:04
            val pass2Chunks = mutableListOf<List<String>>()
            val pass2 =
                boundedIngestor.reconcileDeletedTelephonyIdsDetailed(pageSize = 2) { chunk ->
                    pass2Chunks += chunk
                    chunk.filterNot { it == "sms:04" }.toSet()
                }
            assertEquals(listOf(listOf("sms:03", "sms:04")), pass2Chunks)
            assertEquals(1, pass2.prunedCount)
            assertEquals(setOf("sms:04"), pass2.prunedIds)

            // Pass 3 reaches end -> resets cursor to ""
            val pass3 =
                boundedIngestor.reconcileDeletedTelephonyIdsDetailed(pageSize = 2) { chunk -> chunk.toSet() }
            assertEquals(0, pass3.prunedCount)

            // Pass 4 starts again from beginning (sms:01, sms:03)
            val pass4Chunks = mutableListOf<List<String>>()
            boundedIngestor.reconcileDeletedTelephonyIdsDetailed(pageSize = 2) { chunk ->
                pass4Chunks += chunk
                chunk.toSet()
            }
            assertEquals(listOf(listOf("sms:01", "sms:03")), pass4Chunks)
        }

    @Test
    @Suppress("LongMethod")
    fun `isEligibleForSmartCardExtraction exempts saved contacts from KEYWORD rules while blocking unsaved and explicit SENDER matches`() =
        runTest {
            val nowMs = 1_763_100_000_000L
            passbookDb.blockRuleDao().upsertRulesInTransaction(
                listOf(
                    BlockRuleEntity(
                        ruleId = "blk-kw-loan",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "instant loan",
                        normalizedPattern = "instant loan",
                        createdAtEpochMillis = nowMs,
                        updatedAtEpochMillis = nowMs,
                    ),
                    BlockRuleEntity(
                        ruleId = "blk-sender-saved",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+919876543299",
                        normalizedPattern = "+919876543299",
                        createdAtEpochMillis = nowMs,
                        updatedAtEpochMillis = nowMs,
                    ),
                ),
            )
            val matcher = BlockRuleMatcher(passbookDb.blockRuleDao(), passbookDb.trustedSenderDao())
            val snapshot = matcher.loadCompiledSnapshot()
            val scopedInbox =
                ScopedInboxRepository(
                    database = passbookDb,
                    passbookRepository = offlinePassbookRepository,
                )
            val testIngestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = scopedInbox,
                    offlinePassbookRepository = offlinePassbookRepository,
                    ledgerEngine = spyLedgerEngine,
                    blockRuleMatcher = matcher,
                )

            val evaluated =
                scopedInbox.evaluateAndPersistBatch(
                    messages =
                        listOf(
                            IncomingSms(
                                messageId = "sms:saved-exempt",
                                sender = "+919876543210",
                                body = "Reminder: instant loan EMI due tomorrow.",
                                timestampEpochMs = nowMs - 3_000L,
                                formattedTime = "Now",
                                isSavedContact = true,
                            ),
                            IncomingSms(
                                messageId = "sms:unsaved-blocked",
                                sender = "+919800000001",
                                body = "Reminder: instant loan EMI due tomorrow.",
                                timestampEpochMs = nowMs - 2_000L,
                                formattedTime = "Now",
                                isSavedContact = false,
                            ),
                            IncomingSms(
                                messageId = "sms:saved-explicit-sender",
                                sender = "+919876543299",
                                body = "Reminder: bill due tomorrow.",
                                timestampEpochMs = nowMs - 1_000L,
                                formattedTime = "Now",
                                isSavedContact = true,
                            ),
                        ),
                    nowEpochMs = nowMs,
                    persistDerivedLedger = false,
                )
            val byId = evaluated.associateBy { it.sms.messageId }

            assertTrue(testIngestor.isEligibleForSmartCardExtraction(byId.getValue("sms:saved-exempt"), snapshot))
            assertFalse(testIngestor.isEligibleForSmartCardExtraction(byId.getValue("sms:unsaved-blocked"), snapshot))
            assertFalse(testIngestor.isEligibleForSmartCardExtraction(byId.getValue("sms:saved-explicit-sender"), snapshot))
        }

    @Test
    @Suppress("LongMethod")
    fun `incremental sync uses indexed candidate lookups and syncDerivedDelta matching full rebuild without full corpus reload`() =
        runTest {
            val baseTime = 1_793_500_000_000L // Nov 2026
            val hourMs = 60L * 60L * 1000L
            val initialBatch =
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-1",
                        threadId = 101L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 1,200.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                                "UPI Ref 634011220001. Avl Bal: INR 50,000.00.",
                        timestampEpochMs = baseTime,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-2",
                        threadId = 102L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 199.00 will be debited from HDFC Bank A/c XX4821 on 02-Nov-2026 " +
                                "for Spotify India AutoPay mandate. UMN: sp123@hdfcbank.",
                        timestampEpochMs = baseTime + hourMs,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-3",
                        threadId = 103L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 02-Nov-2026 " +
                                "for Netflix AutoPay mandate. UMN: nf456@hdfcbank.",
                        timestampEpochMs = baseTime + 2 * hourMs,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-4",
                        threadId = 104L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 5,000.00 debited from HDFC Bank A/c XX4821 towards HDFC Credit Card " +
                                "XX9012 bill payment. UPI Ref 634011220004. Avl Bal: INR 45,000.00.",
                        timestampEpochMs = baseTime + 3 * hourMs,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )

            // Initial bootstrap populates derived tables via full rebuild
            ingestor.ingestBatch(initialBatch)
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(0, countingDao.syncDerivedDeltaCalls.get())

            // Reset counters before incremental batches
            countingDao.resetSyncCounters()
            spyLedgerEngine.calls.clear()

            val incrementalBatch1 =
                listOf(
                    // Duplicate debit (same RRN as sms:inc-1)
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-5",
                        threadId = 105L,
                        senderAddress = "VM-GPAY-S",
                        body = "Paid INR 1,200.00 to Swiggy via UPI from A/c XX4821. UPI Ref 634011220001.",
                        timestampEpochMs = baseTime + 4 * hourMs,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    // RuPay Credit Card bill payment receipt pairing with sms:inc-4
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-6",
                        threadId = 106L,
                        senderAddress = "AX-HDFCCB-S",
                        body =
                            "Payment of INR 5,000.00 received towards HDFC RuPay Credit Card XX9012. " +
                                "Ref 634011220004. Avl Limit: INR 95,000.00.",
                        timestampEpochMs = baseTime + 5 * hourMs,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    // AutoPay settlement superseding Spotify mandate (sms:inc-2)
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-7",
                        threadId = 107L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 199.00 debited from HDFC Bank A/c XX4821 to Spotify India via UPI. " +
                                "UPI Ref 634011220007. Avl Bal: INR 44,801.00.",
                        timestampEpochMs = baseTime + 24 * hourMs,
                        formattedTime = "2 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )
            ingestor.ingestBatch(incrementalBatch1)
            ingestor.finalizePassbookSnapshot()

            // Later debit (>48h after Netflix mandate) expires Netflix mandate
            val incrementalBatch2 =
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:inc-8",
                        threadId = 108L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 350.00 debited from HDFC Bank A/c XX4821 to Zomato via UPI. " +
                                "UPI Ref 634011220008. Avl Bal: INR 44,451.00.",
                        timestampEpochMs = baseTime + 120 * hourMs,
                        formattedTime = "6 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )
            ingestor.ingestBatch(incrementalBatch2)
            ingestor.finalizePassbookSnapshot()

            // Verify incremental syncs avoided full-corpus reload & full snapshot rewrites
            assertEquals(0, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(0, countingDao.fullTransactionsSnapshotCalls.get())
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(0, spyLedgerEngine.calls.size)
            assertEquals(2, countingDao.eligibleByIdsCalls.get())
            assertEquals(2, countingDao.syncDerivedDeltaCalls.get())

            // Verify persisted derived state is 100% equivalent to a full rebuild
            val incrementalTransactions = passbookDb.passbookDao().getTransactionsSnapshot().map { it.toDomain() }
            val incrementalAccounts = passbookDb.passbookDao().getAccountsSnapshot().map { it.toDomain() }
            val incrementalReminders = passbookDb.passbookDao().getRemindersSnapshot().map { it.toDomain() }

            val fullMessages = passbookDb.passbookDao().getFinancialEligibleMessagesSnapshot().map { it.toDomain() }
            val fullSummary =
                PassbookLedgerEngine().processCorpus(
                    messages = fullMessages,
                    referenceTimeEpochMillis = fullMessages.maxOf { it.timestampEpochMillis },
                    alreadyGated = true,
                )

            assertEquals(
                fullSummary.allTransactions.associateBy { it.id },
                incrementalTransactions.associateBy { it.id },
            )
            assertEquals(
                fullSummary.accounts.associateBy { it.accountId },
                incrementalAccounts.associateBy { it.accountId },
            )
            assertEquals(
                fullSummary.syncedReminders.associateBy { it.reminderId },
                incrementalReminders.associateBy { it.reminderId },
            )

            // Explicit full rebuild fallback works when requested
            countingDao.resetSyncCounters()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertEquals(1, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(0, countingDao.syncDerivedDeltaCalls.get())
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

    @Test
    fun `ingestBatch reuses suppressed IDs, skips per-batch hidden prune, and batches smart-card reminders`() =
        runTest {
            val unlockChecks = AtomicInteger(0)
            val exactAlarmChecks = AtomicInteger(0)
            val (_, coordinator) =
                buildReminderTestCoordinator(
                    unlockCheckCount = unlockChecks,
                    exactAlarmCheckCount = exactAlarmChecks,
                )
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

            countingDao.resetSyncCounters()
            unlockChecks.set(0)
            exactAlarmChecks.set(0)
            smartIngestor.ingestBatch(sampleSmartReminderBatch(anchorMs))

            assertEquals(
                "ingestBatch must query suppressed IDs once and pass them into evaluateAndPersistBatch",
                1,
                countingDao.suppressedIdsQueryCalls.get(),
            )
            assertEquals(
                "ingestBatch must skip per-batch hidden-suppressed pruning",
                0,
                countingDao.pruneHiddenSuppressedCalls.get(),
            )
            assertEquals(
                "extractSmartCards must batch all extracted reminders into a single scheduleExtractedReminders call",
                1,
                unlockChecks.get(),
            )
            assertEquals(
                "extractSmartCards must refresh exact-alarm capability once per batch",
                1,
                exactAlarmChecks.get(),
            )
            val reminders = passbookDb.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(2, reminders.size)

            smartIngestor.finalizePassbookSnapshot()
            assertEquals(
                "finalizePassbookSnapshot must still prune hidden suppressed messages once",
                1,
                countingDao.pruneHiddenSuppressedCalls.get(),
            )
        }

    @Test
    fun `extractSmartCards forwards pre-parsed decision traiHeader into SmartCardInput`() =
        runTest {
            val (_, coordinator) = buildReminderTestCoordinator()
            val capturedInputs =
                mutableListOf<com.mysmsapp.privatesms.intelligence.extractors.SmartCardInput>()
            val capturingExtractor =
                object : com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractorBoundary {
                    override fun extract(
                        input: com.mysmsapp.privatesms.intelligence.extractors.SmartCardInput,
                        nowEpochMillis: Long,
                    ): com.mysmsapp.privatesms.intelligence.extractors.ExtractedSmartCard? {
                        capturedInputs += input
                        return null
                    }
                }
            val customZone = java.time.ZoneId.of("America/Los_Angeles")
            val smartIngestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository =
                        ScopedInboxRepository(
                            database = passbookDb,
                            passbookRepository = offlinePassbookRepository,
                        ),
                    offlinePassbookRepository = offlinePassbookRepository,
                    ledgerEngine = spyLedgerEngine,
                    smartCardExtractor = capturingExtractor,
                    scheduleCoordinator = coordinator,
                    zoneIdProvider = { customZone },
                )

            val decisions =
                smartIngestor.ingestBatch(
                    listOf(
                        IngestedTelephonyMessage(
                            smsId = "sms:sc-trai-1",
                            threadId = 901L,
                            senderAddress = "AD-IRCTCi-T",
                            body =
                                "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express DOJ 16-Dec-2026 " +
                                    "06:20 Coach C4 Seat 21 Confirmed.",
                            timestampEpochMs = 1_794_200_000_000L,
                            formattedTime = "8 Nov",
                            simSlot = 0,
                            isMms = false,
                        ),
                    ),
                )

            assertEquals(1, capturedInputs.size)
            assertEquals(decisions.getValue("sms:sc-trai-1").traiHeader, capturedInputs.single().parsedHeader)
            assertEquals(customZone, capturedInputs.single().zoneId)
        }

    private fun buildReminderTestCoordinator(
        unlockCheckCount: AtomicInteger? = null,
        exactAlarmCheckCount: AtomicInteger? = null,
    ): Pair<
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
                        override fun canScheduleExactAlarms(): Boolean {
                            exactAlarmCheckCount?.incrementAndGet()
                            return true
                        }

                        override fun createRequestExactAlarmIntent(): android.content.Intent = android.content.Intent()
                    },
                userUnlockedChecker =
                    object : com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean {
                            unlockCheckCount?.incrementAndGet()
                            return true
                        }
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

        @Suppress("LongParameterList")
        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
            persistedAccounts: List<FinancialAccountRef>?,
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
                persistedAccounts = persistedAccounts,
            )
        }
    }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val smsMetaBatchWriteCount = AtomicInteger(0)
        val fullFinancialSnapshotCalls = AtomicInteger(0)
        val fullTransactionsSnapshotCalls = AtomicInteger(0)
        val eligibleByIdsCalls = AtomicInteger(0)
        val syncDerivedSnapshotCalls = AtomicInteger(0)
        val syncDerivedDeltaCalls = AtomicInteger(0)
        val suppressedIdsQueryCalls = AtomicInteger(0)
        val pruneHiddenSuppressedCalls = AtomicInteger(0)

        fun resetSyncCounters() {
            fullFinancialSnapshotCalls.set(0)
            fullTransactionsSnapshotCalls.set(0)
            eligibleByIdsCalls.set(0)
            syncDerivedSnapshotCalls.set(0)
            syncDerivedDeltaCalls.set(0)
            suppressedIdsQueryCalls.set(0)
            pruneHiddenSuppressedCalls.set(0)
        }

        override suspend fun getAllSuppressedPassbookSmsIds(): List<String> {
            suppressedIdsQueryCalls.incrementAndGet()
            return delegate.getAllSuppressedPassbookSmsIds()
        }

        override suspend fun pruneHiddenSuppressedMessages(): Int {
            pruneHiddenSuppressedCalls.incrementAndGet()
            return delegate.pruneHiddenSuppressedMessages()
        }

        override suspend fun getFinancialEligibleMessagesSnapshot(): List<SmsMessageMetaEntity> {
            fullFinancialSnapshotCalls.incrementAndGet()
            return delegate.getFinancialEligibleMessagesSnapshot()
        }

        override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
            fullTransactionsSnapshotCalls.incrementAndGet()
            return delegate.getTransactionsSnapshot()
        }

        override suspend fun getFinancialEligibleMessagesByIds(smsIds: List<String>): List<SmsMessageMetaEntity> {
            eligibleByIdsCalls.incrementAndGet()
            return delegate.getFinancialEligibleMessagesByIds(smsIds)
        }

        override suspend fun syncDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
            pruneHiddenSuppressed: Boolean,
        ) {
            syncDerivedSnapshotCalls.incrementAndGet()
            delegate.syncDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }

        override suspend fun syncDerivedDelta(
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            deletedTransactionIds: List<String>,
            deletedAccountIds: List<String>,
            deletedReminderIds: List<String>,
            obsoleteReminderLinkedTransactionIds: List<String>,
            pruneHiddenSuppressed: Boolean,
        ) {
            syncDerivedDeltaCalls.incrementAndGet()
            delegate.syncDerivedDelta(
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                deletedTransactionIds = deletedTransactionIds,
                deletedAccountIds = deletedAccountIds,
                deletedReminderIds = deletedReminderIds,
                obsoleteReminderLinkedTransactionIds = obsoleteReminderLinkedTransactionIds,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }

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
