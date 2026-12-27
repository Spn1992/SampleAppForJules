package com.mysmsapp.privatesms.feature.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.SensitiveSelectionClipboard
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultReaderCopyAndPhotoPreviewTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(databaseRule)
            .around(composeRule)

    private val mmsVaultItem =
        MessageMetaRecord(
            messageMetaId = 901L,
            threadId = 42L,
            address = "+15550009001",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_000_000L,
            isRead = true,
            displayTitle = "Private Contact",
            previewSummary = "Secret verification code 482910",
            attachmentCount = 2,
            mmsPhotoCount = 2,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    @Test
    @Suppress("LongMethod")
    fun loadArchivedVaultMessageContent_preservesEncryptedMetadataForBinaryPartsAndNullForTextParts() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val messageMetaId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 42L,
                        address = "+15550009001",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        originBeforeTrash = null,
                        timestampMillis = 1_730_000_000_000L,
                        isRead = true,
                        displayTitle = "Private Contact",
                        previewSummary = "Fallback preview",
                        attachmentCount = 3,
                        mmsPhotoCount = 1,
                        trashedAtMillis = null,
                        purgeEligibleAtMillis = null,
                        createdAtMillis = 1_730_000_000_000L,
                        updatedAtMillis = 1_730_000_000_000L,
                    ),
                )
            dao.upsertArchivedMmsPdu(
                ArchivedMmsPduEntity(
                    messageMetaId = messageMetaId,
                    originalPduId = 10L,
                    originalThreadId = 42L,
                    msgBox = 1,
                    dateSeconds = 1_730_000_000L,
                    dateSentSeconds = 0L,
                    read = true,
                    seen = true,
                    messageIdHeader = null,
                    subject = "Vaulted Docs",
                    subjectCharset = 106,
                    contentType = "application/vnd.wap.multipart.related",
                    contentLocation = null,
                    expiry = null,
                    messageClass = null,
                    pduMessageType = 132,
                    mmsVersion = 18,
                    messageSize = 4096L,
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
                    subId = -1,
                    textOnly = false,
                    creator = null,
                ),
            )
            dao.insertArchivedMmsAddrs(
                listOf(
                    ArchivedMmsAddrEntity(
                        messageMetaId = messageMetaId,
                        seqOrder = 0,
                        address = "+15550009001",
                        addrType = 137,
                        charset = 106,
                    ),
                ),
            )
            dao.insertArchivedMmsParts(
                listOf(
                    // Inline text/plain part -> folded into bodyText, not attachments
                    ArchivedMmsPartEntity(
                        messageMetaId = messageMetaId,
                        seqOrder = 0,
                        seq = 0,
                        contentType = "text/plain",
                        name = null,
                        charset = 106,
                        contentDisposition = null,
                        fileName = null,
                        contentId = null,
                        contentLocation = null,
                        contentTransferEncoding = null,
                        textContent = "Private note body",
                        originalPartId = 1L,
                        encryptedFileRelativePath = null,
                        plaintextSha256 = null,
                        ciphertextSha256 = null,
                        plaintextByteSize = null,
                        associatedData = null,
                    ),
                    // Text part with encrypted columns -> encryptedAttachment must remain null
                    ArchivedMmsPartEntity(
                        messageMetaId = messageMetaId,
                        seqOrder = 1,
                        seq = 1,
                        contentType = "text/html",
                        name = "note.html",
                        charset = 106,
                        contentDisposition = null,
                        fileName = "note.html",
                        contentId = null,
                        contentLocation = null,
                        contentTransferEncoding = null,
                        textContent = "<p>Note</p>",
                        originalPartId = 2L,
                        encryptedFileRelativePath = "vault_attachments/note.tink",
                        plaintextSha256 = "aaaa",
                        ciphertextSha256 = "bbbb",
                        plaintextByteSize = 128L,
                        associatedData = "aad:text",
                    ),
                    // Binary image part -> preserves full EncryptedAttachmentMetadata
                    ArchivedMmsPartEntity(
                        messageMetaId = messageMetaId,
                        seqOrder = 2,
                        seq = 2,
                        contentType = "image/png",
                        name = "passport.png",
                        charset = null,
                        contentDisposition = null,
                        fileName = "passport.png",
                        contentId = null,
                        contentLocation = null,
                        contentTransferEncoding = null,
                        textContent = null,
                        originalPartId = 3L,
                        encryptedFileRelativePath = "vault_attachments/passport.tink",
                        plaintextSha256 = "1111",
                        ciphertextSha256 = "2222",
                        plaintextByteSize = 1024L,
                        associatedData = "aad:passport",
                    ),
                    // Binary PDF part -> preserves full EncryptedAttachmentMetadata
                    ArchivedMmsPartEntity(
                        messageMetaId = messageMetaId,
                        seqOrder = 3,
                        seq = 3,
                        contentType = "application/pdf",
                        name = "statement.pdf",
                        charset = null,
                        contentDisposition = null,
                        fileName = "statement.pdf",
                        contentId = null,
                        contentLocation = null,
                        contentTransferEncoding = null,
                        textContent = null,
                        originalPartId = 4L,
                        encryptedFileRelativePath = "vault_attachments/statement.tink",
                        plaintextSha256 = "3333",
                        ciphertextSha256 = "4444",
                        plaintextByteSize = 2048L,
                        associatedData = "aad:statement",
                    ),
                ),
            )

            val loaded =
                loadArchivedVaultMessageContent(
                    dao = dao,
                    item = mmsVaultItem.copy(messageMetaId = messageMetaId),
                )

            assertEquals("Vaulted Docs", loaded.subject)
            assertEquals("Private note body", loaded.bodyText)
            assertEquals(3, loaded.attachments.size)

            val htmlAttachment = loaded.attachments[0]
            assertEquals("text/html", htmlAttachment.mimeType)
            assertNull(htmlAttachment.encryptedAttachment)
            assertFalse(htmlAttachment.isPreviewableImage)

            val imageAttachment = loaded.attachments[1]
            assertEquals("image/png", imageAttachment.mimeType)
            assertEquals(
                EncryptedAttachmentMetadata(
                    relativeFilePath = "vault_attachments/passport.tink",
                    plaintextSha256 = "1111",
                    ciphertextSha256 = "2222",
                    plaintextByteSize = 1024L,
                    associatedData = "aad:passport",
                ),
                imageAttachment.encryptedAttachment,
            )
            assertTrue(imageAttachment.isPreviewableImage)

            val pdfAttachment = loaded.attachments[2]
            assertEquals("application/pdf", pdfAttachment.mimeType)
            assertNotNull(pdfAttachment.encryptedAttachment)
            assertEquals("vault_attachments/statement.tink", pdfAttachment.encryptedAttachment?.relativeFilePath)
            assertFalse(pdfAttachment.isPreviewableImage)
        }

    @Test
    @Suppress("LongMethod")
    fun privateVaultMessageReaderSheet_exposesSelectionContainerAndSensitiveCopyTextAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        var interactionCount = 0

        val content =
            VaultArchivedMessageContent(
                meta = mmsVaultItem,
                senderAddress = mmsVaultItem.address,
                timestampMillis = mmsVaultItem.timestampMillis,
                subject = "Bank OTP",
                bodyText = "Use code 482910 to approve transfer",
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "receipt.pdf",
                            mimeType = "application/pdf",
                            byteSize = 2048L,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultMessageReaderSheet(
                    item = mmsVaultItem,
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onUnvault = {},
                    onMoveToTrash = {},
                    onUserInteraction = { interactionCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_selection_container").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_reader_subject").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_reader_body").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_reader_attachment_notice_0").assertIsDisplayed()

        composeRule
            .onNodeWithTag("vault_reader_copy_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals(
            "Bank OTP\n\nUse code 482910 to approve transfer",
            clip?.getItemAt(0)?.text?.toString(),
        )
        assertTrue(
            "Copied vault text must carry EXTRA_IS_SENSITIVE on API 33+",
            clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
        assertEquals(1, interactionCount)

        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun privateVaultMessageReaderSheet_selectionCopyAppliesSensitiveExtraAutoClearAndFeedback() {
        VaultReaderSelectionTestSupport.assertSelectionCopyAppliesSensitiveExtraAutoClearAndFeedback(
            composeRule = composeRule,
            item = mmsVaultItem,
        )
    }

    @Test
    fun privateVaultMessageReaderSheet_selectionCopyUsesOnCopyTextInjectionAndUpdatesFeedback() {
        VaultReaderSelectionTestSupport.assertSelectionCopyUsesOnCopyTextInjectionAndUpdatesFeedback(
            composeRule = composeRule,
            item = mmsVaultItem,
        )
    }

    @Test
    fun createSensitiveVaultSelectionClipboard_forwardsNullIgnoresBlankAndDelegatesReadAndNative() =
        runBlocking {
            VaultReaderSelectionTestSupport.assertSelectionClipboardAdapterContract()
        }

    @Test
    fun decodeEncryptedVaultImage_decryptsInMemoryWithBoundedSamplingAndZeroPlaintextFiles() {
        val filesRoot = tempFolder.newFolder("vault_crypto_files")
        val cacheRoot = tempFolder.newFolder("vault_crypto_cache")
        val crypto = TinkStreamingAttachmentCrypto(filesRoot, EphemeralAesGcmKeyWrapper())

        val pngBytes = createPngBytes(width = 640, height = 480, color = Color.BLUE)
        val metadata =
            crypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream(pngBytes),
                associatedData = "vault:msg:901:part:0",
                attachmentFileStem = "photo_large",
            )

        val filesBefore =
            filesRoot
                .walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(filesRoot).path }
                .toSet()
        val cacheBefore = cacheRoot.walkTopDown().filter { it.isFile }.toList()

        val decoded =
            decodeEncryptedVaultImage(
                attachmentCrypto = crypto,
                metadata = metadata,
                maxDimensionPx = 200,
            )

        assertNotNull(decoded)
        assertTrue("Expected downsampled width <= 320, got ${decoded!!.bitmap.width}", decoded.bitmap.width <= 320)
        assertTrue("Expected downsampled height <= 240, got ${decoded.bitmap.height}", decoded.bitmap.height <= 240)
        decoded.release()
        assertTrue(decoded.bitmap.isRecycled)

        val filesAfter =
            filesRoot
                .walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(filesRoot).path }
                .toSet()
        val cacheAfter = cacheRoot.walkTopDown().filter { it.isFile }.toList()
        assertEquals("No plaintext or temporary files may be written to filesDir", filesBefore, filesAfter)
        assertEquals("No plaintext or temporary files may be written to cacheDir", cacheBefore, cacheAfter)
        assertEquals(4, computeVaultPowerOfTwoSampleSize(rawWidth = 4000, rawHeight = 3000, maxDimensionPx = 1500))
        assertEquals(8, computeVaultPowerOfTwoSampleSize(rawWidth = 8000, rawHeight = 6000, maxDimensionPx = 1500))
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultManagementScreen_tappingEncryptedImageDecryptsInMemorySupportsZoomPagingAndClearsOnLock() {
        val filesRoot = tempFolder.newFolder("vault_ui_crypto")
        val crypto = TinkStreamingAttachmentCrypto(filesRoot, EphemeralAesGcmKeyWrapper())

        val photo1Meta =
            crypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream(createPngBytes(120, 90, Color.RED)),
                associatedData = "vault:msg:901:part:1",
                attachmentFileStem = "vault_photo_1",
            )
        val photo2Meta =
            crypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream(createPngBytes(120, 90, Color.GREEN)),
                associatedData = "vault:msg:901:part:2",
                attachmentFileStem = "vault_photo_2",
            )
        val filesBefore =
            filesRoot
                .walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(filesRoot).path }
                .toSet()

        val decodedBitmaps = mutableListOf<DecodedVaultBitmap>()
        var unlocked by mutableStateOf(true)
        var interactionCount = 0

        val content =
            VaultArchivedMessageContent(
                meta = mmsVaultItem,
                senderAddress = mmsVaultItem.address,
                timestampMillis = mmsVaultItem.timestampMillis,
                subject = "Vacation Photos",
                bodyText = "Two encrypted photos",
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "beach.png",
                            mimeType = "image/png",
                            byteSize = photo1Meta.plaintextByteSize,
                            encryptedAttachment = photo1Meta,
                        ),
                        VaultAttachmentMetadata(
                            displayName = "sunset.png",
                            mimeType = "image/png",
                            byteSize = photo2Meta.plaintextByteSize,
                            encryptedAttachment = photo2Meta,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    vaultMessages = listOf(mmsVaultItem),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    onLoadReaderContent = { content },
                    onDecodeVaultImage = { metadata, maxDim ->
                        decodeEncryptedVaultImage(crypto, metadata, maxDim)?.also { decodedBitmaps.add(it) }
                    },
                    onUserInteraction = { interactionCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        // Open conversation thread, then open reader sheet for message 901
        composeRule.onNodeWithTag("vault_item_901").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_msg_details_btn_901").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertIsDisplayed()

        // Verify 48dp minimum touch target on interactive image attachment row and tap to open lightbox
        val interactionsBeforeOpen = interactionCount
        composeRule
            .onNodeWithTag("vault_reader_attachment_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_photo_lightbox_image").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        assertTrue("Opening photo preview must reset vault inactivity timer", interactionCount > interactionsBeforeOpen)
        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("mms_photo_viewer_save").assertDoesNotExist()
        composeRule.onNodeWithTag("mms_photo_viewer_share").assertDoesNotExist()
        composeRule.onNodeWithText("Save", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText("Share", substring = true, ignoreCase = true).assertDoesNotExist()

        // Verify polite live-region page counter and Next/Prev paging
        composeRule
            .onNodeWithTag("vault_photo_lightbox_counter")
            .assertIsDisplayed()
            .assertTextEquals("1 / 2")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("vault_photo_lightbox_prev").assertIsNotEnabled()
        composeRule.onNodeWithTag("vault_photo_lightbox_next").assertIsEnabled()

        val interactionsBeforePage = interactionCount
        composeRule.onNodeWithTag("vault_photo_lightbox_next").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("2 / 2")
        assertTrue("Paging must reset vault inactivity timer", interactionCount > interactionsBeforePage)

        composeRule.onNodeWithTag("vault_photo_lightbox_prev").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("1 / 2")

        // Verify zoom button and double-tap zoom + inactivity reset
        val interactionsBeforeZoom = interactionCount
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("150%")
        composeRule.onNodeWithTag("vault_photo_lightbox_pan_left").assertIsDisplayed()
        assertTrue("Zooming must reset vault inactivity timer", interactionCount > interactionsBeforeZoom)

        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_reset").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")

        composeRule.onNodeWithTag("vault_photo_lightbox_image").performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("250%")

        // Verify zero plaintext files written during entire preview session
        val filesAfter =
            filesRoot
                .walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(filesRoot).path }
                .toSet()
        assertEquals(filesBefore, filesAfter)
        assertTrue(decodedBitmaps.isNotEmpty())
        assertTrue(decodedBitmaps.any { !it.bitmap.isRecycled })

        // Lock vault -> lightbox and reader immediately dismiss, and all decoded bitmaps are released
        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
        assertTrue(
            "Locking the vault must release all held decoded bitmaps",
            decodedBitmaps.all { it.bitmap.isRecycled },
        )
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultPhotoLightbox_missingOrCorruptedTinkFileShowsAccessibleErrorPlaceholder() {
        val filesRoot = tempFolder.newFolder("vault_corrupt_crypto")
        val crypto = TinkStreamingAttachmentCrypto(filesRoot, EphemeralAesGcmKeyWrapper())

        val validMeta =
            crypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream(createPngBytes(64, 64, Color.YELLOW)),
                associatedData = "vault:msg:901:part:corrupt",
                attachmentFileStem = "corrupted_photo",
            )
        // Corrupt the ciphertext bytes on disk
        File(filesRoot, validMeta.relativeFilePath).writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))

        val missingMeta =
            EncryptedAttachmentMetadata(
                relativeFilePath = "vault_attachments/does_not_exist.tink",
                plaintextSha256 = "0000",
                ciphertextSha256 = "1111",
                plaintextByteSize = 512L,
                associatedData = "vault:msg:901:part:missing",
            )

        val photos =
            listOf(
                VaultAttachmentMetadata(
                    displayName = "corrupted.png",
                    mimeType = "image/png",
                    byteSize = validMeta.plaintextByteSize,
                    encryptedAttachment = validMeta,
                ),
                VaultAttachmentMetadata(
                    displayName = "missing.png",
                    mimeType = "image/png",
                    byteSize = missingMeta.plaintextByteSize,
                    encryptedAttachment = missingMeta,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultPhotoLightboxDialog(
                    photos = photos,
                    initialIndex = 0,
                    onDecodeVaultImage = { metadata, maxDim ->
                        decodeEncryptedVaultImage(crypto, metadata, maxDim)
                    },
                    onUserInteraction = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_photo_lightbox_error").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("vault_photo_lightbox_image").assertDoesNotExist()

        // Navigate to missing file -> also shows accessible error placeholder without crashing
        composeRule.onNodeWithTag("vault_photo_lightbox_next").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("2 / 2")
                composeRule.onNodeWithTag("vault_photo_lightbox_error").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun privateVaultPhotoLightbox_initialFocusOnClose_directionalKeysDoNotTrap_andPageUpDownZoomWork() {
        val (crypto, photos) = createEncryptedTestPhotos(tempFolder, count = 2, folderName = "vault_a11y_keys")
        withNonTouchKeyboardMode {
            renderVaultPhotoLightbox(composeRule, crypto, photos)
            assertInitialCloseFocusAndKeyboardShortcuts(composeRule)
        }
    }

    @Test
    fun privateVaultPhotoLightbox_semanticsTraversalOrderMatchesVisualTopToBottomLayout() {
        val (crypto, photos) = createEncryptedTestPhotos(tempFolder, count = 2, folderName = "vault_a11y_traversal")
        renderVaultPhotoLightbox(composeRule, crypto, photos)

        assertEquals(0f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_close"))
        assertEquals(1f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_pager"))
        assertEquals(2f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_next"))
        assertEquals(3f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_zoom_controls"))
    }

    @Test
    fun privateVaultPhotoLightbox_singlePhotoTraversalOrderOmitsPageNavAndPreservesSequence() {
        val (crypto, photos) = createEncryptedTestPhotos(tempFolder, count = 1, folderName = "vault_a11y_single_traversal")
        renderVaultPhotoLightbox(composeRule, crypto, photos)

        composeRule.onNodeWithTag("vault_photo_lightbox_prev").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_photo_lightbox_next").assertDoesNotExist()
        assertEquals(0f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_close"))
        assertEquals(1f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_pager"))
        assertEquals(3f, findTraversalIndexForTag(composeRule, "vault_photo_lightbox_zoom_controls"))
    }

    @Test
    fun privateVaultPhotoLightbox_preservesFocusAcrossPageTurnsAndTransitionsCleanlyWhenNavDisabled() {
        val (crypto, photos) = createEncryptedTestPhotos(tempFolder, count = 3, folderName = "vault_a11y_focus_nav")
        withNonTouchKeyboardMode {
            renderVaultPhotoLightbox(composeRule, crypto, photos)
            assertNavFocusPreservedAndTransitionsCleanly(composeRule)
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
    fun privateVaultPhotoLightbox_bottomControlsReflowWithoutHorizontalClippingAt320dpWidth() {
        val (crypto, photos) = createEncryptedTestPhotos(tempFolder, count = 1, folderName = "vault_a11y_reflow_320dp")
        renderVaultPhotoLightbox(composeRule, crypto, photos)
        assertBottomControlsReflowAt320dp(composeRule)
    }

    private fun createPngBytes(
        width: Int,
        height: Int,
        color: Int,
    ): ByteArray = createTestPngBytes(width, height, color)
}

private inline fun withNonTouchKeyboardMode(block: () -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.setInTouchMode(false)
    try {
        block()
    } finally {
        instrumentation.setInTouchMode(true)
    }
}

private fun createEncryptedTestPhotos(
    tempFolder: TemporaryFolder,
    count: Int,
    folderName: String,
): Pair<TinkStreamingAttachmentCrypto, List<VaultAttachmentMetadata>> {
    val filesRoot = tempFolder.newFolder(folderName)
    val crypto = TinkStreamingAttachmentCrypto(filesRoot, EphemeralAesGcmKeyWrapper())
    val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
    val photos =
        (0 until count).map { index ->
            val meta =
                crypto.encryptAndVerifyAttachment(
                    plaintextSource = ByteArrayInputStream(createTestPngBytes(120, 90, colors[index % colors.size])),
                    associatedData = "vault:msg:901:part:$index",
                    attachmentFileStem = "vault_photo_${index + 1}",
                )
            VaultAttachmentMetadata(
                displayName = "photo_${index + 1}.png",
                mimeType = "image/png",
                byteSize = meta.plaintextByteSize,
                encryptedAttachment = meta,
            )
        }
    return crypto to photos
}

private fun renderVaultPhotoLightbox(
    composeRule: ComposeContentTestRule,
    crypto: TinkStreamingAttachmentCrypto,
    photos: List<VaultAttachmentMetadata>,
) {
    composeRule.setContent {
        MySmsTheme {
            PrivateVaultPhotoLightboxDialog(
                photos = photos,
                initialIndex = 0,
                onDecodeVaultImage = { metadata, maxDim ->
                    decodeEncryptedVaultImage(crypto, metadata, maxDim)
                },
                onUserInteraction = {},
                onDismiss = {},
            )
        }
    }
    composeRule.waitUntil(timeoutMillis = 5_000L) {
        runCatching {
            composeRule.onNodeWithTag("vault_photo_lightbox_image").assertIsDisplayed()
            true
        }.getOrDefault(false)
    }
}

@OptIn(ExperimentalTestApi::class)
private fun assertInitialCloseFocusAndKeyboardShortcuts(composeRule: ComposeContentTestRule) {
    composeRule
        .onNodeWithTag("vault_photo_lightbox_close")
        .assertIsDisplayed()
        .assertIsFocused()

    composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
        pressKey(Key.DirectionRight)
        pressKey(Key.DirectionLeft)
        pressKey(Key.DirectionDown)
        pressKey(Key.DirectionUp)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("1 / 2")

    composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput { pressKey(Key.PageDown) }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("2 / 2")

    composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput { pressKey(Key.PageUp) }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("1 / 2")

    // Unmodified character zoom keys and Shift-only combinations must not change zoom (WCAG 2.1.4)
    composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
        pressKey(Key.Plus)
        pressKey(Key.Equals)
        keyDown(Key.ShiftLeft)
        pressKey(Key.Equals)
        keyUp(Key.ShiftLeft)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")

    // Modifier-gated zoom shortcuts update zoom scale
    pressVaultCtrlShortcut(composeRule, listOf(Key.Plus))
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("150%")

    composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
        pressKey(Key.DirectionRight)
        pressKey(Key.DirectionLeft)
        pressKey(Key.DirectionUp)
        pressKey(Key.DirectionDown)
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("1 / 2")
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("150%")

    pressVaultCtrlShortcut(composeRule, listOf(Key.Minus))
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")

    pressVaultCtrlShortcut(composeRule, listOf(Key.Plus, Key.Zero))
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")
}

@OptIn(ExperimentalTestApi::class)
private fun pressVaultCtrlShortcut(
    composeRule: ComposeContentTestRule,
    keys: List<Key>,
) {
    composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
        keyDown(Key.CtrlLeft)
        keys.forEach { pressKey(it) }
        keyUp(Key.CtrlLeft)
    }
    composeRule.waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
private fun assertNavFocusPreservedAndTransitionsCleanly(composeRule: ComposeContentTestRule) {
    composeRule.onNodeWithTag("vault_photo_lightbox_next").requestFocus()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_next").assertIsFocused()

    composeRule.onNodeWithTag("vault_photo_lightbox_next").performKeyInput { pressKey(Key.Enter) }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("2 / 3")
    composeRule.onNodeWithTag("vault_photo_lightbox_next").assertIsEnabled().assertIsFocused()

    composeRule.onNodeWithTag("vault_photo_lightbox_next").performKeyInput { pressKey(Key.Enter) }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("3 / 3")
    composeRule.onNodeWithTag("vault_photo_lightbox_next").assertIsNotEnabled()
    composeRule.onNodeWithTag("vault_photo_lightbox_prev").assertIsEnabled().assertIsFocused()

    composeRule.onNodeWithTag("vault_photo_lightbox_prev").performKeyInput { pressKey(Key.Enter) }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("2 / 3")
    composeRule.onNodeWithTag("vault_photo_lightbox_prev").assertIsEnabled().assertIsFocused()

    composeRule.onNodeWithTag("vault_photo_lightbox_prev").performKeyInput { pressKey(Key.Enter) }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("1 / 3")
    composeRule.onNodeWithTag("vault_photo_lightbox_prev").assertIsNotEnabled()
    composeRule.onNodeWithTag("vault_photo_lightbox_next").assertIsEnabled().assertIsFocused()
}

private fun assertBottomControlsReflowAt320dp(composeRule: ComposeContentTestRule) {
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("150%")

    val dialogBounds = composeRule.onNodeWithTag("vault_photo_lightbox_dialog").fetchSemanticsNode().boundsInRoot
    val controlsBounds =
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_controls").fetchSemanticsNode().boundsInRoot
    assertTrue("Bottom controls must not clip on left at 320dp", controlsBounds.left >= dialogBounds.left)
    assertTrue("Bottom controls must not clip on right at 320dp", controlsBounds.right <= dialogBounds.right)

    val buttonTags =
        listOf(
            "vault_photo_lightbox_zoom_out",
            "vault_photo_lightbox_zoom_reset",
            "vault_photo_lightbox_zoom_in",
            "vault_photo_lightbox_pan_left",
            "vault_photo_lightbox_pan_up",
            "vault_photo_lightbox_pan_down",
            "vault_photo_lightbox_pan_right",
        )
    val controlTops =
        (buttonTags + "vault_photo_lightbox_zoom_level").map { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
            val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue("Control $tag must stay within dialog left", bounds.left >= dialogBounds.left)
            assertTrue("Control $tag must stay within dialog right", bounds.right <= dialogBounds.right)
            bounds.top
        }
    buttonTags.forEach { tag ->
        composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }
    assertTrue("Zoomed controls must wrap onto multiple rows at 320dp", controlTops.max() > controlTops.min() + 1f)
}

private fun findTraversalIndexForTag(
    composeRule: ComposeContentTestRule,
    tag: String,
): Float? {
    var current: SemanticsNode? = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
    while (current != null) {
        val index = current.config.getOrNull(SemanticsProperties.TraversalIndex)
        if (index != null) {
            return index
        }
        current = current.parent
    }
    return null
}

private fun createTestPngBytes(
    width: Int,
    height: Int,
    color: Int,
): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(color)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    bitmap.recycle()
    return out.toByteArray()
}

private object VaultReaderSelectionTestSupport {
    @OptIn(ExperimentalTestApi::class)
    @Suppress("LongMethod")
    fun assertSelectionCopyAppliesSensitiveExtraAutoClearAndFeedback(
        composeRule: ComposeContentTestRule,
        item: MessageMetaRecord,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        var interactionCount = 0

        val content =
            VaultArchivedMessageContent(
                meta = item,
                senderAddress = item.address,
                timestampMillis = item.timestampMillis,
                subject = "Bank OTP",
                bodyText = "Code482910",
                attachments = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultMessageReaderSheet(
                    item = item,
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onUnvault = {},
                    onMoveToTrash = {},
                    onUserInteraction = { interactionCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_body").performMouseInput { doubleClick(center) }
        composeRule.waitForIdle()
        triggerSelectionCopyShortcut(composeRule)

        val clip = clipboard.primaryClip
        assertNotNull("Selection copy must populate the system clipboard", clip)
        assertEquals("Code482910", clip?.getItemAt(0)?.text?.toString())
        assertTrue(
            "Selection-copied vault text must carry EXTRA_IS_SENSITIVE on API 33+",
            clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
        assertEquals(1, interactionCount)

        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assertTextContains(
                context.getString(
                    R.string.private_vault_reader_copy_success,
                    VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                ),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(59))
        assertEquals(
            "Clipboard must not clear before 60 seconds elapse",
            "Code482910",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertFalse(
            "Clipboard must auto-clear after 60 seconds",
            clipboard.hasPrimaryClip(),
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Suppress("LongMethod")
    fun assertSelectionCopyUsesOnCopyTextInjectionAndUpdatesFeedback(
        composeRule: ComposeContentTestRule,
        item: MessageMetaRecord,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        var interactionCount = 0
        val copiedTexts = mutableListOf<String>()
        var nextCopyResult: ClipboardCopyResult = ClipboardCopyResult.Copied

        val content =
            VaultArchivedMessageContent(
                meta = item,
                senderAddress = item.address,
                timestampMillis = item.timestampMillis,
                subject = null,
                bodyText = "SecretToken99",
                attachments = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultMessageReaderSheet(
                    item = item,
                    content = content,
                    isLoading = false,
                    onDismiss = {},
                    onUnvault = {},
                    onMoveToTrash = {},
                    onUserInteraction = { interactionCount++ },
                    onCopyText = { text ->
                        copiedTexts.add(text)
                        nextCopyResult
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_body").performMouseInput { doubleClick(center) }
        composeRule.waitForIdle()
        triggerSelectionCopyShortcut(composeRule)

        assertEquals(listOf("SecretToken99"), copiedTexts)
        assertEquals(1, interactionCount)
        assertFalse("Injected onCopyText must bypass base system clipboard writes", clipboard.hasPrimaryClip())
        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assertTextContains(
                context.getString(
                    R.string.private_vault_reader_copy_success,
                    VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                ),
            )

        nextCopyResult = ClipboardCopyResult.Failed
        triggerSelectionCopyShortcut(composeRule)

        assertEquals(listOf("SecretToken99", "SecretToken99"), copiedTexts)
        assertEquals(2, interactionCount)
        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assertTextContains(context.getString(R.string.private_vault_reader_copy_failed))
    }

    suspend fun assertSelectionClipboardAdapterContract() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val systemClipboard = context.getSystemService(ClipboardManager::class.java)
        val existingEntry = ClipEntry(ClipData.newPlainText("existing", "Existing"))
        val baseSetCalls = mutableListOf<ClipEntry?>()
        val interceptedCopies = mutableListOf<String>()
        val baseClipboard =
            object : Clipboard {
                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override val nativeClipboard: ClipboardManager = systemClipboard

                override suspend fun getClipEntry(): ClipEntry? = existingEntry

                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    baseSetCalls.add(clipEntry)
                }
            }

        val adapter =
            SensitiveSelectionClipboard(
                baseClipboard = baseClipboard,
                onCopySelectedText = { interceptedCopies.add(it) },
            )

        @Suppress("DEPRECATION")
        assertEquals(systemClipboard, adapter.nativeClipboard)
        assertEquals(existingEntry, adapter.getClipEntry())

        adapter.setClipEntry(null)
        assertEquals(1, baseSetCalls.size)
        assertNull(baseSetCalls[0])
        assertTrue(interceptedCopies.isEmpty())

        adapter.setClipEntry(ClipEntry(ClipData.newPlainText("empty", "")))
        adapter.setClipEntry(ClipEntry(ClipData.newPlainText("blank", "   \n\t  ")))
        adapter.setClipEntry(
            ClipEntry(
                ClipData("null-item", arrayOf("text/plain"), ClipData.Item(null as CharSequence?)),
            ),
        )
        assertEquals("Empty or blank ClipEntry must never reach base clipboard", 1, baseSetCalls.size)
        assertTrue("Empty or blank ClipEntry must not trigger sensitive copy", interceptedCopies.isEmpty())

        adapter.setClipEntry(ClipEntry(ClipData.newPlainText("selection", "VaultSecret123")))
        assertEquals("Non-blank ClipEntry must not call base clipboard directly", 1, baseSetCalls.size)
        assertEquals(listOf("VaultSecret123"), interceptedCopies)
    }

    @OptIn(ExperimentalTestApi::class)
    private fun triggerSelectionCopyShortcut(composeRule: ComposeContentTestRule) {
        composeRule.onNodeWithTag("vault_reader_selection_container").performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.C)
            keyUp(Key.CtrlLeft)
            keyUp(Key.C)
        }
        composeRule.waitForIdle()
    }
}
