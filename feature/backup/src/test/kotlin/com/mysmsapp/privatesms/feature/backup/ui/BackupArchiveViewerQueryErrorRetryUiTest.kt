package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupArchiveViewerQueryErrorRetryUiTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun backupSettingsScreen_wiresArchiveViewerRetryAndBackButtonsAndKeepsFlagSecureActive() {
        var retryCalls = 0
        var closeCalls = 0
        var viewerState by mutableStateOf<BackupArchiveViewerUiState?>(
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                isIndexing = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(archiveViewer = viewerState),
                    onRetryArchiveViewer = {
                        retryCalls++
                        viewerState = viewerState?.clearingError()
                    },
                    onCloseArchiveViewer = {
                        closeCalls++
                        viewerState = null
                    },
                )
            }
        }

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.LOADING).assertIsDisplayed()
        assertFlagSecureActive()

        composeRule.runOnIdle {
            viewerState =
                BackupArchiveViewerUiState(
                    archiveDisplayName = "backup-2026.psmsbak",
                    errorMessage = "Could not open this backup archive for viewing.",
                )
        }
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.ERROR_BANNER).assertIsDisplayed()
        assertFlagSecureActive()

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.ERROR_RETRY_BTN).assertIsDisplayed().performClick()
        assertEquals(1, retryCalls)
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.ERROR_BANNER).assertDoesNotExist()
        assertFlagSecureActive()

        composeRule.runOnIdle {
            viewerState =
                BackupArchiveViewerUiState(
                    archiveDisplayName = "backup-2026.psmsbak",
                    errorMessage = "Could not open this backup archive for viewing.",
                )
        }
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.ERROR_BACK_BTN).assertIsDisplayed().performClick()
        assertEquals(1, closeCalls)
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.SCREEN).assertDoesNotExist()
    }

    private fun assertFlagSecureActive() {
        val flags = composeRule.activity.window.attributes.flags
        assertTrue(
            "FLAG_SECURE must stay active in archive viewer loading and error states",
            (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )
    }
}
