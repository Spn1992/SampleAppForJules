package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1410AppLockAuthGuardsUiTest {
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
    fun appLockRoute_enablingAppLockKeepsSessionUnlocked_andLockedMutationsSurfaceErrorFeedback() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                lockSession()
            }
        val fakeBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(VaultBiometricAuthResult.Succeeded)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Enabling App Lock from UI unlocks the current App Lock session
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)
        assertTrue(authSession.isAppUnlocked.value)

        // Lock session to simulate stale/locked route state; timeout & disable mutations must fail closed with error feedback
        authSession.lockSession()
        assertFalse(authSession.isAppUnlocked.value)

        composeRule
            .onNodeWithTag(AppLockTestTags.timeoutOption(VaultAuthSessionManager.INACTIVITY_TIMEOUT_30_MIN_MILLIS))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(
            VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
            authSession.inactivityTimeoutMillis.value,
        )
        composeRule
            .onNodeWithText("Unlock App Lock before changing App Lock settings.")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(AppLockTestTags.backgroundGraceOption(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(
            VaultAuthSessionManager.DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS,
            authSession.backgroundGraceTimeoutMillis.value,
        )

        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)
        assertFalse(authSession.isAppUnlocked.value)
        composeRule
            .onNodeWithText("Unlock App Lock before changing App Lock settings.")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
