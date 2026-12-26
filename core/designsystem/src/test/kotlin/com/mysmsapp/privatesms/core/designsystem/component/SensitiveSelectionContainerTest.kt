package com.mysmsapp.privatesms.core.designsystem.component

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SensitiveSelectionContainerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sensitiveSelectionClipboard_delegatesReadNativeNullAndIgnoresBlankOrNonTextItems() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val systemClipboard = context.getSystemService(ClipboardManager::class.java)
            val existingEntry = ClipEntry(ClipData.newPlainText("existing", "Existing"))
            val baseSetCalls = mutableListOf<ClipEntry?>()
            val interceptedCopies = mutableListOf<String>()
            val baseClipboard =
                object : Clipboard {
                    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                    override val nativeClipboard: ClipboardManager = systemClipboard

                    override suspend fun getClipEntry(): ClipEntry? = existingEntry

                    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                        baseSetCalls.add(clipEntry)
                    }
                }

            val adapter =
                SensitiveSelectionClipboard(
                    baseClipboard = baseClipboard,
                    onCopySelectedText = { interceptedCopies.add(it) },
                )

            @Suppress("DEPRECATION")
            assertEquals(systemClipboard, adapter.nativeClipboard)
            assertEquals(existingEntry, adapter.getClipEntry())

            adapter.setClipEntry(null)
            assertEquals(1, baseSetCalls.size)
            assertNull(baseSetCalls[0])
            assertTrue(interceptedCopies.isEmpty())

            adapter.setClipEntry(ClipEntry(ClipData.newPlainText("empty", "")))
            adapter.setClipEntry(ClipEntry(ClipData.newPlainText("blank", "   \n\t  ")))
            adapter.setClipEntry(
                ClipEntry(
                    ClipData("null-item", arrayOf("text/plain"), ClipData.Item(null as CharSequence?)),
                ),
            )
            adapter.setClipEntry(
                ClipEntry(
                    ClipData("uri-only", arrayOf("text/uri-list"), ClipData.Item(Uri.parse("content://example/1"))),
                ),
            )
            assertEquals("Blank or non-text ClipEntry must not reach base clipboard", 1, baseSetCalls.size)
            assertTrue("Blank or non-text ClipEntry must not trigger sensitive copy", interceptedCopies.isEmpty())

            val multiClip =
                ClipData.newPlainText("multi", "Line1").apply {
                    addItem(ClipData.Item("Line2"))
                }
            adapter.setClipEntry(ClipEntry(multiClip))
            assertEquals("Sensitive text must not call base clipboard directly", 1, baseSetCalls.size)
            assertEquals(listOf("Line1\nLine2"), interceptedCopies)
        }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun sensitiveSelectionContainer_whenSensitiveTrue_routesSelectionCopyThroughSensitiveCopierAndAutoClears() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        val results = mutableListOf<ClipboardCopyResult>()

        composeRule.setContent {
            MySmsTheme {
                SensitiveSelectionContainer(
                    isSensitive = true,
                    autoClearDelaySeconds = 45,
                    onSensitiveCopy = { results.add(it) },
                    modifier = Modifier.testTag("sensitive_container"),
                ) {
                    Text(
                        text = "Code482910",
                        modifier = Modifier.testTag("selectable_text"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("selectable_text").performMouseInput { doubleClick(center) }
        composeRule.waitForIdle()
        triggerCopyShortcut("sensitive_container")

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("Code482910", clip?.getItemAt(0)?.text?.toString())
        assertTrue(
            "Sensitive selection copy must set EXTRA_IS_SENSITIVE on API 33+",
            clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
        assertEquals(listOf(ClipboardCopyResult.Copied), results)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(44))
        assertEquals(
            "Code482910",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertFalse("Clipboard must auto-clear after configured delay", clipboard.hasPrimaryClip())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun sensitiveSelectionContainer_whenSensitiveFalse_preservesStandardClipboardBehavior() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        var sensitiveCallbackInvoked = false

        composeRule.setContent {
            MySmsTheme {
                SensitiveSelectionContainer(
                    isSensitive = false,
                    autoClearDelaySeconds = 30,
                    onSensitiveCopy = { sensitiveCallbackInvoked = true },
                    modifier = Modifier.testTag("non_sensitive_container"),
                ) {
                    Text(
                        text = "HelloWorld",
                        modifier = Modifier.testTag("selectable_text"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("selectable_text").performMouseInput { doubleClick(center) }
        composeRule.waitForIdle()
        triggerCopyShortcut("non_sensitive_container")

        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertEquals("HelloWorld", clip?.getItemAt(0)?.text?.toString())
        assertFalse(
            "Non-sensitive selection copy must not set EXTRA_IS_SENSITIVE",
            clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
        assertFalse(sensitiveCallbackInvoked)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertEquals(
            "Non-sensitive selection copy must not be auto-cleared",
            "HelloWorld",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }

    @OptIn(ExperimentalTestApi::class)
    private fun triggerCopyShortcut(containerTag: String) {
        composeRule.onNodeWithTag(containerTag).performKeyInput {
            keyDown(Key.CtrlLeft)
            keyDown(Key.C)
            keyUp(Key.CtrlLeft)
            keyUp(Key.C)
        }
        composeRule.waitForIdle()
    }
}
