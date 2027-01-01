package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN795RemindersChipReflowTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun reminderCategoryFilterRow_wrapsAllChipsAt320dpAnd200PercentFontScale() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(state = RemindersUiState(isLoading = false))
            }
        }
        composeRule.waitForIdle()

        val compactTags =
            compactReminderFilterCategories(ReminderFilterCategory.ALL).map { "reminders_filter_${it.name}" } +
                RemindersTestTags.FILTER_MORE_BUTTON
        assertAllWrappedWithinRoot(compactTags)

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()

        val sheetTags = ReminderFilterCategory.entries.map { RemindersTestTags.filterSheetOption(it) }
        assertAllWrappedWithinRoot(sheetTags, containerTag = RemindersTestTags.FILTER_SHEET)
    }

    @Test
    fun reminderRecurrenceChipRow_wrapsAllChipsAt320dpAnd200PercentFontScale() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ReminderRecurrenceChipRow(
                        selectedPreset = ReminderRecurrencePreset.NONE,
                        onSelectPreset = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val tags = ReminderRecurrencePreset.entries.map { "new_reminder_repeat_${it.name}" }
        assertAllWrappedWithinRoot(tags)
    }

    private fun assertAllWrappedWithinRoot(
        tags: List<String>,
        containerTag: String? = null,
    ) {
        composeRule.onNodeWithTag(tags.last()).performScrollTo()
        composeRule.waitForIdle()
        val rootBounds =
            if (containerTag != null) {
                composeRule.onNodeWithTag(containerTag).fetchSemanticsNode().boundsInRoot
            } else {
                composeRule.onRoot().fetchSemanticsNode().boundsInRoot
            }
        val chipBounds =
            tags.map { tag ->
                val node =
                    composeRule
                        .onNodeWithTag(tag)
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                node.fetchSemanticsNode().boundsInRoot
            }
        chipBounds.forEachIndexed { index, bounds ->
            assertTrue(
                "Chip ${tags[index]} exceeded horizontal bounds ($bounds vs $rootBounds)",
                bounds.left >= rootBounds.left - 1f && bounds.right <= rootBounds.right + 1f,
            )
        }
        assertTrue(
            "Expected multi-row wrapping at 320dp / 2.0f fontScale",
            chipBounds.maxOf { it.top } >= chipBounds.minOf { it.bottom } - 1f,
        )
    }
}
