package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1432ComposeChatJumpDraftHandoffTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var draftStore: DraftMmsAttachmentStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        draftStore = DraftMmsAttachmentStore.createForTest(context.filesDir)
        draftStore.clearAllStagedAttachments()
    }

    @After
    fun tearDown() {
        draftStore.clearAllStagedAttachments()
        db.close()
    }

    @Test
    fun emptyComposeDraftJump_preservesExistingTargetDraftAndClearsComposeKeys() =
        runBlocking {
            val threadId = 42L
            val address = "+15550102222"
            val fakeRepo =
                FakeDraftTelephonyRepository().apply {
                    providerDrafts[threadId] = "Existing thread reply"
                }
            val subjectKey = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!
            db.appMetadataDao().upsertValue(subjectKey, "Existing subject", 1_000L)

            val vm = createComposeViewModel(telephonyThreadRepository = fakeRepo)
            vm.onRecipientQueryChanged(address)
            vm.onCommitRecipientQuery()
            vm.persistDraftImmediately()

            val handedOff =
                vm.handoffDraftToExistingConversation(
                    ComposeExistingConversationTarget(threadId = threadId, senderAddress = address),
                )
            assertTrue(handedOff)

            // Existing target thread draft and subject must remain completely untouched.
            assertEquals("Existing thread reply", fakeRepo.providerDrafts[threadId])
            assertEquals(0, fakeRepo.saveDraftCalls.size)
            assertEquals(0, fakeRepo.clearDraftCalls.size)
            assertEquals("Existing subject", db.appMetadataDao().getByKey(subjectKey)?.metadataValue)

            // Compose-only keys must be cleared and exit re-persistence must be suppressed.
            vm.persistDraftImmediately()
            assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_RECIPIENTS))
            assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_BODY))
            assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_SUBJECT))
            assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_ATTACHMENTS))
        }

    @Test
    fun textSubjectAndStagedAttachmentsHandoff_transfersAllWithRoleSmsAndSuppressesExitRepersist() =
        runBlocking {
            val threadId = 77L
            val address = "+15550107777"
            val photoUri = "content://media/external/images/media/7701".toUri()
            val fakeRepo = FakeDraftTelephonyRepository()
            val loader = createStagedLoader(setOf(photoUri.toString()), draftStore)

            val vm =
                createComposeViewModel(
                    telephonyThreadRepository = fakeRepo,
                    mmsAttachmentUriLoader = loader,
                    roleHeld = true,
                )
            vm.onRecipientQueryChanged(address)
            vm.onCommitRecipientQuery()
            vm.onToggleSubjectFieldVisibility()
            vm.onSubjectChanged("Weekend trip")
            vm.onBodyChanged("Here are the photos")
            vm.onAddAttachment(photoUri)
            vm.persistDraftImmediately()

            val stagedUri =
                vm.uiState.value.pendingAttachments
                    .single()
                    .uri
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(stagedUri))

            val handedOff =
                vm.handoffDraftToExistingConversation(
                    ComposeExistingConversationTarget(threadId = threadId, senderAddress = address),
                )
            assertTrue(handedOff)

            // Body saved to Telephony provider when ROLE_SMS is held; fallback key not needed.
            assertEquals("Here are the photos", fakeRepo.providerDrafts[threadId])
            assertNull(db.appMetadataDao().getByKey(ThreadReplyDraftMetadataKeys.replyDraftKey(threadId, address)!!))

            // Subject and staged attachment transferred to thread reply keys.
            val subjectKey = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!
            val attachmentsKey = ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(threadId, address)!!
            assertEquals("Weekend trip", db.appMetadataDao().getByKey(subjectKey)?.metadataValue)
            val transferredAttachments =
                MmsDraftAttachmentCodec.decodeAttachments(
                    db
                        .appMetadataDao()
                        .getByKey(attachmentsKey)
                        ?.metadataValue
                        .orEmpty(),
                )
            assertEquals(listOf(stagedUri), transferredAttachments.map { it.uri })

            // Encrypted staged file in DraftMmsAttachmentStore must remain readable!
            assertTrue(draftStore.isStagedTokenReadable(stagedUri))
            assertNotNull(loader.readAttachmentInput(stagedUri.toUri()))

            // Compose keys cleared and LifecycleResumeEffect persistDraftImmediately() suppressed.
            vm.persistDraftImmediately()
            assertComposeKeysCleared()

            // Re-opening Compose shows a clean compose screen.
            assertNull(
                ComposeDraftStorage(
                    appMetadataDao = db.appMetadataDao(),
                    telephonyThreadRepository = fakeRepo,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftMmsAttachmentStore = draftStore,
                    mmsAttachmentUriLoader = loader,
                ).restore(),
            )
        }

    @Test
    fun roleSmsNotHeldOrProviderSaveFailure_fallsBackToAppMetadataReplyDraftKey() =
        runBlocking {
            val threadIdNoRole = 81L
            val addressNoRole = "+15550108181"
            val fakeRepoNoRole = FakeDraftTelephonyRepository()
            val vmNoRole =
                createComposeViewModel(
                    telephonyThreadRepository = fakeRepoNoRole,
                    roleHeld = false,
                )
            vmNoRole.onRecipientQueryChanged(addressNoRole)
            vmNoRole.onCommitRecipientQuery()
            vmNoRole.onBodyChanged("Draft without default SMS role")
            vmNoRole.onSubjectChanged("Fallback subject")

            assertTrue(
                vmNoRole.handoffDraftToExistingConversation(
                    ComposeExistingConversationTarget(threadId = threadIdNoRole, senderAddress = addressNoRole),
                ),
            )
            assertTrue(fakeRepoNoRole.saveDraftCalls.isEmpty())
            assertEquals(
                "Draft without default SMS role",
                db.appMetadataDao().getByKey(ThreadReplyDraftMetadataKeys.replyDraftKey(threadIdNoRole, addressNoRole)!!)?.metadataValue,
            )
            assertEquals(
                "Fallback subject",
                db
                    .appMetadataDao()
                    .getByKey(
                        ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadIdNoRole, addressNoRole)!!,
                    )?.metadataValue,
            )

            // Provider saveDraft failure fallback when ROLE_SMS IS held.
            val threadIdFailedSave = 82L
            val addressFailedSave = "+15550108282"
            val failingRepo = FakeDraftTelephonyRepository(saveDraftResult = false)
            val vmFailing =
                createComposeViewModel(
                    telephonyThreadRepository = failingRepo,
                    roleHeld = true,
                )
            vmFailing.onRecipientQueryChanged(addressFailedSave)
            vmFailing.onCommitRecipientQuery()
            vmFailing.onBodyChanged("Draft when provider save fails")

            assertTrue(
                vmFailing.handoffDraftToExistingConversation(
                    ComposeExistingConversationTarget(threadId = threadIdFailedSave, senderAddress = addressFailedSave),
                ),
            )
            assertEquals(
                "Draft when provider save fails",
                db
                    .appMetadataDao()
                    .getByKey(
                        ThreadReplyDraftMetadataKeys.replyDraftKey(threadIdFailedSave, addressFailedSave)!!,
                    )?.metadataValue,
            )
        }

    @Test
    fun mergeConflicts_appendsBodyPreservesSubjectAndCapsAttachmentsWithOverflowNoticeAndCleanup() =
        runBlocking {
            val threadId = 95L
            val address = "+15550109595"
            val fakeRepo =
                FakeDraftTelephonyRepository().apply {
                    providerDrafts[threadId] = "Original thread text"
                }
            val subjectKey = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!
            val attachmentsKey = ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(threadId, address)!!
            val noticeKey = ThreadReplyDraftMetadataKeys.replyDraftHandoffNoticeKey(threadId, address)!!

            db.appMetadataDao().upsertValue(subjectKey, "Keep original subject", 1_000L)

            val existingAttachments = seedExistingThreadAttachments(attachmentsKey, count = 8)
            val incomingUris = (1..4).map { idx -> "content://media/external/images/media/incoming_$idx".toUri() }
            val loader = createStagedLoader(incomingUris.map { it.toString() }.toSet(), draftStore)
            val vm = createComposeViewModel(fakeRepo, mmsAttachmentUriLoader = loader, roleHeld = true)
            vm.onRecipientQueryChanged(address)
            vm.onCommitRecipientQuery()
            vm.onBodyChanged("New compose text")
            vm.onSubjectChanged("Incoming subject should not overwrite")
            vm.stageSharedAttachmentUris(incomingUris)

            val stagedComposeUris =
                vm.uiState.value.pendingAttachments
                    .map { it.uri }
            assertEquals(4, stagedComposeUris.size)
            assertTrue(vm.handoffDraftToExistingConversation(ComposeExistingConversationTarget(threadId, address)))

            assertEquals("Original thread text\nNew compose text", fakeRepo.providerDrafts[threadId])
            assertEquals("Keep original subject", db.appMetadataDao().getByKey(subjectKey)?.metadataValue)
            val merged =
                MmsDraftAttachmentCodec.decodeAttachments(
                    db
                        .appMetadataDao()
                        .getByKey(attachmentsKey)
                        ?.metadataValue
                        .orEmpty(),
                )
            assertEquals(ThreadReplyDraftMetadataKeys.MAX_THREAD_MMS_ATTACHMENTS, merged.size)
            assertEquals(existingAttachments.map { it.uri } + stagedComposeUris.take(2), merged.map { it.uri })
            assertTrue(draftStore.isStagedTokenReadable(stagedComposeUris[0]))
            assertTrue(draftStore.isStagedTokenReadable(stagedComposeUris[1]))
            assertFalse(draftStore.isStagedTokenReadable(stagedComposeUris[2]))
            assertFalse(draftStore.isStagedTokenReadable(stagedComposeUris[3]))
            assertEquals(
                2 to ThreadReplyDraftMetadataKeys.MAX_THREAD_MMS_ATTACHMENTS,
                ThreadReplyDraftMetadataKeys.parseAttachmentOverflowNotice(
                    db.appMetadataDao().getByKey(noticeKey)?.metadataValue,
                ),
            )
        }

    @Test
    fun vaultedTarget_failsClosedAndNeverWritesToVaultedThreadKeys() =
        runBlocking {
            val threadId = 108L
            val address = "+15550101080"
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = threadId,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(address),
                    lockedAtMillis = 1_000L,
                ),
            )
            val fakeRepo = FakeDraftTelephonyRepository()
            val vm = createComposeViewModel(telephonyThreadRepository = fakeRepo, roleHeld = true)
            vm.onRecipientQueryChanged(address)
            vm.onCommitRecipientQuery()
            vm.onBodyChanged("Should not write to vaulted thread")
            vm.onSubjectChanged("Secret subject")

            val handedOff =
                vm.handoffDraftToExistingConversation(
                    ComposeExistingConversationTarget(threadId = threadId, senderAddress = address),
                )
            assertFalse(handedOff)
            assertTrue(fakeRepo.saveDraftCalls.isEmpty())
            assertNull(db.appMetadataDao().getByKey(ThreadReplyDraftMetadataKeys.replyDraftKey(threadId, address)!!))
            assertNull(db.appMetadataDao().getByKey(ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!))
        }

    @Test
    fun directShareAttachmentsAndCaption_handoffCleanlyToExistingConversation() =
        runBlocking {
            val threadId = 204L
            val address = "+15550102040"
            val sharedPhoto1 = "content://media/external/images/media/2041"
            val sharedPhoto2 = "content://media/external/images/media/2042"
            val fakeRepo = FakeDraftTelephonyRepository()
            val loader = createStagedLoader(setOf(sharedPhoto1, sharedPhoto2), draftStore)

            val vm =
                createComposeViewModel(
                    telephonyThreadRepository = fakeRepo,
                    mmsAttachmentUriLoader = loader,
                    roleHeld = true,
                )
            vm.onRecipientsChanged(address)
            vm.onBodyChanged("Shared from gallery")
            vm.stageSharedAttachmentUriStrings(listOf(sharedPhoto1, sharedPhoto2))

            assertTrue(
                vm.handoffDraftToExistingConversation(
                    ComposeExistingConversationTarget(threadId = threadId, senderAddress = address),
                ),
            )

            assertEquals("Shared from gallery", fakeRepo.providerDrafts[threadId])
            val attachmentsKey = ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(threadId, address)!!
            val transferred =
                MmsDraftAttachmentCodec.decodeAttachments(
                    db
                        .appMetadataDao()
                        .getByKey(attachmentsKey)
                        ?.metadataValue
                        .orEmpty(),
                )
            assertEquals(2, transferred.size)
            assertTrue(transferred.all { draftStore.isStagedTokenReadable(it.uri) })
        }

    private suspend fun assertComposeKeysCleared() {
        assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_RECIPIENTS))
        assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_BODY))
        assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_SUBJECT))
        assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_ATTACHMENTS))
    }

    private suspend fun seedExistingThreadAttachments(
        attachmentsKey: String,
        count: Int,
    ): List<DraftMmsAttachment> {
        val existing =
            (1..count).map { idx ->
                DraftMmsAttachment(
                    uri = "content://media/external/images/media/existing_$idx",
                    contentType = "image/jpeg",
                    displayName = "existing_$idx.jpg",
                    sizeBytes = 1_024L,
                )
            }
        db.appMetadataDao().upsertValue(
            attachmentsKey,
            MmsDraftAttachmentCodec.encodeAttachments(existing),
            1_000L,
        )
        return existing
    }

    private fun createComposeViewModel(
        telephonyThreadRepository: TelephonyThreadRepository,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader? = null,
        roleHeld: Boolean = true,
    ): ComposeViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = roleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            mmsAttachmentUriLoader = mmsAttachmentUriLoader,
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = telephonyThreadRepository,
            ioDispatcher = Dispatchers.Unconfined,
            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            draftMmsAttachmentStore = draftStore,
            vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
        )
    }

    private class FakeDraftTelephonyRepository(
        private val saveDraftResult: Boolean = true,
    ) : TelephonyThreadRepository {
        val providerDrafts = LinkedHashMap<Long, String>()
        val saveDraftCalls = mutableListOf<Triple<Long, String, String>>()
        val clearDraftCalls = mutableListOf<Pair<Long, String?>>()

        override suspend fun resolveThreadId(address: String): Long = -1L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = emptyList()

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = providerDrafts[threadId]

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean {
            saveDraftCalls += Triple(threadId, address, body)
            if (!saveDraftResult) return false
            if (threadId > 0L) {
                providerDrafts[threadId] = body
            }
            return true
        }

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int {
            clearDraftCalls += threadId to fallbackAddress
            return if (providerDrafts.remove(threadId) != null) 1 else 0
        }
    }

    private fun createStagedLoader(
        readableUris: Set<String>,
        store: DraftMmsAttachmentStore,
    ): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    return store.inspectStagedToken(raw)
                        ?: DraftMmsAttachment(uri = raw, contentType = "image/jpeg", displayName = "staged.jpg", sizeBytes = 0L)
                }
                val name =
                    uri.lastPathSegment
                        ?.substringAfterLast('/')
                        .orEmpty()
                        .ifBlank { "photo.jpg" }
                return DraftMmsAttachment(
                    uri = raw,
                    contentType = "image/jpeg",
                    displayName = "$name.jpg",
                    sizeBytes = 2_048L,
                )
            }

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    val token = store.inspectStagedToken(raw) ?: return null
                    val bytes = store.openInputStream(raw)?.use { it.readBytes() } ?: return null
                    return MmsAttachmentInput(
                        contentType = token.contentType,
                        bytes = bytes,
                        filename = token.displayName,
                    )
                }
                return if (raw in readableUris) {
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(1, 2, 3, 4, 5, 6),
                        filename = "${uri.lastPathSegment ?: "photo"}.jpg",
                    )
                } else {
                    null
                }
            }
        }
}
