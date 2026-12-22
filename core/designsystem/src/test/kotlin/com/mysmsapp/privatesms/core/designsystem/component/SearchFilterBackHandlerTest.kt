package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SearchFilterBackHandlerTest {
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

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun whenQueryAndFiltersActive_clearsQueryFirstThenFiltersThenDelegatesToParent() {
        var hasQuery by mutableStateOf(true)
        var hasFilters by mutableStateOf(true)
        val clearQueryCount = AtomicInteger(0)
        val clearFiltersCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                SearchFilterBackHandler(
                    hasActiveQuery = hasQuery,
                    hasActiveFilters = hasFilters,
                    onClearQuery = {
                        clearQueryCount.incrementAndGet()
                        hasQuery = false
                    },
                    onClearFilters = {
                        clearFiltersCount.incrementAndGet()
                        hasFilters = false
                    },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertFalse(hasQuery)
        assertTrue(hasFilters)
        assertEquals(1, clearQueryCount.get())
        assertEquals(0, clearFiltersCount.get())
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertFalse(hasQuery)
        assertFalse(hasFilters)
        assertEquals(1, clearQueryCount.get())
        assertEquals(1, clearFiltersCount.get())
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, clearQueryCount.get())
        assertEquals(1, clearFiltersCount.get())
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun whenOnlyFiltersActive_clearsFiltersThenDelegatesToParent() {
        var hasFilters by mutableStateOf(true)
        val clearQueryCount = AtomicInteger(0)
        val clearFiltersCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                SearchFilterBackHandler(
                    hasActiveQuery = false,
                    hasActiveFilters = hasFilters,
                    onClearQuery = { clearQueryCount.incrementAndGet() },
                    onClearFilters = {
                        clearFiltersCount.incrementAndGet()
                        hasFilters = false
                    },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertFalse(hasFilters)
        assertEquals(0, clearQueryCount.get())
        assertEquals(1, clearFiltersCount.get())
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun whenNeitherQueryNorFiltersActive_delegatesImmediatelyToParent() {
        val clearQueryCount = AtomicInteger(0)
        val clearFiltersCount = AtomicInteger(0)
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                SearchFilterBackHandler(
                    hasActiveQuery = false,
                    hasActiveFilters = false,
                    onClearQuery = { clearQueryCount.incrementAndGet() },
                    onClearFilters = { clearFiltersCount.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(0, clearQueryCount.get())
        assertEquals(0, clearFiltersCount.get())
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun childBackHandlerComposedAfterSearchFilterBackHandler_takesPrecedence() {
        var sheetOpen by mutableStateOf(true)
        var hasQuery by mutableStateOf(true)
        val clearQueryCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                SearchFilterBackHandler(
                    hasActiveQuery = hasQuery,
                    hasActiveFilters = false,
                    onClearQuery = {
                        clearQueryCount.incrementAndGet()
                        hasQuery = false
                    },
                    onClearFilters = {},
                )
                if (sheetOpen) {
                    BackHandler { sheetOpen = false }
                    Text("Overlay")
                }
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertFalse(sheetOpen)
        assertTrue(hasQuery)
        assertEquals(0, clearQueryCount.get())

        triggerSystemBack()
        assertFalse(hasQuery)
        assertEquals(1, clearQueryCount.get())
    }
}
