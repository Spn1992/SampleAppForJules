package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MainWorkspaceBackNavigationTest {
    // Application release manifests exclude compose-ui-test-manifest; register ComponentActivity
    // before createComposeRule() launches it in StandardRelease/OfflineRelease Robolectric tests.
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `system Back from secondary tabs returns to Messages while Messages does not intercept`() {
        var activeSection by mutableStateOf(PrimarySectionTab.REMINDERS)
        val selectedSections = mutableListOf<PrimarySectionTab>()
        var fallbackInvokedCount = 0
        val backDispatcher = NavigationEventDispatcher { fallbackInvokedCount += 1 }
        val backInput = DirectNavigationEventInput().also { backDispatcher.addInput(it) }
        val owner =
            object : NavigationEventDispatcherOwner {
                override val navigationEventDispatcher: NavigationEventDispatcher = backDispatcher
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                MySmsTheme {
                    MainWorkspaceShell(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                        activeSection = activeSection,
                        onSelectSection = { target ->
                            selectedSections += target
                            activeSection = target
                        },
                        visibleInboxMessagesFlow = flowOf(emptyList()),
                        financeContent = { Text("Finance Tab") },
                        remindersContent = { Text("Reminders Tab") },
                        onOpenSettingsClick = {},
                    )
                }
            }
        }

        for (secondaryTab in listOf(PrimarySectionTab.REMINDERS, PrimarySectionTab.FINANCE, PrimarySectionTab.SEARCH)) {
            selectedSections.clear()
            composeRule.runOnIdle { activeSection = secondaryTab }
            composeRule.waitForIdle()

            composeRule.runOnIdle { backInput.backCompleted() }
            composeRule.waitForIdle()

            assertEquals(
                "Back from $secondaryTab should return to MESSAGES",
                listOf(PrimarySectionTab.MESSAGES),
                selectedSections,
            )
            assertEquals(PrimarySectionTab.MESSAGES, activeSection)
            assertEquals("Back from $secondaryTab must not fall through to app exit", 0, fallbackInvokedCount)
        }

        selectedSections.clear()
        composeRule.runOnIdle { backInput.backCompleted() }
        composeRule.waitForIdle()

        assertTrue("Back on MESSAGES must not invoke onSelectSection", selectedSections.isEmpty())
        assertEquals("Back on MESSAGES should propagate to system exit fallback", 1, fallbackInvokedCount)
    }

    @Test
    fun `child BackHandler inside secondary tab intercepts Back before MainWorkspaceShell`() {
        var activeSection by mutableStateOf(PrimarySectionTab.FINANCE)
        var childIntercepted by mutableStateOf(false)
        var fallbackInvoked = false
        val selectedSections = mutableListOf<PrimarySectionTab>()
        val backDispatcher = NavigationEventDispatcher { fallbackInvoked = true }
        val backInput = DirectNavigationEventInput().also { backDispatcher.addInput(it) }
        val owner =
            object : NavigationEventDispatcherOwner {
                override val navigationEventDispatcher: NavigationEventDispatcher = backDispatcher
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                MySmsTheme {
                    MainWorkspaceShell(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                        activeSection = activeSection,
                        onSelectSection = { target ->
                            selectedSections += target
                            activeSection = target
                        },
                        visibleInboxMessagesFlow = flowOf(emptyList()),
                        financeContent = {
                            BackHandler(enabled = !childIntercepted) {
                                childIntercepted = true
                            }
                            Text("Finance Tab With Child Handler")
                        },
                        remindersContent = { Text("Reminders Tab") },
                        onOpenSettingsClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { backInput.backCompleted() }
        composeRule.waitForIdle()

        assertTrue("Child BackHandler should intercept first via LIFO dispatch", childIntercepted)
        assertTrue("MainWorkspaceShell should not switch tab while child BackHandler is active", selectedSections.isEmpty())
        assertEquals(PrimarySectionTab.FINANCE, activeSection)
        assertFalse(fallbackInvoked)

        composeRule.runOnIdle { backInput.backCompleted() }
        composeRule.waitForIdle()

        assertEquals(listOf(PrimarySectionTab.MESSAGES), selectedSections)
        assertEquals(PrimarySectionTab.MESSAGES, activeSection)
        assertFalse(fallbackInvoked)
    }
}
