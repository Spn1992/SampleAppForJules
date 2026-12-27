package com.mysmsapp.privatesms.feature.settings

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.platform.app.InstrumentationRegistry
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultPhotoLightboxAccessibilityTest {
    private val tempFolder = TemporaryFolder()
    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(composeRule)

    @Test
    fun `rejects unmodified and Shift-only zoom keys while accepting Ctrl Alt Meta and unmodified PageUp PageDown`() {
        renderVaultLightbox(photoCount = 2, folderName = "vault_a11y_modifiers")

        // Bare character keys and Shift-only must not change zoom
        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
            pressKey(Key.Plus)
            pressKey(Key.Equals)
            pressKey(Key.NumPadAdd)
            pressKey(Key.Minus)
            pressKey(Key.NumPadSubtract)
            pressKey(Key.Zero)
            pressKey(Key.NumPad0)
            keyDown(Key.ShiftLeft)
            pressKey(Key.Equals)
            pressKey(Key.Plus)
            keyUp(Key.ShiftLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")

        // Ctrl, Alt, and Meta modifiers work for zoom in / zoom out / reset
        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.Equals)
            keyUp(Key.CtrlLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("150%")

        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
            keyDown(Key.AltLeft)
            pressKey(Key.NumPadAdd)
            keyUp(Key.AltLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("200%")

        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
            keyDown(Key.MetaLeft)
            pressKey(Key.NumPadSubtract)
            keyUp(Key.MetaLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("150%")

        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput {
            keyDown(Key.AltLeft)
            pressKey(Key.NumPad0)
            keyUp(Key.AltLeft)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")

        // Non-character PageDown / PageUp work without modifiers
        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput { pressKey(Key.PageDown) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("2 / 2")

        composeRule.onNodeWithTag("vault_photo_lightbox_dialog").performKeyInput { pressKey(Key.PageUp) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_photo_lightbox_counter").assertTextEquals("1 / 2")
    }

    @Test
    fun `rescues focus across ZoomIn max ZoomOut min ResetZoom and unmounted pan buttons`() {
        withNonTouchKeyboardMode {
            renderVaultLightbox(photoCount = 1, folderName = "vault_a11y_zoom_focus")

            // 1. Focus ZoomIn and activate until max zoom (400%) -> focus moves to ZoomOut
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").assertIsFocused()

            repeat(6) {
                composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").performKeyInput { pressKey(Key.Enter) }
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("400%")
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").assertIsNotEnabled()
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_out").assertIsEnabled().assertIsFocused()

            // 2. Activate ZoomOut until 100% -> focus moves to ZoomIn
            repeat(6) {
                composeRule.onNodeWithTag("vault_photo_lightbox_zoom_out").performKeyInput { pressKey(Key.Enter) }
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_out").assertIsNotEnabled()
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").assertIsEnabled().assertIsFocused()

            // 3. Zoom in once, focus ResetZoom, activate -> focus moves to ZoomIn
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").performKeyInput { pressKey(Key.Enter) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_reset").requestFocus()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_reset").assertIsFocused()

            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_reset").performKeyInput { pressKey(Key.Enter) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")
            composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").assertIsEnabled().assertIsFocused()

            // 4. For each pan button, focus it and reset zoom via Ctrl+0 -> pan unmounts, focus moves to ZoomIn
            val panTags =
                listOf(
                    "vault_photo_lightbox_pan_left",
                    "vault_photo_lightbox_pan_up",
                    "vault_photo_lightbox_pan_down",
                    "vault_photo_lightbox_pan_right",
                )
            for (panTag in panTags) {
                composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").performKeyInput { pressKey(Key.Enter) }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag(panTag).assertIsDisplayed().requestFocus()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag(panTag).assertIsFocused()

                composeRule.onNodeWithTag(panTag).performKeyInput {
                    keyDown(Key.CtrlLeft)
                    pressKey(Key.Zero)
                    keyUp(Key.CtrlLeft)
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("vault_photo_lightbox_zoom_level").assertTextContains("100%")
                composeRule.onNodeWithTag(panTag).assertDoesNotExist()
                composeRule.onNodeWithTag("vault_photo_lightbox_zoom_in").assertIsEnabled().assertIsFocused()
            }
        }
    }

    private fun renderVaultLightbox(
        photoCount: Int,
        folderName: String,
    ) {
        val filesRoot = tempFolder.newFolder(folderName)
        val crypto = TinkStreamingAttachmentCrypto(filesRoot, EphemeralAesGcmKeyWrapper())
        val colors = listOf(Color.RED, Color.BLUE)
        val photos =
            (0 until photoCount).map { index ->
                val meta =
                    crypto.encryptAndVerifyAttachment(
                        plaintextSource = ByteArrayInputStream(createPngBytes(120, 90, colors[index % colors.size])),
                        associatedData = "vault:msg:950:part:$index",
                        attachmentFileStem = "vault_a11y_photo_${index + 1}",
                    )
                VaultAttachmentMetadata(
                    displayName = "a11y_${index + 1}.png",
                    mimeType = "image/png",
                    byteSize = meta.plaintextByteSize,
                    encryptedAttachment = meta,
                )
            }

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

    private inline fun withNonTouchKeyboardMode(block: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        try {
            block()
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }
}
