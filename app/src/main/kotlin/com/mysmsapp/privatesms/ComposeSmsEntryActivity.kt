package com.mysmsapp.privatesms

import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.feature.compose.ComposeDestination

/**
 * Required default-SMS `SEND` / `SENDTO` / `SEND_MULTIPLE` activity (`SPEC.md` Section 4.1).
 *
 * Parses `sms:`, `smsto:`, `mms:`, `mmsto:` URIs plus `Intent.EXTRA_TEXT`, `sms_body`, URI
 * query `body` parameters, and shared `content://` attachment URIs (`EXTRA_STREAM` / `clipData`),
 * forwarding recipients, message bodies, and read-granted attachment URIs intact to
 * [MainActivity]'s [ComposeDestination] route for explicit user-confirmed sending
 * (never auto-sending).
 */
class ComposeSmsEntryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = ComposeSmsUriParser.parseComposeIntent(intent)
        val rawAttachmentUris = ComposeSmsUriParser.parseComposeAttachmentUris(intent)
        val attachmentUris =
            IncomingComposeUriValidator.filterValidIncomingAttachmentUris(
                context = this,
                sourceIntent = intent,
                rawUris = rawAttachmentUris,
            )
        val hasIncomingReadGrant =
            ((intent?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        takePersistableReadGrantsIfOffered(intent, attachmentUris)

        val launch =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, draft.recipients)
                putExtra(ComposeDestination.EXTRA_BODY, draft.body)
                if (attachmentUris.isNotEmpty()) {
                    putStringArrayListExtra(
                        ComposeDestination.EXTRA_ATTACHMENT_URIS,
                        ArrayList(attachmentUris),
                    )
                    if (hasIncomingReadGrant) {
                        clipData = buildReadGrantClipData(attachmentUris)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            }
        startMainActivitySafely(launch)
        finish()
    }

    private fun startMainActivitySafely(launch: Intent) {
        try {
            startActivity(launch)
        } catch (_: SecurityException) {
            launch.clipData = null
            launch.flags = launch.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION.inv()
            startActivity(launch)
        }
    }

    private fun takePersistableReadGrantsIfOffered(
        source: Intent?,
        attachmentUris: List<String>,
    ) {
        if (source == null || attachmentUris.isEmpty()) return
        val persistableOffered =
            (source.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 &&
                (source.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        if (!persistableOffered) return
        for (rawUri in attachmentUris) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    rawUri.toUri(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    private fun buildReadGrantClipData(attachmentUris: List<String>): ClipData? {
        val parsed = attachmentUris.map { it.toUri() }
        val first = parsed.firstOrNull() ?: return null
        val clip = ClipData.newRawUri(getString(R.string.compose_shared_mms_attachments_label), first)
        for (index in 1 until parsed.size) {
            clip.addItem(ClipData.Item(parsed[index]))
        }
        return clip
    }
}
