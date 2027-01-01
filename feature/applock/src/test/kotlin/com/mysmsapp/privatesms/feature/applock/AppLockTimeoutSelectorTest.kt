package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
class AppLockTimeoutSelectorTest {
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
    fun appLockScreen_selectsInactivityTimeoutPreset_persistsAcrossReload_andRendersCleanly() {
        val store = InMemoryVaultPinStore()
        val authSession =
            VaultAuthSessionManager(
                pinStore = store,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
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
            MySmsTheme(darkTheme = false) {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.TIMEOUT_CARD).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(AppLockTestTags.timeoutOption(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(
            VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            authSession.inactivityTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            store.read().inactivityTimeoutMillis,
        )
        composeRule
            .onNodeWithText("Locks after 1 min idle", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Capture visual verification screenshot for PR
        val outFile = File("/tmp/applock_timeout_selector.png")
        captureScreenshot(outFile)
        assertTrue(outFile.exists() && outFile.length() > 0L)

        // Verify a fresh session manager re-reads the persisted 1-minute timeout
        val reloadedSession = VaultAuthSessionManager(pinStore = store, pbkdf2Iterations = 10_000)
        assertEquals(
            VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            reloadedSession.inactivityTimeoutMillis.value,
        )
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
