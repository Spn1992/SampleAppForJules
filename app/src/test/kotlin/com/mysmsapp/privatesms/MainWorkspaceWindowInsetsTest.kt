package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MainWorkspaceWindowInsetsTest {
    // Application release manifests exclude compose-ui-test-manifest; register ComponentActivity
    // before createComposeRule() launches it in StandardRelease/OfflineRelease Robolectric tests.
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
    fun `primary bottom navigation clears 3-button system navigation bar`() {
        var hostView: View? = null
        var density: Density? = null

        composeRule.setContent {
            hostView = LocalView.current
            density = LocalDensity.current
            MySmsTheme {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    MySmsBottomNavBar(
                        selectedTab = PrimaryBottomNavTab.MESSAGES,
                        onSelectTab = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val view = requireNotNull(hostView)
        val dens = requireNotNull(density)
        val rootHeightDp = with(dens) { view.height.toDp() }
        val navBarPx = with(dens) { 48.dp.toPx().roundToInt() }

        val baselineTabBottom =
            composeRule
                .onNodeWithTag("nav_tab_MESSAGES")
                .getUnclippedBoundsInRoot()
                .bottom

        composeRule.runOnIdle {
            val navOnlyInsets =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                    .build()
            ViewCompat.dispatchApplyWindowInsets(view, navOnlyInsets)
        }
        composeRule.waitForIdle()

        val insetTabBottom =
            composeRule
                .onNodeWithTag("nav_tab_MESSAGES")
                .getUnclippedBoundsInRoot()
                .bottom
        assertTrue(
            "Bottom nav tab bottom ($insetTabBottom) must sit above 48dp 3-button nav bar (max ${rootHeightDp - 48.dp})",
            insetTabBottom <= rootHeightDp - 48.dp + 1.dp,
        )
        val shiftDp = (baselineTabBottom - insetTabBottom).value
        assertTrue(
            "Expected bottom nav tab to shift up by ~48dp, actual=${shiftDp}dp",
            abs(shiftDp - 48f) <= 2f,
        )
    }
}
