package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w412dp-h920dp-xxhdpi")
class WaveN902AppLockTimeoutPillFontScaleTest {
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

    private fun findTextLayoutInSubtree(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        if (action != null) {
            val layouts = mutableListOf<TextLayoutResult>()
            action.invoke(layouts)
            if (layouts.isNotEmpty()) return layouts.first()
        }
        for (child in node.children) {
            findTextLayoutInSubtree(child)?.let { return it }
        }
        return null
    }

    private fun renderAppLock(
        containerWidth: Dp,
        fontScale: Float,
    ) {
        val store = InMemoryVaultPinStore()
        val authSession =
            VaultAuthSessionManager(
                pinStore = store,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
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
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme(darkTheme = false) {
                    Box(modifier = Modifier.width(containerWidth)) {
                        AppLockRoute(
                            authSessionManager = authSession,
                            biometricAuthenticator = fakeBiometric,
                            onBackClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun timeoutPills_relaxMaxLinesAt200PercentFontScaleAndKeep48dpTouchTargets() {
        renderAppLock(containerWidth = 320.dp, fontScale = 2.0f)

        composeRule.onNodeWithTag(AppLockTestTags.TIMEOUT_CARD).performScrollTo().assertIsDisplayed()
        VaultAuthSessionManager.SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS.forEach { presetMillis ->
            val pillNode =
                composeRule
                    .onNodeWithTag(AppLockTestTags.timeoutOption(presetMillis), useUnmergedTree = true)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
            val layout = findTextLayoutInSubtree(pillNode.fetchSemanticsNode())
            assertTrue("Expected TextLayoutResult inside timeout pill $presetMillis", layout != null)
            assertEquals(
                "Expected relaxed Int.MAX_VALUE maxLines at 2.0f fontScale",
                Int.MAX_VALUE,
                layout!!.layoutInput.maxLines,
            )
            assertFalse("Expected timeout pill $presetMillis not to overflow height", layout.didOverflowHeight)
            assertEquals(
                "Expected all characters of timeout pill $presetMillis to be laid out",
                layout.layoutInput.text.length,
                layout.getLineEnd(layout.lineCount - 1),
            )
            for (line in 0 until layout.lineCount) {
                assertFalse("Timeout pill $presetMillis line $line should not be ellipsized", layout.isLineEllipsized(line))
            }
        }
    }

    @Test
    fun timeoutPills_preserveSingleLineCapAtStandardFontScale() {
        renderAppLock(containerWidth = 390.dp, fontScale = 1.0f)

        composeRule.onNodeWithTag(AppLockTestTags.TIMEOUT_CARD).performScrollTo().assertIsDisplayed()
        VaultAuthSessionManager.SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS.forEach { presetMillis ->
            val pillNode =
                composeRule
                    .onNodeWithTag(AppLockTestTags.timeoutOption(presetMillis), useUnmergedTree = true)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
            val layout = findTextLayoutInSubtree(pillNode.fetchSemanticsNode())
            assertTrue("Expected TextLayoutResult inside timeout pill $presetMillis", layout != null)
            assertEquals("Expected maxLines=1 at 1.0f fontScale", 1, layout!!.layoutInput.maxLines)
        }
    }
}
