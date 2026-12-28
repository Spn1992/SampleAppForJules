@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyDeliveryOutcome
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyLogEntry
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.DayOfWeek

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwayModeSchedulesAndReplyLogUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `adding schedule rule requires carrier cost confirmation when unacknowledged and supports edit, toggle, delete`() {
        var settingsState by mutableStateOf(AwayModeSettings(carrierCostAcknowledged = false))
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settingsState,
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                        onUpsertScheduleRule = { rule ->
                            val existing = settingsState.scheduleRules.indexOfFirst { it.id == rule.id }
                            val updated =
                                if (existing >= 0) {
                                    settingsState.scheduleRules.toMutableList().apply { set(existing, rule) }
                                } else {
                                    settingsState.scheduleRules + rule
                                }
                            settingsState = settingsState.copy(scheduleRules = updated)
                        },
                        onConfirmCarrierCostAndUpsertScheduleRule = { rule ->
                            settingsState =
                                settingsState.copy(
                                    carrierCostAcknowledged = true,
                                    scheduleRules = settingsState.scheduleRules + rule,
                                )
                        },
                        onToggleScheduleRuleEnabled = { ruleId, enabled ->
                            settingsState =
                                settingsState.copy(
                                    scheduleRules =
                                        settingsState.scheduleRules.map {
                                            if (it.id == ruleId) it.copy(enabled = enabled) else it
                                        },
                                )
                        },
                        onDeleteScheduleRule = { ruleId ->
                            settingsState =
                                settingsState.copy(
                                    scheduleRules = settingsState.scheduleRules.filterNot { it.id == ruleId },
                                )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Expand configuration
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_EMPTY).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(AwayModeTestTags.SCHEDULE_ADD_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Schedule editor dialog opens
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_LABEL_INPUT).performTextInput("Morning Drive")
        composeRule
            .onNodeWithTag(AwayModeTestTags.scheduleEditorPreset(AwayModePreset.MEETING))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Carrier cost dialog must appear before saving enabled schedule rule
        composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG_CONFIRM).performClick()
        composeRule.waitForIdle()

        assertTrue(settingsState.carrierCostAcknowledged)
        assertEquals(1, settingsState.scheduleRules.size)
        val created = settingsState.scheduleRules.single()
        assertEquals("Morning Drive", created.label)
        assertEquals(AwayModePreset.MEETING, created.preset)

        // Toggle rule off
        composeRule.onNodeWithTag(AwayModeTestTags.scheduleToggle(created.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(false, settingsState.scheduleRules.single().enabled)

        // Delete rule
        composeRule.onNodeWithTag(AwayModeTestTags.scheduleDeleteButton(created.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(settingsState.scheduleRules.isEmpty())
    }

    @Test
    fun `schedule section disables Add button when 5 rules are configured`() {
        val fiveRules =
            (1..5).map { idx ->
                AwayModeScheduleRule(
                    id = "r-$idx",
                    label = "Rule $idx",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                )
            }
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings =
                            AwayModeSettings(
                                isEnabled = true,
                                carrierCostAcknowledged = true,
                                scheduleRules = fiveRules,
                            ),
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_ADD_BUTTON).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_LIMIT_NOTICE).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `recent auto-replies section renders entries with dual-SIM info and clears on Clear History tap`() {
        val sims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 10,
                    simSlotIndex = 0,
                    displayName = "Personal",
                    carrierName = "Carrier A",
                    phoneNumber = "+14155550101",
                    isDefaultSms = true,
                ),
                ActiveSimSlot(
                    subscriptionId = 20,
                    simSlotIndex = 1,
                    displayName = "Work",
                    carrierName = "Carrier B",
                    phoneNumber = "+14155550102",
                    isDefaultSms = false,
                ),
            )
        var logState by mutableStateOf(
            listOf(
                AwayModeReplyLogEntry(
                    sentAtEpochMillis = 1_750_000_000_000L,
                    normalizedSender = "+14155550199",
                    preset = AwayModePreset.DRIVING,
                    ruleLabel = "Commute",
                    subscriptionId = 20,
                    outcome = AwayModeReplyDeliveryOutcome.SENT,
                ),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = AwayModeSettings(isEnabled = true, carrierCostAcknowledged = true),
                        activeSims = sims,
                        replyLog = logState,
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                        onClearReplyLog = { logState = emptyList() },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AwayModeTestTags.replyLogEntry(0))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("0199", substring = true)
            .assertTextContains("Commute", substring = true)
            .assertTextContains("Sent", substring = true)

        composeRule
            .onNodeWithTag(AwayModeTestTags.REPLY_LOG_CLEAR_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(logState.isEmpty())
        composeRule.onNodeWithTag(AwayModeTestTags.REPLY_LOG_EMPTY).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("No automatic replies sent yet.").assertIsDisplayed()
    }

    @Test
    fun `deleting last schedule displays empty status with polite live region`() {
        val singleRule =
            AwayModeScheduleRule(
                id = "r-last",
                label = "Evening Commute",
                enabled = true,
                activeDays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY),
                startMinutesOfDay = 17 * 60,
                endMinutesOfDay = 18 * 60,
                preset = AwayModePreset.DRIVING,
            )
        var settingsState by mutableStateOf(
            AwayModeSettings(
                isEnabled = true,
                carrierCostAcknowledged = true,
                scheduleRules = listOf(singleRule),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settingsState,
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                        onDeleteScheduleRule = { ruleId ->
                            settingsState =
                                settingsState.copy(
                                    scheduleRules = settingsState.scheduleRules.filterNot { it.id == ruleId },
                                )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_EMPTY).assertDoesNotExist()
        composeRule
            .onNodeWithTag(AwayModeTestTags.scheduleDeleteButton(singleRule.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(settingsState.scheduleRules.isEmpty())
        val emptyNode =
            composeRule
                .onNodeWithTag(AwayModeTestTags.SCHEDULES_EMPTY)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            LiveRegionMode.Polite,
            emptyNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }
}
