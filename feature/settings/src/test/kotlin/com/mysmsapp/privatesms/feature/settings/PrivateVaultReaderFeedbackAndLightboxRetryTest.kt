package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultReaderFeedbackAndLightboxRetryTest {
    private val tempFolder = TemporaryFolder()
    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(composeRule)

    private val mmsVaultItem =
        MessageMetaRecord(
            messageMetaId = 902L,
            threadId = 43L,
            address = "+15550009002",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_000_000L,
            isRead = true,
            displayTitle = "Private Contact",
            previewSummary = "Secret verification code 482910",
            attachmentCount = 6,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    @Test
    fun computeVaultPowerOfTwoSampleSize_boundsLongestEdgeForTallScreenshotsAndWidePanoramas() {
        val tallSample = computeVaultPowerOfTwoSampleSize(rawWidth = 1080, rawHeight = 9600, maxDimensionPx = 2048)
        assertEquals(8, tallSample)
        assertTrue(1080 / tallSample <= 2048)
        assertTrue(9600 / tallSample <= 2048)

        val wideSample = computeVaultPowerOfTwoSampleSize(rawWidth = 9600, rawHeight = 1080, maxDimensionPx = 2048)
        assertEquals(8, wideSample)
        assertTrue(9600 / wideSample <= 2048)
        assertTrue(1080 / wideSample <= 2048)

        assertEquals(1, computeVaultPowerOfTwoSampleSize(rawWidth = 2048, rawHeight = 2048, maxDimensionPx = 2048))
        assertEquals(2, computeVaultPowerOfTwoSampleSize(rawWidth = 2049, rawHeight = 1000, maxDimensionPx = 2048))
        assertEquals(2, computeVaultPowerOfTwoSampleSize(rawWidth = 1000, rawHeight = 2049, maxDimensionPx = 2048))
        assertEquals(1, computeVaultPowerOfTwoSampleSize(rawWidth = 640, rawHeight = 480, maxDimensionPx = 2048))
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultMessageReaderSheet_longMessageWithAttachmentsPinsCopyFeedbackInVisibleFooter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val longBody =
            (1..28).joinToString(separator = "\n\n") { index ->
                "Encrypted paragraph $index: confidential vault details with verification code 482910."
            }
        val attachments =
            (0 until 6).map { index ->
                VaultAttachmentMetadata(
                    displayName = "statement_$index.pdf",
                    mimeType = "application/pdf",
                    byteSize = 4096L * (index + 1),
                )
            }
        val content =
            VaultArchivedMessageContent(
                meta = mmsVaultItem,
                senderAddress = mmsVaultItem.address,
                timestampMillis = mmsVaultItem.timestampMillis,
                subject = "Quarterly Vault Archive",
                bodyText = longBody,
                attachments = attachments,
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
                    onCopyText = { ClipboardCopyResult.Copied },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_attachment_notice_5").performScrollTo()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_reader_copy_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assertTextContains(
                context.getString(
                    R.string.private_vault_reader_copy_success,
                    VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                ),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val sheetBounds = composeRule.onNodeWithTag("private_vault_reader_sheet").fetchSemanticsNode().boundsInRoot
        val feedbackBounds = composeRule.onNodeWithTag("vault_reader_copy_feedback").fetchSemanticsNode().boundsInRoot
        val copyBtnBounds = composeRule.onNodeWithTag("vault_reader_copy_btn").fetchSemanticsNode().boundsInRoot
        assertTrue("Pinned copy feedback must stay inside visible sheet top", feedbackBounds.top >= sheetBounds.top)
        assertTrue("Pinned copy feedback must stay inside visible sheet bottom", feedbackBounds.bottom <= sheetBounds.bottom)
        assertTrue("Pinned copy feedback must render directly above Copy button", feedbackBounds.bottom <= copyBtnBounds.top + 1f)
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultPhotoLightbox_retryRecoversFromTransientDecodeFailureAndResetsInactivity() {
        val filesRoot = tempFolder.newFolder("vault_retry_recovery")
        val crypto = TinkStreamingAttachmentCrypto(filesRoot, EphemeralAesGcmKeyWrapper())
        val pngBytes = createPngBytes(width = 120, height = 90, color = Color.BLUE)
        val meta =
            crypto.encryptAndVerifyAttachment(
                plaintextSource = ByteArrayInputStream(pngBytes),
                associatedData = "vault:msg:902:part:0",
                attachmentFileStem = "vault_retry_photo",
            )
        val photos =
            listOf(
                VaultAttachmentMetadata(
                    displayName = "retry_photo.png",
                    mimeType = "image/png",
                    byteSize = meta.plaintextByteSize,
                    encryptedAttachment = meta,
                ),
            )
        val retryGate = CompletableDeferred<DecodedVaultBitmap?>()
        var decodeAttempts = 0
        var interactionCount = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultPhotoLightboxDialog(
                    photos = photos,
                    initialIndex = 0,
                    onDecodeVaultImage = { metadata, maxDim ->
                        decodeAttempts++
                        if (decodeAttempts == 1) {
                            null
                        } else {
                            val decoded = decodeEncryptedVaultImage(crypto, metadata, maxDim)
                            retryGate.await() ?: decoded
                        }
                    },
                    onUserInteraction = { interactionCount++ },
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
        composeRule
            .onNodeWithTag("vault_photo_lightbox_error")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule
            .onNodeWithTag("vault_photo_lightbox_retry_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertTextEquals("Retry")
            .assertHeightIsAtLeast(48.dp)
        assertEquals(1, decodeAttempts)

        val interactionsBeforeRetry = interactionCount
        composeRule.onNodeWithTag("vault_photo_lightbox_retry_btn").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_photo_lightbox_loading").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertTrue("Retry click must reset vault inactivity timer", interactionCount > interactionsBeforeRetry)

        retryGate.complete(null)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_photo_lightbox_image").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertEquals(2, decodeAttempts)
        composeRule.onNodeWithTag("vault_photo_lightbox_error").assertDoesNotExist()
    }

    @Test
    fun privateVaultMessageReaderSheet_infoCopyBannerRespectsExtendedAccessibilityTimeoutAndDismiss() {
        val accessibilityManager = RecordingAccessibilityManager(recommendedTimeoutMillis = 15_000L)
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides accessibilityManager) {
                MySmsTheme {
                    PrivateVaultMessageReaderSheet(
                        item = mmsVaultItem,
                        content = null,
                        isLoading = false,
                        onDismiss = {},
                        onUnvault = {},
                        onMoveToTrash = {},
                        onCopyText = { ClipboardCopyResult.Copied },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_copy_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, accessibilityManager.callCount)
        assertNull(
            "Outer banner must not carry LiveRegion when Dismiss button is present",
            composeRule
                .onNodeWithTag("vault_reader_copy_feedback_banner")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.LiveRegion),
        )
        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_copy_feedback").assertIsDisplayed()

        composeRule
            .onNodeWithTag("vault_reader_copy_feedback_dismiss_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_copy_feedback").assertDoesNotExist()
    }

    @Test
    fun privateVaultMessageReaderSheet_infoCopyBannerAutoDismissesUnderDefaultTimeout() {
        val accessibilityManager =
            RecordingAccessibilityManager(recommendedTimeoutMillis = VAULT_COPY_FEEDBACK_DURATION_MS)
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides accessibilityManager) {
                MySmsTheme {
                    PrivateVaultMessageReaderSheet(
                        item = mmsVaultItem,
                        content = null,
                        isLoading = false,
                        onDismiss = {},
                        onUnvault = {},
                        onMoveToTrash = {},
                        onCopyText = { ClipboardCopyResult.Copied },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_copy_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_copy_feedback").assertIsDisplayed()
        assertEquals(1, accessibilityManager.callCount)

        composeRule.mainClock.advanceTimeBy(VAULT_COPY_FEEDBACK_DURATION_MS + 500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_copy_feedback").assertDoesNotExist()
    }

    @Test
    fun privateVaultMessageReaderSheet_errorCopyBannerPersistsUntilDismissedAndIsolatesLiveRegion() {
        val accessibilityManager =
            RecordingAccessibilityManager(recommendedTimeoutMillis = VAULT_COPY_FEEDBACK_DURATION_MS)
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides accessibilityManager) {
                MySmsTheme {
                    PrivateVaultMessageReaderSheet(
                        item = mmsVaultItem,
                        content = null,
                        isLoading = false,
                        onDismiss = {},
                        onUnvault = {},
                        onMoveToTrash = {},
                        onCopyText = { ClipboardCopyResult.Failed },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_reader_copy_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_reader_copy_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        composeRule.mainClock.advanceTimeBy(15_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_copy_feedback").assertIsDisplayed()

        val dismissNode =
            composeRule
                .onNodeWithTag("vault_reader_copy_feedback_dismiss_btn")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        assertNull(
            "Dismiss button must stay outside live region",
            dismissNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )
        dismissNode.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_reader_copy_feedback").assertDoesNotExist()
    }

    private class RecordingAccessibilityManager(
        private val recommendedTimeoutMillis: Long,
    ) : AccessibilityManager {
        var callCount: Int = 0

        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long {
            callCount++
            return recommendedTimeoutMillis
        }
    }

    private fun createPngBytes(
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
}
