package com.mysmsapp.privatesms

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

private val CONVERSATION_DOCUMENT_MIME_TYPES =
    arrayOf("audio/*", "text/x-vcard", "text/vcard", "application/pdf")

@Immutable
internal data class ConversationAttachmentLaunchers(
    val launchVisualMediaPicker: () -> Unit,
    val launchDocumentPicker: () -> Unit,
)

/**
 * Registers shared `PickVisualMedia` (`ImageAndVideo`) and `OpenDocument` launchers for
 * conversation screens in both [MainActivity] and [BubbleConversationActivity], taking best-effort
 * persistable read grants before forwarding any non-null picked [Uri] to [onAddAttachment].
 */
@Composable
internal fun rememberConversationAttachmentLaunchers(onAddAttachment: (Uri) -> Unit): ConversationAttachmentLaunchers {
    val context = LocalContext.current
    val currentOnAddAttachment by rememberUpdatedState(onAddAttachment)
    val visualMediaLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
            if (uri != null) {
                takePersistableReadGrants(context.contentResolver, listOf(uri.toString()))
                currentOnAddAttachment(uri)
            }
        }
    val documentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                takePersistableReadGrants(context.contentResolver, listOf(uri.toString()))
                currentOnAddAttachment(uri)
            }
        }
    val launchVisualMediaPicker =
        remember(visualMediaLauncher) {
            {
                visualMediaLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                )
            }
        }
    val launchDocumentPicker =
        remember(documentLauncher) {
            {
                documentLauncher.launch(CONVERSATION_DOCUMENT_MIME_TYPES)
            }
        }
    return remember(launchVisualMediaPicker, launchDocumentPicker) {
        ConversationAttachmentLaunchers(
            launchVisualMediaPicker = launchVisualMediaPicker,
            launchDocumentPicker = launchDocumentPicker,
        )
    }
}
