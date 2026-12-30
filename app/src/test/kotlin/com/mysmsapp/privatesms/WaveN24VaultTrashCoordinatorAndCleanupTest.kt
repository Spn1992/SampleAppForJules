package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.notifications.ConversationBubbleSupport
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadDraftTarget
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN24VaultTrashCoordinatorAndCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var provider: CoordinatorFakeSmsProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler
    private lateinit var sorter: RecordingBackgroundInboxSorter
    private lateinit var dispatcher: RecordingNotificationDispatcher
    private lateinit var threadRepository: RecordingDraftThreadRepository
    private lateinit var coordinator: ConversationVaultTrashCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        provider = CoordinatorFakeSmsProvider()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_crypto"), EphemeralAesGcmKeyWrapper())
        stateMachine = VaultTrashStateMachine(db.vaultTrashDao(), provider, crypto)
        reconciler = TelephonySyncReconciler(db.vaultTrashDao(), provider, stateMachine)
        sorter = RecordingBackgroundInboxSorter()
        dispatcher = RecordingNotificationDispatcher()
        threadRepository = RecordingDraftThreadRepository()
        coordinator =
            ConversationVaultTrashCoordinator(
                context = context,
                privateSmsDatabase = Lazy { db },
                vaultTrashStateMachine = Lazy { stateMachine },
                telephonySyncReconciler = Lazy { reconciler },
                backgroundInboxSorter = sorter,
                smsNotificationDispatcher = Lazy { dispatcher },
                telephonyThreadRepository = Lazy { threadRepository },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `transitionThreadsInVaultTrash cancels notifications and revokes shortcuts on lockToVault`() =
        runTest {
            provider.addSms(threadId = 41L, address = "+919800000041", body = "Vault candidate")
            reconciler.reconcileWithProvider()
            val pinnedChat = publishShortcuts(threadId = 41L, sender = "+919800000041")

            val transitioned =
                coordinator.transitionThreadsInVaultTrash(
                    threads = listOf(sampleThreadSummary(threadId = 41L, sender = "+919800000041", snippet = "Vault candidate")),
                    moveToTrash = false,
                )

            assertEquals(1, transitioned.size)
            assertEquals(listOf(41L to "+919800000041"), dispatcher.canceledConversations)
            assertEquals(1, sorter.refreshCalls)
            val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
            val remainingLongLived =
                ShortcutManagerCompat
                    .getShortcuts(
                        context,
                        ShortcutManagerCompat.FLAG_MATCH_CACHED or ShortcutManagerCompat.FLAG_MATCH_DYNAMIC,
                    ).map { it.id }
            assertFalse(
                remainingLongLived.contains(
                    ConversationBubbleSupport.shortcutIdForConversation(41L, "+919800000041"),
                ),
            )
            assertTrue(
                "Locked pinned chat_* shortcut must be disabled",
                runCatching {
                    shortcutManager.requestPinShortcut(pinnedChat.toShortcutInfo(), null)
                }.exceptionOrNull() is IllegalArgumentException,
            )
        }

    @Test
    fun `transitionSenderInVaultTrash cancels notifications and revokes shortcuts on moveToTrash`() =
        runTest {
            provider.addSms(threadId = 52L, address = "+919800000052", body = "Trash candidate")
            reconciler.reconcileWithProvider()
            val pinnedChat = publishShortcuts(threadId = 52L, sender = "+919800000052")

            val transitioned =
                coordinator.transitionSenderInVaultTrash(
                    senderAddress = "+919800000052",
                    threadId = 52L,
                    moveToTrash = true,
                )

            assertEquals(1, transitioned.size)
            assertEquals(listOf(52L to "+919800000052"), dispatcher.canceledConversations)
            assertEquals(1, sorter.refreshCalls)
            val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
            assertTrue(
                "Trashed pinned chat_* shortcut must be disabled",
                runCatching {
                    shortcutManager.requestPinShortcut(pinnedChat.toShortcutInfo(), null)
                }.exceptionOrNull() is IllegalArgumentException,
            )
        }

    @Test
    fun `coordinator propagates CancellationException from VaultTrashStateMachine`() =
        runTest {
            provider.addSms(threadId = 63L, address = "+919800000063", body = "Cancel test")
            reconciler.reconcileWithProvider()
            val metaId =
                db
                    .vaultTrashDao()
                    .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                    .single()
                    .messageMetaId

            val cancellingCoordinator =
                ConversationVaultTrashCoordinator(
                    context = context,
                    privateSmsDatabase = Lazy { db },
                    vaultTrashStateMachine = Lazy { throw CancellationException("cancelled") },
                    telephonySyncReconciler = Lazy { reconciler },
                    backgroundInboxSorter = sorter,
                    smsNotificationDispatcher = Lazy { dispatcher },
                )

            var caughtThread = false
            try {
                cancellingCoordinator.transitionThreadsInVaultTrash(
                    threads = listOf(sampleThreadSummary(threadId = 63L, sender = "+919800000063", snippet = "Cancel test")),
                    moveToTrash = false,
                )
            } catch (_: CancellationException) {
                caughtThread = true
            }
            assertTrue("transitionThreadsInVaultTrash must propagate CancellationException", caughtThread)

            var caughtRestore = false
            try {
                cancellingCoordinator.restoreTrashedMetaIds(listOf(metaId))
            } catch (_: CancellationException) {
                caughtRestore = true
            }
            assertTrue("restoreTrashedMetaIds must propagate CancellationException", caughtRestore)
        }

    @Test
    fun `handleActivityStopSessionLock only locks when last visible activity stops`() {
        val tracker = AppForegroundActivityTracker()
        val vaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
            }
        val financeAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockWithBiometricSuccess()
            }

        val first = Robolectric.buildActivity(Activity::class.java).create().get()
        val second = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(first)
        tracker.onActivityStarted(second)

        handleActivityStopSessionLock(
            activity = second,
            foregroundActivityTracker = tracker,
            vaultAuthSessionManager = vaultAuth,
            financeAuthSessionManager = financeAuth,
            smsNotificationDispatcherProvider = { dispatcher },
        )
        assertTrue(vaultAuth.isUnlocked.value)
        assertTrue(financeAuth.isFinanceUnlocked.value)

        handleActivityStopSessionLock(
            activity = first,
            foregroundActivityTracker = tracker,
            vaultAuthSessionManager = vaultAuth,
            financeAuthSessionManager = financeAuth,
            smsNotificationDispatcherProvider = { dispatcher },
        )
        assertFalse(vaultAuth.isUnlocked.value)
        assertFalse(financeAuth.isFinanceUnlocked.value)
    }

    @Test
    fun `lazyConversationVaultTrashCoordinator guards uninitialized smsNotificationDispatcher`() =
        runTest {
            provider.addSms(threadId = 64L, address = "+919800000064", body = "Factory test")
            reconciler.reconcileWithProvider()

            lateinit var uninitializedDispatcher: Lazy<SmsNotificationDispatcher>
            val factoryCoordinator by context.lazyConversationVaultTrashCoordinator(
                privateSmsDatabase = { Lazy { db } },
                vaultTrashStateMachine = { Lazy { stateMachine } },
                telephonySyncReconciler = { Lazy { reconciler } },
                backgroundInboxSorter = { sorter },
                smsNotificationDispatcher = { uninitializedDispatcher },
            )

            val moved =
                factoryCoordinator.transitionSenderInVaultTrash(
                    senderAddress = "+919800000064",
                    threadId = 64L,
                    moveToTrash = true,
                )
            assertEquals(1, moved.size)
            assertEquals(0, dispatcher.canceledConversations.size)
        }

    private fun sampleThreadSummary(
        threadId: Long,
        sender: String,
        snippet: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = sender,
            avatarInitials = "TC",
            snippet = snippet,
            isMms = false,
            timestampEpochMs = 1_730_000_000_000L,
            formattedTimestamp = "12:00",
            unreadCount = 1,
        )

    private fun publishShortcuts(
        threadId: Long,
        sender: String,
    ): ShortcutInfoCompat {
        val convId = requireNotNull(ConversationBubbleSupport.shortcutIdForConversation(threadId, sender))
        val convShortcut =
            ShortcutInfoCompat
                .Builder(context, convId)
                .setShortLabel(sender)
                .setLongLived(true)
                .setIntent(Intent(Intent.ACTION_VIEW))
                .build()
        ShortcutManagerCompat.pushDynamicShortcut(context, convShortcut)
        val chatId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(threadId, sender))
        val pinned =
            ShortcutInfoCompat
                .Builder(context, chatId)
                .setShortLabel(sender)
                .setIntent(Intent(Intent.ACTION_VIEW))
                .build()
        ShortcutManagerCompat.requestPinShortcut(context, pinned, null)
        return pinned
    }

    @Test
    fun `transitionThreadsInVaultTrash and transitionSenderInVaultTrash clear pinned_messages for transitioned threads`() =
        runTest {
            val smsId1 = provider.addSms(threadId = 61L, address = "+919800000061", body = "Pinned vaulted thread")
            val smsId2 = provider.addSms(threadId = 62L, address = "+919800000062", body = "Pinned trashed thread")
            reconciler.reconcileWithProvider()
            db.pinnedMessageDao().pinMessages(
                listOf(
                    PinnedMessageEntity(
                        threadId = 61L,
                        messageId = "sms:$smsId1",
                        previewText = "Pinned vaulted thread",
                        messageTimestampEpochMillis = 1_730_000_000_001L,
                        pinnedAtEpochMillis = 1_730_000_000_001L,
                    ),
                    PinnedMessageEntity(
                        threadId = 62L,
                        messageId = "sms:$smsId2",
                        previewText = "Pinned trashed thread",
                        messageTimestampEpochMillis = 1_730_000_000_002L,
                        pinnedAtEpochMillis = 1_730_000_000_002L,
                    ),
                ),
            )

            coordinator.transitionThreadsInVaultTrash(
                threads = listOf(sampleThreadSummary(threadId = 61L, sender = "+919800000061", snippet = "Pinned vaulted thread")),
                moveToTrash = false,
            )
            assertNull(db.pinnedMessageDao().getPinnedMessage(61L))

            coordinator.transitionSenderInVaultTrash(
                senderAddress = "+919800000062",
                threadId = 62L,
                moveToTrash = true,
            )
            assertNull(db.pinnedMessageDao().getPinnedMessage(62L))
        }

    @Test
    fun `transitionThreadsInVaultTrash batches notification cancellation and pin cleanup across multiple threads`() =
        runTest {
            val smsId1 = provider.addSms(threadId = 71L, address = "+919800000071", body = "Bulk one")
            val smsId2 = provider.addSms(threadId = 72L, address = "+919800000072", body = "Bulk two")
            val smsId3 = provider.addSms(threadId = 73L, address = "+919800000073", body = "Bulk three")
            val siblingSmsId = provider.addSms(threadId = 74L, address = "+919800000074", body = "Untouched sibling")
            reconciler.reconcileWithProvider()
            db.pinnedMessageDao().pinMessages(
                listOf(
                    PinnedMessageEntity(71L, "sms:$smsId1", "Bulk one", 1_730_000_000_011L, 1_730_000_000_011L),
                    PinnedMessageEntity(72L, "sms:$smsId2", "Bulk two", 1_730_000_000_012L, 1_730_000_000_012L),
                    PinnedMessageEntity(73L, "sms:$smsId3", "Bulk three", 1_730_000_000_013L, 1_730_000_000_013L),
                    PinnedMessageEntity(74L, "sms:$siblingSmsId", "Sibling", 1_730_000_000_014L, 1_730_000_000_014L),
                ),
            )

            val transitioned =
                coordinator.transitionThreadsInVaultTrash(
                    threads =
                        listOf(
                            sampleThreadSummary(threadId = 71L, sender = "+919800000071", snippet = "Bulk one"),
                            sampleThreadSummary(threadId = 72L, sender = "+919800000072", snippet = "Bulk two"),
                            sampleThreadSummary(threadId = 73L, sender = "+919800000073", snippet = "Bulk three"),
                        ),
                    moveToTrash = true,
                )

            assertEquals(3, transitioned.size)
            assertEquals(1, dispatcher.batchCancelCalls.size)
            assertEquals(
                listOf(71L to "+919800000071", 72L to "+919800000072", 73L to "+919800000073"),
                dispatcher.batchCancelCalls.single(),
            )
            assertNull(db.pinnedMessageDao().getPinnedMessage(71L))
            assertNull(db.pinnedMessageDao().getPinnedMessage(72L))
            assertNull(db.pinnedMessageDao().getPinnedMessage(73L))
            assertEquals("sms:$siblingSmsId", db.pinnedMessageDao().getPinnedMessage(74L)?.messageId)
        }

    @Test
    fun `transitionThreadsInVaultTrash purges Telephony drafts and all app_metadata draft keys on lockToVault`() =
        runTest {
            provider.addSms(threadId = 81L, address = "+91 98000 00081", body = "Vault draft thread")
            provider.addSms(threadId = 82L, address = "+919800000082", body = "Sibling active thread")
            reconciler.reconcileWithProvider()

            val dao = db.appMetadataDao()
            val now = 1_730_000_000_081L
            dao.upsertValue("reply_draft:thread:81", "Secret reply", now)
            dao.upsertValue("reply_draft_subject:thread:81", "Secret subject", now)
            dao.upsertValue("reply_draft_attachments:thread:81", "[\"att1\"]", now)
            dao.upsertValue("reply_draft:addr:+91 98000 00081", "Raw addr reply", now)
            dao.upsertValue("reply_draft_subject:addr:+919800000081", "Normalized addr subject", now)
            dao.upsertValue("reply_draft_attachments:addr:+919800000081", "[\"att2\"]", now)
            // Sibling thread draft must remain untouched
            dao.upsertValue("reply_draft:thread:82", "Keep sibling draft", now)

            val transitioned =
                coordinator.transitionThreadsInVaultTrash(
                    threads = listOf(sampleThreadSummary(threadId = 81L, sender = "+91 98000 00081", snippet = "Vault draft thread")),
                    moveToTrash = false,
                )

            assertEquals(1, transitioned.size)
            assertEquals(listOf(81L to "+91 98000 00081"), threadRepository.clearedDrafts)
            assertNull(dao.getByKey("reply_draft:thread:81"))
            assertNull(dao.getByKey("reply_draft_subject:thread:81"))
            assertNull(dao.getByKey("reply_draft_attachments:thread:81"))
            assertNull(dao.getByKey("reply_draft:addr:+91 98000 00081"))
            assertNull(dao.getByKey("reply_draft_subject:addr:+919800000081"))
            assertNull(dao.getByKey("reply_draft_attachments:addr:+919800000081"))
            assertEquals("Keep sibling draft", dao.getByKey("reply_draft:thread:82")?.metadataValue)
        }

    @Test
    fun `transitionThreadsInVaultTrash purges drafts for all batch-trashed threads while preserving siblings`() =
        runTest {
            provider.addSms(threadId = 91L, address = "+919800000091", body = "Trash one")
            provider.addSms(threadId = 92L, address = "+919800000092", body = "Trash two")
            provider.addSms(threadId = 93L, address = "+919800000093", body = "Keep sibling")
            reconciler.reconcileWithProvider()

            val dao = db.appMetadataDao()
            val now = 1_730_000_000_091L
            dao.upsertValue("reply_draft:thread:91", "Draft 91", now)
            dao.upsertValue("reply_draft_subject:thread:91", "Subj 91", now)
            dao.upsertValue("reply_draft_attachments:thread:91", "[\"a91\"]", now)
            dao.upsertValue("reply_draft:thread:92", "Draft 92", now)
            dao.upsertValue("reply_draft:addr:+919800000092", "Addr 92", now)
            dao.upsertValue("reply_draft:thread:93", "Draft 93", now)

            val transitioned =
                coordinator.transitionThreadsInVaultTrash(
                    threads =
                        listOf(
                            sampleThreadSummary(threadId = 91L, sender = "+919800000091", snippet = "Trash one"),
                            sampleThreadSummary(threadId = 92L, sender = "+919800000092", snippet = "Trash two"),
                        ),
                    moveToTrash = true,
                )

            assertEquals(2, transitioned.size)
            assertEquals(1, threadRepository.clearDraftsCalls.size)
            assertEquals(
                listOf(
                    ThreadDraftTarget(91L, "+919800000091"),
                    ThreadDraftTarget(92L, "+919800000092"),
                ),
                threadRepository.clearDraftsCalls.single(),
            )
            assertEquals(
                listOf(91L to "+919800000091", 92L to "+919800000092"),
                threadRepository.clearedDrafts,
            )
            assertNull(dao.getByKey("reply_draft:thread:91"))
            assertNull(dao.getByKey("reply_draft_subject:thread:91"))
            assertNull(dao.getByKey("reply_draft_attachments:thread:91"))
            assertNull(dao.getByKey("reply_draft:thread:92"))
            assertNull(dao.getByKey("reply_draft:addr:+919800000092"))
            assertEquals("Draft 93", dao.getByKey("reply_draft:thread:93")?.metadataValue)
        }

    @Test
    fun `transitionSenderInVaultTrash purges address-only drafts and contains clearDraft failures`() =
        runTest {
            provider.addSms(threadId = 101L, address = "AD-HDFCBK", body = "Address-only trash test")
            reconciler.reconcileWithProvider()

            val dao = db.appMetadataDao()
            val now = 1_730_000_000_101L
            dao.upsertValue("reply_draft:addr:ad-hdfcbk", "Pending addr reply", now)
            dao.upsertValue("reply_draft_subject:addr:ad-hdfcbk", "Pending addr subject", now)
            dao.upsertValue("reply_draft_attachments:addr:ad-hdfcbk", "[\"a101\"]", now)

            threadRepository.throwOnClearDraft = true
            val transitioned =
                coordinator.transitionSenderInVaultTrash(
                    senderAddress = "AD-HDFCBK",
                    threadId = -1L,
                    moveToTrash = true,
                )

            assertEquals(1, transitioned.size)
            assertEquals(listOf(-1L to "AD-HDFCBK"), threadRepository.clearedDrafts)
            assertNull(dao.getByKey("reply_draft:addr:ad-hdfcbk"))
            assertNull(dao.getByKey("reply_draft_subject:addr:ad-hdfcbk"))
            assertNull(dao.getByKey("reply_draft_attachments:addr:ad-hdfcbk"))
            assertEquals(listOf(null to "AD-HDFCBK"), dispatcher.canceledConversations)
            assertEquals(1, sorter.refreshCalls)
        }

    @Test
    fun `lazyConversationVaultTrashCoordinator guards uninitialized telephonyThreadRepository`() =
        runTest {
            provider.addSms(threadId = 102L, address = "+919800000102", body = "Uninitialized repo test")
            reconciler.reconcileWithProvider()
            val dao = db.appMetadataDao()
            dao.upsertValue("reply_draft:thread:102", "Metadata draft", 1_730_000_000_102L)

            lateinit var uninitializedRepo: Lazy<TelephonyThreadRepository>
            val factoryCoordinator by context.lazyConversationVaultTrashCoordinator(
                privateSmsDatabase = { Lazy { db } },
                vaultTrashStateMachine = { Lazy { stateMachine } },
                telephonySyncReconciler = { Lazy { reconciler } },
                backgroundInboxSorter = { sorter },
                smsNotificationDispatcher = { Lazy { dispatcher } },
                telephonyThreadRepository = { uninitializedRepo },
            )

            val moved =
                factoryCoordinator.transitionSenderInVaultTrash(
                    senderAddress = "+919800000102",
                    threadId = 102L,
                    moveToTrash = false,
                )

            assertEquals(1, moved.size)
            assertNull(dao.getByKey("reply_draft:thread:102"))
            assertEquals(listOf(102L to "+919800000102"), dispatcher.canceledConversations)
        }
}

