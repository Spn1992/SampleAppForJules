package com.mysmsapp.privatesms

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.core.telephony.SmsIntentPayloadParser
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeDraftRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Required default-SMS `SEND` / `SENDTO` activity (`SPEC.md` Section 4.1).
 *
 * Extracts `sms:`, `smsto:`, `mms:`, `mmsto:`, `Intent.EXTRA_TEXT`, and `sms_body`
 * payloads into Room-backed `compose_drafts` and forwards both the active draft ID and
 * parsed recipients/body extras to [MainActivity] (`:feature:compose`) for explicit
 * user-confirmed sending (never auto-sending).
 */
@AndroidEntryPoint
class ComposeSmsEntryActivity : ComponentActivity() {

    @Inject
    lateinit var composeDraftRepository: ComposeDraftRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val payload = SmsIntentPayloadParser.parse(intent)
        val savedDraftId = if (payload != null && ::composeDraftRepository.isInitialized) {
            runBlocking(Dispatchers.IO) {
                composeDraftRepository.saveIntentDraft(payload)
            }
        } else {
            -1L
        }
        val draft = ComposeSmsUriParser.parseComposeIntent(intent)

        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_COMPOSE, true)
            if (savedDraftId > 0L) {
                putExtra(EXTRA_COMPOSE_DRAFT_ID, savedDraftId)
            }
            putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
            putExtra(ComposeDestination.EXTRA_RECIPIENTS, draft.recipients)
            putExtra(ComposeDestination.EXTRA_BODY, draft.body)
        }
        startActivity(launch)
        finish()
    }

    companion object {
        const val EXTRA_OPEN_COMPOSE = "com.mysmsapp.privatesms.EXTRA_OPEN_COMPOSE"
        const val EXTRA_COMPOSE_DRAFT_ID = "com.mysmsapp.privatesms.EXTRA_COMPOSE_DRAFT_ID"
    }
}
