package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class RemindMeCustomPreviewLiveRegionTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun customReminderPreview_exposesPoliteLiveRegionUpdatesWithoutFocusAndKeepsAssertiveError() {
        val fixedNow = 1_764_920_000_000L
        composeRule.setContent {
            MySmsTheme {
                RemindMeBottomSheet(
                    previewText = "Invoice due",
                    defaultNotePlaceholder = "Follow up with Acme",
                    onSchedule = {},
                    onDismiss = {},
                    nowProvider = { fixedNow },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("remind_me_custom_date_time_option").performScrollTo().performClick()
        composeRule.waitForIdle()

        val previewNode = composeRule.onNodeWithTag("remind_me_custom_preview")
        previewNode
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
        val initialPreviewText = previewNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)

        composeRule.onNodeWithTag("remind_me_custom_plus_1h").performScrollTo().performClick()
        composeRule.waitForIdle()
        val updatedPreviewText = previewNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
        assertNotEquals(initialPreviewText, updatedPreviewText)
        previewNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))

        composeRule.onNodeWithTag("remind_me_custom_minus_1h").performScrollTo().performClick()
        composeRule.onNodeWithTag("remind_me_custom_minus_1h").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("remind_me_custom_past_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }
}
