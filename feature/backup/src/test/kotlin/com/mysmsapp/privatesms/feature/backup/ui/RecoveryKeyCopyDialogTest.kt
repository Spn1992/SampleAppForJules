package com.mysmsapp.privatesms.feature.backup.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryKeyCopyDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun copySensitiveTextToClipboard_copiesTextAndMarksSensitiveOnApi33Plus() {
        val context = RuntimeEnvironment.getApplication()
        val key = "ABCD-EFGH-IJKL-MNOP-QRST-UVWX-YZ23-4567"

        val copied = copySensitiveTextToClipboard(context, "Backup recovery key", key)

        assertTrue(copied)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals(key, clip!!.getItemAt(0).text.toString())
        assertTrue(
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
    }

    @Test
    fun recoveryKeyDialog_copyButtonCopiesKeyAndShowsConfirmationFeedback() {
        val context = RuntimeEnvironment.getApplication()
        val key = "K7M9-P4Q2-W8X3-R5T6-Y2N4-B6V8-C3D5-F7G9"

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState.previewMockupState().copy(
                            showRecoveryKeyDialog = true,
                            printableRecoveryKey = key,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recovery_key_value").assertIsDisplayed()
        composeRule.onNodeWithTag("copy_recovery_key_btn").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("recovery_key_copied_feedback").assertIsDisplayed()

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals(key, clip!!.getItemAt(0).text.toString())
        assertTrue(
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
    }
}
