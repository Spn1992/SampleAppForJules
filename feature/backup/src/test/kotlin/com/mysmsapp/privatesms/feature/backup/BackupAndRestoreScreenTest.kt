package com.mysmsapp.privatesms.feature.backup

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.feature.backup.ui.BackupAndRestoreScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupAndRestoreUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupAndRestoreScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupAndRestoreScreen_displaysKdfConsentSheet_enforces48dpTargets_hidesDriveInOffline_andCapturesScreenshots() {
        var uiState by mutableStateOf(
            BackupAndRestoreUiState.previewMockupState(
                showLowMemorySheet = true,
                isDriveSupportedInFlavor = false,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BackupAndRestoreScreen(
                    state = uiState,
                    onRetryLowMemoryArgon2id = {
                        uiState =
                            uiState.copy(
                                activeKdfAlgorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                                activeArgon2MemoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                                lowMemoryKdfPrompt = null,
                                statusAnnouncement = "Retried backup with 16 MiB Argon2id",
                            )
                    },
                    onConsentPbkdf2Once = {
                        uiState =
                            uiState.copy(
                                activeKdfAlgorithm = Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256,
                                lowMemoryKdfPrompt = null,
                                statusAnnouncement = "Completed one-time PBKDF2 backup",
                            )
                    },
                    onCancelLowMemoryBackup = {
                        uiState = uiState.copy(lowMemoryKdfPrompt = null)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Background screen elements
        composeRule.onNodeWithText("Backup & Restore").assertIsDisplayed()
        composeRule.onNodeWithText("Offline Private").assertIsDisplayed()
        composeRule.onNodeWithText("Local SAF Folder").assertIsDisplayed()
        composeRule.onNodeWithText("Argon2id (64 MiB)").assertIsDisplayed()
        composeRule.onNodeWithText("SD Card / SMSBackups").assertIsDisplayed()
        composeRule.onNodeWithText("Keep last 3 verified snapshots").assertIsDisplayed()
        composeRule.onNodeWithText("Recent Verified Snapshots").assertIsDisplayed()
        composeRule.onNodeWithText("backup-2026-12-05.psmsbak · 3.5 MB · Verified").assertIsDisplayed()
        composeRule.onNodeWithText("backup-2026-11-28.psmsbak · 3.4 MB · Verified").assertIsDisplayed()
        composeRule.onNodeWithText("Previous backups stay intact until verification completes").assertIsDisplayed()

        // Google Drive controls strictly hidden in offline flavor
        composeRule.onNodeWithTag("google_drive_backup_card").assertDoesNotExist()

        // Low-memory KDF consent sheet elements & 48dp minimum touch targets
        composeRule.onNodeWithText("Low memory for 64 MiB Argon2id").assertIsDisplayed()
        composeRule
            .onNodeWithTag("retry_16mib_argon2id_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("consent_pbkdf2_once_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("cancel_low_memory_backup_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("backup_restore_back_btn")
            .assertHeightIsAtLeast(48.dp)

        // Capture screenshot matching approved Stitch mockup
        val sheetScreenshot = File("/tmp/backup_and_restore_kdf_sheet.png")
        saveRootScreenshot(sheetScreenshot)
        assertTrue("KDF consent sheet screenshot must be non-empty", sheetScreenshot.length() > 1024)

        // User taps 16 MiB Argon2id retry -> sheet dismisses and KDF badge updates
        composeRule.onNodeWithTag("retry_16mib_argon2id_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("low_memory_kdf_sheet").assertDoesNotExist()
        composeRule.onNodeWithText("Argon2id (16 MiB)").assertIsDisplayed()

        val mainScreenshot = File("/tmp/backup_and_restore_screen.png")
        saveRootScreenshot(mainScreenshot)
        assertTrue("Main Backup & Restore screenshot must be non-empty", mainScreenshot.length() > 1024)
    }

    @Test
    fun backupAndRestoreScreen_showsPbkdf2BadgeAfterOneTimeConsent_andShowsDriveInStandardFlavor() {
        var uiState by mutableStateOf(
            BackupAndRestoreUiState.previewMockupState(
                showLowMemorySheet = true,
                isDriveSupportedInFlavor = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BackupAndRestoreScreen(
                    state = uiState,
                    onConsentPbkdf2Once = {
                        uiState =
                            uiState.copy(
                                activeKdfAlgorithm = Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256,
                                lowMemoryKdfPrompt = null,
                            )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("consent_pbkdf2_once_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("PBKDF2 (600k)").assertIsDisplayed()
        composeRule.onNodeWithTag("google_drive_backup_card").assertIsDisplayed()
    }

    private fun saveRootScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
