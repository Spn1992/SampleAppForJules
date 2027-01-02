package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1432ComposeDraftHandoffRestoreTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundSmsCustodyHandler: OutboundSmsCustodyHandler
    private lateinit var draftStore: DraftMmsAttachmentStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundSmsCustodyHandler = createOutboundHandler()
        draftStore = DraftMmsAttachmentStore.createForTest(context.filesDir)
        draftStore.clearAllStagedAttachments()
    }

    @After
    fun tearDown() {
        draftStore.clearAllStagedAttachments()
        db.close()
    }

    @Test
    fun bindConversation_restoresHandedOffProviderBodySubjectStagedAttachmentsAndConsumesOverflowNoticeOnce() =
        runBlocking {
            val threadId = 301L
            val address = "+15550103010"
            val sourceUri = "content://media/external/images/media/3010".toUri()
            val loader = createStagedLoader(setOf(sourceUri.toString()), draftStore)
            val staged = requireNotNull(draftStore.stageFromLoader(sourceUri, loader))

            val subjectKey = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!
            val attachmentsKey = ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(threadId, address)!!
            val noticeKey = ThreadReplyDraftMetadataKeys.replyDraftHandoffNoticeKey(threadId, address)!!

            db.appMetadataDao().upsertValue(subjectKey, "Handed-off subject", 1_000L)
            db.appMetadataDao().upsertValue(
                attachmentsKey,
                MmsDraftAttachmentCodec.encodeAttachments(listOf(staged)),
                1_000L,
            )
            db.appMetadataDao().upsertValue(
                noticeKey,
                ThreadReplyDraftMetadataKeys.encodeAttachmentOverflowNotice(droppedCount = 2, maxAttachments = 10),
                1_000L,
            )

            val telephonyRepo = FakeTelephonyRepo(providerDrafts = mapOf(threadId to "Merged thread body\nFrom compose"))
            val vm =
                createViewModel(
                    telephonyThreadRepository = telephonyRepo,
                    attachmentLoader = loader,
                    roleHeld = true,
                )
            vm.bindConversation(senderAddress = address, threadId = threadId)

            val state = vm.uiState.value
            assertEquals("Merged thread body\nFrom compose", state.replyDraft)
            assertEquals("Handed-off subject", state.replySubject)
            assertTrue(state.isSubjectFieldVisible)
            assertEquals(listOf(staged.uri), state.pendingAttachments.map { it.uri })
            assertTrue(state.isDraftSaved)
            assertNotNull("Expected overflow status notice to be surfaced", state.mmsStatusMessage)
            assertTrue(state.mmsStatusMessage.orEmpty().contains("2"))
            assertTrue(state.mmsStatusMessage.orEmpty().contains("10"))

            // One-shot notice key must be deleted so re-opening the conversation does not repeat it.
            assertNull(db.appMetadataDao().getByKey(noticeKey))
            val vm2 =
                createViewModel(
                    telephonyThreadRepository = telephonyRepo,
                    attachmentLoader = loader,
                    roleHeld = true,
                )
            vm2.bindConversation(senderAddress = address, threadId = threadId)
            assertNull(vm2.uiState.value.mmsStatusMessage)
        }

    @Test
    fun bindConversation_restoresHandedOffFallbackMetadataDraftWhenRoleSmsNotHeld() =
        runBlocking {
            val threadId = 302L
            val address = "+15550103020"
            val draftKey = ThreadReplyDraftMetadataKeys.replyDraftKey(threadId, address)!!
            val subjectKey = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!
            db.appMetadataDao().upsertValue(draftKey, "Fallback metadata body", 1_000L)
            db.appMetadataDao().upsertValue(subjectKey, "Fallback subject", 1_000L)

            val vm =
                createViewModel(
                    telephonyThreadRepository = FakeTelephonyRepo(),
                    attachmentLoader = createStagedLoader(emptySet(), draftStore),
                    roleHeld = false,
                )
            vm.bindConversation(senderAddress = address, threadId = threadId)

            val state = vm.uiState.value
            assertEquals("Fallback metadata body", state.replyDraft)
            assertEquals("Fallback subject", state.replySubject)
            assertTrue(state.isSubjectFieldVisible)
            assertTrue(state.isDraftSaved)
        }

    private fun createViewModel(
        telephonyThreadRepository: TelephonyThreadRepository,
        attachmentLoader: MmsAttachmentUriLoader,
        roleHeld: Boolean,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = telephonyThreadRepository,
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            smsRoleController = fakeSmsRoleController(roleHeld),
            mmsAttachmentUriLoader = attachmentLoader,
            appMetadataDao = db.appMetadataDao(),
            starredMessageDao = db.starredMessageDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            draftMmsAttachmentStore = draftStore,
            appContext = context,
        )

    private fun createOutboundHandler(): OutboundSmsCustodyHandler = mockk(relaxed = true)

    private fun fakeSmsRoleController(roleHeld: Boolean): SmsRoleController =
        object : SmsRoleController {
            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = roleHeld

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()

            override val packageName: String = context.packageName
            override val sdkInt: Int = 34
        }

    private class FakeTelephonyRepo(
        private val providerDrafts: Map<Long, String> = emptyMap(),
    ) : TelephonyThreadRepository {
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
                return DraftMmsAttachment(
                    uri = raw,
                    contentType = "image/jpeg",
                    displayName = "photo.jpg",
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
                        bytes = byteArrayOf(1, 2, 3, 4),
                        filename = "photo.jpg",
                    )
                } else {
                    null
                }
            }
        }
}
