package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN8AppLockPinSheetAndFeedbackTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun disableFlow_usesPurposeSpecificLabels_neutralBiometricFallback_andErrorOnWrongPin() {
        var now = 50_000_000L
        val authSession =
            VaultAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        setAppLockRouteContent(
            authSession = authSession,
            biometricAuthenticator =
                createFakeBiometric(
                    availability = VaultBiometricAvailability.AVAILABLE,
                    resultProvider = { VaultBiometricAuthResult.Unavailable },
                ),
        )

        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        // Purpose-specific title and submit CTA (never "Enter Vault PIN" or "Unlock")
        composeRule
            .onNode(isHeading() and hasText("Disable App Lock") and hasAnyAncestor(hasTestTag("vault_pin_sheet")))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().assertTextEquals("Disable App Lock")
        composeRule.onNodeWithText("Enter Vault PIN").assertDoesNotExist()
        composeRule.onNodeWithText("Unlock").assertDoesNotExist()

        // Neutral biometric-fallback instruction without error banner or invalid field state
        composeRule
            .onNodeWithText("Biometrics unavailable. Enter your Vault PIN to disable App Lock.")
            .assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_status_message").fetchSemanticsNodes().size)
        assertSecurePinFieldErrorState(expectedError = false)

        // Return to keypad, capture screenshot, and verify wrong PIN triggers error banner and isError=true
        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        captureDialogScreenshot(File("/tmp/applock_disable_pin_sheet_neutral.png"))

        enterAndSubmitPin("1111")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.failedAttempts.value == 1 &&
                composeRule.onAllNodesWithTag("vault_pin_status_message").fetchSemanticsNodes().isNotEmpty()
        }
        now += 3_000L
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !authSession.isThrottled(now) &&
                runCatching {
                    composeRule.onNodeWithText("Incorrect Vault PIN. Try again.").assertIsDisplayed()
                }.isSuccess
        }
        composeRule.onNodeWithText("Incorrect Vault PIN. Try again.").assertIsDisplayed()
        assertSecurePinFieldErrorState(expectedError = true)
    }

    private fun setAppLockRouteContent(
        authSession: VaultAuthSessionManager,
        biometricAuthenticator: VaultBiometricAuthenticator,
    ) {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = biometricAuthenticator,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertSecurePinFieldErrorState(expectedError: Boolean) {
        composeRule.onNodeWithTag("vault_pin_input_mode_toggle_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        val fieldNode = composeRule.onNodeWithTag("vault_pin_secure_text_field").fetchSemanticsNode()
        if (expectedError) {
            assertTrue(
                "Secure PIN field must have isError=true after incorrect PIN submission",
                SemanticsProperties.Error in fieldNode.config,
            )
        } else {
            assertFalse(
                "Secure PIN field must not have isError=true for neutral biometric fallback prompt",
                SemanticsProperties.Error in fieldNode.config,
            )
        }
    }

    @Test
    fun changePinFlow_usesPurposeSpecificLabels_neutralFallback_andCreateNewPinCopy() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                lockSession()
            }
        val fakeBiometric =
            createFakeBiometric(
                availability = VaultBiometricAvailability.AVAILABLE,
                resultProvider = { VaultBiometricAuthResult.Cancelled },
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Tap "Change Vault PIN" -> biometric cancelled falls back to VERIFY_CURRENT_PIN_FOR_CHANGE
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule
            .onNode(isHeading() and hasText("Verify Current Vault PIN"))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .performScrollTo()
            .assertTextEquals("Verify PIN")
        composeRule.onNodeWithText("Enter Vault PIN").assertDoesNotExist()
        composeRule.onNodeWithText("Unlock").assertDoesNotExist()

        // Neutral biometric-cancelled prompt shown without error banner
        composeRule
            .onNodeWithText("Biometric verification cancelled. Enter your current Vault PIN to change it.")
            .assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_status_message").fetchSemanticsNodes().size)

        // Submit current PIN -> transitions to Create New Vault PIN / Confirm New Vault PIN / Update Vault PIN
        enterAndSubmitPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("vault_pin_sheet")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onNodeWithText("Create New Vault PIN")
                    .let {
                        runCatching { it.assertIsDisplayed() }.isSuccess
                    }
        }
        composeRule.onNodeWithText("Create New Vault PIN").assertIsDisplayed()

        enterAndSubmitPin("5678")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Confirm New Vault PIN").assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .performScrollTo()
            .assertTextEquals("Update Vault PIN")
    }

    @Test
    fun feedbackBanner_differentiatesBlockingErrorFromConfirmation_andDismissesCleanly() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val unavailableBiometric =
            createFakeBiometric(
                availability = VaultBiometricAvailability.NONE_ENROLLED,
                resultProvider = { VaultBiometricAuthResult.Unavailable },
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = unavailableBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Trigger blocking error (enable App Lock without PIN or biometrics)
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()

        assertFeedbackBanner(
            expectedLiveRegion = LiveRegionMode.Assertive,
            expectedIconTag = AppLockTestTags.FEEDBACK_ERROR_ICON,
            absentIconTag = AppLockTestTags.FEEDBACK_INFO_ICON,
            scrollToBanner = false,
        )
        composeRule
            .onNodeWithTag(AppLockTestTags.FEEDBACK_DISMISS_BUTTON)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        captureScreenshot(File("/tmp/applock_feedback_error_banner.png"))

        // Dismiss error banner
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.FEEDBACK_BANNER).fetchSemanticsNodes().size)

        // 2. Trigger neutral confirmation (update inactivity timeout)
        composeRule
            .onNodeWithTag(AppLockTestTags.timeoutOption(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertFeedbackBanner(
            expectedLiveRegion = LiveRegionMode.Polite,
            expectedIconTag = AppLockTestTags.FEEDBACK_INFO_ICON,
            absentIconTag = AppLockTestTags.FEEDBACK_ERROR_ICON,
            scrollToBanner = true,
        )

        captureScreenshot(File("/tmp/applock_feedback_info_banner.png"))

        // Dismiss confirmation banner
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.FEEDBACK_BANNER).fetchSemanticsNodes().size)
    }

    private fun enterAndSubmitPin(digits: String) {
        digits.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
    }

    private fun createFakeBiometric(
        availability: VaultBiometricAvailability,
        resultProvider: () -> VaultBiometricAuthResult,
    ): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = availability

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onResult(resultProvider())
            }
        }

    private fun captureDialogScreenshot(outFile: File) {
        composeRule.runOnUiThread {
            val decor =
                ShadowDialog.getLatestDialog()?.window?.decorView
                    ?: composeRule.activity.window.decorView
            val bitmap =
                Bitmap.createBitmap(
                    decor.width.coerceAtLeast(1),
                    decor.height.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
            decor.draw(Canvas(bitmap))
            FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun captureScreenshot(outFile: File) {
        composeRule.runOnUiThread {
            composeRule.activity.actionBar?.hide()
            val decor = composeRule.activity.window.decorView
            val bitmap =
                Bitmap.createBitmap(
                    decor.width.coerceAtLeast(1),
                    decor.height.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
            decor.draw(Canvas(bitmap))
            FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun assertFeedbackBanner(
        expectedLiveRegion: LiveRegionMode,
        expectedIconTag: String,
        absentIconTag: String,
        scrollToBanner: Boolean,
    ) {
        val bannerNode = composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_BANNER)
        if (scrollToBanner) {
            bannerNode.performScrollTo()
        }
        bannerNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, expectedLiveRegion))
            .assertIsDisplayed()
        composeRule.onNodeWithTag(expectedIconTag, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(absentIconTag, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .size,
        )
    }
}
