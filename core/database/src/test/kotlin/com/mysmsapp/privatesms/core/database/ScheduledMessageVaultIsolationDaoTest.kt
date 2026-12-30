package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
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

@RunWith(RobolectricTestRunner::class)
@Suppress("LongMethod", "LongParameterList")
class ScheduledMessageVaultIsolationDaoTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var ledgerDao: ScheduledMessageLedgerDao
    private lateinit var vaultTrashDao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        ledgerDao = db.scheduledMessageLedgerDao()
        vaultTrashDao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun daoObservationQueries_excludeVaultedThreadsAndAddressesWhileKeepingPublicControl() =
        runTest {
            val now = 1_765_000_000_000L
            vaultTrashDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            // Vaulted by thread_id and address
            seedMessage(
                scheduleUuid = "vaulted-scheduled-thread42",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            seedMessage(
                scheduleUuid = "vaulted-attention-thread42",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 1_000L,
            )
            // Vaulted by normalized address when conversation_id = 0 (canonical)
            seedMessage(
                scheduleUuid = "vaulted-address-only",
                conversationId = 0L,
                recipientAddress = "+15550100123",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 2_000L,
            )
            // Vaulted by formatted address when conversation_id <= 0
            seedMessage(
                scheduleUuid = "vaulted-formatted-address-only",
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-0123",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 2_200L,
            )
            seedMessage(
                scheduleUuid = "vaulted-formatted-attention",
                conversationId = -1L,
                recipientAddress = "+1 (555) 010-0123",
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 2_400L,
            )
            // Vaulted by group_recipients_json member even when conversation_id and primary recipient are non-vaulted
            seedMessage(
                scheduleUuid = "vaulted-group-mms-scheduled",
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                isMms = true,
                state = ScheduledMessageState.SCHEDULED,
                now = now + 2_600L,
            )
            seedMessage(
                scheduleUuid = "vaulted-group-mms-attention",
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                isMms = true,
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 2_800L,
            )

            // Public control rows (thread 99 / +15550199999)
            seedMessage(
                scheduleUuid = "public-scheduled-thread99",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 3_000L,
            )
            seedMessage(
                scheduleUuid = "public-attention-thread99",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 4_000L,
            )
            seedMessage(
                scheduleUuid = "public-group-mms-thread88",
                conversationId = 88L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 018-8888")),
                isMms = true,
                state = ScheduledMessageState.SCHEDULED,
                now = now + 5_000L,
            )

            val allWithParts = ledgerDao.observeAllWithParts().first()
            assertEquals(
                setOf("public-scheduled-thread99", "public-attention-thread99", "public-group-mms-thread88"),
                allWithParts.map { it.message.scheduleUuid }.toSet(),
            )

            val attentionWithParts =
                ledgerDao
                    .observeWithPartsByStates(
                        listOf(ScheduledMessageState.NEEDS_ATTENTION.name, ScheduledMessageState.FAILED.name),
                    ).first()
            assertEquals(
                listOf("public-attention-thread99"),
                attentionWithParts.map { it.message.scheduleUuid },
            )

            val scheduled = ScheduledMessageState.SCHEDULED.name
            val vaultedConversationRows =
                ledgerDao.observeScheduledMessagesForConversation(scheduled, 42L, "+15550100123").first()
            assertTrue("Vaulted conversation must return zero rows", vaultedConversationRows.isEmpty())

            val vaultedGroupConversationRows =
                ledgerDao.observeScheduledMessagesForConversation(scheduled, 77L, "+15550199999").first()
            assertTrue("Group MMS conversation with vaulted member must return zero rows", vaultedGroupConversationRows.isEmpty())

            val publicConversationRows =
                ledgerDao.observeScheduledMessagesForConversation(scheduled, 99L, "+15550199999").first()
            assertEquals(listOf("public-scheduled-thread99"), publicConversationRows.map { it.scheduleUuid })

            assertTrue(
                "Vaulted recipient must return zero rows",
                ledgerDao.observeScheduledMessagesForRecipient(scheduled, "+15550100123").first().isEmpty(),
            )
            assertEquals(
                listOf("public-scheduled-thread99", "public-group-mms-thread88"),
                ledgerDao.observeScheduledMessagesForRecipient(scheduled, "+15550199999").first().map { it.scheduleUuid },
            )

            val scheduledByState = ledgerDao.observeScheduledMessagesByState(ScheduledMessageState.SCHEDULED.name).first()
            assertEquals(
                listOf("public-scheduled-thread99", "public-group-mms-thread88"),
                scheduledByState.map { it.scheduleUuid },
            )

            val pendingScheduled = ledgerDao.getPendingScheduledMessages()
            assertEquals(
                listOf("public-scheduled-thread99", "public-group-mms-thread88"),
                pendingScheduled.map { it.scheduleUuid },
            )
        }

    @Test
    fun recipientIndexTable_replacesRowsOnUpdateAndCascadesOnDelete() =
        runTest {
            val now = 1_765_000_000_000L
            val uuid = "recipient-sync-test"
            seedMessage(
                scheduleUuid = uuid,
                conversationId = 77L,
                recipientAddress = "+1 (555) 010-0123",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+1 (555) 010-0123", "+1 (555) 018-8888")),
                isMms = true,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            assertEquals(
                listOf("+15550100123", "+15550188888"),
                ledgerDao.getRecipientsForMessage(uuid).map { it.normalizedAddressKey },
            )

            // Replace message with different recipients; stale normalized key must be removed
            ledgerDao.upsertMessage(
                buildMessage(
                    scheduleUuid = uuid,
                    conversationId = 77L,
                    recipientAddress = "+1 (555) 019-9999",
                    groupRecipientsJson = null,
                    state = ScheduledMessageState.SCHEDULED,
                    now = now + 1_000L,
                ),
            )
            assertEquals(
                listOf("+15550199999"),
                ledgerDao.getRecipientsForMessage(uuid).map { it.normalizedAddressKey },
            )

            // Deleting parent scheduled_messages row must cascade-delete recipient index rows
            ledgerDao.deleteScheduledMessage(uuid)
            assertTrue(ledgerDao.getRecipientsForMessage(uuid).isEmpty())
        }

    @Test
    fun daoVaultIsolationQueries_useIndexedVaultedThreadRuleLookups() {
        val queries =
            listOf(
                """
                SELECT sm.* FROM scheduled_messages sm
                WHERE NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE sm.conversation_id > 0 AND vtr.thread_id = sm.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM scheduled_message_recipients smr
                    INNER JOIN vaulted_thread_rule vtr
                      ON vtr.normalized_address_key = smr.normalized_address_key
                    WHERE smr.schedule_uuid = sm.schedule_uuid
                      AND vtr.normalized_address_key != ''
                )
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
                """
                SELECT sm.* FROM scheduled_messages sm
                WHERE sm.state IN ('NEEDS_ATTENTION', 'FAILED')
                  AND NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE sm.conversation_id > 0 AND vtr.thread_id = sm.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM scheduled_message_recipients smr
                    INNER JOIN vaulted_thread_rule vtr
                      ON vtr.normalized_address_key = smr.normalized_address_key
                    WHERE smr.schedule_uuid = sm.schedule_uuid
                      AND vtr.normalized_address_key != ''
                )
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
                """
                SELECT sm.* FROM (
                    SELECT * FROM scheduled_messages
                    WHERE state = 'SCHEDULED'
                      AND conversation_id = 99
                    UNION ALL
                    SELECT sm_unattached.*
                    FROM scheduled_message_recipients smr_match
                    CROSS JOIN scheduled_messages sm_unattached
                      ON sm_unattached.schedule_uuid = smr_match.schedule_uuid
                    WHERE '+15550199999' != ''
                      AND smr_match.normalized_address_key = '+15550199999'
                      AND sm_unattached.state = 'SCHEDULED'
                      AND sm_unattached.conversation_id <= 0
                      AND sm_unattached.conversation_id != 99
                ) sm
                WHERE NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE sm.conversation_id > 0
                      AND vtr.thread_id = sm.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM scheduled_message_recipients smr
                    INNER JOIN vaulted_thread_rule vtr
                      ON vtr.normalized_address_key = smr.normalized_address_key
                    WHERE smr.schedule_uuid = sm.schedule_uuid
                      AND vtr.normalized_address_key != ''
                )
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
                """
                SELECT sm.*
                FROM scheduled_message_recipients smr_match
                CROSS JOIN scheduled_messages sm
                  ON sm.schedule_uuid = smr_match.schedule_uuid
                WHERE sm.state = 'SCHEDULED'
                  AND '+15550199999' != ''
                  AND smr_match.normalized_address_key = '+15550199999'
                  AND NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE sm.conversation_id > 0
                      AND vtr.thread_id = sm.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM scheduled_message_recipients smr
                    INNER JOIN vaulted_thread_rule vtr
                      ON vtr.normalized_address_key = smr.normalized_address_key
                    WHERE smr.schedule_uuid = sm.schedule_uuid
                      AND vtr.normalized_address_key != ''
                )
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
                """
                SELECT sm.* FROM scheduled_messages sm
                WHERE sm.state = 'SCHEDULED'
                  AND NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE sm.conversation_id > 0
                      AND vtr.thread_id = sm.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM scheduled_message_recipients smr
                    INNER JOIN vaulted_thread_rule vtr
                      ON vtr.normalized_address_key = smr.normalized_address_key
                    WHERE smr.schedule_uuid = sm.schedule_uuid
                      AND vtr.normalized_address_key != ''
                )
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
                """
                SELECT sm.* FROM scheduled_messages sm
                WHERE sm.state = 'SCHEDULED'
                  AND NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE sm.conversation_id > 0
                      AND vtr.thread_id = sm.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1
                    FROM scheduled_message_recipients smr
                    INNER JOIN vaulted_thread_rule vtr
                      ON vtr.normalized_address_key = smr.normalized_address_key
                    WHERE smr.schedule_uuid = sm.schedule_uuid
                      AND vtr.normalized_address_key != ''
                )
                ORDER BY sm.scheduled_for_epoch_millis ASC
                """.trimIndent(),
            )

        val sqliteDb = db.openHelper.readableDatabase
        for (sql in queries) {
            val planLines = mutableListOf<String>()
            sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
                while (cursor.moveToNext()) {
                    planLines += cursor.getString(cursor.getColumnIndexOrThrow("detail"))
                }
            }
            val joinedPlan = planLines.joinToString("\n")
            assertFalse(
                "Query plan must not full-scan vaulted_thread_rule:\n$joinedPlan",
                joinedPlan.contains("SCAN vaulted_thread_rule", ignoreCase = true),
            )
            assertFalse(
                "Query plan must not full-scan scheduled_message_recipients:\n$joinedPlan",
                joinedPlan.contains("SCAN scheduled_message_recipients", ignoreCase = true),
            )
            assertTrue(
                "Query plan should use indexed lookup on index_vaulted_thread_rule_normalized_address_key:\n$joinedPlan",
                joinedPlan.contains("index_vaulted_thread_rule_normalized_address_key", ignoreCase = true),
            )
            assertTrue(
                "Query plan should use indexed primary key lookup on vaulted_thread_rule:\n$joinedPlan",
                joinedPlan.contains("USING INTEGER PRIMARY KEY", ignoreCase = true),
            )
        }
    }

    @Test
    fun scheduledMessageVaultMatcher_matchesThreadIdFormattedPhoneAndGroupMmsRecipients() {
        val now = 1_765_000_000_000L
        val vaultedRules =
            listOf(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

        val formattedVariant =
            buildMessage(
                scheduleUuid = "formatted-variant",
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-0123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
        val groupMmsWithVaultedMember =
            buildMessage(
                scheduleUuid = "group-mms-vaulted",
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
        val publicControl =
            buildMessage(
                scheduleUuid = "public-control",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )

        assertTrue(ScheduledMessageVaultMatcher.isVaulted(formattedVariant, vaultedRules))
        assertTrue(ScheduledMessageVaultMatcher.isVaulted(groupMmsWithVaultedMember, vaultedRules))
        assertFalse(ScheduledMessageVaultMatcher.isVaulted(publicControl, vaultedRules))
    }

    @Test
    fun vaultCleanupIndexedUuidQueries_useCompositeIndexesWithoutFullTableScans() {
        val sqliteDb = db.openHelper.readableDatabase

        val threadIdQuery =
            """
            SELECT schedule_uuid
            FROM scheduled_messages
            WHERE state IN ('SCHEDULED', 'PAUSED', 'SENDING', 'FAILED', 'NEEDS_ATTENTION')
              AND conversation_id IN (42, 43)
            """.trimIndent()
        val threadPlanLines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $threadIdQuery").use { cursor ->
            while (cursor.moveToNext()) {
                threadPlanLines += cursor.getString(cursor.getColumnIndexOrThrow("detail"))
            }
        }
        val threadPlan = threadPlanLines.joinToString("\n")
        assertTrue(
            "Thread ID lookup must use idx_sched_state_conv_time:\n$threadPlan",
            threadPlan.contains("idx_sched_state_conv_time", ignoreCase = true),
        )
        assertFalse(
            "Thread ID lookup must not full-scan scheduled_messages:\n$threadPlan",
            threadPlan.contains("SCAN scheduled_messages", ignoreCase = true),
        )

        val addressQuery =
            """
            SELECT sm.schedule_uuid
            FROM scheduled_message_recipients smr
            INNER JOIN scheduled_messages sm
              ON sm.schedule_uuid = smr.schedule_uuid
            WHERE smr.normalized_address_key IN ('+15550100123', '+15550100456')
              AND sm.state != 'SENT'
            """.trimIndent()
        val addressPlanLines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $addressQuery").use { cursor ->
            while (cursor.moveToNext()) {
                addressPlanLines += cursor.getString(cursor.getColumnIndexOrThrow("detail"))
            }
        }
        val addressPlan = addressPlanLines.joinToString("\n")
        assertTrue(
            "Recipient address lookup must use idx_sched_recip_addr_uuid:\n$addressPlan",
            addressPlan.contains("idx_sched_recip_addr_uuid", ignoreCase = true),
        )
        assertFalse(
            "Recipient address lookup must not full-scan scheduled_message_recipients:\n$addressPlan",
            addressPlan.contains("SCAN scheduled_message_recipients", ignoreCase = true) ||
                addressPlan.contains("SCAN smr", ignoreCase = true),
        )
        assertFalse(
            "Recipient address lookup must not full-scan scheduled_messages:\n$addressPlan",
            addressPlan.contains("SCAN scheduled_messages", ignoreCase = true) ||
                addressPlan.contains("SCAN sm", ignoreCase = true),
        )
    }

    @Test
    fun getNonSentScheduleUuidsForVaultedTargets_handlesEmptyInputsDeduplicationSentExclusionAndChunking() =
        runTest {
            val now = 1_765_000_000_000L

            // Empty and invalid inputs must return empty without running empty IN clauses
            assertTrue(
                ledgerDao
                    .getNonSentScheduleUuidsForVaultedTargets(
                        threadIds = emptyList(),
                        normalizedAddresses = emptyList(),
                    ).isEmpty(),
            )
            assertTrue(
                ledgerDao
                    .getNonSentScheduleUuidsForVaultedTargets(
                        threadIds = listOf(0L, -1L),
                        normalizedAddresses = listOf("", "   "),
                    ).isEmpty(),
            )

            // Seed all non-sent states and SENT rows
            val nonSentStates = ScheduledMessageState.entries.filter { it != ScheduledMessageState.SENT }
            val expectedStateUuids =
                nonSentStates.mapIndexed { index, state ->
                    val uuid = "vaulted-state-${state.name.lowercase()}"
                    seedMessage(
                        scheduleUuid = uuid,
                        conversationId = 42L,
                        recipientAddress = "+15550100123",
                        state = state,
                        now = now + index * 1_000L,
                    )
                    uuid
                }

            // SENT messages matching vaulted thread & address must be excluded
            seedMessage(
                scheduleUuid = "vaulted-sent-thread42",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                state = ScheduledMessageState.SENT,
                now = now + 10_000L,
            )
            seedMessage(
                scheduleUuid = "vaulted-sent-address-only",
                conversationId = 0L,
                recipientAddress = "+15550100123",
                state = ScheduledMessageState.SENT,
                now = now + 11_000L,
            )

            // Group MMS matching two vaulted addresses in the same call must be deduplicated
            seedMessage(
                scheduleUuid = "vaulted-group-mms-dual-addr",
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson =
                    ScheduledMessageRecipientsCodec.encode(
                        listOf("+15550199999", "+1 (555) 010-0123", "+1 (555) 010-0456"),
                    ),
                isMms = true,
                state = ScheduledMessageState.SCHEDULED,
                now = now + 12_000L,
            )

            // Public control must be excluded
            seedMessage(
                scheduleUuid = "public-control-scheduled",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 13_000L,
            )

            // Match by both threadId and normalizedAddress -> deduplicated, SENT excluded
            val matched =
                ledgerDao.getNonSentScheduleUuidsForVaultedTargets(
                    threadIds = listOf(42L),
                    normalizedAddresses = listOf("+15550100123", "+15550100456"),
                )
            val expectedAll = expectedStateUuids + "vaulted-group-mms-dual-addr"
            assertEquals("Duplicate UUIDs must be deduplicated", expectedAll.size, matched.size)
            assertEquals(expectedAll.toSet(), matched.toSet())

            // Chunking > SQLITE_BIND_CHUNK_SIZE (500) for both threadIds and normalizedAddresses
            val highThreadId = 20_000L
            val highAddress = "+15550991234"
            seedMessage(
                scheduleUuid = "chunked-thread-match",
                conversationId = highThreadId,
                recipientAddress = "+15550188888",
                state = ScheduledMessageState.PAUSED,
                now = now + 14_000L,
            )
            seedMessage(
                scheduleUuid = "chunked-address-match",
                conversationId = 0L,
                recipientAddress = highAddress,
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 15_000L,
            )

            val largeThreadIds = (1_000L..2_100L).toList() + highThreadId
            val largeAddresses = (1..1_100).map { "+1555080${it.toString().padStart(4, '0')}" } + highAddress
            val chunkedMatched =
                ledgerDao.getNonSentScheduleUuidsForVaultedTargets(
                    threadIds = largeThreadIds,
                    normalizedAddresses = largeAddresses,
                )
            assertEquals(
                setOf("chunked-thread-match", "chunked-address-match"),
                chunkedMatched.toSet(),
            )
        }

    private suspend fun seedMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        groupRecipientsJson: String? = null,
        isMms: Boolean = false,
        state: ScheduledMessageState,
        now: Long,
    ) {
        val message =
            buildMessage(
                scheduleUuid = scheduleUuid,
                conversationId = conversationId,
                recipientAddress = recipientAddress,
                groupRecipientsJson = groupRecipientsJson,
                isMms = isMms,
                state = state,
                now = now,
            )
        ledgerDao.insertScheduledMessageWithParts(
            message = message,
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = message.bodyText.length,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = scheduleUuid.hashCode(),
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
    }

    private fun buildMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        groupRecipientsJson: String?,
        isMms: Boolean = false,
        state: ScheduledMessageState,
        now: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = scheduleUuid,
            conversationId = conversationId,
            recipientAddress = recipientAddress,
            recipientDisplayName = recipientAddress,
            groupRecipientsJson = groupRecipientsJson,
            isMms = isMms,
            bodyText = "Confidential body for $scheduleUuid",
            scheduledForEpochMillis = now + 60_000L,
            exactAlarmGranted = true,
            state = state.name,
            attemptCount = 0,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )
}
