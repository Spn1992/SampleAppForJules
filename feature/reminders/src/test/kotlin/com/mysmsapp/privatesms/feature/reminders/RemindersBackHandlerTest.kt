package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
class RemindersBackHandlerTest {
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
    fun systemBack_clearsSearchQueryFirstThenCategoryFilterThenDelegatesToParent() {
        var uiState by mutableStateOf(
            RemindersUiState(
                isLoading = false,
                searchQuery = "electricity",
            ),
        )
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                RemindersScreen(
                    state = uiState,
                    onSearchQueryChange = { uiState = uiState.copy(searchQuery = it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminders_filter_${ReminderFilterCategory.BILLS.name}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminders_filter_${ReminderFilterCategory.BILLS.name}").assertIsSelected()

        triggerSystemBack()
        assertEquals("", uiState.searchQuery)
        composeRule.onNodeWithTag("reminders_filter_${ReminderFilterCategory.BILLS.name}").assertIsSelected()
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        composeRule.onNodeWithTag("reminders_filter_${ReminderFilterCategory.ALL.name}").assertIsSelected()
        assertEquals(0, parentBackCount.get())

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }

    @Test
    fun systemBack_whenDefaultState_delegatesImmediatelyToParent() {
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                RemindersScreen(
                    state = RemindersUiState(isLoading = false),
                )
            }
        }
        composeRule.waitForIdle()

        triggerSystemBack()
        assertEquals(1, parentBackCount.get())
    }
}
