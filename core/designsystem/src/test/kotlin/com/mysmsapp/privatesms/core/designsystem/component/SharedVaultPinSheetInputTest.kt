package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SharedVaultPinSheetInputTest {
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

    @Test
    fun vaultPinInputHelper_validatesStrictAsciiDigitsAndMapsHardwareKeys() {
        assertTrue(VaultPinInputHelper.isValidPinPrefix("1234"))
        assertFalse(VaultPinInputHelper.isValidPinPrefix("123456789"))
        assertFalse(VaultPinInputHelper.isValidPinPrefix("12ab"))
        assertFalse(VaultPinInputHelper.isValidPinPrefix("١٢٣٤"))
        assertEquals('7', VaultPinInputHelper.mapHardwareKeyToDigit(Key.Seven))
        assertEquals('0', VaultPinInputHelper.mapHardwareKeyToDigit(Key.NumPad0))
        assertNull(VaultPinInputHelper.mapHardwareKeyToDigit(Key.A))
        assertTrue(VaultPinInputHelper.isHardwareEnterKey(Key.Enter))
        assertTrue(VaultPinInputHelper.isHardwareEnterKey(Key.NumPadEnter))
    }

    @Test
    fun enterMode_toggleToSecureTextField_exposesPasswordAutofillAcceptsValidDigitsAndClearsOnSubmit() {
        var submittedPin = ""

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = { submittedPin = it.concatToString() },
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        val toggleBtn = composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn")
        toggleBtn
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val secureField = composeRule.onNodeWithTag("vault_pin_secure_text_field")
        secureField
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))

        val screenshotFile = File("/tmp/shared_vault_pin_sheet_secure_input.png")
        saveRootScreenshot(screenshotFile)
        assertTrue(screenshotFile.exists() && screenshotFile.length() > 1024)

        secureField.performTextInput("482910")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("482910", submittedPin)
        composeRule.onNodeWithTag("vault_pin_submit_btn").assertIsNotEnabled()
    }

    @Test
    fun enterMode_invalidPasteInSecureTextField_showsLiveRegionErrorAndBlocksSubmit() {
        var submitCount = 0

        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = { submitCount += 1 },
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_secure_text_field").performTextInput("12ab56")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_pin_status_message")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("Enter 4 to 8 digits (0–9 only).").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_submit_btn").assertIsNotEnabled()
        assertEquals(0, submitCount)
    }

    @Test
    fun createAndConfirmMode_exposesNewPasswordAutofill_passwordManagerNotice_andClearsBetweenSteps() {
        var configuredPin = ""

        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = false,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    isBiometricAvailable = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = { configuredPin = it.concatToString() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_pin_no_screen_lock_notice")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Save this PIN in a password manager", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performClick()
        composeRule.waitForIdle()

        val secureField = composeRule.onNodeWithTag("vault_pin_secure_text_field")
        secureField.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))

        secureField.performTextInput("2468")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitForIdle()

        // Transitioned to CONFIRM and transient text cleared (submit disabled until re-entered)
        composeRule.onNodeWithText("Confirm Vault PIN").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_submit_btn").assertIsNotEnabled()

        secureField.performTextInput("2468")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("2468", configuredPin)
    }

    @Test
    fun keypadMode_hardwareKeyboardDigitsBackspaceAndEnterSubmitPin() {
        var submittedPin = ""

        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = { submittedPin = it.concatToString() },
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("vault_pin_sheet")
            .requestFocus()
            .performKeyInput {
                pressKey(Key.One)
                pressKey(Key.Two)
                pressKey(Key.Nine)
                pressKey(Key.Backspace)
                pressKey(Key.NumPad3)
                pressKey(Key.NumPad4)
                pressKey(Key.Enter)
            }
        composeRule.waitForIdle()

        assertEquals("1234", submittedPin)
    }

    @Test
    fun compactViewport_createToConfirmTransition_scrollsBackToTopSoConfirmTitleIsDisplayed() {
        var configuredPin = ""

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.height(420.dp)) {
                    SharedVaultPinSheet(
                        isPinConfigured = false,
                        remainingThrottleSeconds = 0L,
                        errorMessage = null,
                        isBusy = false,
                        onClose = {},
                        onRequestBiometricUnlock = {},
                        onRequestDeviceLockRecovery = {},
                        onSubmitPinForUnlock = {},
                        onConfigureNewPin = { configuredPin = it.concatToString() },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()
        listOf('4', '5', '6', '7').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Confirm Vault PIN").assertIsDisplayed()
        listOf('4', '5', '6', '7').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("4567", configuredPin)
    }

    @Test
    fun secureTextInputMode_confirmMismatch_preservesMismatchErrorAfterClearingInput() {
        var configuredCount = 0

        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = false,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = { configuredCount += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performClick()
        composeRule.waitForIdle()

        val secureField = composeRule.onNodeWithTag("vault_pin_secure_text_field")
        secureField.performTextInput("2468")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Confirm Vault PIN").assertIsDisplayed()
        secureField.performTextInput("1357")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, configuredCount)
        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_status_message").assertIsDisplayed()
        composeRule.onNodeWithText("PINs do not match. Try again.").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_submit_btn").assertIsNotEnabled()
    }

    @Test
    fun keypadMode_enterOnFocusedChildButton_triggersChildActionInsteadOfSubmittingPin() {
        var closeCount = 0
        var submitCount = 0
        var inputModeManager: InputModeManager? = null

        composeRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = { closeCount += 1 },
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = { submitCount += 1 },
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            inputModeManager?.requestInputMode(InputMode.Keyboard)
        }
        composeRule
            .onNodeWithTag("vault_pin_sheet")
            .requestFocus()
            .performKeyInput {
                pressKey(Key.One)
                pressKey(Key.Two)
                pressKey(Key.Three)
                pressKey(Key.Four)
            }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("close_vault_pin_sheet_btn")
            .requestFocus()
            .assertIsFocused()
            .performKeyInput {
                pressKey(Key.Enter)
            }
        composeRule.waitForIdle()

        assertEquals(1, closeCount)
        assertEquals(0, submitCount)
    }

    @Test
    fun secureTextInputMode_invalidPasteAndValidRecovery_updatesErrorSemantics() {
        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = null,
                    isBusy = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performClick()
        composeRule.waitForIdle()

        val secureField = composeRule.onNodeWithTag("vault_pin_secure_text_field")
        secureField.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        secureField.performTextInput("12ab56")
        composeRule.waitForIdle()

        secureField.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.Error,
                "Enter 4 to 8 digits (0–9 only).",
            ),
        )

        secureField.performTextClearance()
        secureField.performTextInput("1234")
        composeRule.waitForIdle()

        secureField.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    fun secureTextInputMode_callerSuppliedErrorMessage_setsAndClearsErrorSemantics() {
        var errorMessage by mutableStateOf<String?>("Incorrect PIN. Try again.")

        composeRule.setContent {
            MySmsTheme {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = 0L,
                    errorMessage = errorMessage,
                    isBusy = false,
                    onClose = {},
                    onRequestBiometricUnlock = {},
                    onRequestDeviceLockRecovery = {},
                    onSubmitPinForUnlock = {},
                    onConfigureNewPin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performClick()
        composeRule.waitForIdle()

        val secureField = composeRule.onNodeWithTag("vault_pin_secure_text_field")
        secureField.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.Error,
                "Incorrect PIN. Try again.",
            ),
        )

        composeRule.runOnIdle { errorMessage = "   " }
        composeRule.waitForIdle()
        secureField.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        composeRule.runOnIdle { errorMessage = null }
        composeRule.waitForIdle()
        secureField.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
    }

    @Test
    @Config(sdk = [34], qualifiers = "fr-rFR-w390dp-h844dp-xxhdpi")
    fun defaultSharedVaultPinSheetStrings_usesLocalLocaleAndRecomposesOnLocaleChange() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dotsTemplate = context.getString(R.string.vault_pin_dots_cd_format)
        val throttledTemplate = context.getString(R.string.vault_pin_error_throttled_format)
        val arabicLocale = Locale.forLanguageTag("ar-EG")
        val expectedDotsUs = String.format(Locale.US, dotsTemplate, 2, 4)
        val expectedDotsAr = String.format(arabicLocale, dotsTemplate, 2, 4)
        val expectedThrottledUs = String.format(Locale.US, throttledTemplate, 45L)
        val expectedThrottledAr = String.format(arabicLocale, throttledTemplate, 45L)
        assertNotEquals(expectedDotsUs, expectedDotsAr)
        assertNotEquals(expectedThrottledUs, expectedThrottledAr)

        var activeLocaleTag by mutableStateOf("en-US")
        var qualifierLanguage = ""
        var resolvedStrings: SharedVaultPinSheetStrings? = null

        composeRule.setContent {
            qualifierLanguage = LocalLocale.current.platformLocale.language
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(activeLocaleTag)) {
                MySmsTheme {
                    resolvedStrings = defaultSharedVaultPinSheetStrings()
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals("fr", qualifierLanguage)
        val initialStrings = requireNotNull(resolvedStrings)
        assertEquals(expectedDotsUs, initialStrings.dotsDescriptionFormat(2, 4))
        assertEquals(expectedThrottledUs, initialStrings.throttledFormat(45L))

        composeRule.runOnIdle { activeLocaleTag = "ar-EG" }
        composeRule.waitForIdle()

        val updatedStrings = requireNotNull(resolvedStrings)
        assertEquals(expectedDotsAr, updatedStrings.dotsDescriptionFormat(2, 4))
        assertEquals(expectedThrottledAr, updatedStrings.throttledFormat(45L))
    }

    private fun saveRootScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
