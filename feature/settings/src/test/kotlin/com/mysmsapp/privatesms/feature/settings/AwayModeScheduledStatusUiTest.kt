@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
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
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AwayModeScheduledStatusUiTest {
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

    private val utc: ZoneId = ZoneId.of("UTC")
    private val mondayAt0830: Long = ZonedDateTime.of(2026, 5, 18, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
    private val mondayAt0945: Long = ZonedDateTime.of(2026, 5, 18, 9, 45, 0, 0, utc).toInstant().toEpochMilli()
    private val mondayAt1100: Long = ZonedDateTime.of(2026, 5, 18, 11, 0, 0, 0, utc).toInstant().toEpochMilli()

    private val commuteRule =
        AwayModeScheduleRule(
            id = "commute",
            label = "Morning Drive",
            enabled = true,
            activeDays = setOf(DayOfWeek.MONDAY),
            startMinutesOfDay = 8 * 60,
            endMinutesOfDay = 9 * 60 + 45,
            preset = AwayModePreset.DRIVING,
        )

    private val eveningRule =
        AwayModeScheduleRule(
            id = "evening",
            label = "",
            enabled = true,
            activeDays = setOf(DayOfWeek.TUESDAY),
            startMinutesOfDay = 18 * 60,
            endMinutesOfDay = 19 * 60,
            preset = AwayModePreset.MEETING,
        )

    @Test
    fun `SettingsHubSummaries reports manual active, scheduled active, paused, armed counts, and off`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            var manualSummary = ""
            var scheduledLabeledSummary = ""
            var scheduledUnlabeledSummary = ""
            var pausedSummary = ""
            var armedOneSummary = ""
            var armedTwoSummary = ""
            var offSummary = ""

            val installSource = InstallSourceClassification.fromApi33InstallSource(34, 2)
            composeRule.setContent {
                manualSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings =
                                    AwayModeSettings(
                                        isEnabled = true,
                                        activePreset = AwayModePreset.VACATION,
                                        scheduleRules = listOf(commuteRule),
                                    ),
                            ),
                        nowEpochMillis = mondayAt0830,
                        zoneId = utc,
                    ).autoReply

                scheduledLabeledSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings =
                                    AwayModeSettings(
                                        isEnabled = false,
                                        scheduleRules = listOf(commuteRule),
                                    ),
                            ),
                        nowEpochMillis = mondayAt0830,
                        zoneId = utc,
                    ).autoReply

                scheduledUnlabeledSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings =
                                    AwayModeSettings(
                                        isEnabled = false,
                                        scheduleRules = listOf(commuteRule.copy(label = "")),
                                    ),
                            ),
                        nowEpochMillis = mondayAt0830,
                        zoneId = utc,
                    ).autoReply

                pausedSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings =
                                    AwayModeSettings(
                                        isEnabled = false,
                                        scheduleRules = listOf(commuteRule),
                                        schedulePausedUntilEpochMillis = mondayAt0945,
                                    ),
                            ),
                        nowEpochMillis = mondayAt0830,
                        zoneId = utc,
                    ).autoReply

                armedOneSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings =
                                    AwayModeSettings(
                                        isEnabled = false,
                                        scheduleRules = listOf(commuteRule),
                                    ),
                            ),
                        nowEpochMillis = mondayAt1100,
                        zoneId = utc,
                    ).autoReply

                armedTwoSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings =
                                    AwayModeSettings(
                                        isEnabled = false,
                                        scheduleRules = listOf(commuteRule, eveningRule),
                                    ),
                            ),
                        nowEpochMillis = mondayAt1100,
                        zoneId = utc,
                    ).autoReply

                offSummary =
                    SettingsHubSummaries(
                        uiState =
                            SettingsUiState(
                                installSource = installSource,
                                awayModeSettings = AwayModeSettings(isEnabled = false),
                            ),
                        nowEpochMillis = mondayAt0830,
                        zoneId = utc,
                    ).autoReply
            }
            composeRule.waitForIdle()

            assertEquals("Active · Vacation", manualSummary)
            assertEquals("Active (scheduled) · Morning Drive", scheduledLabeledSummary)
            assertEquals("Active (scheduled) · Driving", scheduledUnlabeledSummary)
            val expectedResumeTime = formatAwayModeTimestamp(mondayAt0945, Locale.US, utc)
            assertEquals("Schedule paused · Until $expectedResumeTime", pausedSummary)
            assertEquals("1 schedule armed", armedOneSummary)
            assertEquals("2 schedules armed", armedTwoSummary)
            assertTrue(offSummary.startsWith("Off"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `active recurring schedule shows inline banner, clarifies manual toggle, and keeps schedules and reply log visible`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val expectedEndTime = formatAwayModeTimestamp(mondayAt0945, Locale.US, utc)
            val sampleLog =
                listOf(
                    AwayModeReplyLogEntry(
                        sentAtEpochMillis = mondayAt0830,
                        normalizedSender = "+14155550199",
                        preset = AwayModePreset.DRIVING,
                        ruleLabel = "Morning Drive",
                        subscriptionId = 1,
                        outcome = AwayModeReplyDeliveryOutcome.SENT,
                    ),
                )

            setAwayModeCard(
                settings =
                    AwayModeSettings(
                        isEnabled = false,
                        carrierCostAcknowledged = true,
                        scheduleRules = listOf(commuteRule),
                    ),
                replyLog = sampleLog,
                nowEpochMillis = mondayAt0830,
            )

            composeRule
                .onNodeWithTag(AwayModeTestTags.SCHEDULE_STATUS_BANNER)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("Recurring schedule active. Morning Drive is sending automatic replies until $expectedEndTime."),
                    ),
                )
            composeRule.onNodeWithText("Recurring schedule active").assertIsDisplayed()
            composeRule
                .onNodeWithText("Morning Drive is sending automatic replies until $expectedEndTime.")
                .assertIsDisplayed()

            composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).assertIsOff()
            composeRule.onNodeWithText("Manual Away Mode").assertIsDisplayed()
            composeRule
                .onNodeWithText(
                    "Turn on immediate auto-replies now. Runs independently of recurring schedules and takes precedence while on.",
                ).assertIsDisplayed()

            // No disclosure tap required: schedules and reply log are visible immediately
            composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertDoesNotExist()
            composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_SECTION).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(AwayModeTestTags.scheduleRow(commuteRule.id)).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(AwayModeTestTags.REPLY_LOG_SECTION).performScrollTo().assertIsDisplayed()
            composeRule
                .onNodeWithTag(AwayModeTestTags.replyLogEntry(0))
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains("0199", substring = true)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `paused recurring schedule shows paused inline banner with resume time and keeps schedules visible`() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val expectedResumeTime = formatAwayModeTimestamp(mondayAt0945, Locale.US, utc)

            setAwayModeCard(
                settings =
                    AwayModeSettings(
                        isEnabled = false,
                        carrierCostAcknowledged = true,
                        scheduleRules = listOf(commuteRule),
                        schedulePausedUntilEpochMillis = mondayAt0945,
                    ),
                nowEpochMillis = mondayAt0830,
            )

            composeRule
                .onNodeWithTag(AwayModeTestTags.SCHEDULE_STATUS_BANNER)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            composeRule.onNodeWithText("Recurring schedule paused").assertIsDisplayed()
            composeRule
                .onNodeWithText("Morning Drive is paused and will resume at $expectedResumeTime.")
                .assertIsDisplayed()

            composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertDoesNotExist()
            composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_SECTION).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(AwayModeTestTags.REPLY_LOG_SECTION).performScrollTo().assertIsDisplayed()
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `armed recurring schedule outside window expands schedules and reply log without showing active banner`() {
        setAwayModeCard(
            settings =
                AwayModeSettings(
                    isEnabled = false,
                    carrierCostAcknowledged = true,
                    scheduleRules = listOf(commuteRule),
                ),
            nowEpochMillis = mondayAt1100,
        )

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_STATUS_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_SECTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.REPLY_LOG_SECTION).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `off state with no enabled schedules remains collapsed behind disclosure button without schedule banner`() {
        setAwayModeCard(
            settings =
                AwayModeSettings(
                    isEnabled = false,
                    scheduleRules = listOf(commuteRule.copy(enabled = false)),
                ),
            nowEpochMillis = mondayAt0830,
        )

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_STATUS_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULES_SECTION).assertDoesNotExist()
        composeRule.onNodeWithTag(AwayModeTestTags.REPLY_LOG_SECTION).assertDoesNotExist()
    }

    private fun setAwayModeCard(
        settings: AwayModeSettings,
        replyLog: List<AwayModeReplyLogEntry> = emptyList(),
        nowEpochMillis: Long,
    ) {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settings,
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
                        replyLog = replyLog,
                        nowEpochMillis = nowEpochMillis,
                        zoneId = utc,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
