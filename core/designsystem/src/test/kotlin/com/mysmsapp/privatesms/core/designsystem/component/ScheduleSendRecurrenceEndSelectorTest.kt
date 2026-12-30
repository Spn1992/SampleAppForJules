package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalProvidableLocaleList
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale
import androidx.compose.ui.text.intl.LocaleList as ComposeLocaleList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScheduleSendRecurrenceEndSelectorTest {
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
    fun `ScheduleSendRecurrenceEndSelector exposes radio role, merged content descriptions, and 48dp height`() {
        val tags = ScheduleSendSheetTestTags.Default
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendRecurrenceEndSelector(
                    recurrenceEndEpochMillis = null,
                    recurrenceMaxOccurrences = null,
                    onSelectRecurrenceEndEpochMillis = {},
                    onSelectRecurrenceMaxOccurrences = {},
                    referenceEpochMillis = 1_800_000_000_000L,
                    testTags = tags,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(tags.repeatEndGroup).assert(groupMatcher)

        composeRule
            .onNodeWithTag(tags.repeatEndNever)
            .assertHeightIsAtLeast(48.dp)
            .assert(radioMatcher)
            .assertIsSelected()
            .assertContentDescriptionEquals("Never, repeat end rule, selected")
        composeRule
            .onNodeWithTag(tags.repeatEndOnDate)
            .assertHeightIsAtLeast(48.dp)
            .assert(radioMatcher)
            .assertIsNotSelected()
            .assertContentDescriptionEquals("On date, repeat end rule")
        composeRule
            .onNodeWithTag(tags.repeatEndAfterCount)
            .assertHeightIsAtLeast(48.dp)
            .assert(radioMatcher)
            .assertIsNotSelected()
            .assertContentDescriptionEquals("After sends, repeat end rule")
    }

    @Test
    fun `ScheduleSendRecurrenceEndSelector invokes callbacks and updates selected content description suffix`() {
        val tags = ScheduleSendSheetTestTags.Default
        var endEpochMillis by mutableStateOf<Long?>(null)
        var maxOccurrences by mutableStateOf<Int?>(null)
        val emittedEndEpochMillis = mutableListOf<Long?>()
        val emittedMaxOccurrences = mutableListOf<Int?>()

        composeRule.setContent {
            MySmsTheme {
                ScheduleSendRecurrenceEndSelector(
                    recurrenceEndEpochMillis = endEpochMillis,
                    recurrenceMaxOccurrences = maxOccurrences,
                    onSelectRecurrenceEndEpochMillis = { value ->
                        endEpochMillis = value
                        emittedEndEpochMillis += value
                    },
                    onSelectRecurrenceMaxOccurrences = { value ->
                        maxOccurrences = value
                        emittedMaxOccurrences += value
                    },
                    referenceEpochMillis = 1_800_000_000_000L,
                    testTags = tags,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(tags.repeatEndOnDate).performClick()
        composeRule.waitForIdle()
        assertNotNull(emittedEndEpochMillis.last())
        assertNull(emittedMaxOccurrences.last())
        assertChipSelection(tags.repeatEndOnDate, selected = true, "On date, repeat end rule, selected")
        assertChipSelection(tags.repeatEndNever, selected = false, "Never, repeat end rule")

        composeRule.onNodeWithTag(tags.repeatEndAfterCount).performClick()
        composeRule.waitForIdle()
        assertNull(emittedEndEpochMillis.last())
        assertEquals(5, emittedMaxOccurrences.last())
        assertChipSelection(tags.repeatEndAfterCount, selected = true, "After sends, repeat end rule, selected")
        assertChipSelection(tags.repeatEndOnDate, selected = false, "On date, repeat end rule")

        composeRule.onNodeWithTag(tags.repeatEndNever).performClick()
        composeRule.waitForIdle()
        assertNull(emittedEndEpochMillis.last())
        assertNull(emittedMaxOccurrences.last())
        assertChipSelection(tags.repeatEndNever, selected = true, "Never, repeat end rule, selected")
        assertChipSelection(tags.repeatEndAfterCount, selected = false, "After sends, repeat end rule")
    }

    private fun assertChipSelection(
        tag: String,
        selected: Boolean,
        expectedContentDescription: String,
    ) {
        val node = composeRule.onNodeWithTag(tag)
        if (selected) node.assertIsSelected() else node.assertIsNotSelected()
        node.assertContentDescriptionEquals(expectedContentDescription)
    }

    @Test
    fun `ScheduleSendRecurrenceEndSelector chips maintain 48dp minimum height at 200 percent fontScale`() {
        val tags = ScheduleSendSheetTestTags.Default
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ScheduleSendRecurrenceEndSelector(
                        recurrenceEndEpochMillis = null,
                        recurrenceMaxOccurrences = 5,
                        onSelectRecurrenceEndEpochMillis = {},
                        onSelectRecurrenceMaxOccurrences = {},
                        referenceEpochMillis = 1_800_000_000_000L,
                        testTags = tags,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        listOf(
            tags.repeatEndNever,
            tags.repeatEndOnDate,
            tags.repeatEndAfterCount,
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithTag(tags.repeatEndAfterCount)
            .assertIsSelected()
    }

    @Test
    fun `ScheduleSendRecurrenceEndSelector formats end date button using LocalLocale and recomposes`() {
        val tags = ScheduleSendSheetTestTags.Default
        val endMillis = Instant.parse("2026-05-15T23:59:59Z").toEpochMilli()
        val expectedFr = ScheduleSendTimeCalculator.formatDateOnly(endMillis, locale = Locale.FRANCE)
        val expectedUs = ScheduleSendTimeCalculator.formatDateOnly(endMillis, locale = Locale.US)
        assertNotEquals(expectedFr, expectedUs)

        var localeTag by mutableStateOf("fr-FR")
        composeRule.setContent {
            CompositionLocalProvider(LocalProvidableLocaleList provides ComposeLocaleList(localeTag)) {
                MySmsTheme {
                    ScheduleSendRecurrenceEndSelector(
                        recurrenceEndEpochMillis = endMillis,
                        recurrenceMaxOccurrences = null,
                        onSelectRecurrenceEndEpochMillis = {},
                        onSelectRecurrenceMaxOccurrences = {},
                        referenceEpochMillis = endMillis,
                        testTags = tags,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(tags.repeatEndPickDateButton)
            .assertTextContains(expectedFr, substring = true)

        composeRule.runOnIdle { localeTag = "en-US" }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(tags.repeatEndPickDateButton)
            .assertTextContains(expectedUs, substring = true)
    }
}
