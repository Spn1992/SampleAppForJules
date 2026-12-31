package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.CalendarGridMath
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CalendarPrimitivesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun adaptiveViewModeToggle_rendersInlineOnWideWidth_andSupportsThreeSegments() {
        var selected by mutableStateOf("list")
        val options =
            listOf(
                AdaptiveViewModeOption("list", "List", Icons.AutoMirrored.Outlined.ViewList, "seg_list"),
                AdaptiveViewModeOption("calendar", "Calendar", Icons.Outlined.CalendarMonth, "seg_calendar"),
                AdaptiveViewModeOption("agenda", "Agenda", Icons.Outlined.Today, "seg_agenda"),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(360.dp)) {
                    AdaptiveViewModeToggle(
                        options = options,
                        selectedValue = selected,
                        onSelect = { selected = it },
                        contentDescription = "View mode",
                        toggleTestTag = "view_toggle",
                        minWidthForInline = 240.dp,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule
            .onNode(hasTestTag("seg_list") and hasAnyAncestor(groupMatcher))
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        composeRule
            .onNode(hasTestTag("seg_calendar") and hasAnyAncestor(groupMatcher))
            .assertIsNotSelected()

        val listBounds = composeRule.onNodeWithTag("seg_list").getUnclippedBoundsInRoot()
        val calendarBounds = composeRule.onNodeWithTag("seg_calendar").getUnclippedBoundsInRoot()
        assertTrue(
            "Inline segments should sit side-by-side (list.right=${listBounds.right}, calendar.left=${calendarBounds.left})",
            calendarBounds.left >= listBounds.right,
        )

        composeRule.onNodeWithTag("seg_agenda").performClick()
        composeRule.waitForIdle()
        assertEquals("agenda", selected)
        composeRule.onNodeWithTag("seg_agenda").assertIsSelected()
    }

    @Test
    fun adaptiveViewModeToggle_stacksVerticallyAtNarrowWidthOrLargeFontScale() {
        val options =
            listOf(
                AdaptiveViewModeOption("list", "List", Icons.AutoMirrored.Outlined.ViewList, "seg_list"),
                AdaptiveViewModeOption("calendar", "Calendar", Icons.Outlined.CalendarMonth, "seg_calendar"),
            )

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.6f)) {
                    Box(modifier = Modifier.width(360.dp)) {
                        AdaptiveViewModeToggle(
                            options = options,
                            selectedValue = "list",
                            onSelect = {},
                            contentDescription = "View mode",
                            toggleTestTag = "view_toggle",
                            minWidthForInline = 240.dp,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val listBounds = composeRule.onNodeWithTag("seg_list").getUnclippedBoundsInRoot()
        val calendarBounds = composeRule.onNodeWithTag("seg_calendar").getUnclippedBoundsInRoot()
        assertTrue(
            "Stacked segments should place second segment below first (list.bottom=${listBounds.bottom}, cal.top=${calendarBounds.top})",
            calendarBounds.top >= listBounds.bottom,
        )
    }

    @Test
    fun calendarMonthHeader_respectsNavigationVisibilityBoundsAndTrailingAction() {
        var prevClicks = 0
        var nextClicks = 0
        var actionClicks = 0
        var showNav by mutableStateOf(true)
        var canPrev by mutableStateOf(false)
        var canNext by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                CalendarMonthHeader(
                    monthTitle = "March 2026",
                    showNavigation = showNav,
                    canNavigatePrevious = canPrev,
                    canNavigateNext = canNext,
                    onNavigatePrevious = { prevClicks += 1 },
                    onNavigateNext = { nextClicks += 1 },
                    previousMonthContentDescription = "Previous month",
                    nextMonthContentDescription = "Next month",
                    monthLabelTestTag = "month_label",
                    previousButtonTestTag = "prev_btn",
                    nextButtonTestTag = "next_btn",
                    trailingAction = {
                        TextButton(
                            onClick = { actionClicks += 1 },
                            modifier = Modifier.testTag("trailing_btn"),
                        ) {
                            Text("Today")
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("month_label").assertTextEquals("March 2026")
        composeRule
            .onNodeWithTag("prev_btn")
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("next_btn")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag("trailing_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, prevClicks)
        assertEquals(1, nextClicks)
        assertEquals(1, actionClicks)

        showNav = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("prev_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("next_btn").assertDoesNotExist()
    }

    @Test
    fun calendarWeekdayHeaderRow_switchesBetweenShortAndNarrowLabels_preservingFullContentDescription() {
        var containerWidth by mutableStateOf(360.dp)
        val locale = Locale.getDefault()

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(containerWidth)) {
                    CalendarWeekdayHeaderRow(
                        weekdayTestTag = { "wk_${it.name.lowercase(Locale.ROOT)}" },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val shortWed = DayOfWeek.WEDNESDAY.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
        val narrowWed = DayOfWeek.WEDNESDAY.getDisplayName(TextStyle.NARROW_STANDALONE, locale)
        val fullWed = DayOfWeek.WEDNESDAY.getDisplayName(TextStyle.FULL_STANDALONE, locale)

        composeRule
            .onNodeWithTag("wk_wednesday")
            .assertTextEquals(shortWed)
            .assertContentDescriptionEquals(fullWed)

        containerWidth = 260.dp
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("wk_wednesday")
            .assertTextEquals(narrowWed)
            .assertContentDescriptionEquals(fullWed)
    }

    @Test
    fun calendarCardShellAndGrid_rendersDaysWithLeadingSpacersAndFooter() {
        var clickedDay: Int? = null

        composeRule.setContent {
            MySmsTheme {
                CalendarCardShell(
                    modifier = Modifier.testTag("calendar_card"),
                    header = { CalendarMonthHeader(monthTitle = "May 2026", showNavigation = false) },
                    weekdayHeader = { CalendarWeekdayHeaderRow() },
                    grid = {
                        CalendarMonthGrid(
                            leadingEmptyCellCount = 5,
                            days = (1..31).toList(),
                        ) { day, cellModifier ->
                            CalendarDayCellShell(
                                dayNumber = day,
                                isSelected = day == 15,
                                isToday = day == 10,
                                onClick = { clickedDay = day },
                                modifier = cellModifier,
                                testTag = "day_$day",
                            )
                        }
                    },
                    footer = {
                        Text(
                            text = "Legend footer",
                            modifier = Modifier.testTag("legend_footer"),
                        )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("calendar_card").assertIsDisplayed()
        composeRule.onNodeWithTag("legend_footer").assertIsDisplayed()
        composeRule.onNodeWithTag("day_1").assertHeightIsAtLeast(52.dp).performClick()
        composeRule.waitForIdle()
        assertEquals(1, clickedDay)
    }

    @Test
    fun calendarDayCellPaletteAndShell_differentiatesSelectedTodayOutOfPeriodAndDefaultStates() {
        lateinit var defaultPalette: CalendarDayCellPalette
        lateinit var todayPalette: CalendarDayCellPalette
        lateinit var selectedPalette: CalendarDayCellPalette
        lateinit var mutedPalette: CalendarDayCellPalette

        composeRule.setContent {
            MySmsTheme {
                defaultPalette = rememberCalendarDayCellPalette(isSelected = false, isToday = false, isInActivePeriod = true)
                todayPalette = rememberCalendarDayCellPalette(isSelected = false, isToday = true, isInActivePeriod = true)
                selectedPalette = rememberCalendarDayCellPalette(isSelected = true, isToday = true, isInActivePeriod = true)
                mutedPalette = rememberCalendarDayCellPalette(isSelected = false, isToday = false, isInActivePeriod = false)

                CalendarDayCellShell(
                    dayNumber = 12,
                    isSelected = true,
                    isToday = false,
                    onClick = {},
                    testTag = "cell_12",
                    semanticsModifier =
                        Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "May 12, Selected"
                            selected = true
                        },
                ) {
                    Text(text = "Badge")
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(Color.Transparent, defaultPalette.containerColor)
        assertNull(defaultPalette.borderStroke)
        assertNotNull("Today cell should render a border when not selected", todayPalette.borderStroke)
        assertNull("Selected today cell should not render an extra border", selectedPalette.borderStroke)
        assertNotEquals(defaultPalette.containerColor, selectedPalette.containerColor)
        assertNotEquals(defaultPalette.containerColor, mutedPalette.containerColor)
        assertNotEquals(defaultPalette.dayNumberColor, mutedPalette.dayNumberColor)

        composeRule
            .onNodeWithTag("cell_12")
            .assertHeightIsAtLeast(52.dp)
            .assertIsSelected()
            .assertContentDescriptionEquals("May 12, Selected")
        composeRule.onNodeWithText("Badge", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w390dp-h844dp-xxhdpi")
    fun calendarWeekdayHeaderRow_defaultsToMondayFirstUnderUkLocale() {
        composeRule.setContent {
            MySmsTheme {
                CalendarWeekdayHeaderRow(
                    weekdayTestTag = { "wk_${it.name.lowercase(Locale.ROOT)}" },
                )
            }
        }
        composeRule.waitForIdle()

        val mondayBounds = composeRule.onNodeWithTag("wk_monday").fetchSemanticsNode().boundsInRoot
        val sundayBounds = composeRule.onNodeWithTag("wk_sunday").fetchSemanticsNode().boundsInRoot
        assertTrue("Monday header must precede Sunday header in en-GB", mondayBounds.left < sundayBounds.left)
    }

    @Test
    @Config(qualifiers = "en-rUS-w390dp-h844dp-xxhdpi")
    fun calendarWeekdayHeaderRow_defaultsToSundayFirstUnderUsLocale_andRespectsExplicitOverride() {
        var useExplicitMondayFirst by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme {
                if (useExplicitMondayFirst) {
                    CalendarWeekdayHeaderRow(
                        weekdays = CalendarGridMath.weekdaysFor(DayOfWeek.MONDAY),
                        weekdayTestTag = { "wk_${it.name.lowercase(Locale.ROOT)}" },
                    )
                } else {
                    CalendarWeekdayHeaderRow(
                        weekdayTestTag = { "wk_${it.name.lowercase(Locale.ROOT)}" },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val usSunday = composeRule.onNodeWithTag("wk_sunday").fetchSemanticsNode().boundsInRoot
        val usMonday = composeRule.onNodeWithTag("wk_monday").fetchSemanticsNode().boundsInRoot
        assertTrue("Sunday header must precede Monday header in en-US", usSunday.left < usMonday.left)

        useExplicitMondayFirst = true
        composeRule.waitForIdle()

        val overrideSunday = composeRule.onNodeWithTag("wk_sunday").fetchSemanticsNode().boundsInRoot
        val overrideMonday = composeRule.onNodeWithTag("wk_monday").fetchSemanticsNode().boundsInRoot
        assertTrue("Explicit Monday-first override must place Monday before Sunday", overrideMonday.left < overrideSunday.left)
    }
}
