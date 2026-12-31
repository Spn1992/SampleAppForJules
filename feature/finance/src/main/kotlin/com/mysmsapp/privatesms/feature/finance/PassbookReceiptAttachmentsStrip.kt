package com.mysmsapp.privatesms.feature.finance

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveEqualButtonRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto

object PassbookReceiptTestTags {
    const val STRIP = "detail_receipt_attachments_strip"
    const val ADD_PHOTO_BUTTON = "detail_receipt_add_photo_button"
    const val ADD_PDF_BUTTON = "detail_receipt_add_pdf_button"
    const val FEEDBACK_TEXT = "detail_receipt_feedback_text"
    const val DELETE_CONFIRM_DIALOG = "detail_receipt_delete_confirm_dialog"
    const val DELETE_CONFIRM_BUTTON = "detail_receipt_delete_confirm_button"
    const val DELETE_CANCEL_BUTTON = "detail_receipt_delete_cancel_button"
    const val VIEWER_DIALOG = "detail_receipt_viewer_dialog"
    const val VIEWER_CLOSE_BUTTON = "detail_receipt_viewer_close_button"
    const val VIEWER_DELETE_BUTTON = "detail_receipt_viewer_delete_button"
    const val VIEWER_RETRY_BUTTON = "detail_receipt_viewer_retry_button"
    const val VIEWER_IMAGE = "detail_receipt_viewer_image"
    const val VIEWER_ZOOM_CONTROLS = "detail_receipt_viewer_zoom_controls"
    const val VIEWER_ZOOM_OUT = "detail_receipt_viewer_zoom_out"
    const val VIEWER_ZOOM_RESET = "detail_receipt_viewer_zoom_reset"
    const val VIEWER_ZOOM_IN = "detail_receipt_viewer_zoom_in"
    const val VIEWER_ZOOM_LEVEL = "detail_receipt_viewer_zoom_level"
    const val VIEWER_PDF_PAGE = "detail_receipt_viewer_pdf_page"
    const val VIEWER_PDF_PAGE_INDICATOR = "detail_receipt_viewer_pdf_page_indicator"
    const val VIEWER_PDF_PREV = "detail_receipt_viewer_pdf_prev"
    const val VIEWER_PDF_NEXT = "detail_receipt_viewer_pdf_next"
    const val LOCKED_PICKER_FEEDBACK_DISMISS_BUTTON = "passbook_locked_receipt_picker_feedback_dismiss"

    fun chipTag(attachmentId: String): String = "detail_receipt_chip_$attachmentId"

    fun deleteButtonTag(attachmentId: String): String = "detail_receipt_delete_$attachmentId"
}

internal const val RECEIPT_PICKER_LOCKED_FEEDBACK_MESSAGE =
    "Finance Passbook locked while the receipt picker was open. Unlock and select the receipt again."

data class PassbookReceiptPickerGraceCallbacks(
    val onBeforeLaunchPicker: () -> Unit = {},
    val onPickerReturned: () -> Boolean = { true },
)

val LocalPassbookReceiptPickerGraceCallbacks =
    staticCompositionLocalOf<PassbookReceiptPickerGraceCallbacks?> { null }

internal class PassbookReceiptPickerLaunchers(
    val launchPhotoPicker: (String) -> Unit,
    val launchPdfPicker: (String) -> Unit,
    private val unavailableFeedbackProvider: (String) -> String? = { null },
    val clearPickerUnavailableFeedback: () -> Unit = {},
) {
    fun unavailableFeedbackFor(transactionId: String): String? = unavailableFeedbackProvider(transactionId)
}

