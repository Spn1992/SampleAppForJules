package com.mysmsapp.privatesms

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.feature.compose.ComposeDestination

/**
 * Required default-SMS `SEND` / `SENDTO` activity (`SPEC.md` Section 4.1).
 *
 * Parses `sms:`, `smsto:`, `mms:`, `mmsto:` URIs plus `Intent.EXTRA_TEXT`, `sms_body`, and URI
 * query `body` parameters, forwarding recipients and message bodies intact to [MainActivity]'s
 * [ComposeDestination] route for explicit user-confirmed sending (never auto-sending).
 */
class ComposeSmsEntryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = ComposeSmsUriParser.parseComposeIntent(intent)
        val launch =
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, draft.recipients)
                putExtra(ComposeDestination.EXTRA_BODY, draft.body)
            }
        startActivity(launch)
        finish()
    }
}
