package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.StagedDraftAttachmentToken
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ComposeEncryptedDraftAttachmentTest {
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
    fun `stages compose draft attachment encrypted at rest and restores after source URI expires`() =
        runBlocking {
            val sourceUri = "content://media/external/images/media/701".toUri()
            val readableUris = mutableSetOf(sourceUri.toString())
            val loader = createStagedLoader(readableUris, draftStore)

            val vm1 = createComposeViewModel(loader)
            vm1.stageSharedAttachmentUris(listOf(sourceUri))
            vm1.persistDraftImmediately()

            val stagedUri =
                vm1.uiState.value.pendingAttachments
                    .single()
                    .uri
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(stagedUri))
            assertNotNull(draftStore.inspectStagedToken(stagedUri))

            // Simulate process death & picker URI permission expiration
            readableUris.clear()

            val vm2 = createComposeViewModel(loader)
            assertEquals(
                listOf(stagedUri),
                vm2.uiState.value.pendingAttachments
                    .map { it.uri },
            )
            assertNotNull(loader.readAttachmentInput(stagedUri.toUri()))
        }

    @Test
    fun `rejects forged internal draft tokens from external share intents`() =
        runBlocking {
            val loader = createStagedLoader(emptySet(), draftStore)
            val vm = createComposeViewModel(loader)
            val forgedToken =
                StagedDraftAttachmentToken(
                    attachmentUuid = "123e4567-e89b-12d3-a456-426614174000",
                    contentType = "image/jpeg",
                    displayName = "forged.jpg",
                    plaintextByteSize = 128L,
                    plaintextSha256 = "a".repeat(64),
                    ciphertextSha256 = "b".repeat(64),
                ).toTokenUri()

            vm.stageSharedAttachmentUriStrings(listOf(forgedToken))
            assertTrue(
                vm.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            assertNotNull(vm.uiState.value.attachmentValidationErrorText)
        }

    @Test
    fun `deletes staged compose tink files on remove and clear`() =
        runBlocking {
            val uriA = "content://media/external/images/media/702".toUri()
            val uriB = "content://media/external/images/media/703".toUri()
            val loader = createStagedLoader(setOf(uriA.toString(), uriB.toString()), draftStore)
            val vm = createComposeViewModel(loader)

            vm.stageSharedAttachmentUris(listOf(uriA, uriB))
            val (tokenA, tokenB) =
                vm.uiState.value.pendingAttachments
                    .map { it.uri }

            vm.onRemoveAttachment(tokenA)
            assertNull(draftStore.inspectStagedToken(tokenA))
            assertNotNull(draftStore.inspectStagedToken(tokenB))

            vm.onRemoveAttachment(tokenB)
            assertNull(draftStore.inspectStagedToken(tokenB))
        }

    @Test
    fun `restore uses lightweight readability probes without calling readStagedAttachmentInput or readAttachmentInput`() =
        runBlocking {
            val spiedStore = spyk(draftStore)
            val staged = spiedStore.stageAttachmentInput(MmsAttachmentInput("video/mp4", byteArrayOf(1, 2, 3, 4), "clip.mp4"))!!
            val externalUri = "content://media/external/audio/media/704"
            val expiredUri = "content://media/external/audio/media/705"
            var externalReadCalls = 0
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment =
                        DraftMmsAttachment(uri.toString(), "audio/mp4", "note.m4a", 512L)

                    override fun isAttachmentReadable(uri: Uri): Boolean = uri.toString() == externalUri

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                        externalReadCalls += 1
                        return null
                    }
                }
            val storage =
                ComposeDraftStorage(
                    appMetadataDao = db.appMetadataDao(),
                    telephonyThreadRepository = null,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftMmsAttachmentStore = spiedStore,
                    mmsAttachmentUriLoader = loader,
                )

            db.appMetadataDao().upsertValue(
                key = ComposeDraftStorage.KEY_ATTACHMENTS,
                value =
                    ComposeDraftStorage.encodeAttachments(
                        listOf(
                            staged,
                            DraftMmsAttachment(externalUri, "audio/mp4", "note.m4a", 512L),
                            DraftMmsAttachment(expiredUri, "audio/mp4", "expired.m4a", 512L),
                        ),
                    ),
                nowMillis = 1_000L,
            )

            val restored = storage.restore()
            assertNotNull(restored)
            assertEquals(listOf(staged.uri, externalUri), restored!!.attachments.map { it.uri })
            assertEquals(0, externalReadCalls)
            verify(exactly = 0) { spiedStore.readStagedAttachmentInput(any()) }

            // When all restored attachments are unreadable, stale metadata key is deleted without full reads
            db.appMetadataDao().upsertValue(
                key = ComposeDraftStorage.KEY_ATTACHMENTS,
                value = ComposeDraftStorage.encodeAttachments(listOf(DraftMmsAttachment(expiredUri, "audio/mp4", "expired.m4a", 512L))),
                nowMillis = 2_000L,
            )
            assertNull(storage.restore())
            assertNull(db.appMetadataDao().getByKey(ComposeDraftStorage.KEY_ATTACHMENTS))
            assertEquals(0, externalReadCalls)
            verify(exactly = 0) { spiedStore.readStagedAttachmentInput(any()) }
        }

    @Test
    fun `deletes newly staged tink files rejected during compose state transition and preserves live duplicates`() =
        runBlocking {
            val liveUri = "content://media/external/images/media/801".toUri()
            val racingUri = "content://media/external/images/media/802".toUri()
            var onReadRacing: (() -> Unit)? = null
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment {
                        val raw = uri.toString()
                        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                            return draftStore.inspectStagedToken(raw)
                                ?: DraftMmsAttachment(raw, "application/octet-stream", "missing", 0L)
                        }
                        return DraftMmsAttachment(raw, "image/jpeg", "compose_photo.jpg", 1_024L)
                    }

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                        val raw = uri.toString()
                        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                            return draftStore.readStagedAttachmentInput(raw)
                        }
                        if (raw == racingUri.toString()) {
                            onReadRacing?.invoke()
                        }
                        return MmsAttachmentInput("image/jpeg", byteArrayOf(9, 8, 7, 6), "compose_photo.jpg")
                    }
                }
            db.appMetadataDao().upsertValue("sms_send_delay_seconds", "5", 1_000L)
            val vm = createComposeViewModel(loader)

            // Stage a live attachment, then re-pass its own staged token URI: live file must stay intact.
            vm.stageSharedAttachmentUris(listOf(liveUri))
            val liveToken =
                vm.uiState.value.pendingAttachments
                    .single()
                    .uri
            vm.stageSharedAttachmentUris(listOf(liveToken.toUri()))
            assertEquals(
                listOf(liveToken),
                vm.uiState.value.pendingAttachments
                    .map { it.uri },
            )
            assertNotNull("Live staged .tink file must not be deleted on duplicate token", draftStore.inspectStagedToken(liveToken))

            // Simulate compose entering SMS send countdown while racingUri is being staged on IO:
            // the newly staged .tink file is not adopted into pendingAttachments and must be deleted immediately.
            vm.onRemoveAttachment(liveToken)
            assertNull(draftStore.inspectStagedToken(liveToken))
            vm.onAccessibilityRecommendedSendDelayMillisChanged(5_000L)
            vm.onRecipientsChanged("+15550000001")
            vm.onBodyChanged("Hi")
            onReadRacing = { vm.onSendClicked() }
            vm.stageSharedAttachmentUris(listOf(racingUri))

            assertTrue("Compose must be in send countdown", vm.uiState.value.isSendCountdownActive)
            assertTrue(
                "Rejected attachment must not be added to pendingAttachments",
                vm.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            val stagedFiles =
                java.io
                    .File(context.filesDir, "mms_draft_attachments")
                    .listFiles { f -> f.isFile && f.name.endsWith(".tink") }
                    ?.size
                    ?: 0
            assertEquals("Rejected newly staged .tink file must be deleted immediately", 0, stagedFiles)
            vm.onCancelPendingSmsSend()
        }

    private fun createComposeViewModel(loader: MmsAttachmentUriLoader): ComposeViewModel =
        ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            outboundSmsCustodyHandler = createOutboundHandler(context),
            smsRoleController = createSmsRoleController(),
            mmsAttachmentUriLoader = loader,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftMmsAttachmentStore = draftStore,
        )
}

private fun createStagedLoader(
    readableUris: Set<String>,
    draftStore: DraftMmsAttachmentStore,
): MmsAttachmentUriLoader =
    object : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment {
            val raw = uri.toString()
            if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                return draftStore.inspectStagedToken(raw)
                    ?: DraftMmsAttachment(raw, "application/octet-stream", "missing", 0L)
            }
            return DraftMmsAttachment(raw, "image/jpeg", "compose_photo.jpg", 1_024L)
        }

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
            val raw = uri.toString()
            if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                return draftStore.readStagedAttachmentInput(raw)
            }
            return if (raw in readableUris) {
                MmsAttachmentInput("image/jpeg", byteArrayOf(9, 8, 7, 6), "compose_photo.jpg")
            } else {
                null
            }
        }
    }

private fun createSmsRoleController(): SmsRoleController =
    object : SmsRoleController {
        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()

        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34
    }

private fun createOutboundHandler(context: Context): OutboundSmsCustodyHandler =
    OutboundSmsCustodyHandler(
        context = context,
        smsTransportGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            },
        notificationDispatcher =
            object : SmsNotificationDispatcher {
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
            },
        backgroundInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            },
    )
