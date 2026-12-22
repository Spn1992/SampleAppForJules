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
            // Vaulted by normalized address when conversation_id = 0
            seedMessage(
                scheduleUuid = "vaulted-address-only",
                conversationId = 0L,
                recipientAddress = "+15550100123",
                state = ScheduledMessageState.SCHEDULED,
                now = now + 2_000L,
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

            val allWithParts = ledgerDao.observeAllWithParts().first()
            assertEquals(
                setOf("public-scheduled-thread99", "public-attention-thread99"),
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

            val vaultedConversationRows =
                ledgerDao.observeScheduledMessagesForConversation(ScheduledMessageState.SCHEDULED.name, 42L).first()
            assertTrue("Vaulted conversation must return zero rows", vaultedConversationRows.isEmpty())

            val publicConversationRows =
                ledgerDao.observeScheduledMessagesForConversation(ScheduledMessageState.SCHEDULED.name, 99L).first()
            assertEquals(
                listOf("public-scheduled-thread99"),
                publicConversationRows.map { it.scheduleUuid },
            )

            val scheduledByState = ledgerDao.observeScheduledMessagesByState(ScheduledMessageState.SCHEDULED.name).first()
            assertEquals(
                listOf("public-scheduled-thread99"),
                scheduledByState.map { it.scheduleUuid },
            )

            val pendingScheduled = ledgerDao.getPendingScheduledMessages()
            assertEquals(
                listOf("public-scheduled-thread99"),
                pendingScheduled.map { it.scheduleUuid },
            )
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
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE vtr.normalized_address_key = sm.recipient_address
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
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE vtr.normalized_address_key = sm.recipient_address
                )
                """.trimIndent(),
                """
                SELECT * FROM scheduled_messages
                WHERE state = 'SCHEDULED'
                  AND NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE scheduled_messages.conversation_id > 0
                      AND vtr.thread_id = scheduled_messages.conversation_id
                )
                  AND NOT EXISTS (
                    SELECT 1 FROM vaulted_thread_rule vtr
                    WHERE vtr.normalized_address_key != ''
                      AND vtr.normalized_address_key = scheduled_messages.recipient_address
                )
                ORDER BY scheduled_for_epoch_millis ASC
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

    private suspend fun seedMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        state: ScheduledMessageState,
        now: Long,
    ) {
        val message =
            buildMessage(
                scheduleUuid = scheduleUuid,
                conversationId = conversationId,
                recipientAddress = recipientAddress,
                groupRecipientsJson = null,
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
        state: ScheduledMessageState,
        now: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = scheduleUuid,
            conversationId = conversationId,
            recipientAddress = recipientAddress,
            recipientDisplayName = recipientAddress,
            groupRecipientsJson = groupRecipientsJson,
            bodyText = "Confidential body for $scheduleUuid",
            scheduledForEpochMillis = now + 60_000L,
            exactAlarmGranted = true,
            state = state.name,
            attemptCount = 0,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )
}
