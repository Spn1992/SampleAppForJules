package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Suppress("LongMethod", "LargeClass")
class PassbookSnapshotPrivacyAndBackfillTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultResolver: VaultMembershipResolver
    private lateinit var repository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        vaultResolver =
            VaultMembershipResolver(
                vaultTrashDao = database.vaultTrashDao(),
                appMetadataDao = database.appMetadataDao(),
            )
        repository =
            OfflinePassbookRepository(
                dao = database.passbookDao(),
                logger = PrivacySafeLogger(),
                vaultMembershipResolver = vaultResolver,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `PassbookDao snapshot and sender queries exclude VAULT_OWNED and TRASH_OWNED tombstones`() =
        runTest {
            val baseTime = 1_763_000_000_000L
            val dao = database.passbookDao()
            dao.upsertSmsMessages(
                listOf(
                    smsEntity("sms:101", "AD-HDFCBK-T", "Rs. 500 debited from A/c XX1234", baseTime + 1_000L),
                    smsEntity("sms:102", "AD-VAULTB-T", "Vault secret Rs. 900 debited", baseTime + 2_000L),
                    smsEntity("sms:103", "AD-TRASHB-T", "Trash secret Rs. 700 debited", baseTime + 3_000L),
                    smsEntity("mms:204", "AD-VAULTM-T", "Vault MMS secret", baseTime + 4_000L),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    eligibleAudit("sms:101", baseTime + 1_000L),
                    eligibleAudit("sms:102", baseTime + 2_000L),
                    eligibleAudit("sms:103", baseTime + 3_000L),
                    eligibleAudit("mms:204", baseTime + 4_000L),
                ),
            )
            insertTombstone(
                providerId = 102L,
                protocol = MessageProtocol.SMS,
                sender = "AD-VAULTB-T",
                ownershipState = MessageStorageState.VAULT_OWNED,
                timestamp = baseTime,
            )
            insertTombstone(
                providerId = 103L,
                protocol = MessageProtocol.SMS,
                sender = "AD-TRASHB-T",
                ownershipState = MessageStorageState.TRASH_OWNED,
                timestamp = baseTime,
            )
            insertTombstone(
                providerId = 204L,
                protocol = MessageProtocol.MMS,
                sender = "AD-VAULTM-T",
                ownershipState = MessageStorageState.VAULT_OWNED,
                timestamp = baseTime,
            )

            assertEquals(listOf("sms:101"), dao.getAllMessagesSnapshot().map { it.smsId })
            assertEquals(listOf("sms:101"), dao.getRecentMessagesSnapshot(10).map { it.smsId })
            assertEquals(listOf("sms:101"), dao.getFinancialEligibleMessagesSnapshot().map { it.smsId })
            assertEquals(listOf("AD-HDFCBK-T"), dao.getDistinctSenderAddresses())
            assertEquals(
                listOf("sms:101"),
                dao
                    .getMessagesBySenders(listOf("AD-HDFCBK-T", "AD-VAULTB-T", "AD-TRASHB-T", "AD-VAULTM-T"))
                    .map { it.smsId },
            )
            assertEquals(listOf("sms:101"), dao.observeAllMessages().first().map { it.smsId })
            assertEquals(listOf("sms:101"), dao.observeRecentMessages(10).first().map { it.smsId })
            assertEquals("sms:101", dao.getSmsById("sms:101")?.smsId)
            assertNull(dao.getSmsById("sms:102"))
            assertNull(dao.getSmsById("sms:103"))
            assertNull(dao.getSmsById("mms:204"))
            assertEquals(
                listOf("sms:101"),
                dao.getSmsByIds(listOf("sms:101", "sms:102", "sms:103", "mms:204")).map { it.smsId },
            )
            assertEquals("sms:101", dao.observeSmsById("sms:101").first()?.smsId)
            assertNull(dao.observeSmsById("sms:102").first())
            assertNull(dao.observeSmsById("sms:103").first())
            assertNull(dao.observeSmsById("mms:204").first())
            // Verify searchMessages filters tombstones across all three OR predicates (body, sender, smsId).
            assertEquals(listOf("sms:101"), dao.searchMessages("debited", 10).first().map { it.smsId })
            assertTrue(dao.searchMessages("Vault secret", 10).first().isEmpty())
            assertTrue(dao.searchMessages("AD-VAULTB-T", 10).first().isEmpty())
            assertTrue(dao.searchMessages("AD-TRASHB-T", 10).first().isEmpty())
            assertTrue(dao.searchMessages("sms:102", 10).first().isEmpty())
            assertTrue(dao.searchMessages("sms:103", 10).first().isEmpty())
            assertTrue(dao.searchMessages("mms:204", 10).first().isEmpty())
            assertEquals(listOf("sms:101"), dao.observeMessagesBySender("AD-HDFCBK-T").first().map { it.smsId })
            assertTrue(dao.observeMessagesBySender("AD-VAULTB-T").first().isEmpty())
            assertTrue(dao.observeMessagesBySender("AD-TRASHB-T").first().isEmpty())
            assertTrue(dao.observeMessagesBySender("AD-VAULTM-T").first().isEmpty())
        }

    @Test
    fun `OfflinePassbookRepository excludes vaulted_thread_rule and VaultPreRegisteredContactsStore senders`() =
        runTest {
            val baseTime = 1_763_100_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:201", "AD-HDFCBK-T", "Rs. 500 debited from A/c XX1234", baseTime + 1_000L),
                    smsEntity("sms:202", "+91 98765 43210", "Vaulted thread message", baseTime + 2_000L),
                    smsEntity("sms:203", "+91 91234 56789", "Pre-registered vault contact message", baseTime + 3_000L),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    eligibleAudit("sms:201", baseTime + 1_000L),
                    eligibleAudit("sms:202", baseTime + 2_000L),
                    eligibleAudit("sms:203", baseTime + 3_000L),
                ),
            )
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+91 98765 43210"),
                    lockedAtMillis = baseTime,
                ),
            )
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            assertTrue(
                preRegStore
                    .registerContact(
                        rawAddress = "+91 91234 56789",
                        displayName = "Secret Contact",
                        nowMillis = baseTime,
                    ).isSuccess,
            )

            assertEquals(listOf("sms:201"), repository.getAllMessagesSnapshot().map { it.smsId })
            assertEquals(listOf("sms:201"), repository.getRecentMessagesSnapshot(10).map { it.smsId })
            assertEquals(listOf("sms:201"), repository.getFinancialEligibleMessagesSnapshot().map { it.smsId })
            assertEquals(
                listOf("sms:201"),
                repository
                    .getFinancialEligibleMessagesByIds(listOf("sms:201", "sms:202", "sms:203"))
                    .map { it.smsId },
            )
            assertEquals(listOf("AD-HDFCBK-T"), repository.getDistinctSenderAddresses())
            assertEquals(
                listOf("sms:201"),
                repository
                    .getMessagesBySenders(listOf("AD-HDFCBK-T", "+91 98765 43210", "+91 91234 56789"))
                    .map { it.smsId },
            )
            assertEquals(listOf("sms:201"), repository.observeAllMessages().first().map { it.smsId })
            assertEquals("sms:201", repository.getSmsById("sms:201")?.smsId)
            assertNull(repository.getSmsById("sms:202"))
            assertNull(repository.getSmsById("sms:203"))
            assertEquals(
                listOf("sms:201"),
                repository.getSmsByIds(listOf("sms:201", "sms:202", "sms:203")).map { it.smsId },
            )
            assertEquals("sms:201", repository.observeSmsById("sms:201").first()?.smsId)
            assertNull(repository.observeSmsById("sms:202").first())
            assertNull(repository.observeSmsById("sms:203").first())
            assertEquals(listOf("sms:201"), repository.searchMessages("").first().map { it.smsId })
            assertEquals(listOf("sms:201"), repository.searchMessages("sms:").first().map { it.smsId })
            assertTrue(repository.searchMessages("Vaulted").first().isEmpty())
            assertTrue(repository.searchMessages("Pre-registered").first().isEmpty())
            assertEquals(listOf("sms:201"), repository.observeMessagesBySender("AD-HDFCBK-T").first().map { it.smsId })
            assertTrue(repository.observeMessagesBySender("+91 98765 43210").first().isEmpty())
            assertTrue(repository.observeMessagesBySender("+91 91234 56789").first().isEmpty())
        }

    @Test
    fun `OfflinePassbookRepository reactive flows react to Vault rule and pre-registered contact updates`() =
        runTest {
            val baseTime = 1_763_150_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:251", "AD-HDFCBK-T", "Rs. 500 debited public", baseTime + 1_000L),
                    smsEntity("sms:252", "+91 98765 00001", "Rs. 600 debited dynamic thread", baseTime + 2_000L),
                    smsEntity("sms:253", "+91 98765 00002", "Rs. 700 debited dynamic prereg", baseTime + 3_000L),
                ),
            )

            val allChannel = Channel<List<String>>(Channel.UNLIMITED)
            val byIdChannel = Channel<String?>(Channel.UNLIMITED)
            val searchChannel = Channel<List<String>>(Channel.UNLIMITED)
            val recentSearchChannel = Channel<List<String>>(Channel.UNLIMITED)
            val bySenderChannel = Channel<List<String>>(Channel.UNLIMITED)

            val jobs =
                listOf(
                    backgroundScope.launch {
                        repository.observeAllMessages().collect { list -> allChannel.trySend(list.map { it.smsId }) }
                    },
                    backgroundScope.launch {
                        repository.observeSmsById("sms:252").collect { rec -> byIdChannel.trySend(rec?.smsId) }
                    },
                    backgroundScope.launch {
                        repository.searchMessages("debited").collect { list -> searchChannel.trySend(list.map { it.smsId }) }
                    },
                    backgroundScope.launch {
                        repository.searchMessages("").collect { list -> recentSearchChannel.trySend(list.map { it.smsId }) }
                    },
                    backgroundScope.launch {
                        repository
                            .observeMessagesBySender("+91 98765 00002")
                            .collect { list -> bySenderChannel.trySend(list.map { it.smsId }) }
                    },
                )

            assertEquals(listOf("sms:253", "sms:252", "sms:251"), awaitMatching(allChannel) { it.size == 3 })
            assertEquals("sms:252", awaitMatching(byIdChannel) { it == "sms:252" })
            assertEquals(listOf("sms:253", "sms:252", "sms:251"), awaitMatching(searchChannel) { it.size == 3 })
            assertEquals(listOf("sms:253", "sms:252", "sms:251"), awaitMatching(recentSearchChannel) { it.size == 3 })
            assertEquals(listOf("sms:253"), awaitMatching(bySenderChannel) { it == listOf("sms:253") })

            // Vault thread rule dynamically hides sms:252.
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 88L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+91 98765 00001"),
                    lockedAtMillis = baseTime,
                ),
            )
            assertEquals(listOf("sms:253", "sms:251"), awaitMatching(allChannel) { it == listOf("sms:253", "sms:251") })
            assertNull(awaitMatching(byIdChannel) { it == null })
            assertEquals(listOf("sms:253", "sms:251"), awaitMatching(searchChannel) { it == listOf("sms:253", "sms:251") })
            assertEquals(listOf("sms:253", "sms:251"), awaitMatching(recentSearchChannel) { it == listOf("sms:253", "sms:251") })

            // Pre-registered Vault contact dynamically hides sms:253.
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            assertTrue(
                preRegStore
                    .registerContact(
                        rawAddress = "+91 98765 00002",
                        displayName = "Dynamic Secret",
                        nowMillis = baseTime,
                    ).isSuccess,
            )
            assertEquals(listOf("sms:251"), awaitMatching(allChannel) { it == listOf("sms:251") })
            assertEquals(listOf("sms:251"), awaitMatching(searchChannel) { it == listOf("sms:251") })
            assertEquals(listOf("sms:251"), awaitMatching(recentSearchChannel) { it == listOf("sms:251") })
            assertTrue(awaitMatching(bySenderChannel) { it.isEmpty() }.isEmpty())

            jobs.forEach { it.cancel() }
        }

    @Test
    fun `OfflinePassbookRepository with null VaultMembershipResolver preserves legacy non-vaulted reads while excluding tombstones`() =
        runTest {
            val baseTime = 1_763_175_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:261", "AD-HDFCBK-T", "Rs. 100 debited public", baseTime + 1_000L),
                    smsEntity("sms:262", "AD-VAULTB-T", "Rs. 200 debited vaulted", baseTime + 2_000L),
                ),
            )
            insertTombstone(
                providerId = 262L,
                protocol = MessageProtocol.SMS,
                sender = "AD-VAULTB-T",
                ownershipState = MessageStorageState.VAULT_OWNED,
                timestamp = baseTime,
            )

            val legacyRepo = OfflinePassbookRepository(dao = database.passbookDao())
            assertEquals(listOf("sms:261"), legacyRepo.observeAllMessages().first().map { it.smsId })
            assertNotNull(legacyRepo.getSmsById("sms:261"))
            assertNull(legacyRepo.getSmsById("sms:262"))
            assertEquals(listOf("sms:261"), legacyRepo.getSmsByIds(listOf("sms:261", "sms:262")).map { it.smsId })
            assertEquals("sms:261", legacyRepo.observeSmsById("sms:261").first()?.smsId)
            assertNull(legacyRepo.observeSmsById("sms:262").first())
            assertEquals(listOf("sms:261"), legacyRepo.searchMessages("debited").first().map { it.smsId })
            assertEquals(listOf("sms:261"), legacyRepo.observeMessagesBySender("AD-HDFCBK-T").first().map { it.smsId })
        }

    @Test
    fun `malformed vault_pre_registered_contacts_v1 JSON fails closed across repository and ledger rebuild`() =
        runTest {
            val baseTime = 1_763_200_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity("sms:301", "AD-HDFCBK-T", "Rs. 500.00 debited from HDFC Bank A/c XX1234 at Store", baseTime),
                ),
            )
            database.classificationAuditDao().upsertAll(listOf(eligibleAudit("sms:301", baseTime)))
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = baseTime,
                    updatedAtEpochMillis = baseTime,
                ),
            )

            assertTrue(repository.getAllMessagesSnapshot().isEmpty())
            assertTrue(repository.getRecentMessagesSnapshot(25).isEmpty())
            assertTrue(repository.getFinancialEligibleMessagesSnapshot().isEmpty())
            assertTrue(repository.getFinancialEligibleMessagesByIds(listOf("sms:301")).isEmpty())
            assertTrue(repository.getDistinctSenderAddresses().isEmpty())
            assertTrue(repository.getMessagesBySenders(listOf("AD-HDFCBK-T")).isEmpty())
            assertTrue(repository.observeAllMessages().first().isEmpty())
            assertNull(repository.getSmsById("sms:301"))
            assertTrue(repository.getSmsByIds(listOf("sms:301")).isEmpty())
            assertNull(repository.observeSmsById("sms:301").first())
            assertTrue(repository.searchMessages("").first().isEmpty())
            assertTrue(repository.searchMessages("HDFC").first().isEmpty())
            assertTrue(repository.observeMessagesBySender("AD-HDFCBK-T").first().isEmpty())

            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookRepository = repository,
                    vaultMembershipResolver = vaultResolver,
                )
            scopedRepo.rebuildPassbookForCustomRules(nowEpochMs = baseTime)
            assertTrue(
                "Corrupted vault metadata must fail closed during rebuildPassbookDerivedLedger",
                database.passbookDao().getTransactionsSnapshot().isEmpty(),
            )
        }

    @Test
    fun `EXPLAIN QUERY PLAN confirms index usage for bounded recent, distinct sender, and sender lookup queries`() =
        runTest {
            val baseTime = 1_763_300_000_000L
            val rows =
                (1..200).map { idx ->
                    smsEntity(
                        smsId = "sms:$idx",
                        sender = "VM-BANK${idx % 20}-S",
                        body = "Body $idx",
                        timestamp = baseTime + idx * 1_000L,
                    )
                }
            database.passbookDao().upsertSmsMessages(rows)

            val db = database.openHelper.readableDatabase

            val recentPlan =
                explainQueryPlan(
                    db = db,
                    sql =
                        """
                        SELECT m.*
                        FROM sms_message_meta AS m
                        WHERE ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                        ORDER BY m.timestampEpochMillis DESC
                        LIMIT 25
                        """.trimIndent(),
                )
            assertTrue(
                "Expected timestampEpochMillis index in recent query plan, got:\n$recentPlan",
                recentPlan.contains("index_sms_message_meta_timestampEpochMillis", ignoreCase = true),
            )

            val distinctSenderPlan =
                explainQueryPlan(
                    db = db,
                    sql =
                        """
                        WITH RECURSIVE distinct_senders(senderAddress) AS (
                            SELECT MIN(senderAddress)
                            FROM sms_message_meta
                            UNION ALL
                            SELECT (
                                SELECT MIN(m2.senderAddress)
                                FROM sms_message_meta AS m2
                                WHERE m2.senderAddress > d.senderAddress
                            )
                            FROM distinct_senders AS d
                            WHERE d.senderAddress IS NOT NULL
                        )
                        SELECT d.senderAddress
                        FROM distinct_senders AS d
                        WHERE d.senderAddress IS NOT NULL
                          AND EXISTS (
                              SELECT 1
                              FROM sms_message_meta AS m
                              WHERE m.senderAddress = d.senderAddress
                                AND ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                          )
                        """.trimIndent(),
                )
            assertTrue(
                "Expected covering-index SEARCH on senderAddress index in distinct-sender query plan, got:\n$distinctSenderPlan",
                Regex(
                    """SEARCH\s+\S+\s+USING\s+COVERING\s+INDEX\s+index_sms_message_meta_senderAddress_timestampEpochMillis""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(distinctSenderPlan),
            )
            assertFalse(
                "Expected no SCAN on sms_message_meta or m in distinct-sender query plan, got:\n$distinctSenderPlan",
                Regex(
                    """\bSCAN\s+(?:TABLE\s+)?(?:sms_message_meta|m2?)\b""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(distinctSenderPlan),
            )

            val bySendersPlan =
                explainQueryPlan(
                    db = db,
                    sql =
                        """
                        SELECT m.*
                        FROM sms_message_meta AS m
                        LEFT JOIN classification_audit_records AS a
                            ON a.messageId = m.smsId
                        WHERE m.senderAddress IN ('VM-BANK1-S', 'VM-BANK2-S')
                          AND COALESCE(a.phishingFlagged, 0) = 0
                          AND ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                        ORDER BY m.timestampEpochMillis DESC
                        """.trimIndent(),
                )
            assertTrue(
                "Expected senderAddress index in by-senders query plan, got:\n$bySendersPlan",
                bySendersPlan.contains("index_sms_message_meta_senderAddress_timestampEpochMillis", ignoreCase = true),
            )
        }

    @Test
    fun `getDistinctSenderAddresses handles empty table, mixed-case COLLATE NOCASE, and full or partial tombstones`() =
        runTest {
            val dao = database.passbookDao()

            // 1. Empty sms_message_meta table must return an empty list (no NULL row leakage).
            assertTrue(
                "Expected empty distinct senders on empty sms_message_meta table",
                dao.getDistinctSenderAddresses().isEmpty(),
            )

            val baseTime = 1_763_350_000_000L
            dao.upsertSmsMessages(
                listOf(
                    // Mixed-case COLLATE NOCASE sender where both variants are visible.
                    smsEntity("sms:501", "ad-hdfcbk-t", "Visible lowercase", baseTime + 1_000L),
                    smsEntity("sms:502", "AD-HDFCBK-T", "Visible uppercase", baseTime + 2_000L),
                    // Mixed-case sender where one variant is tombstoned and the other is visible.
                    smsEntity("sms:503", "vm-icici-s", "Tombstoned lowercase", baseTime + 3_000L),
                    smsEntity("sms:504", "VM-ICICI-S", "Visible uppercase", baseTime + 4_000L),
                    // Fully tombstoned sender across VAULT_OWNED SMS and TRASH_OWNED MMS.
                    smsEntity("sms:505", "AD-FULLTB-T", "Vaulted SMS", baseTime + 5_000L),
                    smsEntity("mms:506", "ad-fulltb-t", "Trashed MMS", baseTime + 6_000L),
                    // Partially tombstoned sender with tombstoned rows and one visible row.
                    smsEntity("sms:507", "AX-PARTTB-T", "Vaulted msg 1", baseTime + 7_000L),
                    smsEntity("sms:508", "AX-PARTTB-T", "Trashed msg 2", baseTime + 8_000L),
                    smsEntity("sms:509", "AX-PARTTB-T", "Visible msg 3", baseTime + 9_000L),
                ),
            )
            insertTombstone(
                providerId = 503L,
                protocol = MessageProtocol.SMS,
                sender = "vm-icici-s",
                ownershipState = MessageStorageState.VAULT_OWNED,
                timestamp = baseTime,
            )
            insertTombstone(
                providerId = 505L,
                protocol = MessageProtocol.SMS,
                sender = "AD-FULLTB-T",
                ownershipState = MessageStorageState.VAULT_OWNED,
                timestamp = baseTime,
            )
            insertTombstone(
                providerId = 506L,
                protocol = MessageProtocol.MMS,
                sender = "ad-fulltb-t",
                ownershipState = MessageStorageState.TRASH_OWNED,
                timestamp = baseTime,
            )
            insertTombstone(
                providerId = 507L,
                protocol = MessageProtocol.SMS,
                sender = "AX-PARTTB-T",
                ownershipState = MessageStorageState.VAULT_OWNED,
                timestamp = baseTime,
            )
            insertTombstone(
                providerId = 508L,
                protocol = MessageProtocol.SMS,
                sender = "AX-PARTTB-T",
                ownershipState = MessageStorageState.TRASH_OWNED,
                timestamp = baseTime,
            )

            val distinctSenders = dao.getDistinctSenderAddresses()
            assertEquals(
                "Expected exactly 3 distinct case-insensitive visible senders, got $distinctSenders",
                3,
                distinctSenders.size,
            )
            assertEquals(
                listOf("ad-hdfcbk-t", "ax-parttb-t", "vm-icici-s"),
                distinctSenders.map { it.lowercase() }.sorted(),
            )
        }

    @Test
    fun `getMessagesBySenders chunks beyond SQLite IN limit cleanly`() =
        runTest {
            val baseTime = 1_763_400_000_000L
            val senderCount = 560
            val rows =
                (1..senderCount).map { idx ->
                    smsEntity(
                        smsId = "sms:chunk-$idx",
                        sender = "VM-SND$idx-S",
                        body = "Message $idx",
                        timestamp = baseTime + idx * 100L,
                    )
                }
            database.passbookDao().upsertSmsMessages(rows)

            val requestedSenders = (1..senderCount).map { "VM-SND$it-S" }
            val result = repository.getMessagesBySenders(requestedSenders)
            assertEquals(senderCount, result.size)
            assertEquals("sms:chunk-$senderCount", result.first().smsId)
            assertEquals("sms:chunk-1", result.last().smsId)
        }

    @Test
    fun `custom rule backfill makes zero getAllMessagesSnapshot calls, skips redundant rule reloads, and excludes Vault`() =
        runTest {
            val baseTime = 1_763_500_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity(
                        smsId = "sms:fin-1",
                        sender = "AD-HDFCBK-T",
                        body = "Rs. 500.00 debited from HDFC Bank A/c XX1234 at Metro",
                        timestamp = baseTime + 1_000L,
                    ),
                    smsEntity(
                        smsId = "sms:custom-exact",
                        sender = "VM-EXACTB-S",
                        body = "A/c XX1111 settled INR 250.00 at Exact Shop",
                        timestamp = baseTime + 2_000L,
                    ),
                    smsEntity(
                        smsId = "sms:custom-principal",
                        sender = "AX-PRINCB-T",
                        body = "A/c XX2222 settled INR 350.00 at Principal Shop",
                        timestamp = baseTime + 3_000L,
                    ),
                    smsEntity(
                        smsId = "sms:custom-sub",
                        sender = "JD-MYSUBB-S",
                        body = "A/c XX3333 settled INR 450.00 at Sub Shop",
                        timestamp = baseTime + 4_000L,
                    ),
                    smsEntity(
                        smsId = "sms:custom-glob",
                        sender = "TM-GLOB99-S",
                        body = "A/c XX4444 settled INR 550.00 at Glob Shop",
                        timestamp = baseTime + 5_000L,
                    ),
                    smsEntity(
                        smsId = "sms:vault-custom",
                        sender = "VM-EXACTV-S",
                        body = "A/c XX5555 settled INR 999.00 at Vault Shop",
                        timestamp = baseTime + 6_000L,
                    ),
                    smsEntity(
                        smsId = "sms:promo-custom",
                        sender = "VM-EXACTB-P",
                        body = "A/c XX1111 settled INR 888.00 promo",
                        timestamp = baseTime + 7_000L,
                    ),
                    smsEntity(
                        smsId = "sms:unrelated",
                        sender = "FRIEND-1",
                        body = "Hey see you at 5pm",
                        timestamp = baseTime + 8_000L,
                    ),
                ),
            )
            database.classificationAuditDao().upsertAll(listOf(eligibleAudit("sms:fin-1", baseTime + 1_000L)))
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 77L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("VM-EXACTV-S"),
                    lockedAtMillis = baseTime,
                ),
            )

            val delegatePassbookDao = database.passbookDao()
            var getAllMessagesSnapshotCalls = 0
            var getDistinctSenderCalls = 0
            var getMessagesBySendersCalls = 0
            val countingPassbookDao =
                object : PassbookDao by delegatePassbookDao {
                    override suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity> {
                        getAllMessagesSnapshotCalls += 1
                        return delegatePassbookDao.getAllMessagesSnapshot()
                    }

                    override suspend fun getDistinctSenderAddresses(): List<String> {
                        getDistinctSenderCalls += 1
                        return delegatePassbookDao.getDistinctSenderAddresses()
                    }

                    override suspend fun getMessagesBySenders(senders: List<String>): List<SmsMessageMetaEntity> {
                        getMessagesBySendersCalls += 1
                        return delegatePassbookDao.getMessagesBySenders(senders)
                    }
                }

            var clearCacheCalls = 0
            val spyEngine =
                object : PassbookLedgerEngine() {
                    override fun clearExtractionCache() {
                        clearCacheCalls += 1
                        super.clearExtractionCache()
                    }
                }

            val countingPassbookRepo =
                OfflinePassbookRepository(
                    dao = countingPassbookDao,
                    logger = PrivacySafeLogger(),
                    vaultMembershipResolver = vaultResolver,
                )
            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookLedgerEngine = spyEngine,
                    passbookRepository = countingPassbookRepo,
                    vaultMembershipResolver = vaultResolver,
                )
            val ruleRepo =
                CustomSmsParserRuleRepository(
                    dao = database.customSmsParserRuleDao(),
                    ledgerEngine = spyEngine,
                    scopedInboxRepository = scopedRepo,
                )

            val rules =
                listOf(
                    CustomSmsParserRule(
                        ruleId = "r-exact",
                        senderPattern = "VM-EXACTB-S",
                        senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                        debitKeywords = listOf("settled"),
                        customCurrencyTokens = listOf("INR"),
                        accountKind = AccountKind.BANK_ACCOUNT,
                        enabled = true,
                    ),
                    CustomSmsParserRule(
                        ruleId = "r-principal",
                        senderPattern = "PRINCB",
                        senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                        debitKeywords = listOf("settled"),
                        customCurrencyTokens = listOf("INR"),
                        accountKind = AccountKind.BANK_ACCOUNT,
                        enabled = true,
                    ),
                    CustomSmsParserRule(
                        ruleId = "r-sub",
                        senderPattern = "SUBB",
                        senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                        debitKeywords = listOf("settled"),
                        customCurrencyTokens = listOf("INR"),
                        accountKind = AccountKind.BANK_ACCOUNT,
                        enabled = true,
                    ),
                    CustomSmsParserRule(
                        ruleId = "r-glob",
                        senderPattern = "*GLOB*",
                        senderMatchMode = CustomSmsSenderMatchMode.WILDCARD_GLOB,
                        debitKeywords = listOf("settled"),
                        customCurrencyTokens = listOf("INR"),
                        accountKind = AccountKind.BANK_ACCOUNT,
                        enabled = true,
                    ),
                    CustomSmsParserRule(
                        ruleId = "r-vault-target",
                        senderPattern = "VM-EXACTV-S",
                        senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                        debitKeywords = listOf("settled"),
                        customCurrencyTokens = listOf("INR"),
                        accountKind = AccountKind.BANK_ACCOUNT,
                        enabled = true,
                    ),
                )

            // Save first 4 without backfill, then save last with backfill
            for (rule in rules.dropLast(1)) {
                ruleRepo.saveRule(rule, nowMillis = baseTime, triggerBackfill = false)
            }
            clearCacheCalls = 0
            getAllMessagesSnapshotCalls = 0
            getDistinctSenderCalls = 0
            getMessagesBySendersCalls = 0

            val saveResult = ruleRepo.saveRule(rules.last(), nowMillis = baseTime + 10_000L, triggerBackfill = true)
            assertTrue(saveResult is CustomSmsParserRuleSaveResult.Saved)

            assertEquals("Backfill must NOT call getAllMessagesSnapshot", 0, getAllMessagesSnapshotCalls)
            assertEquals("Expected single distinct-sender scan", 1, getDistinctSenderCalls)
            assertEquals("Expected single chunked sender lookup", 1, getMessagesBySendersCalls)
            assertEquals(
                "Saving a rule should clear extractionCache exactly once before backfill",
                1,
                clearCacheCalls,
            )

            // Subsequent Room Flow delivery of the same rules must NOT clear cache
            spyEngine.setCustomSmsRules(ruleRepo.getAllRulesSnapshot().filter { it.enabled })
            assertEquals(1, clearCacheCalls)

            val persistedSourceIds =
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(
                setOf("sms:fin-1", "sms:custom-exact", "sms:custom-principal", "sms:custom-sub", "sms:custom-glob"),
                persistedSourceIds,
            )
            assertFalse("Vaulted sender must never enter Passbook ledger", "sms:vault-custom" in persistedSourceIds)
            assertFalse("TRAI -P promotional SMS must never enter Passbook ledger", "sms:promo-custom" in persistedSourceIds)
        }

    @Test
    fun `rebuildPassbookForCustomRules excludes phishing-flagged custom-rule SMS while preserving non-phishing and unaudited rows`() =
        runTest {
            val baseTime = 1_763_600_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsEntity(
                        smsId = "sms:custom-phish",
                        sender = "VM-COOPBK-S",
                        body = "A/c XX4321 settled INR 1250.00 at ScamShop",
                        timestamp = baseTime + 1_000L,
                    ),
                    smsEntity(
                        smsId = "sms:custom-clean",
                        sender = "VM-COOPBK-S",
                        body = "A/c XX4321 settled INR 650.00 at CleanShop",
                        timestamp = baseTime + 2_000L,
                    ),
                    smsEntity(
                        smsId = "sms:custom-unaudited",
                        sender = "VM-COOPBK-S",
                        body = "A/c XX4321 settled INR 350.00 at LegacyShop",
                        timestamp = baseTime + 3_000L,
                    ),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    eligibleAudit("sms:custom-phish", baseTime + 1_000L).copy(
                        phishingFlagged = true,
                        passbookEligible = false,
                    ),
                    eligibleAudit("sms:custom-clean", baseTime + 2_000L).copy(
                        phishingFlagged = false,
                        passbookEligible = false,
                    ),
                ),
            )

            val customRule =
                CustomSmsParserRule(
                    ruleId = "r-coop-phish-guard",
                    senderPattern = "COOPBK",
                    senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                    debitKeywords = listOf("settled"),
                    customCurrencyTokens = listOf("INR"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                )
            val scopedRepo =
                ScopedInboxRepository(
                    database = database,
                    passbookLedgerEngine = PassbookLedgerEngine(),
                    passbookRepository = repository,
                    vaultMembershipResolver = vaultResolver,
                )

            scopedRepo.rebuildPassbookForCustomRules(
                nowEpochMs = baseTime + 10_000L,
                preSyncedEnabledRules = listOf(customRule),
            )

            val persistedSourceIds =
                database
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .map { it.sourceSmsId }
                    .toSet()
            assertEquals(setOf("sms:custom-clean", "sms:custom-unaudited"), persistedSourceIds)
            assertFalse("Phishing-flagged custom-rule SMS must never enter Passbook ledger", "sms:custom-phish" in persistedSourceIds)
        }

    @Test
    fun `benchmark bounded recent snapshot on 10k rows and indexed custom-rule backfill on 20k rows`() =
        runTest {
            val baseTime = 1_760_000_000_000L
            val totalRows = 20_000
            val financialCount = 1_000
            val customSender = "VM-LOCALB-S"
            val customMatchCount = 20

            val smsRows = ArrayList<SmsMessageMetaEntity>(totalRows)
            val auditRows = ArrayList<ClassificationAuditEntity>(financialCount)
            for (i in 1..totalRows) {
                val isFinancial = i <= financialCount
                val isCustom = i in (financialCount + 1)..(financialCount + customMatchCount)
                val sender =
                    when {
                        isFinancial -> "AD-HDFCBK-T"
                        isCustom -> customSender
                        else -> "FRIEND-${i % 150}"
                    }
                val body =
                    when {
                        isFinancial -> "Rs. ${(i % 500) + 10}.00 debited from HDFC Bank A/c XX1234 at Merchant $i"
                        isCustom -> "A/c XX4321 settled INR ${(i % 200) + 50}.00 at Local Store $i"
                        else -> "Regular chat message number $i"
                    }
                val ts = baseTime + i * 1_000L
                val id = "sms:$i"
                smsRows.add(smsEntity(id, sender, body, ts))
                if (isFinancial) {
                    auditRows.add(eligibleAudit(id, ts))
                }
            }
            smsRows.chunked(1_000).forEach { database.passbookDao().upsertSmsMessages(it) }
            auditRows.chunked(500).forEach { database.classificationAuditDao().upsertAll(it) }

            // 1. Bounded recent snapshot benchmark (10k+ / 20k table)
            val fullStartNs = System.nanoTime()
            val fullRows = repository.getAllMessagesSnapshot()
            val fullMs = (System.nanoTime() - fullStartNs) / 1_000_000.0

            val recent25StartNs = System.nanoTime()
            val recent25 = repository.getRecentMessagesSnapshot(25)
            val recent25Ms = (System.nanoTime() - recent25StartNs) / 1_000_000.0

            val recent500StartNs = System.nanoTime()
            val recent500 = repository.getRecentMessagesSnapshot(500)
            val recent500Ms = (System.nanoTime() - recent500StartNs) / 1_000_000.0

            assertEquals(totalRows, fullRows.size)
            assertEquals(25, recent25.size)
            assertEquals(500, recent500.size)
            assertEquals(fullRows.take(25).map { it.smsId }, recent25.map { it.smsId })
            assertEquals(fullRows.take(500).map { it.smsId }, recent500.map { it.smsId })

            // 2. Indexed sender pre-filter backfill benchmark on 20k rows
            val engine = PassbookLedgerEngine()
            val customRule =
                CustomSmsParserRule(
                    ruleId = "bench-rule",
                    senderPattern = "LOCALB",
                    senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                    debitKeywords = listOf("settled"),
                    customCurrencyTokens = listOf("INR"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                )
            engine.setCustomSmsRules(listOf(customRule))

            val indexedStartNs = System.nanoTime()
            val distinctSenders = repository.getDistinctSenderAddresses()
            val matchedSenders = distinctSenders.filter { engine.matchesAnyCustomSmsRuleSender(it) }
            val matchedRows = repository.getMessagesBySenders(matchedSenders)
            val indexedMs = (System.nanoTime() - indexedStartNs) / 1_000_000.0

            assertEquals(listOf(customSender), matchedSenders)
            assertEquals(customMatchCount, matchedRows.size)
            assertTrue(
                "Indexed backfill lookup ($indexedMs ms, ${matchedRows.size} rows) should decode far fewer rows than full scan ($fullMs ms, ${fullRows.size} rows)",
                matchedRows.size < fullRows.size / 100,
            )
            println(
                "BENCHMARK_METRICS: fullScanMs=$fullMs fullRows=${fullRows.size} " +
                    "recent25Ms=$recent25Ms recent500Ms=$recent500Ms " +
                    "indexedSenderLookupMs=$indexedMs matchedRows=${matchedRows.size}",
            )
        }

    private fun explainQueryPlan(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        sql: String,
    ): String {
        val sb = StringBuilder()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            while (cursor.moveToNext()) {
                val detail = cursor.getString(cursor.columnCount - 1)
                sb.appendLine(detail)
            }
        }
        return sb.toString()
    }

    private suspend fun insertTombstone(
        providerId: Long,
        protocol: MessageProtocol,
        sender: String,
        ownershipState: MessageStorageState,
        timestamp: Long,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = sender,
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = ownershipState,
                    timestampMillis = timestamp,
                    isRead = true,
                    displayTitle = sender,
                    previewSummary = "suppressed",
                    createdAtMillis = timestamp,
                    updatedAtMillis = timestamp,
                ),
            )
        val uriPrefix = if (protocol == MessageProtocol.MMS) "content://mms" else "content://sms"
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = protocol,
                suppressedProviderId = providerId,
                suppressedProviderUri = "$uriPrefix/$providerId",
                envelopeFingerprint = "fp-$providerId",
                ownershipState = ownershipState,
                createdAtMillis = timestamp,
            ),
        )
    }

    private suspend fun <T> awaitMatching(
        channel: Channel<T>,
        predicate: (T) -> Boolean,
    ): T {
        while (true) {
            val value = channel.receive()
            if (predicate(value)) return value
        }
    }

    private fun smsEntity(
        smsId: String,
        sender: String,
        body: String,
        timestamp: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestamp,
            simSlot = 0,
            category = "TRANSACTIONS",
            createdAt = timestamp,
            updatedAt = timestamp,
        )

    private fun eligibleAudit(
        messageId: String,
        timestamp: Long,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = "TRANSACTIONS",
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.99,
            promotionScore = 0.0,
            confidence = 0.99,
            traiSuffix = "T",
            traiPriorWeight = 0.25,
            winningRuleId = "bank_debit",
            rulePackVersion = "v1",
            normalizedTemplateHash = "hash-$messageId",
            phishingFlagged = false,
            passbookEligible = true,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = timestamp,
        )
}
