package com.mysmsapp.privatesms.feature.inbox

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE
import com.mysmsapp.privatesms.core.designsystem.component.PHOTO_LIGHTBOX_MIN_ZOOM_SCALE
import com.mysmsapp.privatesms.core.designsystem.component.PHOTO_LIGHTBOX_ZOOM_STEP
import com.mysmsapp.privatesms.core.designsystem.component.clampPhotoLightboxZoomOffset
import com.mysmsapp.privatesms.core.designsystem.component.formatPhotoLightboxZoomPercentage
import com.mysmsapp.privatesms.core.designsystem.component.stepPhotoLightboxZoomScale
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MmsMediaViewerAndRetryTest {
    @get:Rule(order = 0)
    val registerComposeActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)

        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = db,
                ioDispatcher = Dispatchers.Unconfined,
            )
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `LiveConversationViewModel routes failed MMS retry to MmsTransportCoordinator and surfaces rejected errors`() {
        val rejectedError = MmsErrorMapper.mapSmsManagerError(android.telephony.SmsManager.MMS_ERROR_DATA_DISABLED)
        val fakeCoordinator =
            RetryRecordingMmsCoordinator(
                retryResultFactory = { mmsId ->
                    if (mmsId == 42L) {
                        MmsSubmissionResult.InFlight(
                            transferId = "tx-retry-42",
                            mmsId = 42L,
                            stagedContentUri = Uri.parse("content://mms/staged/42"),
                            slotId = "slot-42",
                        )
                    } else {
                        MmsSubmissionResult.Rejected(rejectedError)
                    }
                },
            )
        val vm = createRetryViewModel(fakeCoordinator)

        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.outboundMetaByMessageId
                .containsKey("mms:42")
        }

        // 1. Successful MMS retry routes to MmsTransportCoordinator (not SMS handler)
        vm.onRetryFailedMessage("content://mms/42")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            fakeCoordinator.retriedMmsIds.contains(42L)
        }

        // 2. Rejected MMS retry surfaces error in mmsStatusMessage and mmsMetaByMessageId
        vm.onRetryFailedMessage("content://mms/43")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.mmsStatusMessage == rejectedError.userMessage
        }
        assertEquals(
            rejectedError,
            vm.uiState.value.mmsMetaByMessageId["mms:43"]
                ?.errorState,
        )
        assertEquals(
            OutboundMessageStatus.FAILED,
            vm.uiState.value.outboundMetaByMessageId["mms:43"]
                ?.status,
        )

        // 3. Failed SMS retry still routes to retryFailedSmsSuspend and surfaces OutboundSmsResult.Failed reason
        vm.onRetryFailedMessage("content://sms/99")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.mmsStatusMessage == "Failed message not found"
        }
    }

    @Test
    fun `tapping inline MMS photo opens lightbox with 48dp controls without opening move sheet, and non-image taps consume clicks`() {
        var selectedMessageId: String? = null
        val launchedMedia = mutableListOf<Pair<Long, MmsMediaAction>>()
        val state = buildInteractiveMediaConversationState()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = state,
                        onSelectMessage = { selectedMessageId = it },
                        onLaunchMmsMedia = { part, action -> launchedMedia += part.partId to action },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        captureGoldenScreenshot("src/test/screenshots/mms_conversation_interactive_media.png")

        assertNonImageMediaViewTaps(launchedMedia) { selectedMessageId }
        assertPhotoLightboxActions(launchedMedia) { selectedMessageId }
        assertNonImageMediaSaveTaps(launchedMedia) { selectedMessageId }
    }

    private fun assertNonImageMediaViewTaps(
        launchedMedia: List<Pair<Long, MmsMediaAction>>,
        selectedMessageId: () -> String?,
    ) {
        composeRule.onNodeWithTag("mms_video_part_202").performScrollTo().performClick()
        composeRule.onNodeWithTag("mms_attachment_chip_203").performScrollTo().performClick()
        composeRule.onNodeWithTag("mms_attachment_chip_204").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(202L to MmsMediaAction.VIEW, 203L to MmsMediaAction.VIEW, 204L to MmsMediaAction.VIEW),
            launchedMedia,
        )
        assertEquals("Media taps must not open the bubble move sheet", null, selectedMessageId())
    }

    private fun assertPhotoLightboxActions(
        launchedMedia: List<Pair<Long, MmsMediaAction>>,
        selectedMessageId: () -> String?,
    ) {
        composeRule.onNodeWithTag("mms_image_part_201").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Photo tap must not open the bubble move sheet", null, selectedMessageId())
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("mms_photo_viewer_close").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag("mms_photo_viewer_save").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag("mms_photo_viewer_share").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        waitForPhotoViewerImage()
        composeRule.onNodeWithTag("mms_photo_viewer_image").assertIsDisplayed()
        captureGoldenScreenshot("src/test/screenshots/mms_photo_viewer_lightbox.png")

        composeRule.onNodeWithTag("mms_photo_viewer_save").performClick()
        composeRule.waitForIdle()
        assertEquals(201L to MmsMediaAction.SAVE, launchedMedia.last())

        composeRule.onNodeWithTag("mms_photo_viewer_share").performClick()
        composeRule.waitForIdle()
        assertEquals(201L to MmsMediaAction.SHARE, launchedMedia.last())

        composeRule.onNodeWithTag("mms_photo_viewer_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mms_photo_viewer_dialog").assertDoesNotExist()
    }

    private fun assertNonImageMediaSaveTaps(
        launchedMedia: List<Pair<Long, MmsMediaAction>>,
        selectedMessageId: () -> String?,
    ) {
        listOf("mms_save_part_202", "mms_save_part_203", "mms_save_part_204").forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
        }
        composeRule.waitForIdle()
        assertEquals(
            listOf(202L to MmsMediaAction.SAVE, 203L to MmsMediaAction.SAVE, 204L to MmsMediaAction.SAVE),
            launchedMedia.takeLast(3),
        )
        assertEquals("Save taps must not open the bubble move sheet", null, selectedMessageId())
    }

    private fun waitForPhotoViewerImage() {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            ShadowLooper.idleMainLooper()
            val loaded =
                composeRule
                    .onAllNodes(hasTestTag("mms_photo_viewer_image"), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            if (!loaded) {
                Thread.sleep(15)
            }
            loaded
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `MmsPhotoViewerDialog exposes 48dp accessible zoom pan controls and keyboard shortcuts`() {
        val photoFile = createSamplePng(File(context.cacheDir, "zoom_controls_photo.png"), 320, 200, 0xFF335577.toInt())
        val part = ThreadMmsPart(901L, Uri.fromFile(photoFile), "image/png", "zoom_controls_photo.png")

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                MmsPhotoViewerDialog(part = part, onDismiss = {}, onShareClick = {}, onSaveClick = {})
            }
        }
        waitForPhotoViewerImage()
        assertInitialZoomControlsState()
        assertZoomedInControlsAndPanButtons()
        assertMmsZoomKeyboardShortcuts(composeRule)
    }

    private fun assertInitialZoomControlsState() {
        composeRule.onNodeWithTag("mms_photo_viewer_zoom_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("mms_photo_viewer_zoom_level").assertIsDisplayed()
        composeRule.onNodeWithText("100%").assertIsDisplayed()
        composeRule
            .onNodeWithTag("mms_photo_viewer_zoom_out")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("mms_photo_viewer_zoom_reset")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("mms_photo_viewer_zoom_in")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertIsEnabled()
        composeRule.onNodeWithTag("mms_photo_viewer_pan_up").assertDoesNotExist()
    }

    private fun assertZoomedInControlsAndPanButtons() {
        composeRule.onNodeWithTag("mms_photo_viewer_zoom_in").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("150%").assertIsDisplayed()
        composeRule.onNodeWithTag("mms_photo_viewer_zoom_out").assertIsEnabled()
        composeRule.onNodeWithTag("mms_photo_viewer_zoom_reset").assertIsEnabled()
        listOf(
            "mms_photo_viewer_pan_left",
            "mms_photo_viewer_pan_up",
            "mms_photo_viewer_pan_down",
            "mms_photo_viewer_pan_right",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test
    fun `zoom helpers clamp scale and offset and MediaStore save helpers map collections and sanitize filenames`() =
        runBlocking {
            assertEquals(1.5f, stepPhotoLightboxZoomScale(1f, PHOTO_LIGHTBOX_ZOOM_STEP))
            assertEquals(PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, stepPhotoLightboxZoomScale(1f, -PHOTO_LIGHTBOX_ZOOM_STEP))
            assertEquals(
                PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE,
                stepPhotoLightboxZoomScale(PHOTO_LIGHTBOX_DEFAULT_MAX_ZOOM_SCALE, PHOTO_LIGHTBOX_ZOOM_STEP),
            )
            assertEquals(
                Offset.Zero,
                clampPhotoLightboxZoomOffset(Offset(100f, 100f), PHOTO_LIGHTBOX_MIN_ZOOM_SCALE, IntSize(400, 800)),
            )
            assertEquals(Offset(200f, -400f), clampPhotoLightboxZoomOffset(Offset(500f, -900f), 2f, IntSize(400, 800)))
            assertEquals("150%", formatPhotoLightboxZoomPercentage(1.5f))

            assertEquals("Gallery", resolveMediaStoreDestination("image/jpeg").destinationLabel)
            assertEquals("Gallery", resolveMediaStoreDestination("video/mp4").destinationLabel)
            assertEquals("Music", resolveMediaStoreDestination("audio/mp4").destinationLabel)
            assertEquals("Downloads", resolveMediaStoreDestination("application/pdf").destinationLabel)

            assertEquals("safe_name.pdf", resolveSaveFilename("../unsafe/safe name", "application/pdf", 1234L))
            assertEquals("mms_photo_1234.jpg", resolveSaveFilename("   ", "image/jpeg", 1234L))
            assertEquals("contact.vcf", resolveSaveFilename("contact", "text/x-vcard", 1234L))

            val missingPart =
                ThreadMmsPart(
                    partId = 950L,
                    partUri = Uri.fromFile(File(context.cacheDir, "does_not_exist_save.jpg")),
                    contentType = "image/jpeg",
                    filename = "missing.jpg",
                )
            val saveResult = saveMmsMediaToDevice(context, missingPart)
            assertTrue("Expected error when source stream is missing", saveResult is MmsMediaSaveResult.Error)
        }

    private fun buildInteractiveMediaConversationState(): ConversationMoveUiState {
        val evaluatedMessages =
            runBlocking {
                scopedInboxRepository.evaluateAndPersistBatch(
                    listOf(
                        IncomingSms("mms:20", "Maya Patel", "Here are the photos and lease draft.", 1_730_000_100_000L, "2:14 PM"),
                        IncomingSms("mms:21", "Maya Patel", "Signed page attached", 1_730_000_200_000L, "2:16 PM"),
                    ),
                )
            }
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("Maya Patel"),
            dateLabel = "Today",
            messages = evaluatedMessages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId =
                mapOf(
                    "mms:21" to OutboundMessageMeta("content://mms/21", OutboundMessageStatus.FAILED, "SIM 1", 1),
                ),
            mmsMetaByMessageId = buildInteractiveMmsMetaMap(),
            mmsStatusMessage = "Unable to resend MMS. Check mobile data and try again.",
            availableSims = listOf(ActiveSimSlot(1, 0, "SIM 1", "Jio", isDefaultSms = true)),
            selectedSubscriptionId = 1,
            hasReadPhoneStatePermission = true,
            isSmsRoleHeld = true,
        )
    }

    private fun buildInteractiveMmsMetaMap(): Map<String, MmsMessageMeta> {
        val photoFile = createSamplePng(File(context.cacheDir, "maya_room.png"), 320, 200, 0xFFD9C3A3.toInt())
        val outboundPhotoFile = createSamplePng(File(context.cacheDir, "signed_lease.png"), 240, 160, 0xFF9EB5A8.toInt())
        val vcardFile =
            File(context.cacheDir, "alex_rivera.vcf").apply {
                writeText("BEGIN:VCARD\nVERSION:3.0\nFN:Alex Rivera\nTEL:+14155550199\nEND:VCARD")
            }
        return mapOf(
            "mms:20" to
                MmsMessageMeta(
                    mmsId = 20L,
                    parts =
                        listOf(
                            ThreadMmsPart(201L, Uri.fromFile(photoFile), "image/png", "living_room.png"),
                            ThreadMmsPart(202L, Uri.parse("content://mms/part/202"), "video/mp4", "kitchen_tour.mp4"),
                            ThreadMmsPart(203L, Uri.fromFile(vcardFile), "text/x-vcard", "alex_rivera.vcf"),
                            ThreadMmsPart(204L, Uri.parse("content://mms/part/204"), "application/pdf", "Lease_Summary.pdf"),
                        ),
                    downloadState = MmsDownloadState.DOWNLOADED,
                ),
            "mms:21" to
                MmsMessageMeta(
                    mmsId = 21L,
                    parts = listOf(ThreadMmsPart(211L, Uri.fromFile(outboundPhotoFile), "image/png", "signed_lease.png")),
                    downloadState = MmsDownloadState.DOWNLOADED,
                ),
        )
    }

    @Test
    fun `launchMmsMediaWithFileProvider exports via FileProvider with read permission and surfaces ActivityNotFoundException`() =
        runBlocking {
            val pdfFile =
                File(context.cacheDir, "lease_export_test.pdf").apply {
                    writeBytes("%PDF-1.4\nSample Lease".toByteArray())
                }
            val pdfPart =
                ThreadMmsPart(
                    partId = 301L,
                    partUri = Uri.fromFile(pdfFile),
                    contentType = "application/pdf",
                    filename = "Lease_Summary.pdf",
                )

            // 1. Successful ACTION_VIEW launch with FileProvider URI and FLAG_GRANT_READ_URI_PERMISSION
            val error = launchMmsMediaWithFileProvider(context, pdfPart, MmsMediaAction.VIEW)
            assertEquals(null, error)

            val startedIntent = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity
            assertNotNull("Expected ACTION_VIEW intent to be launched", startedIntent)
            assertEquals(Intent.ACTION_VIEW, startedIntent.action)
            assertEquals("application/pdf", startedIntent.type)
            assertEquals(MmsPduFileProvider.authorityFor(context), startedIntent.data?.authority)
            assertTrue(
                startedIntent.data
                    ?.path
                    .orEmpty()
                    .startsWith("/mms_media_export/media_"),
            )
            assertFalse(
                startedIntent.data
                    ?.path
                    .orEmpty()
                    .contains("Lease_Summary"),
            )
            assertTrue(
                "Expected FLAG_GRANT_READ_URI_PERMISSION",
                (startedIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0,
            )

            // 2. ActivityNotFoundException returns clear plain-language error banner text
            val throwingContext =
                object : android.content.ContextWrapper(context) {
                    override fun startActivity(intent: Intent?): Unit = throw ActivityNotFoundException("No PDF viewer")
                }
            val notFoundError = launchMmsMediaWithFileProvider(throwingContext, pdfPart, MmsMediaAction.VIEW)
            assertEquals("No installed app can open this PDF attachment.", notFoundError)

            // 3. Unreadable source URI returns clear error
            val missingPart =
                ThreadMmsPart(
                    partId = 302L,
                    partUri = Uri.fromFile(File(context.cacheDir, "nonexistent_file.mp4")),
                    contentType = "video/mp4",
                    filename = "missing.mp4",
                )
            val missingError = launchMmsMediaWithFileProvider(context, missingPart, MmsMediaAction.VIEW)
            assertTrue(missingError.orEmpty().contains("Unable to open", ignoreCase = true))
        }

    @Test
    fun `launchMmsMediaWithFileProvider blocks disallowed MIME types before export or startActivity for VIEW and SHARE`() =
        runBlocking {
            val payloadFile =
                File(context.cacheDir, "blocked_payload.bin").apply {
                    writeBytes("<html><body>test</body></html>".toByteArray())
                }
            val exportDir = File(context.cacheDir, "mms_media_export")
            exportDir.deleteRecursively()

            val disallowedMimes =
                listOf(
                    "application/vnd.android.package-archive",
                    "text/html",
                    "text/html; charset=utf-8",
                    "application/xhtml+xml",
                    "image/svg+xml",
                    "application/octet-stream",
                    "",
                    "   ",
                    "; charset=utf-8",
                )
            val appShadow = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            var partId = 700L
            for (mime in disallowedMimes) {
                for (action in MmsMediaAction.entries) {
                    val part = ThreadMmsPart(partId++, Uri.fromFile(payloadFile), mime, "inert_attachment.bin")
                    val error = launchMmsMediaWithFileProvider(context, part, action)
                    assertNotNull("Expected error for disallowed MIME '$mime' ($action)", error)
                    assertEquals(null, appShadow.nextStartedActivity)
                }
            }
            assertTrue("Disallowed MIME types must not export staged files", exportDir.listFiles().isNullOrEmpty())
        }

    @Test
    fun `launchMmsMediaWithFileProvider allows safe MIME types including parameterized PDF`() =
        runBlocking {
            val pdfFile = File(context.cacheDir, "safe_doc.pdf").apply { writeBytes("%PDF-1.4\nOK".toByteArray()) }
            val mp4File = File(context.cacheDir, "safe_vid.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 24)) }
            val vcfFile = File(context.cacheDir, "safe_card.vcf").apply { writeText("BEGIN:VCARD\nEND:VCARD") }
            val pngFile = createSamplePng(File(context.cacheDir, "safe_img.png"), 16, 16, 0xFF336699.toInt())

            val allowedCases =
                listOf(
                    Triple(Uri.fromFile(pdfFile), "application/pdf; name=\"doc.pdf\"", "application/pdf"),
                    Triple(Uri.fromFile(mp4File), "video/mp4", "video/mp4"),
                    Triple(Uri.fromFile(vcfFile), "text/x-vcard", "text/x-vcard"),
                    Triple(Uri.fromFile(pngFile), "image/png", "image/png"),
                )
            val appShadow = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            allowedCases.forEachIndexed { idx, (uri, rawMime, expectedBaseMime) ->
                val part = ThreadMmsPart(800L + idx, uri, rawMime, "attachment_$idx")
                val action = if (expectedBaseMime == "image/png") MmsMediaAction.SHARE else MmsMediaAction.VIEW
                val error = launchMmsMediaWithFileProvider(context, part, action)
                assertEquals("Expected safe MIME '$rawMime' to succeed", null, error)
                val started = appShadow.nextStartedActivity
                assertNotNull("Expected activity launch for '$rawMime'", started)
                if (action == MmsMediaAction.VIEW) {
                    assertEquals(expectedBaseMime, started.type)
                }
            }
        }

    @Test
    fun `ConversationMoveRuleScreen displays error banner when default FileProvider media launch fails`() {
        val evaluatedMessages =
            runBlocking {
                scopedInboxRepository.evaluateAndPersistBatch(
                    listOf(
                        IncomingSms(
                            messageId = "mms:50",
                            sender = "Maya Patel",
                            body = "Check this file",
                            timestampEpochMs = 1_730_000_100_000L,
                            formattedTime = "2:20 PM",
                        ),
                    ),
                )
            }
        val missingPart =
            ThreadMmsPart(
                partId = 501L,
                partUri = Uri.fromFile(File(context.cacheDir, "missing_doc.pdf")),
                contentType = "application/pdf",
                filename = "Missing.pdf",
            )
        var reportedStatus: String? = null
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Maya Patel"),
                dateLabel = "Today",
                messages = evaluatedMessages,
                selectedMessageId = null,
                mmsMetaByMessageId =
                    mapOf(
                        "mms:50" to
                            MmsMessageMeta(
                                mmsId = 50L,
                                parts = listOf(missingPart),
                                downloadState = MmsDownloadState.DOWNLOADED,
                            ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ConversationMoveRuleScreen(
                    state = state,
                    onReportMmsStatus = { reportedStatus = it },
                )
            }
        }

        composeRule.onNodeWithTag("mms_attachment_chip_501").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            reportedStatus != null
        }
        composeRule.onNodeWithTag("conversation_mms_status_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_mms_status_banner").assertDoesNotExist()
    }

    @Test
    fun `IncomingMmsDownloadStatusCard formats slot label and falls back without raw subscriptionId`() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column {
                    IncomingMmsDownloadStatusCard(
                        mmsMeta =
                            MmsMessageMeta(
                                mmsId = 91L,
                                downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                                messageSizeBytes = 204_800L,
                                subscriptionId = 15,
                                simLabel = "SIM 2",
                            ),
                        shape = RoundedCornerShape(16.dp),
                        onRetryMmsDownload = {},
                    )
                    IncomingMmsDownloadStatusCard(
                        mmsMeta =
                            MmsMessageMeta(
                                mmsId = 92L,
                                downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                                subscriptionId = 15,
                                simLabel = null,
                            ),
                        shape = RoundedCornerShape(16.dp),
                        onRetryMmsDownload = {},
                    )
                    IncomingMmsDownloadStatusCard(
                        mmsMeta =
                            MmsMessageMeta(
                                mmsId = 93L,
                                downloadState = MmsDownloadState.RETRYABLE_FAILURE,
                                subscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                                simLabel = null,
                            ),
                        shape = RoundedCornerShape(16.dp),
                        onRetryMmsDownload = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Enable Mobile Data on SIM 2 to retrieve this 200 KB attachment")
            .assertIsDisplayed()
        composeRule
            .onAllNodes(
                hasText("Enable Mobile Data on your SIM to retrieve this MMS attachment"),
            ).assertCountEquals(2)
        composeRule
            .onNodeWithText("SIM 1", substring = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithText("SIM 15", substring = true)
            .assertDoesNotExist()
    }

    private fun captureGoldenScreenshot(path: String) {
        val file = File(path)
        composeRule
            .onAllNodes(
                androidx.compose.ui.test
                    .isRoot(),
            )[0]
            .captureRoboImage(file)
    }

    private fun createSamplePng(
        target: File,
        width: Int,
        height: Int,
        color: Int,
    ): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        FileOutputStream(target).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return target
    }

    private fun createRetryViewModel(coordinator: MmsTransportCoordinator): LiveConversationViewModel {
        val fakeRepo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> =
                    listOf(
                        ThreadSmsRecord(
                            providerId = 42L,
                            threadId = 10L,
                            address = "+919876543210",
                            body = "Signed lease",
                            timestampEpochMs = 1_730_000_100_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                            subId = 1,
                            isRead = true,
                            isMms = true,
                        ),
                        ThreadSmsRecord(
                            providerId = 43L,
                            threadId = 10L,
                            address = "+919876543210",
                            body = "Second photo",
                            timestampEpochMs = 1_730_000_200_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                            subId = 1,
                            isRead = true,
                            isMms = true,
                        ),
                    )

                override suspend fun resolveThreadId(address: String): Long = 10L

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0
            }

        val noOpGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: android.app.PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: android.app.PendingIntent?,
                ) = Unit
            }
        val noOpNotifications =
            object : com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher {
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
            }
        val noOpSorter =
            object : com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter {
                override val sortingState: kotlinx.coroutines.flow.StateFlow<com.mysmsapp.privatesms.core.model.InboxSortingState> =
                    MutableStateFlow(
                        com.mysmsapp.privatesms.core.model.InboxSortingState
                            .UpToDate(0),
                    )

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val custodyHandler = OutboundSmsCustodyHandler(context, noOpGateway, noOpNotifications, noOpSorter)
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "SIM 1", "Jio", isDefaultSms = true))

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }

        return LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = fakeRepo,
            outboundSmsCustodyHandler = custodyHandler,
            activeSimProvider = simProvider,
            mmsTransportCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private class RetryRecordingMmsCoordinator(
        private val retryResultFactory: (Long) -> MmsSubmissionResult,
    ) : MmsTransportCoordinator {
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
        val retriedMmsIds = mutableListOf<Long>()

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult = error("Not used")

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Not used")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Not used")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult {
            retriedMmsIds += mmsId
            return retryResultFactory(mmsId)
        }

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) {
            // No-op
        }
    }
}