private class RecordingDraftThreadRepository : TelephonyThreadRepository {
    val clearedDrafts = mutableListOf<Pair<Long, String?>>()
    val clearDraftsCalls = mutableListOf<List<ThreadDraftTarget>>()
    var throwOnClearDraft = false

    override suspend fun resolveThreadId(address: String): Long? = null

    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ) = emptyList<com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord>()

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int = 0

    override suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String?,
    ): Int {
        clearedDrafts.add(threadId to fallbackAddress)
        if (throwOnClearDraft) {
            error("Simulated clearDraft provider failure")
        }
        return 1
    }

    override suspend fun clearDrafts(targets: List<ThreadDraftTarget>): Int {
        clearDraftsCalls.add(targets)
        return super.clearDrafts(targets)
    }
}

private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
    val canceledConversations = mutableListOf<Pair<Long?, String?>>()
    val batchCancelCalls = mutableListOf<List<Pair<Long?, String?>>>()

    override fun ensureChannelsRegistered() = Unit

    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
    ) = Unit

    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
    ) = Unit

    override fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
    ) = Unit

    override fun cancelConversationNotification(
        threadId: Long?,
        sender: String?,
    ) {
        canceledConversations.add(threadId to sender)
    }

    override fun cancelConversationNotifications(conversations: Collection<Pair<Long?, String?>>) {
        batchCancelCalls.add(conversations.toList())
        super.cancelConversationNotifications(conversations)
    }
}

