package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val WCAG_AA_TEXT_CONTRAST = 4.5
private const val WCAG_AA_NON_TEXT_CONTRAST = 3.0
private const val RGB_CHANNEL_TOLERANCE = 32

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
class ArchiveAttachmentPhotoCardContrastTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun resolvedCardColors_meetWcagAaAcrossLightDarkAndAmoledThemes() {
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        var currentTheme by mutableStateOf(ThemePreference.LIGHT)
        var capturedScheme: ColorScheme? = null
        var capturedExtended: PrivateSmsExtendedColors? = null

        composeRule.setContent {
            MySmsTheme(themePreference = currentTheme) {
                capturedScheme = MaterialTheme.colorScheme
                capturedExtended = LocalPrivateSmsExtendedColors.current
            }
        }

        for (theme in themes) {
            currentTheme = theme
            composeRule.waitForIdle()
            val scheme = requireNotNull(capturedScheme) { "Expected ColorScheme for $theme" }
            val extended = requireNotNull(capturedExtended) { "Expected PrivateSmsExtendedColors for $theme" }

            assertResolvedCardColors(theme = theme, isIncoming = false, scheme = scheme, extended = extended)
            assertResolvedCardColors(theme = theme, isIncoming = true, scheme = scheme, extended = extended)
        }
    }

    @Test
    fun outboundAndInboundRetryCards_renderHighContrastRetryLabelAcrossThemes() {
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        var currentTheme by mutableStateOf(ThemePreference.LIGHT)
        var isIncoming by mutableStateOf(false)
        var expectedAccentColor by mutableStateOf(Color.Unspecified)
        var expectedContainerColor by mutableStateOf(Color.Unspecified)

        composeRule.setContent {
            MySmsTheme(themePreference = currentTheme) {
                val resolved =
                    resolveArchiveAttachmentCardColors(
                        isIncoming = isIncoming,
                        colorScheme = MaterialTheme.colorScheme,
                        extendedColors = LocalPrivateSmsExtendedColors.current,
                    )
                expectedAccentColor = resolved.accentColor
                expectedContainerColor = resolved.containerColor
                ArchiveViewerMessageBubble(
                    message = buildPhotoMessage(isIncoming = isIncoming, mediaKey = "retry-key"),
                    locale = Locale.US,
                    highlightTerms = emptyList(),
                    onLoadAttachmentPreview = { null },
                    onOpenPhotoLightbox = { _, _ -> },
                )
            }
        }

        for (theme in themes) {
            for (incoming in listOf(false, true)) {
                currentTheme = theme
                isIncoming = incoming
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("archive_viewer_attachment_thumb_retry_retry-key").assertIsDisplayed()
                val retryLayout = extractTextLayout("Retry")
                val actualRetryColor = retryLayout.layoutInput.style.color
                assertEquals(
                    "Retry label color mismatch for theme=$theme isIncoming=$incoming",
                    expectedAccentColor,
                    actualRetryColor,
                )
                val ratio = contrastRatio(actualRetryColor, expectedContainerColor)
                assertTrue(
                    "Retry label contrast must be >= $WCAG_AA_TEXT_CONTRAST for theme=$theme isIncoming=$incoming (got $ratio)",
                    ratio >= WCAG_AA_TEXT_CONTRAST,
                )
            }
        }
    }

    @Test
    fun outboundLoadingCard_rendersVisibleHighContrastSpinnerAcrossThemes() {
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        val pendingPreview = CompletableDeferred<Bitmap?>()
        var currentTheme by mutableStateOf(ThemePreference.LIGHT)
        var expectedSpinnerColor by mutableStateOf(Color.Unspecified)
        var expectedContainerColor by mutableStateOf(Color.Unspecified)

        composeRule.setContent {
            MySmsTheme(themePreference = currentTheme) {
                val resolved =
                    resolveArchiveAttachmentCardColors(
                        isIncoming = false,
                        colorScheme = MaterialTheme.colorScheme,
                        extendedColors = LocalPrivateSmsExtendedColors.current,
                    )
                expectedSpinnerColor = resolved.accentColor
                expectedContainerColor = resolved.containerColor
                ArchiveViewerMessageBubble(
                    message = buildPhotoMessage(isIncoming = false, mediaKey = "loading-key"),
                    locale = Locale.US,
                    highlightTerms = emptyList(),
                    onLoadAttachmentPreview = { pendingPreview.await() },
                    onOpenPhotoLightbox = { _, _ -> },
                )
            }
        }

        for (theme in themes) {
            currentTheme = theme
            composeRule.waitForIdle()

            val loadingNode =
                composeRule
                    .onNodeWithTag("archive_viewer_attachment_thumb_loading_loading-key")
                    .assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Loading archived photo preview").assertIsDisplayed()

            val bitmap = loadingNode.captureToImage().asAndroidBitmap()
            val highContrastPixels =
                countMatchingCenterPixels(
                    bitmap = bitmap,
                    expectedColor = expectedSpinnerColor,
                )
            assertTrue(
                "Expected visible spinner pixels matching $expectedSpinnerColor on $expectedContainerColor " +
                    "for outbound loading card in $theme (matched=$highContrastPixels)",
                highContrastPixels > 0,
            )
        }
    }

    private fun assertResolvedCardColors(
        theme: ThemePreference,
        isIncoming: Boolean,
        scheme: ColorScheme,
        extended: PrivateSmsExtendedColors,
    ) {
        val colors = resolveArchiveAttachmentCardColors(isIncoming = isIncoming, colorScheme = scheme, extendedColors = extended)
        val direction = if (isIncoming) "inbound" else "outbound"
        if (isIncoming) {
            assertEquals("$theme $direction containerColor", scheme.surfaceContainerLowest, colors.containerColor)
            assertEquals("$theme $direction contentColor", scheme.onSurface, colors.contentColor)
            assertEquals("$theme $direction accentColor", extended.accentForeground, colors.accentColor)
        } else {
            assertEquals("$theme $direction containerColor", extended.outboundAttachment.container, colors.containerColor)
            assertEquals("$theme $direction contentColor", extended.outboundAttachment.content, colors.contentColor)
            assertEquals("$theme $direction accentColor", extended.outboundAttachment.content, colors.accentColor)
            assertNotNull("$theme $direction borderColor", colors.borderColor)
            val borderContrast = contrastRatio(colors.borderColor!!, colors.containerColor)
            assertTrue(
                "$theme $direction border contrast must be >= $WCAG_AA_NON_TEXT_CONTRAST (got $borderContrast)",
                borderContrast >= WCAG_AA_NON_TEXT_CONTRAST,
            )
        }

        val textContrast = contrastRatio(colors.contentColor, colors.containerColor)
        assertTrue(
            "$theme $direction summary text contrast must be >= $WCAG_AA_TEXT_CONTRAST (got $textContrast)",
            textContrast >= WCAG_AA_TEXT_CONTRAST,
        )
        val retryTextContrast = contrastRatio(colors.accentColor, colors.containerColor)
        assertTrue(
            "$theme $direction retry label contrast must be >= $WCAG_AA_TEXT_CONTRAST (got $retryTextContrast)",
            retryTextContrast >= WCAG_AA_TEXT_CONTRAST,
        )
        assertTrue(
            "$theme $direction spinner/icon contrast must be >= $WCAG_AA_NON_TEXT_CONTRAST (got $retryTextContrast)",
            retryTextContrast >= WCAG_AA_NON_TEXT_CONTRAST,
        )
    }

    private fun buildPhotoMessage(
        isIncoming: Boolean,
        mediaKey: String,
    ): ArchiveViewerMessage =
        ArchiveViewerMessage(
            id = if (isIncoming) 1L else 2L,
            conversationKey = "+15551234567",
            senderLabel = if (isIncoming) "Alice Smith" else "Me",
            senderAddress = "+15551234567",
            timestampEpochMs = 1_700_000_000_000L,
            isIncoming = isIncoming,
            storageScope = ArchiveMessageScope.INBOX,
            protocol = ArchiveMessageProtocol.MMS,
            body = "Photo attachment",
            attachments =
                listOf(
                    ArchiveAttachmentMetadata(
                        contentType = "image/jpeg",
                        fileName = "receipt.jpg",
                        byteSize = 24_000L,
                        previewMediaKey = mediaKey,
                    ),
                ),
        )

    private fun extractTextLayout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(text, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for '$text'", layouts.isNotEmpty())
        return layouts.first()
    }
}

private fun countMatchingCenterPixels(
    bitmap: Bitmap,
    expectedColor: Color,
): Int {
    val targetArgb = expectedColor.toArgb()
    val targetR = android.graphics.Color.red(targetArgb)
    val targetG = android.graphics.Color.green(targetArgb)
    val targetB = android.graphics.Color.blue(targetArgb)

    val startX = bitmap.width / 4
    val endX = (bitmap.width * 3) / 4
    val startY = bitmap.height / 4
    val endY = (bitmap.height * 3) / 4
    var matches = 0
    for (y in startY until endY) {
        for (x in startX until endX) {
            val pixel = bitmap.getPixel(x, y)
            if (abs(android.graphics.Color.red(pixel) - targetR) <= RGB_CHANNEL_TOLERANCE &&
                abs(android.graphics.Color.green(pixel) - targetG) <= RGB_CHANNEL_TOLERANCE &&
                abs(android.graphics.Color.blue(pixel) - targetB) <= RGB_CHANNEL_TOLERANCE
            ) {
                matches += 1
            }
        }
    }
    return matches
}

private fun contrastRatio(
    foreground: Color,
    background: Color,
): Double {
    val l1 = foreground.luminance().toDouble()
    val l2 = background.luminance().toDouble()
    return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
}
