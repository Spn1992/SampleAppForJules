package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.NormalizedCropRect
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1087ComposePhotoLightboxTest {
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
    fun `composeViewModel editStagedPhotoAttachment replaces URI atomically and deletes superseded tink file`() =
        runBlocking {
            val pngBytes = createTestPngBytes(width = 200, height = 100)
            val sourceUri = "content://media/external/images/media/901".toUri()
            val loader = createPhotoLoader(mapOf(sourceUri.toString() to pngBytes), draftStore)
            val vm = createComposeViewModel(loader)

            vm.stageSharedAttachmentUris(listOf(sourceUri))
            val oldStagedUri =
                vm.uiState.value.pendingAttachments
                    .single()
                    .uri
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(oldStagedUri))
            assertNotNull(draftStore.inspectStagedToken(oldStagedUri))

            val saved =
                vm.editStagedPhotoAttachment(
                    oldUri = oldStagedUri,
                    transform =
                        StagedPhotoTransform(
                            rotationDegrees = 90,
                            cropRect = NormalizedCropRect(0f, 0f, 1f, 0.5f),
                        ),
                )
            assertTrue(saved)

            val newAttachment =
                vm.uiState.value.pendingAttachments
                    .single()
            assertNotEquals(oldStagedUri, newAttachment.uri)
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(newAttachment.uri))
            assertNull("Superseded .tink file must be deleted", draftStore.inspectStagedToken(oldStagedUri))
            assertNotNull("New .tink file must exist", draftStore.inspectStagedToken(newAttachment.uri))

            val decrypted = draftStore.readStagedAttachmentInput(newAttachment.uri)!!
            val decoded = BitmapFactory.decodeByteArray(decrypted.bytes, 0, decrypted.bytes.size)!!
            // 200x100 rotated 90 deg -> 100x200, cropped bottom half -> 100x100
            assertEquals(100, decoded.width)
            assertEquals(100, decoded.height)
            decoded.recycle()
        }

    @Test
    fun `composeViewModel disables photo editing while send countdown is active`() =
        runBlocking {
            val pngBytes = createTestPngBytes(width = 120, height = 80)
            val sourceUri = "content://media/external/images/media/902".toUri()
            val loader = createPhotoLoader(mapOf(sourceUri.toString() to pngBytes), draftStore)
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                    metadataValue = "5",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            val vm = createComposeViewModel(loader)
            ShadowLooper.idleMainLooper()

            vm.onRecipientsChanged("+15550000002")
            vm.onBodyChanged("Test")
            vm.onSendClicked()
            ShadowLooper.idleMainLooper()

            assertTrue(vm.uiState.value.isSendCountdownActive)
            val result =
                vm.editStagedPhotoAttachment(
                    oldUri = sourceUri.toString(),
                    transform = StagedPhotoTransform(rotationDegrees = 90),
                )
            assertFalse(result)
            vm.onCancelPendingSmsSend()
        }

    @Test
    fun `tapping staged photo tile in ComposeScreenContent opens lightbox and readOnly strip stays nonClickable`() {
        val pngBytes = createTestPngBytes(width = 160, height = 120)
        val stagedAttachment =
            DraftMmsAttachment(
                uri = "content://test/compose_photo.png",
                contentType = "image/png",
                displayName = "receipt_compose.png",
                sizeBytes = pngBytes.size.toLong(),
            )
        var savedCalled = false

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            pendingAttachments = listOf(stagedAttachment),
                            isSmsRoleHeld = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onEditStagedPhoto = { _, _ ->
                        savedCalled = true
                        true
                    },
                    openAttachmentInputStream = { ByteArrayInputStream(pngBytes) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription("Preview or edit receipt_compose.png")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("compose_staged_photo_editor_dialog").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("compose_staged_photo_editor_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("compose_staged_photo_editor_rotate").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("compose_staged_photo_editor_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("compose_staged_photo_editor_save").performClick()
        composeRule.waitForIdle()

        assertTrue(savedCalled)
    }

    @Test
    fun `scheduled readOnly strip remains nonClickable`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ComposeReadOnlyAttachments.Strip(
                    attachments =
                        listOf(
                            ScheduledMmsAttachmentSummary(
                                attachmentUuid = "uuid-scheduled-1",
                                contentType = "image/jpeg",
                                displayName = "scheduled_photo.jpg",
                                plaintextByteSize = 1024L,
                            ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasClickAction()).assertDoesNotExist()
        composeRule.onNodeWithTag("preview_attachment_0").assertDoesNotExist()
    }

    @Test
    fun `composeScreen disables preview tile when editing scheduled sms`() {
        val pngBytes = createTestPngBytes(width = 120, height = 120)
        val stagedAttachment =
            DraftMmsAttachment(
                uri = "content://test/locked.png",
                contentType = "image/png",
                displayName = "locked.png",
                sizeBytes = pngBytes.size.toLong(),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            pendingAttachments = listOf(stagedAttachment),
                            editingScheduleUuid = "sched-uuid-1",
                            isSmsRoleHeld = true,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    openAttachmentInputStream = { ByteArrayInputStream(pngBytes) },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_attachment_0").assertDoesNotExist()
    }

    private fun createComposeViewModel(loader: MmsAttachmentUriLoader): ComposeViewModel =
        ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            outboundSmsCustodyHandler = createTestOutboundHandler(context),
            smsRoleController = createTestSmsRoleController(),
            mmsAttachmentUriLoader = loader,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftMmsAttachmentStore = draftStore,
        )

    private fun createTestPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(40, 90, 140))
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
                return DraftMmsAttachment(raw, "image/png", "compose_photo.png", bytes.size.toLong())
            }

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    return store.readStagedAttachmentInput(raw)
                }
                val bytes = bytesByUri[raw] ?: return null
                return MmsAttachmentInput("image/png", bytes, "compose_photo.png")
            }
        }

    private fun createTestSmsRoleController(): SmsRoleController =
        object : SmsRoleController {
            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()

            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34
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
