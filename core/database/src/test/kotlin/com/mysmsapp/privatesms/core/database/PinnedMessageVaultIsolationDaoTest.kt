package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.first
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
class PinnedMessageVaultIsolationDaoTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var pinnedDao: PinnedMessageDao
    private lateinit var vaultTrashDao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        pinnedDao = db.pinnedMessageDao()
        vaultTrashDao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun commitSmsSnapshot_vaultAndTrash_deletesPinnedMessageAndClearsQueries() =
        runTest {
            assertSmsTransitionClearsPin(
                threadId = 10L,
                providerId = 202L,
                targetState = MessageStorageState.VAULT_OWNED,
                vaultThreadRule = null,
            )
            assertSmsTransitionClearsPin(
                threadId = 11L,
                providerId = 203L,
                targetState = MessageStorageState.TRASH_OWNED,
                vaultThreadRule = null,
            )
        }

    @Test
    fun commitMmsSnapshot_vaultAndTrash_deletesPinnedMessageAndClearsQueries() =
        runTest {
            assertMmsTransitionClearsPin(
                threadId = 20L,
                providerId = 302L,
                targetState = MessageStorageState.VAULT_OWNED,
                vaultThreadRule = null,
            )
            assertMmsTransitionClearsPin(
                threadId = 21L,
                providerId = 303L,
                targetState = MessageStorageState.TRASH_OWNED,
                vaultThreadRule = null,
            )
        }

    @Test
    fun commitSnapshotWithVaultThreadRule_deletesAnyPinnedMessageInThread() =
        runTest {
            val now = 1_765_000_000_000L
            // Pin a different message (sms:999) in thread 30, then vault sms:301 with a thread rule.
            pinnedDao.pinMessage(samplePin(threadId = 30L, messageId = "sms:999", now = now))
            assertNotNull(pinnedDao.getPinnedMessage(30L))

            val meta = insertProviderBackedMeta(threadId = 30L, providerId = 301L, protocol = MessageProtocol.SMS, now = now)
            vaultTrashDao.commitHideSnapshotsBatchBeforeProviderDelete(
                smsItems =
                    listOf(
                        SmsHideSnapshotBatchItem(
                            updatedMeta = meta.copy(storageState = MessageStorageState.VAULT_OWNED, providerMessageId = null),
                            smsEnvelope = sampleArchivedSms(meta.messageMetaId, threadId = 30L, providerId = 301L, now = now),
                            tombstone =
                                sampleTombstone(
                                    meta.messageMetaId,
                                    MessageProtocol.SMS,
                                    301L,
                                    MessageStorageState.VAULT_OWNED,
                                    now,
                                ),
                            vaultThreadRule =
                                VaultedThreadEntity(
                                    threadId = 30L,
                                    normalizedAddressKey = "+15550100030",
                                    lockedAtMillis = now,
                                ),
                        ),
                    ),
                mmsItems = emptyList(),
            )

            assertNull(pinnedDao.getPinnedMessage(30L))
            assertNull(pinnedDao.observePinnedMessage(30L).first())
            // Verify row is actually removed from pinned_messages table even if rule is later deleted.
            vaultTrashDao.deleteVaultedThreadsByIds(listOf(30L))
            assertNull(pinnedDao.getPinnedMessage(30L))
        }

    @Test
    fun pinnedDaoQueries_excludeVaultedThreadAndSuppressedSmsOrMmsWhileKeepingPublicPin() =
        runTest {
            val now = 1_765_000_000_000L

            // 1. Direct vaulted_thread_rule without deleting pinned_messages row
            pinnedDao.pinMessage(samplePin(threadId = 40L, messageId = "sms:401", now = now))
            vaultTrashDao.upsertVaultedThread(
                VaultedThreadEntity(threadId = 40L, normalizedAddressKey = "+15550100040", lockedAtMillis = now),
            )
            assertNull(pinnedDao.getPinnedMessage(40L))
            assertNull(pinnedDao.observePinnedMessage(40L).first())

            // 2. Direct suppression_tombstone for VAULT_OWNED SMS and TRASH_OWNED MMS
            pinnedDao.pinMessage(samplePin(threadId = 41L, messageId = "sms:411", now = now))
            val smsMeta = insertProviderBackedMeta(threadId = 41L, providerId = 411L, protocol = MessageProtocol.SMS, now = now)
            vaultTrashDao.upsertSuppressionTombstone(
                sampleTombstone(smsMeta.messageMetaId, MessageProtocol.SMS, 411L, MessageStorageState.VAULT_OWNED, now),
            )
            assertNull(pinnedDao.getPinnedMessage(41L))
            assertNull(pinnedDao.observePinnedMessage(41L).first())

            pinnedDao.pinMessage(samplePin(threadId = 42L, messageId = "mms:421", now = now))
            val mmsMeta = insertProviderBackedMeta(threadId = 42L, providerId = 421L, protocol = MessageProtocol.MMS, now = now)
            vaultTrashDao.upsertSuppressionTombstone(
                sampleTombstone(mmsMeta.messageMetaId, MessageProtocol.MMS, 421L, MessageStorageState.TRASH_OWNED, now),
            )
            assertNull(pinnedDao.getPinnedMessage(42L))
            assertNull(pinnedDao.observePinnedMessage(42L).first())

            // 3. Active PROVIDER_BACKED pin in a non-vaulted thread remains visible
            pinnedDao.pinMessage(samplePin(threadId = 99L, messageId = "sms:991", now = now, preview = "Public gate code 5511"))
            val fetched = pinnedDao.getPinnedMessage(99L)
            val observed = pinnedDao.observePinnedMessage(99L).first()
            assertEquals("sms:991", fetched?.messageId)
            assertEquals("Public gate code 5511", fetched?.previewText)
            assertEquals(fetched, observed)
        }

    @Test
    fun unpinThreads_removesMultipleTargetsWhilePreservingSibling() =
        runTest {
            val now = 1_765_000_000_000L
            pinnedDao.pinMessages(
                listOf(
                    samplePin(threadId = 201L, messageId = "sms:2010", now = now, preview = "Target 1"),
                    samplePin(threadId = 202L, messageId = "sms:2020", now = now, preview = "Target 2"),
                    samplePin(threadId = 203L, messageId = "sms:2030", now = now, preview = "Sibling"),
                ),
            )

            pinnedDao.unpinThreads(listOf(201L, 202L, 201L))

            assertNull(pinnedDao.getPinnedMessage(201L))
            assertNull(pinnedDao.getPinnedMessage(202L))
            assertEquals("sms:2030", pinnedDao.getPinnedMessage(203L)?.messageId)
        }

    @Test
    fun unpinThreads_emptyAndNonPositiveIds_leaveExistingPinsUntouched() =
        runTest {
            val now = 1_765_000_000_000L
            pinnedDao.pinMessage(samplePin(threadId = 210L, messageId = "sms:2100", now = now, preview = "Keep me"))

            pinnedDao.unpinThreads(emptyList())
            pinnedDao.unpinThreads(listOf(0L, -1L, -999L))

            assertEquals("sms:2100", pinnedDao.getPinnedMessage(210L)?.messageId)
        }

    @Test
    fun unpinThreads_over500Ids_deletesAcrossChunksAndKeepsSibling() =
        runTest {
            val now = 1_765_000_000_000L
            val targetIds = (1_001L..1_550L).toList()
            val siblingThreadId = 9_999L
            val pins =
                targetIds.map { threadId ->
                    samplePin(threadId = threadId, messageId = "sms:$threadId", now = now, preview = "Pin $threadId")
                } + samplePin(threadId = siblingThreadId, messageId = "sms:$siblingThreadId", now = now, preview = "Sibling")
            pinnedDao.pinMessages(pins)

            pinnedDao.unpinThreads(targetIds + listOf(1_001L, 0L, -5L))

            val remaining = pinnedDao.getAllPinnedMessages()
            assertEquals(1, remaining.size)
            assertEquals(siblingThreadId, remaining.single().threadId)
        }

    @Test
    fun multiPinThread_tombstoningOnePinHidesOnlyThatPin_andVaultingThreadClearsAllPins() =
        runTest {
            val now = 1_765_500_000_000L
            val threadId = 777L
            pinnedDao.pinMessages(
                listOf(
                    samplePin(threadId = threadId, messageId = "sms:7771", now = now, preview = "Pin 1"),
                    samplePin(threadId = threadId, messageId = "sms:7772", now = now + 1_000L, preview = "Pin 2"),
                    samplePin(threadId = threadId, messageId = "sms:7773", now = now + 2_000L, preview = "Pin 3"),
                ),
            )
            assertEquals(
                listOf("sms:7773", "sms:7772", "sms:7771"),
                pinnedDao.getPinnedMessages(threadId).map { it.messageId },
            )

            // Tombstoning only sms:7772 hides it from visible queries while leaving sms:7773 and sms:7771 visible.
            val meta2 = insertProviderBackedMeta(threadId = threadId, providerId = 7772L, protocol = MessageProtocol.SMS, now = now)
            vaultTrashDao.upsertSuppressionTombstone(
                sampleTombstone(meta2.messageMetaId, MessageProtocol.SMS, 7772L, MessageStorageState.TRASH_OWNED, now),
            )
            assertEquals(
                listOf("sms:7773", "sms:7771"),
                pinnedDao.getPinnedMessages(threadId).map { it.messageId },
            )
            assertEquals(
                listOf("sms:7773", "sms:7771"),
                pinnedDao.observePinnedMessages(threadId).first().map { it.messageId },
            )

            // Vaulting the thread via commitHideSnapshotsBatchBeforeProviderDelete clears all pins in that thread.
            val meta1 = insertProviderBackedMeta(threadId = threadId, providerId = 7771L, protocol = MessageProtocol.SMS, now = now)
            vaultTrashDao.commitHideSnapshotsBatchBeforeProviderDelete(
                smsItems =
                    listOf(
                        SmsHideSnapshotBatchItem(
                            updatedMeta = meta1.copy(storageState = MessageStorageState.VAULT_OWNED, providerMessageId = null),
                            smsEnvelope = sampleArchivedSms(meta1.messageMetaId, threadId = threadId, providerId = 7771L, now = now),
                            tombstone =
                                sampleTombstone(
                                    meta1.messageMetaId,
                                    MessageProtocol.SMS,
                                    7771L,
                                    MessageStorageState.VAULT_OWNED,
                                    now,
                                ),
                            vaultThreadRule =
                                VaultedThreadEntity(
                                    threadId = threadId,
                                    normalizedAddressKey = "+15550100777",
                                    lockedAtMillis = now,
                                ),
                        ),
                    ),
                mmsItems = emptyList(),
            )
            assertEquals(emptyList<PinnedMessageEntity>(), pinnedDao.getPinnedMessages(threadId))
            assertEquals(emptyList<PinnedMessageEntity>(), pinnedDao.getAllPinnedMessages().filter { it.threadId == threadId })
        }

    @Test
    fun visiblePinnedMessageQuery_explainQueryPlanUsesCompositeTombstoneIndexWithoutListSubquery() {
        val sqliteDb = db.openHelper.readableDatabase
        val plan =
            queryPlanLines(
                sqliteDb = sqliteDb,
                sql = VISIBLE_PINNED_MESSAGE_SQL.replace(":threadId", "?"),
                bindArgs = arrayOf(42L),
            )
        val formattedPlan = plan.joinToString("\n")

        assertTrue(
            "Expected indexed SEARCH on suppression_tombstone composite index, got:\n$formattedPlan",
            plan.any { line ->
                line.contains("SEARCH", ignoreCase = true) &&
                    line.contains("index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id") &&
                    line.contains("ownership_state=? AND protocol=? AND suppressed_provider_id=?")
            },
        )
        assertFalse(
            "Expected no ephemeral LIST SUBQUERY in query plan, got:\n$formattedPlan",
            plan.any { it.contains("LIST SUBQUERY", ignoreCase = true) },
        )
    }

    @Test
    fun pinnedDaoQueries_hideCanonicalTombstonedIdsWhilePreservingNonCanonicalIds() =
        runTest {
            val now = 1_766_000_000_000L
            val threadId = 888L
            pinnedDao.pinMessages(
                listOf(
                    samplePin(threadId = threadId, messageId = "sms:500", now = now + 6_000L, preview = "Canonical SMS"),
                    samplePin(threadId = threadId, messageId = "mms:500", now = now + 5_000L, preview = "Canonical MMS"),
                    samplePin(threadId = threadId, messageId = "sms:0500", now = now + 4_000L, preview = "Leading zero"),
                    samplePin(threadId = threadId, messageId = "sms:500abc", now = now + 3_000L, preview = "Trailing text"),
                    samplePin(threadId = threadId, messageId = "SMS:500", now = now + 2_000L, preview = "Uppercase prefix"),
                    samplePin(threadId = threadId, messageId = "invalid-id", now = now + 1_000L, preview = "Malformed ID"),
                    samplePin(threadId = threadId, messageId = "mms:600", now = now, preview = "Cross-protocol MMS"),
                ),
            )

            val smsMeta500 = insertProviderBackedMeta(threadId = threadId, providerId = 500L, protocol = MessageProtocol.SMS, now = now)
            vaultTrashDao.upsertSuppressionTombstone(
                sampleTombstone(smsMeta500.messageMetaId, MessageProtocol.SMS, 500L, MessageStorageState.VAULT_OWNED, now),
            )
            val mmsMeta500 = insertProviderBackedMeta(threadId = threadId, providerId = 500L, protocol = MessageProtocol.MMS, now = now)
            vaultTrashDao.upsertSuppressionTombstone(
                sampleTombstone(mmsMeta500.messageMetaId, MessageProtocol.MMS, 500L, MessageStorageState.TRASH_OWNED, now),
            )
            val smsMeta600 = insertProviderBackedMeta(threadId = threadId, providerId = 600L, protocol = MessageProtocol.SMS, now = now)
            vaultTrashDao.upsertSuppressionTombstone(
                sampleTombstone(smsMeta600.messageMetaId, MessageProtocol.SMS, 600L, MessageStorageState.VAULT_OWNED, now),
            )

            val expectedVisibleIds = listOf("sms:0500", "sms:500abc", "SMS:500", "invalid-id", "mms:600")
            assertEquals(expectedVisibleIds, pinnedDao.getPinnedMessages(threadId).map { it.messageId })
            assertEquals(expectedVisibleIds, pinnedDao.observePinnedMessages(threadId).first().map { it.messageId })
        }

    private fun queryPlanLines(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any>,
    ): List<String> {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailColumnIndex = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailColumnIndex)
            }
        }
        return lines
    }

    private suspend fun assertSmsTransitionClearsPin(
        threadId: Long,
        providerId: Long,
        targetState: MessageStorageState,
        vaultThreadRule: VaultedThreadEntity?,
    ) {
        val now = 1_765_000_000_000L
        pinnedDao.pinMessage(samplePin(threadId = threadId, messageId = "sms:$providerId", now = now))
        val meta = insertProviderBackedMeta(threadId = threadId, providerId = providerId, protocol = MessageProtocol.SMS, now = now)

        vaultTrashDao.commitHideSnapshotsBatchBeforeProviderDelete(
            smsItems =
                listOf(
                    SmsHideSnapshotBatchItem(
                        updatedMeta = meta.copy(storageState = targetState, providerMessageId = null),
                        smsEnvelope = sampleArchivedSms(meta.messageMetaId, threadId = threadId, providerId = providerId, now = now),
                        tombstone = sampleTombstone(meta.messageMetaId, MessageProtocol.SMS, providerId, targetState, now),
                        vaultThreadRule = vaultThreadRule,
                    ),
                ),
            mmsItems = emptyList(),
        )

        assertNull(pinnedDao.getPinnedMessage(threadId))
        assertNull(pinnedDao.observePinnedMessage(threadId).first())
        // Confirm row was deleted from pinned_messages rather than only hidden by tombstone.
        vaultTrashDao.deleteTombstoneForMessage(meta.messageMetaId)
        assertNull(pinnedDao.getPinnedMessage(threadId))
    }

    private suspend fun assertMmsTransitionClearsPin(
        threadId: Long,
        providerId: Long,
        targetState: MessageStorageState,
        vaultThreadRule: VaultedThreadEntity?,
    ) {
        val now = 1_765_000_000_000L
        pinnedDao.pinMessage(samplePin(threadId = threadId, messageId = "mms:$providerId", now = now))
        val meta = insertProviderBackedMeta(threadId = threadId, providerId = providerId, protocol = MessageProtocol.MMS, now = now)

        vaultTrashDao.commitHideSnapshotsBatchBeforeProviderDelete(
            smsItems = emptyList(),
            mmsItems =
                listOf(
                    MmsHideSnapshotBatchItem(
                        updatedMeta = meta.copy(storageState = targetState, providerMessageId = null),
                        pdu = sampleArchivedMmsPdu(meta.messageMetaId, threadId = threadId, providerId = providerId, now = now),
                        addrs = emptyList(),
                        parts = emptyList(),
                        tombstone = sampleTombstone(meta.messageMetaId, MessageProtocol.MMS, providerId, targetState, now),
                        vaultThreadRule = vaultThreadRule,
                    ),
                ),
        )

        assertNull(pinnedDao.getPinnedMessage(threadId))
        assertNull(pinnedDao.observePinnedMessage(threadId).first())
        vaultTrashDao.deleteTombstoneForMessage(meta.messageMetaId)
        assertNull(pinnedDao.getPinnedMessage(threadId))
    }

    @Test
    fun visiblePinnedQueries_excludePreRegisteredVaultNormalizedAddressesWhileKeepingPublicPin() =
        runTest {
            val now = 1_765_800_000_000L
            // Pre-registered Vault contact has thread 810 (no vaulted_thread_rule row!)
            insertProviderBackedMeta(threadId = 810L, providerId = 8101L, protocol = MessageProtocol.SMS, now = now)
            pinnedDao.pinMessage(samplePin(threadId = 810L, messageId = "sms:8101", now = now, preview = "Secret pre-reg pin"))

            // Public contact has thread 811
            insertProviderBackedMeta(threadId = 811L, providerId = 8111L, protocol = MessageProtocol.SMS, now = now)
            pinnedDao.pinMessage(samplePin(threadId = 811L, messageId = "sms:8111", now = now, preview = "Public pin"))

            val excluded = listOf("+155501000810")
            assertTrue(
                pinnedDao
                    .getVisiblePinnedMessages(
                        threadId = 810L,
                        hasExcludedVaultAddresses = true,
                        excludedVaultAddresses = excluded,
                    ).isEmpty(),
            )
            assertTrue(
                pinnedDao
                    .observeVisiblePinnedMessages(
                        threadId = 810L,
                        hasExcludedVaultAddresses = true,
                        excludedVaultAddresses = excluded,
                    ).first()
                    .isEmpty(),
            )
            assertEquals(
                listOf("sms:8111"),
                pinnedDao
                    .getVisiblePinnedMessages(
                        threadId = 811L,
                        hasExcludedVaultAddresses = true,
                        excludedVaultAddresses = excluded,
                    ).map { it.messageId },
            )
        }

    private suspend fun insertProviderBackedMeta(
        threadId: Long,
        providerId: Long,
        protocol: MessageProtocol,
        now: Long,
    ): MessageMetaEntity {
        val insertedId =
            vaultTrashDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = "+155501000$threadId",
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = "Contact $threadId",
                    previewSummary = "VAULT_SECRET_CANARY_98765",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        return requireNotNull(vaultTrashDao.getMessageMetaById(insertedId))
    }

    private fun samplePin(
        threadId: Long,
        messageId: String,
        now: Long,
        preview: String = "VAULT_SECRET_CANARY_98765",
    ): PinnedMessageEntity =
        PinnedMessageEntity(
            threadId = threadId,
            messageId = messageId,
            previewText = preview,
            messageTimestampEpochMillis = now,
            pinnedAtEpochMillis = now,
        )

    private fun sampleTombstone(
        messageMetaId: Long,
        protocol: MessageProtocol,
        providerId: Long,
        state: MessageStorageState,
        now: Long,
    ): SuppressionTombstoneEntity =
        SuppressionTombstoneEntity(
            messageMetaId = messageMetaId,
            protocol = protocol,
            suppressedProviderId = providerId,
            suppressedProviderUri = "content://${protocol.name.lowercase()}/$providerId",
            envelopeFingerprint = "fp-$protocol-$providerId",
            ownershipState = state,
            createdAtMillis = now,
        )

    private fun sampleArchivedSms(
        messageMetaId: Long,
        threadId: Long,
        providerId: Long,
        now: Long,
    ): ArchivedSmsEnvelopeEntity =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = messageMetaId,
            originalProviderId = providerId,
            originalThreadId = threadId,
            address = "+155501000$threadId",
            body = "VAULT_SECRET_CANARY_98765",
            dateMillis = now,
            dateSentMillis = now,
            smsType = 1,
            read = true,
            seen = true,
            status = -1,
            subject = null,
            serviceCenter = null,
            protocolId = null,
            replyPathPresent = false,
            locked = false,
            subId = 1,
            errorCode = 0,
            creator = null,
            person = null,
        )

    private fun sampleArchivedMmsPdu(
        messageMetaId: Long,
        threadId: Long,
        providerId: Long,
        now: Long,
    ): ArchivedMmsPduEntity =
        ArchivedMmsPduEntity(
            messageMetaId = messageMetaId,
            originalPduId = providerId,
            originalThreadId = threadId,
            msgBox = 1,
            dateSeconds = now / 1_000L,
            dateSentSeconds = now / 1_000L,
            read = true,
            seen = true,
            messageIdHeader = null,
            subject = "VAULT_SECRET_CANARY_98765",
            subjectCharset = null,
            contentType = "application/vnd.wap.multipart.related",
            contentLocation = null,
            expiry = null,
            messageClass = null,
            pduMessageType = 132,
            mmsVersion = 18,
            messageSize = 128L,
            priority = 129,
            readReport = null,
            reportAllowed = null,
            responseStatus = null,
            status = null,
            transactionId = null,
            retrieveStatus = null,
            retrieveText = null,
            retrieveTextCharset = null,
            readStatus = null,
            contentClass = null,
            responseText = null,
            deliveryTime = null,
            deliveryReport = null,
            locked = false,
            subId = 1,
            textOnly = true,
            creator = null,
        )
}
