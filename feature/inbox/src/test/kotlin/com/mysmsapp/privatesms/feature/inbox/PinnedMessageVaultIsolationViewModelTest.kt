package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MmsHideSnapshotBatchItem
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsHideSnapshotBatchItem
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PinnedMessageVaultIsolationViewModelTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun multiPageThread_singleSmsVaultAndTrash_clearsPinnedBannerAndDao() =
        runBlocking {
            assertSingleSmsTransitionInMultiPageThread(
                threadId = 10L,
                providerId = 202L,
                targetState = MessageStorageState.VAULT_OWNED,
            )
            assertSingleSmsTransitionInMultiPageThread(
                threadId = 11L,
                providerId = 203L,
                targetState = MessageStorageState.TRASH_OWNED,
            )
        }

    @Test
    fun multiPageThread_singleMmsVaultAndTrash_clearsPinnedBannerAndDao() =
        runBlocking {
            assertSingleMmsTransitionInMultiPageThread(
                threadId = 20L,
                providerId = 302L,
                targetState = MessageStorageState.VAULT_OWNED,
            )
            assertSingleMmsTransitionInMultiPageThread(
                threadId = 21L,
                providerId = 303L,
                targetState = MessageStorageState.TRASH_OWNED,
            )
        }

    @Test
    fun fullThreadVault_withEmptyLoadedRecords_clearsPinnedBannerAndDao() =
        runBlocking {
            val now = 1_765_000_000_000L
            val threadId = 30L
            val providerId = 402L
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:$providerId",
                    previewText = "VAULT_SECRET_CANARY_98765",
                    messageTimestampEpochMillis = now,
                    pinnedAtEpochMillis = now,
                ),
            )
            val meta = insertMeta(threadId, providerId, MessageProtocol.SMS, now)
            assertEquals("sms:$providerId", db.pinnedMessageDao().getPinnedMessage(threadId)?.messageId)
            val emptyRepo = FakeMultiPagePinRepo(threadId = threadId, newerPage = emptyList(), olderPage = emptyList())
            val vm = createViewModel(emptyRepo)
            vm.bindConversation(senderAddress = "+15550100030", threadId = threadId)
            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )
            // Empty loaded thread fails closed on bind and clears the pinned banner.
            assertNull(vm.uiState.value.pinnedMessage)

            // Re-seed a stale pin row before full-thread vault to verify VaultTrashDao also deletes it.
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:$providerId",
                    previewText = "VAULT_SECRET_CANARY_98765",
                    messageTimestampEpochMillis = now,
                    pinnedAtEpochMillis = now,
                ),
            )
            val tombstone =
                sampleTombstone(meta.messageMetaId, MessageProtocol.SMS, providerId, MessageStorageState.VAULT_OWNED, now)
            val vaultRule =
                VaultedThreadEntity(threadId = threadId, normalizedAddressKey = "+15550100030", lockedAtMillis = now)
            db.vaultTrashDao().commitHideSnapshotsBatchBeforeProviderDelete(
                smsItems =
                    listOf(
                        SmsHideSnapshotBatchItem(
                            updatedMeta = meta.copy(storageState = MessageStorageState.VAULT_OWNED, providerMessageId = null),
                            smsEnvelope = sampleArchivedSms(meta.messageMetaId, threadId, providerId, now),
                            tombstone = tombstone,
                            vaultThreadRule = vaultRule,
                        ),
                    ),
                mmsItems = emptyList(),
            )

            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
            assertNull(db.pinnedMessageDao().observePinnedMessage(threadId).first())
            assertTrue(db.pinnedMessageDao().getAllPinnedMessages().none { it.threadId == threadId })
            assertNull(vm.uiState.value.pinnedMessage)
        }

    @Test
    fun activeProviderBackedPin_inNonVaultedMultiPageThread_remainsVisibleAndJumpable() =
        runBlocking {
            val now = 1_765_000_000_000L
            val threadId = 40L
            val repo = createMultiPageRepo(threadId = threadId, pinnedOlderId = 101L, newerId = 202L, now = now)
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:101",
                    previewText = "Public gate code 5511",
                    messageTimestampEpochMillis = now - 10_000L,
                    pinnedAtEpochMillis = now,
                ),
            )

            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+15550100040", threadId = threadId)

            assertTrue(vm.uiState.value.hasMoreOlderMessages)
            assertEquals(
                "sms:101",
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )
            assertEquals(
                "Public gate code 5511",
                vm.uiState.value.pinnedMessage
                    ?.previewText,
            )
            assertFalse(
                vm.uiState.value.messages
                    .any { it.sms.messageId == "sms:101" },
            )

            vm.jumpToPinnedMessage()
            assertTrue(
                vm.uiState.value.messages
                    .any { it.sms.messageId == "sms:101" },
            )
            assertEquals("sms:101", vm.uiState.value.highlightedMessageId)
        }

    private suspend fun assertSingleSmsTransitionInMultiPageThread(
        threadId: Long,
        providerId: Long,
        targetState: MessageStorageState,
    ) {
        val now = 1_765_000_000_000L
        val repo = createMultiPageRepo(threadId = threadId, pinnedOlderId = 101L, newerId = providerId, now = now)
        db.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = threadId,
                messageId = "sms:$providerId",
                previewText = "VAULT_SECRET_CANARY_98765",
                messageTimestampEpochMillis = now,
                pinnedAtEpochMillis = now,
            ),
        )
        val meta = insertMeta(threadId, providerId, MessageProtocol.SMS, now)
        val vm = createViewModel(repo)
        vm.bindConversation(senderAddress = "+155501000$threadId", threadId = threadId)
        assertTrue(vm.uiState.value.hasMoreOlderMessages)
        assertEquals(
            "sms:$providerId",
            vm.uiState.value.pinnedMessage
                ?.messageId,
        )

        db.vaultTrashDao().commitHideSnapshotsBatchBeforeProviderDelete(
            smsItems =
                listOf(
                    SmsHideSnapshotBatchItem(
                        updatedMeta = meta.copy(storageState = targetState, providerMessageId = null),
                        smsEnvelope = sampleArchivedSms(meta.messageMetaId, threadId, providerId, now),
                        tombstone = sampleTombstone(meta.messageMetaId, MessageProtocol.SMS, providerId, targetState, now),
                        vaultThreadRule = null,
                    ),
                ),
            mmsItems = emptyList(),
        )

        assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        assertNull(db.pinnedMessageDao().observePinnedMessage(threadId).first())
        assertNull(vm.uiState.value.pinnedMessage)
    }

    private suspend fun assertSingleMmsTransitionInMultiPageThread(
        threadId: Long,
        providerId: Long,
        targetState: MessageStorageState,
    ) {
        val now = 1_765_000_000_000L
        val repo = createMultiPageRepo(threadId = threadId, pinnedOlderId = 101L, newerId = 202L, now = now)
        db.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = threadId,
                messageId = "mms:$providerId",
                previewText = "VAULT_SECRET_MMS_98765",
                messageTimestampEpochMillis = now,
                pinnedAtEpochMillis = now,
            ),
        )
        val meta = insertMeta(threadId, providerId, MessageProtocol.MMS, now)
        val vm = createViewModel(repo)
        vm.bindConversation(senderAddress = "+155501000$threadId", threadId = threadId)
        assertTrue(vm.uiState.value.hasMoreOlderMessages)
        assertEquals(
            "mms:$providerId",
            vm.uiState.value.pinnedMessage
                ?.messageId,
        )

        db.vaultTrashDao().commitHideSnapshotsBatchBeforeProviderDelete(
            smsItems = emptyList(),
            mmsItems =
                listOf(
                    MmsHideSnapshotBatchItem(
                        updatedMeta = meta.copy(storageState = targetState, providerMessageId = null),
                        pdu = sampleArchivedMmsPdu(meta.messageMetaId, threadId, providerId, now),
                        addrs = emptyList(),
                        parts = emptyList(),
                        tombstone = sampleTombstone(meta.messageMetaId, MessageProtocol.MMS, providerId, targetState, now),
                        vaultThreadRule = null,
                    ),
                ),
        )

        assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        assertNull(db.pinnedMessageDao().observePinnedMessage(threadId).first())
        assertNull(vm.uiState.value.pinnedMessage)
    }

    private fun createViewModel(repo: TelephonyThreadRepository): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            ioDispatcher = Dispatchers.Unconfined,
            pinnedMessageDao = db.pinnedMessageDao(),
        )

    private fun createMultiPageRepo(
        threadId: Long,
        pinnedOlderId: Long,
        newerId: Long,
        now: Long,
    ): FakeMultiPagePinRepo {
        val address = "+155501000$threadId"
        val older =
            listOf(
                ThreadSmsRecord(
                    providerId = pinnedOlderId,
                    threadId = threadId,
                    address = address,
                    body = "Public gate code 5511",
                    timestampEpochMs = now - 10_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )
        val newer =
            listOf(
                ThreadSmsRecord(
                    providerId = newerId,
                    threadId = threadId,
                    address = address,
                    body = "VAULT_SECRET_CANARY_98765",
                    timestampEpochMs = now,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                ),
            )
        return FakeMultiPagePinRepo(threadId = threadId, newerPage = newer, olderPage = older)
    }

    private suspend fun insertMeta(
        threadId: Long,
        providerId: Long,
        protocol: MessageProtocol,
        now: Long,
    ): MessageMetaEntity {
        val insertedId =
            db.vaultTrashDao().insertMessageMeta(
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
        return requireNotNull(db.vaultTrashDao().getMessageMetaById(insertedId))
    }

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
            subject = "VAULT_SECRET_MMS_98765",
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

    private class FakeMultiPagePinRepo(
        private val threadId: Long,
        private val newerPage: List<ThreadSmsRecord>,
        private val olderPage: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = olderPage + newerPage

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage =
            if (beforeTimestampEpochMs == null && beforeCursor == null) {
                ThreadMessagePage(records = newerPage, hasMoreOlder = olderPage.isNotEmpty())
            } else {
                ThreadMessagePage(records = olderPage, hasMoreOlder = false)
            }

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = newerPage.size + olderPage.size,
                maxSmsId = (newerPage + olderPage).maxOfOrNull { it.providerId } ?: 0L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun resolveThreadId(address: String): Long = threadId

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }
}
