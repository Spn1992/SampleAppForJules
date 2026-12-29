package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPresetResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1062SchedulerPresetParityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tomorrowMorningChip_usesSharedResolverTimeAndTimestamp() {
        val zone = ZoneId.systemDefault()
        val fixedNow = ZonedDateTime.of(2026, 8, 20, 14, 0, 0, 0, zone).toInstant().toEpochMilli()
        val expectedResolved =
            ScheduleSendPresetResolver.resolvePreset(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                nowEpochMillis = fixedNow,
                zoneId = zone,
            )
        var savedTimestamp: Long? = null

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target =
                        ScheduledMessageActionSheetTarget(
                            scheduleUuid = "sched-1",
                            recipientTitle = "Aarav",
                            scheduleSubtitle = "Tomorrow",
                            bodyText = "See you soon",
                            scheduledForEpochMillis = fixedNow + 3_600_000L,
                            sentPartCount = 0,
                        ),
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, epochMillis -> savedTimestamp = epochMillis },
                    openDirectlyInEditMode = true,
                    clockMillis = { fixedNow },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_TOMORROW)
            .assertIsDisplayed()
            .assertTextContains(expectedResolved.formattedTime, substring = true)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(expectedResolved.epochMillis, savedTimestamp)
    }
}
