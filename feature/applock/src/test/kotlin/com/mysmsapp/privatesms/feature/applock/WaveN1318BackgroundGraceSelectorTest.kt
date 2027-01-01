package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
class WaveN1318BackgroundGraceSelectorTest {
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
    fun backgroundGraceSelectorCard_persistsSelection_meets48dpAndRadioSemantics_andCapturesScreenshot() {
        val store = InMemoryVaultPinStore()
        val authSession = createUnlockedAppLockSession(store)
        setAppLockRouteContent(authSession)

        assertBackgroundGraceCardAndRadioSemantics()
        selectThirtySecPresetAndAssertPersistence(store, authSession)

        composeRule.onNodeWithTag(AppLockTestTags.BACKGROUND_GRACE_CARD).performScrollTo()
        composeRule.waitForIdle()
        val outFile = File("/tmp/applock_background_grace_selector.png")
        captureScreenshot(outFile)
        assertTrue(outFile.exists() && outFile.length() > 0L)
    }

    private fun createUnlockedAppLockSession(store: InMemoryVaultPinStore): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = store,
            pbkdf2Iterations = 10_000,
        ).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin("7391".toCharArray())
            setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        }

    private fun setAppLockRouteContent(authSession: VaultAuthSessionManager) {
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
    }

    private fun assertBackgroundGraceCardAndRadioSemantics() {
        composeRule
            .onNodeWithTag(AppLockTestTags.BACKGROUND_GRACE_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Private Vault and Finance Lock always lock immediately.", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        val radioRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        VaultAuthSessionManager.SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS.forEach { presetMillis ->
            composeRule
                .onNodeWithTag(AppLockTestTags.backgroundGraceOption(presetMillis))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(radioRoleMatcher)
        }
        composeRule
            .onNodeWithTag(AppLockTestTags.backgroundGraceOption(VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS))
            .assertIsSelected()
            .assertContentDescriptionEquals("Immediate background lock delay selected")
    }

    private fun selectThirtySecPresetAndAssertPersistence(
        store: InMemoryVaultPinStore,
        authSession: VaultAuthSessionManager,
    ) {
        val thirtySecTag = AppLockTestTags.backgroundGraceOption(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
        composeRule
            .onNodeWithTag(thirtySecTag)
            .assertIsNotSelected()
            .assertContentDescriptionEquals("Set background lock delay to 30 sec")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS, authSession.backgroundGraceTimeoutMillis.value)
        assertEquals(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS, store.read().backgroundGraceTimeoutMillis)
        composeRule
            .onNodeWithTag(thirtySecTag)
            .performScrollTo()
            .assertIsSelected()
            .assertContentDescriptionEquals("30 sec background lock delay selected")
        composeRule
            .onNodeWithText("or 30 sec in background", substring = true)
            .performScrollTo()
            .assertIsDisplayed()

        val reloaded = VaultAuthSessionManager(pinStore = store, pbkdf2Iterations = 10_000)
        assertEquals(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS, reloaded.backgroundGraceTimeoutMillis.value)
    }

    @Test
    fun backgroundGraceChips_keep48dpTouchTargetsAt200PercentFontScale() {
        val authSession =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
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

        composeRule.onNodeWithTag(AppLockTestTags.BACKGROUND_GRACE_CARD).performScrollTo().assertIsDisplayed()
        VaultAuthSessionManager.SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS.forEach { presetMillis ->
            val node =
                composeRule
                    .onNodeWithTag(AppLockTestTags.backgroundGraceOption(presetMillis))
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
            assertEquals(Role.RadioButton, node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        }
    }

    private fun fakeBiometricAuthenticator(): VaultBiometricAuthenticator =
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
