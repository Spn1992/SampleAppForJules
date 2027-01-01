package com.mysmsapp.privatesms

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.pm.ShortcutManagerCompat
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
    internal var packageManagerOverride: PackageManager? = null

    override fun getPackageManager(): PackageManager = packageManagerOverride ?: super.getPackageManager()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = ComposeSmsUriParser.parseComposeIntent(intent)
        val directShareShortcutId =
            intent
                ?.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val rawAttachmentUris = ComposeSmsUriParser.parseComposeAttachmentUris(intent)
        val attachmentUris =
            IncomingComposeUriValidator.filterValidIncomingAttachmentUris(
                context = this,
                sourceIntent = intent,
                rawUris = rawAttachmentUris,
                verifyProviderOwnership = false,
            )
        val incomingFlags = intent?.flags ?: 0
        val hasIncomingReadGrant =
            (incomingFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        val hasIncomingPersistableGrant =
            hasIncomingReadGrant &&
                (incomingFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0
        val forwardedGrantFlags =
            when {
                hasIncomingPersistableGrant ->
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                hasIncomingReadGrant -> Intent.FLAG_GRANT_READ_URI_PERMISSION
                else -> 0
            }

        val launch =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, draft.recipients)
                putExtra(ComposeDestination.EXTRA_BODY, draft.body)
                if (directShareShortcutId != null) {
                    putExtra(ComposeDestination.EXTRA_DIRECT_SHARE_SHORTCUT_ID, directShareShortcutId)
                }
                if (attachmentUris.isNotEmpty()) {
                    putStringArrayListExtra(
                        ComposeDestination.EXTRA_ATTACHMENT_URIS,
                        ArrayList(attachmentUris),
                    )
                    ComposeAttachmentHandoff.attachToken(this)
                    if (forwardedGrantFlags != 0) {
                        clipData = buildReadGrantClipData(attachmentUris)
                        addFlags(forwardedGrantFlags)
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
            stripForwardedUriGrantFlags(launch)
            startActivity(launch)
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
