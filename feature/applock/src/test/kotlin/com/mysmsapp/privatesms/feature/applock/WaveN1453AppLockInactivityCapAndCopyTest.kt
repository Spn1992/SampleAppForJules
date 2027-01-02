package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1453AppLockInactivityCapAndCopyTest {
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
    fun loweringInactivityTo1Min_disables5MinGraceChip_clampsSelection_andShowsBannerAndHelper() {
        val store = InMemoryVaultPinStore()
        val authSession =
            VaultAuthSessionManager(
                pinStore = store,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_5_MIN_MILLIS)
                setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Initially 5 min inactivity -> 5 min grace chip is enabled and selected, no cap helper note
        val fiveMinGraceTag = AppLockTestTags.backgroundGraceOption(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        composeRule
            .onNodeWithTag(fiveMinGraceTag)
            .performScrollTo()
            .assertIsEnabled()
            .assertIsSelected()
        composeRule.onNodeWithTag(AppLockTestTags.BACKGROUND_GRACE_CAP_HELPER).assertDoesNotExist()

        // Lower inactivity timeout to 1 min -> clamps grace to 1 min, disables 5 min chip, announces clamp
        composeRule
            .onNodeWithTag(AppLockTestTags.timeoutOption(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            authSession.backgroundGraceTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            store.read().backgroundGraceTimeoutMillis,
        )
        assertClampedTo1MinState(fiveMinGraceTag)

        val outFile = File("/tmp/applock_inactivity_cap_selector.png")
        captureScreenshot(outFile)
        assertTrue(outFile.exists() && outFile.length() > 0L)
    }

    private fun assertClampedTo1MinState(fiveMinGraceTag: String) {
        composeRule
            .onNodeWithText("Auto-lock after inactivity set to 1 min. Background lock delay adjusted to 1 min to match.")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Active · Locks after 1 min idle or 1 min in background")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(AppLockTestTags.backgroundGraceOption(VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS))
            .performScrollTo()
            .assertIsEnabled()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(fiveMinGraceTag)
            .performScrollTo()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("5 min background lock delay unavailable; exceeds 1 min inactivity timeout")
        composeRule
            .onNodeWithTag(AppLockTestTags.BACKGROUND_GRACE_CAP_HELPER)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Background lock delay cannot exceed your 1 min inactivity timeout.")
    }

    @Test
    fun formatAppLockStatusText_neverReportsGraceLongerThanInactivity() {
        composeRule.setContent {
            MySmsTheme {
                Text(
                    text =
                        formatAppLockStatusText(
                            isAppLockEnabled = true,
                            inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                            backgroundGraceTimeoutMillis = VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS,
                        ),
                    modifier = Modifier.testTag("formatted_status"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("formatted_status")
            .assertTextEquals("Active · Locks after 1 min idle or 1 min in background")
    }

    @Test
    fun appLockGateOverlay_showsImmediateFooterWhenGraceIsZero_andDelayedFooterWhenGraceIsActive() {
        val immediateSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS)
                lockSession()
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockGateOverlay(
                    authSessionManager = immediateSession,
                    biometricAuthenticator = fakeBiometricAuthenticator(VaultBiometricAuthResult.Cancelled),
                    appName = "MySMSApp",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AppLockTestTags.GATE_FOOTER)
            .assertIsDisplayed()
            .assertTextEquals("Auto-locks when you leave the app · Screenshots blocked")
    }

    @Test
    fun appLockGateOverlay_showsDelayedFooterWhen30SecGraceIsActive_andCapturesScreenshot() {
        val delayedSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
                lockSession()
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockGateOverlay(
                    authSessionManager = delayedSession,
                    biometricAuthenticator = fakeBiometricAuthenticator(VaultBiometricAuthResult.Cancelled),
                    appName = "MySMSApp",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AppLockTestTags.GATE_FOOTER)
            .assertIsDisplayed()
            .assertTextEquals("Locks after 30 sec in background · Screenshots blocked")

        val outFile = File("/tmp/applock_gate_delayed_footer.png")
        val gateBitmap = composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).captureToImage().asAndroidBitmap()
        FileOutputStream(outFile).use { gateBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(outFile.exists() && outFile.length() > 0L)
    }

    @Test
    fun disabledGraceChip_keeps48dpTouchTargetAndCapHelperAt200PercentFontScale() {
        val authSession =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS)
            }

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(darkTheme = false) {
                    Box(modifier = Modifier.width(320.dp)) {
                        AppLockRoute(
                            authSessionManager = authSession,
                            biometricAuthenticator = fakeBiometricAuthenticator(),
                            onBackClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AppLockTestTags.backgroundGraceOption(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(AppLockTestTags.BACKGROUND_GRACE_CAP_HELPER)
            .performScrollTo()
            .assertIsDisplayed()
    }

    private fun fakeBiometricAuthenticator(
        authResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Succeeded,
    ): VaultBiometricAuthenticator =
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
                onResult(authResult)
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
}
