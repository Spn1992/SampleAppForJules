package com.mysmsapp.privatesms.feature.scheduler

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SchedulePreviewFixtures
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SchedulerSearchAndFilterUiTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun searchFieldAndFilterChips_enforce48dpTouchTargets_updateCallbacks_andCaptureScreenshot() {
        var currentQuery by mutableStateOf("")
        var currentFilter by mutableStateOf(SchedulerStatusFilter.ALL)

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        samplePopulatedState(
                            searchQuery = currentQuery,
                            selectedStatusFilter = currentFilter,
                        ),
                    onSearchQueryChange = { currentQuery = it },
                    onClearSearchQuery = { currentQuery = "" },
                    onSelectStatusFilter = { currentFilter = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SchedulerTestTags.SEARCH_INPUT).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SchedulerTestTags.FILTER_ROW)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val screenshotFile = File("/tmp/scheduler_search_and_filters.png")
        saveAllRootViewsScreenshot(screenshotFile)
        assertTrue("Search and filters screenshot must be non-empty", screenshotFile.length() > 1024)

        // Verify every chip has RadioButton role, >= 48dp height, and invokes callback
        for (filter in SchedulerStatusFilter.entries) {
            val tag = SchedulerTestTags.filterChip(filter)
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .performClick()
            composeRule.waitForIdle()
            assertEquals(filter, currentFilter)
            composeRule.onNodeWithTag(tag).assertIsSelected()
        }

        // Type query and tap clear button
        composeRule.onNodeWithTag(SchedulerTestTags.SEARCH_INPUT).performTextInput("Rohan")
        composeRule.waitForIdle()
        assertEquals("Rohan", currentQuery)

        composeRule
            .onNodeWithTag(SchedulerTestTags.SEARCH_CLEAR_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals("", currentQuery)
    }

    @Test
    fun filteredEmptyState_showsResetPlaceholderInsteadOfTrueEmptyCard_andResetsState() {
        var isFilteredEmpty by mutableStateOf(true)
        var query by mutableStateOf("no-match")
        var filter by mutableStateOf(SchedulerStatusFilter.PAUSED)
        var resetClicks = 0

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        if (isFilteredEmpty) {
                            SchedulerUiState(
                                isLoading = false,
                                searchQuery = query,
                                selectedStatusFilter = filter,
                                filterCounts = SchedulerFilterCounts(all = 0),
                                totalQueueCount = 3,
                                isFilteredEmpty = true,
                            )
                        } else {
                            samplePopulatedState(
                                searchQuery = "",
                                selectedStatusFilter = SchedulerStatusFilter.ALL,
                            )
                        },
                    onSearchQueryChange = { query = it },
                    onSelectStatusFilter = { filter = it },
                    onResetSearchAndFilters = {
                        resetClicks++
                        query = ""
                        filter = SchedulerStatusFilter.ALL
                        isFilteredEmpty = false
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SchedulerTestTags.FILTERED_EMPTY_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("No matching scheduled messages").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduler_empty_state_card").assertDoesNotExist()

        val emptyScreenshot = File("/tmp/scheduler_filtered_empty.png")
        saveAllRootViewsScreenshot(emptyScreenshot)
        assertTrue("Filtered empty screenshot must be non-empty", emptyScreenshot.length() > 1024)

        composeRule
            .onNodeWithTag(SchedulerTestTags.FILTERED_EMPTY_RESET_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, resetClicks)
        composeRule.onNodeWithTag(SchedulerTestTags.FILTERED_EMPTY_STATE).assertDoesNotExist()
        composeRule.onNodeWithText("Rohan Sharma").assertIsDisplayed()
    }

    @Test
    fun trueEmptyQueue_hidesSearchAndFilterControlsAndShowsTrueEmptyCard() {
        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = SchedulerUiState(isLoading = false, totalQueueCount = 0),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduler_empty_state_card").assertIsDisplayed()
        composeRule.onNodeWithTag(SchedulerTestTags.SEARCH_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(SchedulerTestTags.FILTER_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(SchedulerTestTags.FILTERED_EMPTY_STATE).assertDoesNotExist()
    }

    @Test
    fun systemBackPress_clearsQueryThenFilterBeforeExitingScreen() {
        var query by mutableStateOf("Rohan")
        var filter by mutableStateOf(SchedulerStatusFilter.UPCOMING)
        var screenExited = 0

        composeRule.setContent {
            MySmsTheme {
                BackHandler { screenExited++ }
                SchedulerScreen(
                    state =
                        samplePopulatedState(
                            searchQuery = query,
                            selectedStatusFilter = filter,
                        ),
                    onSearchQueryChange = { query = it },
                    onClearSearchQuery = { query = "" },
                    onSelectStatusFilter = { filter = it },
                )
            }
        }
        composeRule.waitForIdle()

        // 1st Back clears active search query while preserving filter and staying on screen
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals("", query)
        assertEquals(SchedulerStatusFilter.UPCOMING, filter)
        assertEquals(0, screenExited)

        // 2nd Back resets non-default status filter to ALL while staying on screen
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals("", query)
        assertEquals(SchedulerStatusFilter.ALL, filter)
        assertEquals(0, screenExited)

        // 3rd Back exits screen normally
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(1, screenExited)
    }

    private fun samplePopulatedState(
        searchQuery: String,
        selectedStatusFilter: SchedulerStatusFilter,
    ): SchedulerUiState =
        SchedulerUiState(
            isLoading = false,
            canScheduleExactAlarms = true,
            isDirectBootReady = true,
            needsAttentionItems = listOf(SchedulePreviewFixtures.threePartHindiNeedsAttentionMessage()),
            scheduledItems =
                listOf(
                    ScheduledQueueItemUiModel(
                        scheduleUuid = "upcoming-1",
                        recipientTitle = "Rohan Sharma",
                        timingSubtitle = "Tomorrow, 8:30 AM · Exact time",
                        bodyPreview = "See you at the station tomorrow morning.",
                        recurrenceBadgeLabel = "Repeats weekly",
                    ),
                    ScheduledQueueItemUiModel(
                        scheduleUuid = "paused-1",
                        recipientTitle = "Gym Reminder",
                        timingSubtitle = "Paused · Was Tomorrow, 7:00 AM",
                        bodyPreview = "Morning workout",
                        recurrenceBadgeLabel = "Repeats daily",
                        isPaused = true,
                    ),
                ),
            sentItems =
                listOf(
                    ScheduledQueueItemUiModel(
                        scheduleUuid = "sent-1",
                        recipientTitle = "Priya Patel",
                        timingSubtitle = "Yesterday, 6:00 PM · Sent (1 SMS part)",
                        bodyPreview = "Happy birthday!",
                        isEditable = false,
                    ),
                ),
            searchQuery = searchQuery,
            selectedStatusFilter = selectedStatusFilter,
            filterCounts =
                SchedulerFilterCounts(
                    all = 4,
                    needsAttention = 1,
                    upcoming = 1,
                    paused = 1,
                    recurring = 2,
                    sent = 1,
                ),
            totalQueueCount = 4,
            isFilteredEmpty = false,
        )

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        val windowManagerGlobalClass = Class.forName("android.view.WindowManagerGlobal")
        val instance = windowManagerGlobalClass.getMethod("getInstance").invoke(null)
        val viewsField = windowManagerGlobalClass.getDeclaredField("mViews").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val rootViews = (viewsField.get(instance) as List<View>).filter { it.width > 0 && it.height > 0 }
        val base = rootViews.first()
        val bitmap = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        for (view in rootViews) {
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            canvas.save()
            canvas.translate(location[0].toFloat(), location[1].toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        bitmap.recycle()
    }
}
