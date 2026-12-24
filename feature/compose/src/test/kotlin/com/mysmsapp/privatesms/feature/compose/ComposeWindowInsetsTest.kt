package com.mysmsapp.privatesms.feature.compose

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeWindowInsetsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `compose topBar clears status bar and pinned actions stay above nav bar and IME`() {
        assertComposeActionsAboveIme(fontScale = 1.0f)
    }

    @Test
    fun `compose pinned actions stay displayed above IME at 1_3x font scale`() {
        assertComposeActionsAboveIme(fontScale = 1.3f)
    }

    private fun assertComposeActionsAboveIme(fontScale: Float) {
        val (view, dens) = setComposeScreenContent(fontScale)
        val baselineBackTop =
            composeRule
                .onNodeWithTag(ComposeTestTags.BACK_BUTTON)
                .getUnclippedBoundsInRoot()
                .top

        dispatchWindowInsets(view = view, density = dens)

        val insetBackTop =
            composeRule
                .onNodeWithTag(ComposeTestTags.BACK_BUTTON)
                .getUnclippedBoundsInRoot()
                .top
        val topShiftDp = (insetBackTop - baselineBackTop).value
        assertTrue(
            "Expected back button to shift down by ~28dp for status bar, actual=${topShiftDp}dp",
            abs(topShiftDp - 28f) <= 2f,
        )

        assertPinnedActionsAboveIme(fontScale)
    }

    private fun setComposeScreenContent(fontScale: Float): Pair<View, Density> {
        var hostView: View? = null
        var density: Density? = null
        composeRule.setContent {
            hostView = LocalView.current
            val baseDensity = LocalDensity.current
            val effectiveDensity = Density(density = baseDensity.density, fontScale = fontScale)
            density = effectiveDensity
            CompositionLocalProvider(LocalDensity provides effectiveDensity) {
                MySmsTheme {
                    ComposeScreen(
                        uiState =
                            ComposeUiState(
                                recipients = "1909",
                                body = "Hello from Compose",
                            ),
                        onRecipientsChanged = {},
                        onBodyChanged = {},
                        onSendClick = {},
                        onBackClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        return requireNotNull(hostView) to requireNotNull(density)
    }

    private fun dispatchWindowInsets(
        view: View,
        density: Density,
    ) {
        val statusBarPx = with(density) { 28.dp.toPx().roundToInt() }
        val navBarPx = with(density) { 48.dp.toPx().roundToInt() }
        val imePx = with(density) { 280.dp.toPx().roundToInt() }
        composeRule.runOnIdle {
            val insets =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                    .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        composeRule.waitForIdle()
    }

    private fun assertPinnedActionsAboveIme(fontScale: Float) {
        val rootHeight = composeRule.onRoot().getUnclippedBoundsInRoot().bottom
        val imeTop = rootHeight - 280.dp

        val scheduleNode = composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_BUTTON)
        val sendNode = composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON)
        scheduleNode.assertIsDisplayed()
        sendNode.assertIsDisplayed()

        val scheduleBounds = scheduleNode.getUnclippedBoundsInRoot()
        val sendBounds = sendNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected SCHEDULE_BUTTON bottom (${scheduleBounds.bottom}) to stay above IME top ($imeTop) at fontScale=$fontScale",
            scheduleBounds.bottom <= imeTop + 1.dp,
        )
        assertTrue(
            "Expected SEND_BUTTON bottom (${sendBounds.bottom}) to stay above IME top ($imeTop) at fontScale=$fontScale",
            sendBounds.bottom <= imeTop + 1.dp,
        )
        val gapAboveImeDp = (imeTop - sendBounds.bottom).value
        assertTrue(
            "Expected SEND_BUTTON to sit directly above IME without double navBar+IME padding, actual gap=${gapAboveImeDp}dp",
            gapAboveImeDp <= 24f,
        )
    }
}
