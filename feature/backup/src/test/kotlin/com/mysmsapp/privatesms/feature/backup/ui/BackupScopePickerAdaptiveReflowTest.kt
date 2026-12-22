package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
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
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
class BackupScopePickerAdaptiveReflowTest {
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
    fun conversationPickerSheet_fitsWithin320dpAtDefaultFontScale() {
        var appliedSelection: Set<Long>? = null
        setConversationPickerSheetContent { appliedSelection = it }

        assertConversationSheetActionsWithinViewport("320dp/1.0f")
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(setOf(1L), appliedSelection)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi", fontScale = 2.0f)
    fun conversationPickerSheet_wrapsActionsWithoutOverflowAt320dpAnd200PercentScale() {
        var appliedSelection: Set<Long>? = null
        setConversationPickerSheetContent { appliedSelection = it }

        assertConversationSheetActionsWithinViewport("320dp/2.0f")
        val allBtn = composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_ALL_BTN).getUnclippedBoundsInRoot()
        val applyBtn = composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Apply to wrap below All conversations at 320dp/200% (all=$allBtn, apply=$applyBtn)",
            applyBtn.top >= allBtn.bottom - 1.dp,
        )

        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(setOf(1L), appliedSelection)
    }

    @Test
    fun customDateRangeDialog_fitsWithin320dpAtDefaultFontScale() {
        var allTimeClicked = false
        setCustomDateRangeDialogContent { allTimeClicked = true }

        assertDateDialogActionsWithinViewport("320dp/1.0f")
        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN).performClick()
        composeRule.waitForIdle()
        assertTrue(allTimeClicked)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi", fontScale = 2.0f)
    fun customDateRangeDialog_wrapsActionsWithoutOverflowAt320dpAnd200PercentScale() {
        var allTimeClicked = false
        setCustomDateRangeDialogContent { allTimeClicked = true }

        assertDateDialogActionsWithinViewport("320dp/2.0f")
        val allTimeBounds = composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN).getUnclippedBoundsInRoot()
        val applyBounds = composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected date dialog actions to wrap at 320dp/200% (allTime=$allTimeBounds, apply=$applyBounds)",
            applyBounds.top >= allTimeBounds.bottom - 1.dp,
        )

        composeRule.onNodeWithTag(BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN).performClick()
        composeRule.waitForIdle()
        assertTrue(allTimeClicked)
    }

    private fun setConversationPickerSheetContent(onApplySelection: (Set<Long>) -> Unit) {
        val conversations =
            listOf(
                BackupConversationSummary(
                    threadId = 1L,
                    displayLabel = "Aarav Mehta",
                    address = "+919811122334",
                    messageCount = 12,
                    latestTimestampEpochMs = 1_760_000_000_000L,
                ),
            )
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupConversationPickerSheet(
                    conversations = conversations,
                    selectedThreadIds = setOf(1L),
                    searchQuery = "",
                    isLoading = false,
                    onUpdateSearchQuery = {},
                    onApplySelection = onApplySelection,
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun setCustomDateRangeDialogContent(onSelectAllTime: () -> Unit) {
        val mar1Start =
            LocalDate
                .of(2026, 3, 1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val mar31End =
            LocalDate
                .of(2026, 4, 1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli() - 1L
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupCustomDateRangeDialog(
                    initialStartEpochMs = mar1Start,
                    initialEndEpochMs = mar31End,
                    onDismiss = {},
                    onApply = { _, _ -> },
                    onSelectAllTime = onSelectAllTime,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertConversationSheetActionsWithinViewport(caseLabel: String) {
        val allBounds =
            composeRule
                .onNodeWithTag(BackupScopeTestTags.CONVERSATION_ALL_BTN)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val applyBounds =
            composeRule
                .onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected All conversations within 320dp at $caseLabel (right=${allBounds.right})", allBounds.right <= 321.dp)
        assertTrue("Expected Apply within 320dp at $caseLabel (right=${applyBounds.right})", applyBounds.right <= 321.dp)
    }

    private fun assertDateDialogActionsWithinViewport(caseLabel: String) {
        val tags =
            listOf(
                BackupScopeTestTags.CUSTOM_DATE_ALL_TIME_BTN,
                BackupScopeTestTags.CUSTOM_DATE_CANCEL_BTN,
                BackupScopeTestTags.CUSTOM_DATE_APPLY_BTN,
            )
        tags.forEach { tag ->
            val bounds =
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
            assertTrue("Expected $tag within 320dp at $caseLabel (right=${bounds.right})", bounds.right <= 321.dp)
        }
    }
}
