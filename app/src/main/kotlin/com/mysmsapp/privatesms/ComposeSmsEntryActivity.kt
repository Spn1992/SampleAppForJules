package com.mysmsapp.privatesms

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import com.mysmsapp.privatesms.feature.compose.ComposeDestination

/**
 * Required default-SMS `SEND` / `SENDTO` activity (`SPEC.md` Section 4.1).
 *
 * Disabled in `AndroidManifest.xml` while `SmsPersistenceCapability.IS_ENABLED` is `false`.
 * - When `SmsPersistenceCapability.isEnabled()` is `false`, forwards `sms:`, `smsto:`, `mms:`,
 *   `mmsto:` URIs and `Intent.EXTRA_TEXT` / `sms_body` payloads to an external messaging chooser
 *   (excluding itself) so recipient and message text are never lost.
 * - When `SmsPersistenceCapability.isEnabled()` is `true`, parses recipients and message bodies
 *   via [ComposeSmsUriParser] and forwards them intact to [MainActivity]'s [ComposeDestination]
 *   route for explicit user-confirmed sending (never auto-sending).
 */
class ComposeSmsEntryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (SmsPersistenceCapability.isEnabled()) {
            val draft = ComposeSmsUriParser.parseComposeIntent(intent)
            val launch = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, draft.recipients)
                putExtra(ComposeDestination.EXTRA_BODY, draft.body)
            }
            startActivity(launch)
        } else {
            val chooser = buildExternalMessagingChooserIntent(this, intent)
            try {
                startActivity(chooser)
            } catch (_: ActivityNotFoundException) {
                val fallback = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                runCatching { startActivity(fallback) }
            }
        }
        finish()
    }

    companion object {
        private val ALLOWED_SMS_SCHEMES = setOf("sms", "smsto", "mms", "mmsto")
        private const val EXTRA_SMS_BODY = "sms_body"
        private const val EXTRA_ADDRESS = "address"

        internal fun buildExternalMessagingChooserIntent(
            context: Context,
            incoming: Intent?,
        ): Intent {
            val incomingUri = incoming?.data
            val explicitAddress = incoming?.getStringExtra(EXTRA_ADDRESS).orEmpty()
            val targetUri = if (
                incomingUri != null &&
                incomingUri.scheme?.lowercase() in ALLOWED_SMS_SCHEMES
            ) {
                incomingUri
            } else {
                Uri.parse("smsto:$explicitAddress")
            }

            val forwardIntent = Intent(Intent.ACTION_SENDTO, targetUri)

            val extraText = incoming?.getCharSequenceExtra(Intent.EXTRA_TEXT)
                ?: incoming?.getStringExtra(Intent.EXTRA_TEXT)
            val smsBody = incoming?.getStringExtra(EXTRA_SMS_BODY)

            when {
                extraText != null && smsBody != null -> {
                    forwardIntent.putExtra(Intent.EXTRA_TEXT, extraText)
                    forwardIntent.putExtra(EXTRA_SMS_BODY, smsBody)
                }
                extraText != null -> {
                    forwardIntent.putExtra(Intent.EXTRA_TEXT, extraText)
                    forwardIntent.putExtra(EXTRA_SMS_BODY, extraText.toString())
                }
                smsBody != null -> {
                    forwardIntent.putExtra(EXTRA_SMS_BODY, smsBody)
                    forwardIntent.putExtra(Intent.EXTRA_TEXT, smsBody)
                }
            }

            if (explicitAddress.isNotEmpty()) {
                forwardIntent.putExtra(EXTRA_ADDRESS, explicitAddress)
            }
            incoming?.getStringExtra(Intent.EXTRA_SUBJECT)
                ?.takeIf { it.isNotEmpty() }
                ?.let { subject ->
                    forwardIntent.putExtra(Intent.EXTRA_SUBJECT, subject)
                }

            return Intent.createChooser(forwardIntent, "Send message with").apply {
                putExtra(
                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                    arrayOf(ComponentName(context, ComposeSmsEntryActivity::class.java)),
                )
            }
        }
    }
}