@OptIn(ExperimentalTestApi::class)
private fun assertMmsZoomKeyboardShortcuts(composeRule: ComposeContentTestRule) {
    val dialog = composeRule.onNodeWithTag("mms_photo_viewer_dialog")
    dialog.performKeyInput {
        pressKey(Key.Equals)
        pressKey(Key.Minus)
        pressKey(Key.Zero)
        keyDown(Key.ShiftLeft)
        pressKey(Key.Equals)
        keyUp(Key.ShiftLeft)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithText("150%").assertIsDisplayed()

    dialog.performKeyInput {
        keyDown(Key.CtrlLeft)
        pressKey(Key.Equals)
        keyUp(Key.CtrlLeft)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithText("200%").assertIsDisplayed()

    dialog.performKeyInput {
        pressKey(Key.DirectionRight)
        keyDown(Key.CtrlLeft)
        pressKey(Key.Minus)
        keyUp(Key.CtrlLeft)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithText("150%").assertIsDisplayed()

    dialog.performKeyInput {
        keyDown(Key.CtrlLeft)
        pressKey(Key.Zero)
        keyUp(Key.CtrlLeft)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithText("100%").assertIsDisplayed()
    composeRule.onNodeWithTag("mms_photo_viewer_pan_up").assertDoesNotExist()
}
