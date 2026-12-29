package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import dagger.Lazy
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1057StagedDraftCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var draftStore: DraftMmsAttachmentStore
    private lateinit var provider: FakeSmsProvider
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var reconciler: TelephonySyncReconciler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        draftStore = DraftMmsAttachmentStore.createForTest(tempFolder.newFolder("draft_store"))
        provider = FakeSmsProvider()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_crypto"), EphemeralAesGcmKeyWrapper())
        stateMachine = VaultTrashStateMachine(db.vaultTrashDao(), provider, crypto)
        reconciler = TelephonySyncReconciler(db.vaultTrashDao(), provider, stateMachine)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `transitionThreadsInVaultTrash deletes staged tink draft files on vault and trash while preserving sibling`() =
        runTest {
            provider.addSms(threadId = 201L, address = "+919800000201", body = "Vault target")
            provider.addSms(threadId = 202L, address = "+919800000202", body = "Trash target")
            provider.addSms(threadId = 203L, address = "+919800000203", body = "Sibling target")
            reconciler.reconcileWithProvider()

            val vaultDraft = draftStore.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "vault.jpg"))!!
            val trashDraft = draftStore.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(4, 5, 6), "trash.jpg"))!!
            val siblingDraft = draftStore.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(7, 8, 9), "sibling.jpg"))!!

            val dao = db.appMetadataDao()
            val now = 1_760_000_000_000L
            dao.upsertValue("reply_draft_attachments:thread:201", MmsDraftAttachmentCodec.encodeAttachments(listOf(vaultDraft)), now)
            dao.upsertValue("reply_draft_attachments:thread:202", MmsDraftAttachmentCodec.encodeAttachments(listOf(trashDraft)), now)
            dao.upsertValue("reply_draft_attachments:thread:203", MmsDraftAttachmentCodec.encodeAttachments(listOf(siblingDraft)), now)

            val coordinator = createCoordinator(draftStore)
            coordinator.transitionThreadsInVaultTrash(
                threads = listOf(sampleThread(threadId = 201L, sender = "+919800000201")),
                moveToTrash = false,
            )
            coordinator.transitionThreadsInVaultTrash(
                threads = listOf(sampleThread(threadId = 202L, sender = "+919800000202")),
                moveToTrash = true,
            )

            assertNull("Vaulted thread staged .tink file must be deleted", draftStore.inspectStagedToken(vaultDraft.uri))
            assertNull("Trashed thread staged .tink file must be deleted", draftStore.inspectStagedToken(trashDraft.uri))
            assertNotNull("Sibling thread staged .tink file must remain intact", draftStore.inspectStagedToken(siblingDraft.uri))
            assertNull(dao.getByKey("reply_draft_attachments:thread:201"))
            assertNull(dao.getByKey("reply_draft_attachments:thread:202"))
            assertNotNull(dao.getByKey("reply_draft_attachments:thread:203"))
        }

    @Test
    fun `clearPersistedDrafts still deletes metadata rows if staged file deletion throws`() =
        runTest {
            provider.addSms(threadId = 204L, address = "+919800000204", body = "Failure resilience")
            reconciler.reconcileWithProvider()
            val draft = draftStore.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2), "fail.jpg"))!!
            val dao = db.appMetadataDao()
            dao.upsertValue(
                "reply_draft_attachments:thread:204",
                MmsDraftAttachmentCodec.encodeAttachments(listOf(draft)),
                1_760_000_000_000L,
            )

            val failingStore = spyk(draftStore)
            every { failingStore.deleteStagedAttachment(any()) } throws IllegalStateException("Simulated IO failure")

            val coordinator = createCoordinator(failingStore)
            val transitioned =
                coordinator.transitionThreadsInVaultTrash(
                    threads = listOf(sampleThread(threadId = 204L, sender = "+919800000204")),
                    moveToTrash = true,
                )

            assertEquals(1, transitioned.size)
            assertNull("Metadata row must still be deleted when file deletion fails", dao.getByKey("reply_draft_attachments:thread:204"))
        }

    @Test
    fun `MmsColdStartRecoveryCoordinator schedules orphan prune when staged draft files exist with zero in-flight transfers`() =
        runTest {
            val nowMs = 2_000_000_000L
            val stagingStore = MmsPduStagingStore(context)
            val emptyJournal = EmptyMmsTransferJournal()
            var pruneScheduledCount = 0
            val scheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) {
                        pruneScheduledCount++
                    }
                }
            val coordinator =
                MmsColdStartRecoveryCoordinator(
                    transferJournal = emptyJournal,
                    stagingStore = stagingStore,
                    pruneScheduler = scheduler,
                    accessGuard = authorizedAccessGuard(),
                    persistenceAdapter = mockk<MmsProviderPersistenceAdapter>(relaxed = true),
                    lifecycleHooks = mockk<MmsTransferLifecycleHooks>(relaxed = true),
                    draftMmsAttachmentStore = draftStore,
                )

            assertFalse(draftStore.hasStagedFiles())
            coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)
            assertEquals("No prune should be scheduled when journal and staged draft dir are both empty", 0, pruneScheduledCount)

            draftStore.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "orphan.jpg"))
            assertTrue(draftStore.hasStagedFiles())
            coordinator.recoverInterruptedTransfersIfNeeded(nowEpochMs = nowMs)
            assertEquals("Orphan prune must be scheduled when staged draft files exist", 1, pruneScheduledCount)
        }

    private fun createCoordinator(store: DraftMmsAttachmentStore): ConversationVaultTrashCoordinator =
        ConversationVaultTrashCoordinator(
            context = context,
            privateSmsDatabase = Lazy { db },
            vaultTrashStateMachine = Lazy { stateMachine },
            telephonySyncReconciler = Lazy { reconciler },
            backgroundInboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit
                },
            smsNotificationDispatcher = Lazy { mockk<SmsNotificationDispatcher>(relaxed = true) },
            draftMmsAttachmentStore = Lazy { store },
        )

    private fun sampleThread(
        threadId: Long,
        sender: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = sender,
            displayTitle = sender,
            avatarInitials = "S",
            snippet = "Body",
            isMms = false,
            timestampEpochMs = 1_760_000_000_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = 0,
            category = SmsCategory.PERSONAL,
        )

    private fun authorizedAccessGuard(): TelephonyAccessGuard {
        val onboarding =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
            }
        val role =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboarding, role)
    }

    private class EmptyMmsTransferJournal : MmsTransferJournal {
        override fun record(metadata: MmsTransferMetadata) = Unit

        override fun find(transferId: String): MmsTransferMetadata? = null

        override fun remove(transferId: String): MmsTransferMetadata? = null

        override fun listOlderThan(cutoffEpochMs: Long): List<MmsTransferMetadata> = emptyList()

        override fun listAll(): List<MmsTransferMetadata> = emptyList()
    }

    @Suppress("TooManyFunctions")
    private class FakeSmsProvider : TelephonyProviderGateway {
        private var nextId = 1L
        private val smsById = linkedMapOf<Long, SmsEnvelope>()

        fun addSms(
            threadId: Long,
            address: String,
            body: String,
        ): Long {
            val id = nextId++
            smsById[id] =
                SmsEnvelope(
                    originalProviderId = id,
                    originalThreadId = threadId,
                    address = address,
                    body = body,
                    dateMillis = 1_760_000_000_000L + id,
                    dateSentMillis = 1_760_000_000_000L + id,
                    smsType = 1,
                    read = true,
                    seen = true,
                )
            return id
        }

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsById[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = error("Unused")

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsById.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean = smsById.remove(providerSmsId) != null

        override fun deleteMms(providerPduId: Long): Boolean = false

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            val id = nextId++
            smsById[id] = envelope.copy(originalProviderId = id)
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
}
