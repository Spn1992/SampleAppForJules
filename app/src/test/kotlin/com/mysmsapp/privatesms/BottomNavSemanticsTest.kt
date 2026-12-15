package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class BottomNavSemanticsTest {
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
    fun primaryBottomNavBar_exposesTabRoleSelectedStateAndSingleLabelPerTab() {
        composeRule.setContent {
            var activeTab by remember { mutableStateOf(PrimaryBottomNavTab.MESSAGES) }
            MySmsTheme {
                MySmsBottomNavBar(
                    selectedTab = activeTab,
                    onSelectTab = { activeTab = it },
                )
            }
        }
        composeRule.waitForIdle()

        val selectableGroups =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
                ).fetchSemanticsNodes()
        assertTrue("Bottom nav bar must expose SelectableGroup", selectableGroups.isNotEmpty())

        PrimaryBottomNavTab.entries.forEach { tab ->
            val tabNode = composeRule.onNodeWithTag("nav_tab_${tab.name}")
            tabNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            val semantics = tabNode.fetchSemanticsNode()
            val labels = semantics.config[SemanticsProperties.Text].map { it.text }
            assertEquals(listOf(tab.label), labels)
            assertNull(semantics.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null })
        }

        composeRule.onNodeWithTag("nav_tab_MESSAGES").assertIsSelected()
        composeRule.onNodeWithTag("nav_tab_REMINDERS").assertIsNotSelected()

        composeRule.onNodeWithTag("nav_tab_REMINDERS").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_REMINDERS").assertIsSelected()
        composeRule.onNodeWithTag("nav_tab_MESSAGES").assertIsNotSelected()
    }
}