@Composable
internal fun rememberPassbookReceiptPickerLaunchers(
    context: Context,
    isFinanceLocked: Boolean,
    onAttachReceipt: ((String, String, String, () -> java.io.InputStream?) -> Unit)?,
    onBeforeLaunchPicker: (() -> Unit)? = null,
    onPickerReturned: (() -> Boolean)? = null,
    onPickerBlockedWhileLocked: ((String) -> Unit)? = null,
    onPickerUnavailable: ((transactionId: String, message: String) -> Unit)? = null,
): PassbookReceiptPickerLaunchers {
    val resources = LocalResources.current
    var pendingTransactionId by rememberSaveable { mutableStateOf<String?>(null) }
    var unavailableTransactionId by rememberSaveable { mutableStateOf<String?>(null) }
    var unavailableMessage by rememberSaveable { mutableStateOf<String?>(null) }
    val currentIsFinanceLocked by rememberUpdatedState(isFinanceLocked)
    val currentOnAttachReceipt by rememberUpdatedState(onAttachReceipt)
    val currentOnBeforeLaunch by rememberUpdatedState(onBeforeLaunchPicker)
    val currentOnPickerReturned by rememberUpdatedState(onPickerReturned)
    val currentOnPickerBlockedWhileLocked by rememberUpdatedState(onPickerBlockedWhileLocked)
    val currentOnPickerUnavailable by rememberUpdatedState(onPickerUnavailable)

    fun handlePickerResult(
        uri: Uri?,
        fallback: Pair<String, String>,
    ) {
        val targetTxnId = pendingTransactionId
        pendingTransactionId = null
        val unlockedAfterConsume = currentOnPickerReturned?.invoke() ?: !currentIsFinanceLocked
        val effectivelyLocked = currentIsFinanceLocked || !unlockedAfterConsume
        if (uri == null || targetTxnId == null) {
            return
        }
        if (effectivelyLocked) {
            currentOnPickerBlockedWhileLocked?.invoke(RECEIPT_PICKER_LOCKED_FEEDBACK_MESSAGE)
            return
        }
        dispatchPickedReceiptUri(
            context = context,
            uri = uri,
            transactionId = targetTxnId,
            fallback = fallback,
            onAttachReceipt = currentOnAttachReceipt,
        )
    }

    val pickPhotoLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia(),
        ) { photoUri: Uri? ->
            handlePickerResult(
                uri = photoUri,
                fallback = "receipt.jpg" to PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG,
            )
        }

    val openPdfLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { pdfUri: Uri? ->
            handlePickerResult(
                uri = pdfUri,
                fallback = "receipt.pdf" to PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
            )
        }

    return remember(resources, pickPhotoLauncher, openPdfLauncher) {
        PassbookReceiptPickerLaunchers(
            launchPhotoPicker = { transactionId ->
                if (!currentIsFinanceLocked) {
                    unavailableTransactionId = null
                    unavailableMessage = null
                    pendingTransactionId = transactionId
                    currentOnBeforeLaunch?.invoke()
                    try {
                        pickPhotoLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    } catch (_: ActivityNotFoundException) {
                        pendingTransactionId = null
                        currentOnPickerReturned?.invoke()
                        val message = resources.getString(R.string.passbook_receipt_error_photo_picker_unavailable)
                        unavailableTransactionId = transactionId
                        unavailableMessage = message
                        currentOnPickerUnavailable?.invoke(transactionId, message)
                    }
                }
            },
            launchPdfPicker = { transactionId ->
                if (!currentIsFinanceLocked) {
                    unavailableTransactionId = null
                    unavailableMessage = null
                    pendingTransactionId = transactionId
                    currentOnBeforeLaunch?.invoke()
                    try {
                        openPdfLauncher.launch(arrayOf(PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF))
                    } catch (_: ActivityNotFoundException) {
                        pendingTransactionId = null
                        currentOnPickerReturned?.invoke()
                        val message = resources.getString(R.string.passbook_receipt_error_pdf_picker_unavailable)
                        unavailableTransactionId = transactionId
                        unavailableMessage = message
                        currentOnPickerUnavailable?.invoke(transactionId, message)
                    }
                }
            },
            unavailableFeedbackProvider = { transactionId ->
                if (unavailableTransactionId == transactionId) unavailableMessage else null
            },
            clearPickerUnavailableFeedback = {
                unavailableTransactionId = null
                unavailableMessage = null
            },
        )
    }
}

private fun dispatchPickedReceiptUri(
    context: Context,
    uri: Uri,
    transactionId: String,
    fallback: Pair<String, String>,
    onAttachReceipt: ((String, String, String, () -> java.io.InputStream?) -> Unit)?,
) {
    val (fallbackName, fallbackMime) = fallback
    val resolvedName =
        runCatching {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(0)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
        }.getOrNull() ?: fallbackName
    val resolvedMime =
        runCatching {
            context.contentResolver.getType(uri)
        }.getOrNull() ?: fallbackMime
    val opener: () -> java.io.InputStream? = {
        runCatching {
            context.contentResolver.openInputStream(uri)
        }.getOrNull()
    }
    onAttachReceipt?.invoke(transactionId, resolvedName, resolvedMime, opener)
}