private class RecordingBackgroundInboxSorter : BackgroundInboxSorter {
    var refreshCalls = 0
    override val sortingState: StateFlow<InboxSortingState> =
        MutableStateFlow(InboxSortingState.UpToDate(0))

    override fun syncAuthorizationState() = Unit

    override fun startInitialSortIfAuthorized() = Unit

    override fun refreshInboxIfAuthorized() {
        refreshCalls++
    }
}

private class CoordinatorFakeSmsProvider : TelephonyProviderGateway {
    private var seq = 1L
    private val map = linkedMapOf<Long, SmsEnvelope>()

    fun addSms(
        threadId: Long,
        address: String,
        body: String,
    ): Long {
        val id = seq++
        map[id] =
            SmsEnvelope(
                originalProviderId = id,
                originalThreadId = threadId,
                address = address,
                body = body,
                dateMillis = 1_730_000_000_000L + id,
                dateSentMillis = 1_730_000_000_000L + id,
                smsType = 1,
                read = true,
                seen = true,
            )
        return id
    }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = map[providerSmsId]

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

    override fun openMmsPartInputStream(partId: Long): InputStream = error("Unused")

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = map.values.toList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

    override fun deleteSms(providerSmsId: Long): Boolean = map.remove(providerSmsId) != null

    override fun deleteMms(providerPduId: Long): Boolean = false

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val id = seq++
        map[id] = envelope.copy(originalProviderId = id)
        return InsertedProviderMessage(id, envelope.originalThreadId, "content://sms/$id")
    }

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage = error("Unused")

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = "content://sms/$providerId"
}
