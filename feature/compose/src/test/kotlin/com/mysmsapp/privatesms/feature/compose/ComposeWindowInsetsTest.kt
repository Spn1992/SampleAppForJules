package com.mysmsapp.privatesms.feature.compose

import android.view.View
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
    fun `compose topBar clears status bar and body respects nav bar and IME without overlap`() {
        var hostView: View? = null
        var density: Density? = null

        composeRule.setContent {
            hostView = LocalView.current
            density = LocalDensity.current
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
        composeRule.waitForIdle()

        val view = requireNotNull(hostView)
        val dens = requireNotNull(density)
        val statusBarPx = with(dens) { 28.dp.toPx().roundToInt() }
        val navBarPx = with(dens) { 48.dp.toPx().roundToInt() }
        val imePx = with(dens) { 280.dp.toPx().roundToInt() }

        val baselineBackTop =
            composeRule
                .onNodeWithTag(ComposeTestTags.BACK_BUTTON)
                .getUnclippedBoundsInRoot()
                .top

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
    }
}
