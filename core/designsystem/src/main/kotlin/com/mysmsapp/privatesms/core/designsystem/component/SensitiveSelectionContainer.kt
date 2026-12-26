package com.mysmsapp.privatesms.core.designsystem.component

import android.content.ClipboardManager
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier

const val DEFAULT_SENSITIVE_SELECTION_AUTO_CLEAR_SECONDS = 60

/**
 * Wraps [SelectionContainer] and, when [isSensitive] is true, overrides [LocalClipboard] so
 * text copied via the system selection toolbar or keyboard shortcuts is routed through
 * [SensitiveClipboardCopier] with `ClipDescription.EXTRA_IS_SENSITIVE` (Android 13+) and
 * delayed auto-clear.
 *
 * When [isSensitive] is false, delegates directly to [SelectionContainer] without overriding
 * [LocalClipboard], preserving standard clipboard behavior.
 */
@Composable
fun SensitiveSelectionContainer(
    isSensitive: Boolean,
    modifier: Modifier = Modifier,
    autoClearDelaySeconds: Int = DEFAULT_SENSITIVE_SELECTION_AUTO_CLEAR_SECONDS,
    clipLabel: String = SensitiveClipboardCopier.OTP_CLIP_LABEL,
    onCopyText: ((String) -> ClipboardCopyResult)? = null,
    onSensitiveCopy: ((ClipboardCopyResult) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (!isSensitive) {
        SelectionContainer(
            modifier = modifier,
            content = content,
        )
        return
    }

    val context = LocalContext.current
    val baseClipboard = LocalClipboard.current
    val currentAutoClearDelaySeconds by rememberUpdatedState(autoClearDelaySeconds)
    val currentClipLabel by rememberUpdatedState(clipLabel)
    val currentOnCopyText by rememberUpdatedState(onCopyText)
    val currentOnSensitiveCopy by rememberUpdatedState(onSensitiveCopy)

    val sensitiveClipboard =
        remember(baseClipboard, context) {
            SensitiveSelectionClipboard(
                baseClipboard = baseClipboard,
                onCopySelectedText = { selectedText ->
                    val customCopier = currentOnCopyText
                    val result =
                        if (customCopier != null) {
                            customCopier(selectedText)
                        } else {
                            SensitiveClipboardCopier.copyTextWithResult(
                                context = context,
                                label = currentClipLabel,
                                text = selectedText,
                                isSensitive = true,
                                autoClearDelaySeconds = currentAutoClearDelaySeconds.coerceAtLeast(0),
                            )
                        }
                    currentOnSensitiveCopy?.invoke(result)
                },
            )
        }

    CompositionLocalProvider(LocalClipboard provides sensitiveClipboard) {
        SelectionContainer(
            modifier = modifier,
            content = content,
        )
    }
}

/**
 * [Clipboard] adapter that intercepts [setClipEntry] writes from [SelectionContainer] and routes
 * extracted plain text through [onCopySelectedText] without writing plaintext directly to
 * [baseClipboard].
 */
class SensitiveSelectionClipboard(
    private val baseClipboard: Clipboard,
    private val onCopySelectedText: (String) -> Unit,
) : Clipboard {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val nativeClipboard: ClipboardManager
        get() = baseClipboard.nativeClipboard

    override suspend fun getClipEntry(): ClipEntry? = baseClipboard.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (clipEntry == null) {
            baseClipboard.setClipEntry(null)
            return
        }
        val extractedText = extractPlainTextOrNull(clipEntry) ?: return
        if (extractedText.isNotBlank()) {
            onCopySelectedText(extractedText)
        }
    }

    private fun extractPlainTextOrNull(clipEntry: ClipEntry): String? =
        try {
            val clipData = clipEntry.clipData
            buildString {
                for (index in 0 until clipData.itemCount) {
                    val itemText =
                        clipData
                            .getItemAt(index)
                            ?.text
                            ?.toString()
                            .orEmpty()
                    if (itemText.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append(itemText)
                    }
                }
            }
        } catch (_: RuntimeException) {
            null
        }
}