@Suppress("LongMethod")
@Composable
internal fun PassbookReceiptAttachmentsStrip(
    attachments: List<PassbookReceiptAttachment>,
    isAttaching: Boolean,
    feedbackMessage: String?,
    onAddPhotoClick: () -> Unit,
    onAddPdfClick: () -> Unit,
    onPreviewAttachment: (PassbookReceiptAttachment) -> Unit,
    onDeleteAttachment: (String) -> Unit,
    onDismissFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingDeleteAttachment by remember { mutableStateOf<PassbookReceiptAttachment?>(null) }
    val limitReached = attachments.size >= PassbookReceiptVaultCrypto.MAX_RECEIPTS_PER_TRANSACTION

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(PassbookReceiptTestTags.STRIP),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        stringResource(
                            R.string.passbook_receipt_section_title,
                            attachments.size,
                            PassbookReceiptVaultCrypto.MAX_RECEIPTS_PER_TRANSACTION,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                if (isAttaching) {
                    AccessibleProgressIndicator(
                        contentDescription = stringResource(R.string.passbook_receipt_attaching_cd),
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }

            Text(
                text = stringResource(R.string.passbook_receipt_vault_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val labelMaxLines = adaptiveMaxLines()
            val labelOverflow = adaptiveTextOverflow()
            AdaptiveEqualButtonRow(
                firstButton = { buttonModifier, _ ->
                    PrivateSmsOutlinedButton(
                        onClick = onAddPhotoClick,
                        enabled = !isAttaching && !limitReached,
                        modifier =
                            buttonModifier
                                .testTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Image,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.passbook_receipt_add_photo),
                            maxLines = labelMaxLines,
                            overflow = labelOverflow,
                        )
                    }
                },
                secondButton = { buttonModifier, _ ->
                    PrivateSmsOutlinedButton(
                        onClick = onAddPdfClick,
                        enabled = !isAttaching && !limitReached,
                        modifier =
                            buttonModifier
                                .testTag(PassbookReceiptTestTags.ADD_PDF_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PictureAsPdf,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.passbook_receipt_add_pdf),
                            maxLines = labelMaxLines,
                            overflow = labelOverflow,
                        )
                    }
                },
            )

            if (!feedbackMessage.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccessibleInlineStatusText(
                        text = feedbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        liveRegionMode = LiveRegionMode.Polite,
                        modifier =
                            Modifier
                                .weight(1f)
                                .testTag(PassbookReceiptTestTags.FEEDBACK_TEXT),
                    )
                    IconButton(
                        onClick = onDismissFeedback,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.passbook_receipt_dismiss_feedback_cd),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (attachments.isEmpty()) {
                Text(
                    text = stringResource(R.string.passbook_receipt_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    attachments.forEach { attachment ->
                        ReceiptAttachmentChip(
                            attachment = attachment,
                            onPreviewClick = { onPreviewAttachment(attachment) },
                            onDeleteClick = { pendingDeleteAttachment = attachment },
                        )
                    }
                }
            }
        }
    }

    val toDelete = pendingDeleteAttachment
    if (toDelete != null) {
        PassbookReceiptDeleteConfirmDialog(
            displayName = toDelete.displayName,
            onConfirm = {
                pendingDeleteAttachment = null
                onDeleteAttachment(toDelete.attachmentId)
            },
            onDismiss = { pendingDeleteAttachment = null },
        )
    }
}

@Composable
internal fun PassbookReceiptDeleteConfirmDialog(
    displayName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    secure: Boolean = false,
) {
    if (secure) {
        FlagSecureScreenEffect(enabled = true)
    }
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.passbook_receipt_delete_confirm_title),
        impactSummary =
            stringResource(
                R.string.passbook_receipt_delete_confirm_body,
                displayName,
            ),
        confirmLabel = stringResource(R.string.passbook_receipt_delete_confirm_action),
        cancelLabel = stringResource(R.string.passbook_receipt_cancel_action),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = PassbookReceiptTestTags.DELETE_CONFIRM_DIALOG,
        confirmTestTag = PassbookReceiptTestTags.DELETE_CONFIRM_BUTTON,
        dismissTestTag = PassbookReceiptTestTags.DELETE_CANCEL_BUTTON,
    )
}

@Composable
private fun ReceiptAttachmentChip(
    attachment: PassbookReceiptAttachment,
    onPreviewClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val typeLabel =
        if (attachment.isPdf) {
            stringResource(R.string.passbook_receipt_type_pdf)
        } else {
            stringResource(R.string.passbook_receipt_type_photo)
        }
    val sizeText = formatReceiptByteSize(attachment.plaintextByteSize)
    val previewCd = stringResource(R.string.passbook_receipt_preview_cd, attachment.displayName, typeLabel, sizeText)
    val deleteCd = stringResource(R.string.passbook_receipt_delete_cd, attachment.displayName)
    val labelMaxLines = adaptiveMaxLines()
    val labelOverflow = adaptiveTextOverflow()

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReceiptTestTags.chipTag(attachment.attachmentId))
                        .clickable(
                            role = Role.Button,
                            onClick = onPreviewClick,
                        ).clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = previewCd
                        }.padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (attachment.isPdf) Icons.Outlined.PictureAsPdf else Icons.Outlined.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = attachment.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = labelMaxLines,
                        overflow = labelOverflow,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text =
                            if (attachment.isPdf && attachment.pageCount != null) {
                                "$typeLabel • ${attachment.pageCount}p • $sizeText"
                            } else {
                                "$typeLabel • $sizeText"
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = labelMaxLines,
                        overflow = labelOverflow,
                    )
                }
            }
            IconButton(
                onClick = onDeleteClick,
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(PassbookReceiptTestTags.deleteButtonTag(attachment.attachmentId)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = deleteCd,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
