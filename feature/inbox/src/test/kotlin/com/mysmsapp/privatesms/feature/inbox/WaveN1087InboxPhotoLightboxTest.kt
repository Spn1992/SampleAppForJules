package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.NormalizedCropRect
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1087InboxPhotoLightboxTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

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
        outboundSmsCustodyHandler = createTestOutboundHandler(context)
        draftStore = DraftMmsAttachmentStore.createForTest(context.filesDir)
        draftStore.clearAllStagedAttachments()
    }

    @After
    fun tearDown() {
        draftStore.clearAllStagedAttachments()
        db.close()
    }

    @Test
    fun `liveConversationViewModel editStagedPhotoAttachment via actionBridge replaces URI atomically and cleans up old tink file`() =
        runBlocking {
            val pngBytes = createTestPngBytes(width = 160, height = 80)
            val sourceUri = "content://media/external/images/media/881".toUri()
            val loader = createPhotoLoader(mapOf(sourceUri.toString() to pngBytes), draftStore)
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = fakeTelephonyRepository(),
                    outboundSmsCustodyHandler = outboundSmsCustodyHandler,
                    smsRoleController = fakeSmsRoleController(),
                    mmsAttachmentUriLoader = loader,
                    appMetadataDao = db.appMetadataDao(),
                    starredMessageDao = db.starredMessageDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    draftMmsAttachmentStore = draftStore,
                )

            vm.bindConversation(senderAddress = "+15551234567", threadId = 88L)
            vm.onAddAttachments(listOf(sourceUri))

            val oldUri =
                vm.uiState.value.pendingAttachments
                    .single()
                    .uri
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(oldUri))
            assertNotNull(draftStore.inspectStagedToken(oldUri))

            val bridgeCallback =
                vm.uiState.value.actionBridge
                    ?.onEditStagedPhotoAttachment
            assertNotNull("ConversationActionBridge must expose onEditStagedPhotoAttachment", bridgeCallback)

            val saved =
                bridgeCallback!!.invoke(
                    oldUri,
                    StagedPhotoTransform(
                        rotationDegrees = 90,
                        cropRect = NormalizedCropRect(0f, 0f, 1f, 0.5f),
                    ),
                )
            assertTrue(saved)

            val updated =
                vm.uiState.value.pendingAttachments
                    .single()
            assertNotEquals(oldUri, updated.uri)
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(updated.uri))
            assertNull("Superseded .tink file must be deleted", draftStore.inspectStagedToken(oldUri))
            assertNotNull("Edited .tink file must exist", draftStore.inspectStagedToken(updated.uri))

            val decrypted = draftStore.readStagedAttachmentInput(updated.uri)!!
            val decoded = BitmapFactory.decodeByteArray(decrypted.bytes, 0, decrypted.bytes.size)!!
            // 160x80 rotated 90 deg -> 80x160, cropped to top half -> 80x80
            assertEquals(80, decoded.width)
            assertEquals(80, decoded.height)
            decoded.recycle()
        }

    @Test
    fun `tapping staged image tile in ConversationMoveRuleScreen reply bar opens lightbox and invokes save`() {
        val pngBytes = createTestPngBytes(width = 160, height = 120)
        val stagedAttachment =
            DraftMmsAttachment(
                uri = "content://test/reply_photo.png",
                contentType = "image/png",
                displayName = "reply_receipt.png",
                sizeBytes = pngBytes.size.toLong(),
            )
        var savedTransform: StagedPhotoTransform? = null
        val bridge =
            createTestActionBridge { _, transform ->
                savedTransform = transform
                true
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader =
                                TraiHeaderInfo(
                                    rawSender = "+15551234567",
                                    normalizedSender = "+15551234567",
                                    suffix = TraiSuffix.NONE,
                                    senderKind = SenderKind.PERSONAL_NUMBER,
                                ),
                            contactDisplayName = "Alex",
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            pendingAttachments = listOf(stagedAttachment),
                            isSmsRoleHeld = true,
                            actionBridge = bridge,
                        ),
                    onBackClick = {},
                    openAttachmentInputStream = { ByteArrayInputStream(pngBytes) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription("Preview or edit reply_receipt.png")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_staged_photo_editor_dialog").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("conversation_staged_photo_editor_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("conversation_staged_photo_editor_rotate").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("conversation_staged_photo_editor_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_staged_photo_editor_save").performClick()
        composeRule.waitForIdle()

        assertEquals(90, savedTransform?.normalizedRotationDegrees)
    }

    private fun createTestActionBridge(onEditStagedPhoto: suspend (String, StagedPhotoTransform) -> Boolean): ConversationActionBridge =
        ConversationActionBridge(
            onToggleMuteChat = {},
            onSelectNotificationMode = {},
            onSnoozeChat = {},
            onClearChatSnooze = {},
            onScheduleRemindMe = { _, _ -> },
            onReportNotSpam = {},
            onEmptySpam = {},
            onSetCustomScheduleEpochMillis = {},
            onEditScheduledMessage = { _, _, _ -> },
            onSendScheduledMessageNow = {},
            onCancelScheduledMessage = {},
            onSelectChatThemeColor = {},
            onEditStagedPhotoAttachment = onEditStagedPhoto,
        )

    private fun createTestPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(20, 80, 120))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun createPhotoLoader(
        bytesByUri: Map<String, ByteArray>,
        store: DraftMmsAttachmentStore,
    ): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    return store.inspectStagedToken(raw)
                        ?: DraftMmsAttachment(raw, "application/octet-stream", "missing", 0L)
                }
                val bytes = bytesByUri[raw] ?: ByteArray(0)
                return DraftMmsAttachment(raw, "image/png", "reply_photo.png", bytes.size.toLong())
            }

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    return store.readStagedAttachmentInput(raw)
                }
                val bytes = bytesByUri[raw] ?: return null
                return MmsAttachmentInput("image/png", bytes, "reply_photo.png")
            }
        }

    private fun fakeSmsRoleController(): SmsRoleController =
        object : SmsRoleController {
            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()

            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34
        }

    private fun fakeTelephonyRepository(): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            override suspend fun resolveThreadId(address: String): Long = 88L

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = 0

            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> = emptyList()

            override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
        }

    private fun createTestOutboundHandler(context: Context): OutboundSmsCustodyHandler =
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
}
