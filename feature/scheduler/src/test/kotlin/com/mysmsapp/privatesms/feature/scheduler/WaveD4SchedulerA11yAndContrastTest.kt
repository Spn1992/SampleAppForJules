package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveD4SchedulerA11yAndContrastTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun editSheet_exposesSelectableGroupOnSimAndPresetRadioRows() {
        val futureEpochMillis = System.currentTimeMillis() + 3_600_000L
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "11111111-1111-4111-8111-111111111111",
                recipientTitle = "Asha",
                bodyText = "See you soon",
                scheduledForEpochMillis = futureEpochMillis,
                scheduleSubtitle = "In 1 hour",
                subId = 1,
                simLabel = "SIM 1",
            )
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "SIM 1", carrierName = "Jio"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "SIM 2", carrierName = "Airtel"),
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    availableSims = sims,
                    openDirectlyInEditMode = true,
                )
            }
        }
        composeRule.waitForIdle()

        val hasSelectableGroup = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW)
            .performScrollTo()
            .assert(hasSelectableGroup)
        composeRule
            .onNodeWithTag("scheduled_edit_presets_row")
            .performScrollTo()
            .assert(hasSelectableGroup)
    }

    @Test
    fun actionSheetRowCards_exposeButtonRoleForTalkBack() {
        val futureEpochMillis = System.currentTimeMillis() + 3_600_000L
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "22222222-2222-4222-8222-222222222222",
                recipientTitle = "Asha",
                bodyText = "See you soon",
                scheduledForEpochMillis = futureEpochMillis,
                scheduleSubtitle = "In 1 hour",
                subId = 1,
                simLabel = "SIM 1",
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    openDirectlyInEditMode = false,
                )
            }
        }
        composeRule.waitForIdle()

        val expectButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW)
            .assert(expectButton)
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW)
            .assert(expectButton)
    }

    @Test
    fun actionSheetInteractiveBorders_meetWcag3To1AcrossLightDarkAndAmoled() {
        val themes = linkedMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    themes[preference] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, pair) in themes) {
            val (scheme, extended) = pair
            val sheetBackground = scheme.surfaceContainerLowest
            val editBorderRatio = contrastRatio(extended.controlBorder, sheetBackground)
            val cancelBorderRatio = contrastRatio(extended.destructiveControlBorder, sheetBackground)
            assertTrue(
                "Expected controlBorder vs sheet surface >= 3.0:1 in $preference, got $editBorderRatio",
                editBorderRatio >= 3.0,
            )
            assertTrue(
                "Expected destructiveControlBorder vs sheet surface >= 3.0:1 in $preference, got $cancelBorderRatio",
                cancelBorderRatio >= 3.0,
            )
        }
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
