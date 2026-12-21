package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrashUndoSnackbarTest {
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
    fun `trash undo snackbar displays Moved to Recycle Bin and invokes restore with moved IDs on Undo tap`() {
        val restoredBatches = mutableListOf<List<Long>>()
        val movedIds = listOf(101L, 102L)

        composeRule.setContent {
            MySmsTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                Scaffold(
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                ) { padding ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(padding),
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val result =
                                        snackbarHostState.showSnackbar(
                                            message = "Moved to Recycle Bin",
                                            actionLabel = "Undo",
                                            duration = SnackbarDuration.Long,
                                        )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        restoredBatches += movedIds
                                    }
                                }
                            },
                        ) {
                            Text("Trigger Trash")
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Trigger Trash").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(101L, 102L)), restoredBatches)
    }

    @Test
    fun `TrashUndoCoordinator restores moved IDs on Undo and retries on failure`() {
        val restoredBatches = mutableListOf<List<Long>>()
        var attempts = 0

        composeRule.setContent {
            MySmsTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                val coordinator =
                    remember(snackbarHostState, scope) {
                        TrashUndoCoordinator(
                            snackbarHostState = snackbarHostState,
                            scope = scope,
                            messages =
                                TrashUndoMessages(
                                    movedToRecycleBin = "Moved to Recycle Bin",
                                    undoAction = "Undo",
                                    restoreFailed = "Could not restore from Recycle Bin.",
                                    retryAction = "Retry",
                                ),
                            restoreTrashedMetaIds = { ids ->
                                attempts += 1
                                restoredBatches += ids
                                attempts >= 2
                            },
                            dismissMode = TrashUndoDismissMode.DISMISS_IMMEDIATELY,
                            ioDispatcher = Dispatchers.Unconfined,
                        )
                    }
                Scaffold(
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                ) { padding ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(padding),
                    ) {
                        Button(onClick = { coordinator.showTrashUndoSnackbar(listOf(201L, 202L)) }) {
                            Text("Coordinator Trash")
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Coordinator Trash").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Could not restore from Recycle Bin.").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(201L, 202L), listOf(201L, 202L)), restoredBatches)
    }
}
