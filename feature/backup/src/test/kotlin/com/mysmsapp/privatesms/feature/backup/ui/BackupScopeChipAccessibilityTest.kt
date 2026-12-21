package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupScopeChipAccessibilityTest {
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
    fun `BackupScopeFilterSection exposes selectableGroup, RadioButton role, checkmark, and 48dp targets`() {
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        var lastSelected: BackupDateRangePreset? = null

        composeRule.setContent {
            var selection by remember {
                mutableStateOf(BackupContentSelection(dateRangePreset = BackupDateRangePreset.ALL_TIME))
            }
            MySmsTheme(themePreference = ThemePreference.DARK, dynamicColor = false) {
                BackupScopeFilterSection(
                    selection = selection,
                    onSelectDateRangePreset = { preset ->
                        selection = selection.copy(dateRangePreset = preset)
                        lastSelected = preset
                    },
                    onOpenConversationPicker = {},
                )
            }
        }
        composeRule.waitForIdle()

        BackupDateRangePreset.entries.forEach { preset ->
            val tag = BackupScopeTestTags.DATE_RANGE_CHIP_PREFIX + preset.name.lowercase(Locale.ROOT)
            val node = composeRule.onNode(hasTestTag(tag) and hasAnyAncestor(groupMatcher))
            node
                .assertIsDisplayed()
                .assert(radioMatcher)
                .assertHeightIsAtLeast(48.dp)
            assertNull(
                "Chip must not duplicate selected state text via contentDescription",
                node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
            )
        }

        val allTimeTag = BackupScopeTestTags.DATE_RANGE_CHIP_PREFIX + BackupDateRangePreset.ALL_TIME.name.lowercase(Locale.ROOT)
        val last30Tag = BackupScopeTestTags.DATE_RANGE_CHIP_PREFIX + BackupDateRangePreset.LAST_30_DAYS.name.lowercase(Locale.ROOT)

        composeRule.onNode(hasTestTag(allTimeTag) and hasAnyAncestor(groupMatcher)).assertIsSelected()
        composeRule.onNode(hasTestTag(last30Tag) and hasAnyAncestor(groupMatcher)).assertIsNotSelected()
        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)

        composeRule.onNode(hasTestTag(last30Tag) and hasAnyAncestor(groupMatcher)).performClick()
        composeRule.waitForIdle()

        assertEquals(BackupDateRangePreset.LAST_30_DAYS, lastSelected)
        composeRule.onNode(hasTestTag(last30Tag) and hasAnyAncestor(groupMatcher)).assertIsSelected()
        composeRule.onNode(hasTestTag(allTimeTag) and hasAnyAncestor(groupMatcher)).assertIsNotSelected()
        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)
    }
}
