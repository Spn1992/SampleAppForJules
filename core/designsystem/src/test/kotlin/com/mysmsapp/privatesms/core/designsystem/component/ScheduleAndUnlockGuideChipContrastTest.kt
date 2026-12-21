package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.AmoledColors
import com.mysmsapp.privatesms.core.designsystem.theme.AmoledExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.DarkColors
import com.mysmsapp.privatesms.core.designsystem.theme.DarkExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.OemSkin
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScheduleAndUnlockGuideChipContrastTest {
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
    fun `controlBorder meets 3 to 1 non-text contrast against schedule sheet surfaces across themes`() {
        val palettes =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        palettes.forEach { (name, colors, extended) ->
            val lowContrast = SimColorResolver.contrastRatio(extended.controlBorder, colors.surfaceContainerLow)
            val lowestContrast = SimColorResolver.contrastRatio(extended.controlBorder, colors.surfaceContainerLowest)
            val outlineVariantLowContrast = SimColorResolver.contrastRatio(colors.outlineVariant, colors.surfaceContainerLow)
            assertTrue(
                "$name controlBorder contrast on surfaceContainerLow ($lowContrast) must be >= 3.0",
                lowContrast >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            )
            assertTrue(
                "$name controlBorder contrast on surfaceContainerLowest ($lowestContrast) must be >= 3.0",
                lowestContrast >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            )
            assertTrue(
                "$name controlBorder ($lowContrast) must exceed outlineVariant ($outlineVariantLowContrast)",
                lowContrast > outlineVariantLowContrast,
            )
        }
    }

    @Test
    fun `ScheduleSendBottomSheet recurrence group preserves repeatGroup, tags, radio role, and 48dp height`() {
        val tags = ScheduleSendSheetTestTags.Default
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        composeRule.setContent {
            var recurrenceRule by remember { mutableStateOf<String?>(null) }
            MySmsTheme(themePreference = ThemePreference.DARK, dynamicColor = false) {
                ScheduleSendBottomSheet(
                    selectedPreset = ScheduleSendPreset.LATER_TODAY,
                    customScheduledEpochMillis = 1_800_000_000_000L,
                    simAndPartSummary = "SIM 1 · 1 SMS",
                    canScheduleExactAlarms = true,
                    onSelectPreset = {},
                    onAdjustCustomSchedule = { _, _ -> },
                    onSetCustomScheduleEpochMillis = {},
                    onConfirmClick = {},
                    onCancelClick = {},
                    selectedRecurrenceRule = recurrenceRule,
                    onSelectRecurrenceRule = { recurrenceRule = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(tags.repeatGroup).performScrollTo().assert(groupMatcher)
        composeRule
            .onNodeWithTag(tags.repeatNever)
            .performScrollTo()
            .assert(radioMatcher)
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(tags.repeatWeekly)
            .performScrollTo()
            .assert(radioMatcher)
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(tags.repeatWeekly).assertIsSelected()
        composeRule.onNodeWithTag(tags.repeatNever).assertIsNotSelected()
    }

    @Test
    fun `ActiveStepTwoCard OEM skin chips expose selectableGroup, RadioButton role, checkmark, and 48dp height`() {
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        var selectedSkin = OemSkin.PIXEL

        composeRule.setContent {
            var currentSkin by remember { mutableStateOf(OemSkin.PIXEL) }
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    RestrictedSettingsUnlockChecklistContent(
                        appName = "MySMSApp",
                        phase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
                        selectedOemSkin = currentSkin,
                        isOemGuideExpanded = true,
                        statusAnnouncement = null,
                        onToggleOemGuide = {},
                        onSelectOemSkin = {
                            currentSkin = it
                            selectedSkin = it
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        OemSkin.entries.forEach { skin ->
            val chipNode = composeRule.onNode(hasText(skin.displayName) and hasAnyAncestor(groupMatcher))
            chipNode
                .performScrollTo()
                .assertIsDisplayed()
                .assert(radioMatcher)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNode(hasText(OemSkin.PIXEL.displayName) and hasAnyAncestor(groupMatcher))
            .assertIsSelected()
        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)

        val targetSkin = OemSkin.entries.first { it != OemSkin.PIXEL }
        composeRule
            .onNode(hasText(targetSkin.displayName) and hasAnyAncestor(groupMatcher))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(targetSkin, selectedSkin)
        composeRule
            .onNode(hasText(targetSkin.displayName) and hasAnyAncestor(groupMatcher))
            .assertIsSelected()
        composeRule
            .onNode(hasText(OemSkin.PIXEL.displayName) and hasAnyAncestor(groupMatcher))
            .assertIsNotSelected()
        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)
    }
}
