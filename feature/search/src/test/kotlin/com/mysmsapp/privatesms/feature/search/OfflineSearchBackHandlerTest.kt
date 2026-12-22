package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
class OfflineSearchBackHandlerTest {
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
    fun systemBack_clearsQueryFirstThenFiltersThenExits() {
        var query by mutableStateOf("invoice")
        var filters by mutableStateOf(
            SearchFilterCriteria(
                unreadOnly = true,
                starredOnly = true,
            ),
        )
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                OfflineSearchTab(
                    results = emptyList(),
                    query = query,
                    onQueryChange = { query = it },
                    onOpenConversation = {},
                    filters = filters,
                    onClearQuery = { query = "" },
                    onClearFilters = { filters = SearchFilterCriteria() },
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals("", query)
        assertTrue(filters.hasActiveFilters)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertFalse(filters.hasActiveFilters)
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBack_whenNeitherQueryNorFiltersActive_exitsImmediately() {
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = SearchFilterCriteria(),
                    onClearFilters = {},
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }
}
