package com.mysmsapp.privatesms.feature.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentItem
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentKind
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentStrip
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoPreviewEditDialog
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import java.io.InputStream

/**
 * Maps a staged [DraftMmsAttachment] into the design-system [StagedAttachmentItem] representation
 * used by [StagedAttachmentStrip] and [StagedPhotoPreviewEditDialog].
 */
fun DraftMmsAttachment.toStagedAttachmentItem(): StagedAttachmentItem =
    StagedAttachmentItem(
        uri = uri,
        displayName = displayName,
        kind =
            when {
                isImage -> StagedAttachmentKind.IMAGE
                isVCard -> StagedAttachmentKind.VCARD
                isAudio -> StagedAttachmentKind.AUDIO
                isVideo -> StagedAttachmentKind.VIDEO
                else -> StagedAttachmentKind.FILE
            },
    )

/**
 * Shared staged attachment strip and full-screen photo preview/edit lightbox wiring used by both
 * Compose and Inbox reply bars.
 */
@Composable
fun StagedAttachmentPreviewSection(
    pendingAttachments: List<DraftMmsAttachment>,
    canPreviewAndEditAttachments: Boolean,
    onRemoveAttachment: (String) -> Unit,
    onEditStagedPhoto: (suspend (String, StagedPhotoTransform) -> Boolean)?,
    openAttachmentInputStream: ((String) -> InputStream?)?,
    stripTestTag: String,
    removeButtonTestTag: (Int) -> String,
    editorTestTagPrefix: String,
    stripModifier: Modifier = Modifier,
) {
    var previewPhotoIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(canPreviewAndEditAttachments) {
        if (!canPreviewAndEditAttachments) {
            previewPhotoIndex = null
        }
    }
    val stagedImageAttachments =
        remember(pendingAttachments) {
            pendingAttachments.filter { it.isImage && it.uri.isNotBlank() }
        }

    if (pendingAttachments.isNotEmpty()) {
        StagedAttachmentStrip(
            attachments = pendingAttachments.map { it.toStagedAttachmentItem() },
            modifier = stripModifier,
            onRemoveAttachment = onRemoveAttachment,
            stripTestTag = stripTestTag,
            removeButtonTestTag = removeButtonTestTag,
            openInputStream = openAttachmentInputStream,
            onPreviewAttachment =
                if (canPreviewAndEditAttachments) {
                    { tappedIndex ->
                        val tappedUri = pendingAttachments.getOrNull(tappedIndex)?.uri
                        val imageIdx =
                            stagedImageAttachments.indexOfFirst { it.uri == tappedUri }
                        if (imageIdx >= 0) {
                            previewPhotoIndex = imageIdx
                        }
                    }
                } else {
                    null
                },
        )
    }

    val activePreviewIndex = previewPhotoIndex
    if (activePreviewIndex != null && canPreviewAndEditAttachments && stagedImageAttachments.isNotEmpty()) {
        StagedPhotoPreviewEditDialog(
            attachments = stagedImageAttachments.map { it.toStagedAttachmentItem() },
            initialIndex = activePreviewIndex.coerceIn(0, stagedImageAttachments.lastIndex),
            onDismiss = { previewPhotoIndex = null },
            onRemoveAttachment = onRemoveAttachment,
            onSaveEdit =
                onEditStagedPhoto?.let { editor ->
                    { item, transform -> editor(item.uri, transform) }
                },
            openInputStream = openAttachmentInputStream,
            testTagPrefix = editorTestTagPrefix,
        )
    }
}
