package com.mysmsapp.privatesms.core.designsystem

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.util.Locale

private const val MIME_PREFIX_IMAGE = "image/"
private const val MIME_PREFIX_VIDEO = "video/"
private const val MIME_PREFIX_AUDIO = "audio/"
private const val MIME_TYPE_PDF = "application/pdf"
private const val MIME_TYPE_VCARD = "text/vcard"
private const val MIME_TYPE_X_VCARD = "text/x-vcard"

@StringRes
fun attachmentMediaLabelRes(mimeType: String?): Int {
    val normalized =
        mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
    return when {
        normalized.startsWith(MIME_PREFIX_IMAGE) -> R.string.attachment_media_category_image
        normalized.startsWith(MIME_PREFIX_VIDEO) -> R.string.attachment_media_category_video
        normalized.startsWith(MIME_PREFIX_AUDIO) -> R.string.attachment_media_category_audio
        normalized == MIME_TYPE_PDF -> R.string.attachment_media_category_pdf
        normalized == MIME_TYPE_VCARD || normalized == MIME_TYPE_X_VCARD -> R.string.attachment_media_category_vcard
        else -> R.string.attachment_media_category_file
    }
}

fun Context.formatAttachmentMediaLabel(mimeType: String?): String = getString(attachmentMediaLabelRes(mimeType))

@Composable
fun localizedAttachmentMediaLabel(mimeType: String?): String = stringResource(attachmentMediaLabelRes(mimeType))

fun formatLocalizedAttachmentSize(
    context: Context,
    byteSize: Long?,
): String? {
    if (byteSize == null || byteSize < 0L) return null
    return Formatter.formatShortFileSize(context, byteSize)
}

@Composable
fun localizedAttachmentSize(byteSize: Long?): String? =
    formatLocalizedAttachmentSize(
        context = LocalContext.current,
        byteSize = byteSize,
    )
