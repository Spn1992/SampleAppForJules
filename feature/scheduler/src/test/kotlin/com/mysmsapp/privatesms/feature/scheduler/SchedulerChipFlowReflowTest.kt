package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class SchedulerChipFlowReflowTest {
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
    fun editScheduledSheet_simAndPresetChipsWrapWithin320dpAndExposeSelectableGroup() {
        var fontScale by mutableStateOf(1.0f)
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "Personal SIM"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "Work SIM"),
            )
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "reflow-uuid-1",
                recipientTitle = "Rohan (+91 98201 44121)",
                scheduleSubtitle = "Today, 10:30 AM",
                bodyText = "See you soon",
                scheduledForEpochMillis = fixedNow + 30L * 60L * 1_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    ScheduledMessageActionSheet(
                        target = target,
                        availableSims = sims,
                        openDirectlyInEditMode = true,
                        clockMillis = { fixedNow },
                        onDismiss = {},
                        onSaveEdit = { _, _, _ -> },
                        onConfirmCancel = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.OPTIONS_DISCLOSURE_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertSchedulerRowsWrapped(sims, "320dp/1.0x")

        fontScale = 2.0f
        composeRule.waitForIdle()
        assertSchedulerRowsWrapped(sims, "320dp/2.0x")
    }

    @Test
    fun statusFilterRow_wrapsAllSixChipsWithin320dpAt1xAnd2xFontScaleAndExposesRadioGroup() {
        var fontScale by mutableStateOf(1.0f)
        val counts =
            SchedulerFilterCounts(
                all = 12,
                needsAttention = 3,
                upcoming = 4,
                paused = 2,
                recurring = 5,
                sent = 3,
            )
        val filterChipTags = SchedulerStatusFilter.entries.map { SchedulerTestTags.filterChip(it) }

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                    ) {
                        SchedulerStatusFilterRow(
                            selectedFilter = SchedulerStatusFilter.ALL,
                            counts = counts,
                            onSelectFilter = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertRowWrappedAndSelectable(
            rowTag = SchedulerTestTags.FILTER_ROW,
            chipTags = filterChipTags,
            caseLabel = "320dp/1.0x/statusFilterRow",
            verifyRadioRole = true,
        )

        fontScale = 2.0f
        composeRule.waitForIdle()
        assertRowWrappedAndSelectable(
            rowTag = SchedulerTestTags.FILTER_ROW,
            chipTags = filterChipTags,
            caseLabel = "320dp/2.0x/statusFilterRow",
            verifyRadioRole = true,
        )
    }

    private fun assertSchedulerRowsWrapped(
        sims: List<ActiveSimSlot>,
        caseLabel: String,
    ) {
        val simTags =
            listOf(ScheduledMessageActionSheetTestTags.simChip(null)) +
                sims.map { ScheduledMessageActionSheetTestTags.simChip(it.subscriptionId) }
        assertRowWrappedAndSelectable(
            rowTag = ScheduledMessageActionSheetTestTags.SIM_SELECTOR_ROW,
            chipTags = simTags,
            caseLabel = "$caseLabel/sim",
        )
        val presetTags =
            listOf(
                ScheduledMessageActionSheetTestTags.PRESET_KEEP,
                ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M,
                ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H,
                ScheduledMessageActionSheetTestTags.PRESET_TOMORROW,
                ScheduledMessageActionSheetTestTags.PRESET_CUSTOM,
            )
        assertRowWrappedAndSelectable(
            rowTag = "scheduled_edit_presets_row",
            chipTags = presetTags,
            caseLabel = "$caseLabel/presets",
        )
    }

    private fun assertRowWrappedAndSelectable(
        rowTag: String,
        chipTags: List<String>,
        caseLabel: String,
        verifyRadioRole: Boolean = false,
    ) {
        val maxViewportPx = with(composeRule.density) { 320.dp.toPx() }
        composeRule
            .onNodeWithTag(rowTag)
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        val rowBounds = composeRule.onNodeWithTag(rowTag).fetchSemanticsNode().boundsInRoot
        val boundsList =
            chipTags.map { tag ->
                val node =
                    composeRule
                        .onNodeWithTag(tag)
                        .performScrollTo()
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                if (verifyRadioRole) {
                    node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                }
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            }
        boundsList.forEachIndexed { index, bounds ->
            assertTrue(
                "Expected ${chipTags[index]} within 320dp bounds ($bounds vs row=$rowBounds, max=$maxViewportPx) at $caseLabel",
                bounds.left >= rowBounds.left - 1f && bounds.right <= maxViewportPx + 1f,
            )
        }
        val minBottom = boundsList.minOf { it.bottom }
        val maxTop = boundsList.maxOf { it.top }
        assertTrue("Expected $rowTag chips to wrap onto multiple lines at $caseLabel", maxTop >= minBottom - 1f)
    }
}
