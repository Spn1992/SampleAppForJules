package com.mysmsapp.privatesms.feature.backup.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.common.ClipboardClearScheduler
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
        val key = "AAAA-BBBB-CCCC-DDDD"
        val scheduler = RecordingClipboardClearScheduler()

        val copied =
            copySensitiveTextToClipboard(
                context = context,
                label = "Backup recovery key",
                text = key,
                clearScheduler = scheduler,
            )

        assertTrue(copied)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals(key, clip!!.getItemAt(0).text.toString())
        assertTrue(
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
        assertEquals(
            RECOVERY_KEY_CLIPBOARD_AUTO_CLEAR_SECONDS * 1_000L,
            scheduler.lastDelayMs,
        )
    }

    @Test
    fun copySensitiveTextToClipboard_clearsClipboardWhenAutoClearFires() {
        val context = RuntimeEnvironment.getApplication()
        val key = "EEEE-FFFF-1111-2222"
        val scheduler = RecordingClipboardClearScheduler()

        val copied =
            copySensitiveTextToClipboard(
                context = context,
                label = "Backup recovery key",
                text = key,
                clearScheduler = scheduler,
            )

        assertTrue(copied)
        assertNotNull(scheduler.scheduledAction)
        scheduler.runScheduled()

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val remainingText =
            clipboard.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertTrue(remainingText.isNullOrEmpty())
    }

    @Test
    fun copySensitiveTextToClipboard_doesNotClearClipboardIfOverwrittenBeforeTimer() {
        val context = RuntimeEnvironment.getApplication()
        val key = "3333-4444-5555-6666"
        val scheduler = RecordingClipboardClearScheduler()

        copySensitiveTextToClipboard(
            context = context,
            label = "Backup recovery key",
            text = key,
            clearScheduler = scheduler,
        )

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Other", "unrelated-clipboard-value"))
        scheduler.runScheduled()

        assertEquals(
            "unrelated-clipboard-value",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }

    @Test
    fun recoveryKeyDialog_copyButtonCopiesKeyAndDisablesPlainTextSelection() {
        val context = RuntimeEnvironment.getApplication()
        val key = "TEST-1111-TEST-2222"

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showRecoveryKeyDialog = true,
                            printableRecoveryKey = key,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("recovery_key_value")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CopyText))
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

    private class RecordingClipboardClearScheduler : ClipboardClearScheduler {
        var lastDelayMs: Long? = null
        var scheduledAction: (() -> Unit)? = null

        override fun schedule(
            delayMillis: Long,
            action: () -> Unit,
        ) {
            lastDelayMs = delayMillis
            scheduledAction = action
        }

        fun runScheduled() {
            val action = scheduledAction
            scheduledAction = null
            assertNotNull(action)
            action!!.invoke()
        }
    }
}
