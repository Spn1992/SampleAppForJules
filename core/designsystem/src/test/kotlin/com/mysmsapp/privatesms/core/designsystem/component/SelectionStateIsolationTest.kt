package com.mysmsapp.privatesms.core.designsystem.component

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelectionStateIsolationTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val componentName = ComponentName(appContext, ComponentActivity::class.java)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(componentName.className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun togglingOneRow_recomposesOnlyToggledRowAndSkipsUnselectedRows() {
        val keys = listOf("a", "b", "c")
        val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()

        composeRule.setContent {
            MySmsTheme {
                val selectedState = remember { mutableStateOf(setOf("a")) }
                val selectionState = rememberSelectionStateHolder(selectedState)
                val onToggle =
                    remember(selectedState) {
                        { key: String ->
                            val current = selectedState.value
                            selectedState.value = if (key in current) current - key else current + key
                        }
                    }

                LazyColumn {
                    items(keys, key = { it }) { itemKey ->
                        IsolatedTestRow(
                            itemKey = itemKey,
                            selectionState = selectionState,
                            onToggle = onToggle,
                            rowCompositions = rowCompositions,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val beforeA = rowCompositions["a"]?.get() ?: 0
        val beforeB = rowCompositions["b"]?.get() ?: 0
        val beforeC = rowCompositions["c"]?.get() ?: 0

        composeRule.onNodeWithTag("isolated_row_b").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected row 'a' must skip recomposition", beforeA, rowCompositions["a"]?.get() ?: 0)
        assertEquals("Toggled row 'b' must recompose once", beforeB + 1, rowCompositions["b"]?.get() ?: 0)
        assertEquals("Unselected row 'c' must skip recomposition", beforeC, rowCompositions["c"]?.get() ?: 0)

        composeRule.onNodeWithTag("isolated_row_b").performClick()
        composeRule.waitForIdle()

        assertEquals("Row 'a' must skip on deselect", beforeA, rowCompositions["a"]?.get() ?: 0)
        assertEquals("Deselected row 'b' must recompose once", beforeB + 2, rowCompositions["b"]?.get() ?: 0)
        assertEquals("Row 'c' must skip on deselect", beforeC, rowCompositions["c"]?.get() ?: 0)
    }

    @Composable
    private fun IsolatedTestRow(
        itemKey: String,
        selectionState: SelectionStateHolder<String>,
        onToggle: (String) -> Unit,
        rowCompositions: ConcurrentHashMap<String, AtomicInteger>,
    ) {
        val isSelected = selectionState.isSelected(itemKey)
        val onClick = remember(itemKey, onToggle) { { onToggle(itemKey) } }
        rowCompositions.computeIfAbsent(itemKey) { AtomicInteger(0) }.incrementAndGet()
        Text(
            text = "$itemKey:$isSelected",
            modifier =
                Modifier
                    .clickable(onClick = onClick)
                    .testTag("isolated_row_$itemKey"),
        )
    }
}
