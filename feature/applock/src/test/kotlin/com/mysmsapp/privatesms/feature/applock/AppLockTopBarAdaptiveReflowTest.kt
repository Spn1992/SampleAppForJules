package com.mysmsapp.privatesms.feature.applock

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h844dp-xxhdpi")
class AppLockTopBarAdaptiveReflowTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun appLockScreenTopBar_inlineWhenWide_andReflowsAt320dpAnd200PercentScale() {
        var screenWidthDp by mutableStateOf(420.dp)
        var activeFontScale by mutableStateOf(1.0f)
        var backClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(screenWidthDp).testTag("applock_container")) {
                        AppLockScreen(
                            isAppLockEnabled = true,
                            isPinConfigured = true,
                            feedbackMessage = null,
                            onBackClick = { backClicks += 1 },
                            onToggleAppLock = {},
                            onSetupPinClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val titleWide = composeRule.onNodeWithText("App Lock").fetchSemanticsNode().boundsInRoot
        val badgeWide = composeRule.onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected inline top bar at 420dp/1.0f (title=$titleWide, badge=$badgeWide)",
            badgeWide.left >= titleWide.right - 1f && badgeWide.top < titleWide.bottom,
        )

        screenWidthDp = 320.dp
        activeFontScale = 1.0f
        composeRule.waitForIdle()
        assertTopBarWithinBounds("320dp/1.0f")

        activeFontScale = 2.0f
        composeRule.waitForIdle()
        assertTopBarWithinBounds("320dp/2.0f")

        val titleScaled = composeRule.onNodeWithText("App Lock").fetchSemanticsNode().boundsInRoot
        val badgeScaled = composeRule.onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected OfflinePrivateBadge to reflow below title at 320dp/200% (title=$titleScaled, badge=$badgeScaled)",
            badgeScaled.top >= titleScaled.bottom - 1f,
        )

        composeRule
            .onNodeWithText("App Lock")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        composeRule
            .onNodeWithContentDescription("Go back")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, backClicks)
    }

    private fun assertTopBarWithinBounds(caseLabel: String) {
        val container = composeRule.onNodeWithTag("applock_container").fetchSemanticsNode().boundsInRoot
        val backBounds = composeRule.onNodeWithContentDescription("Go back").fetchSemanticsNode().boundsInRoot
        val titleBounds = composeRule.onNodeWithText("App Lock").fetchSemanticsNode().boundsInRoot
        val badgeBounds = composeRule.onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE).fetchSemanticsNode().boundsInRoot

        assertTrue("Expected back button within container at $caseLabel", backBounds.right <= container.right + 1f)
        assertTrue("Expected title within container at $caseLabel", titleBounds.right <= container.right + 1f)
        assertTrue("Expected badge within container at $caseLabel", badgeBounds.right <= container.right + 1f)
    }
}
