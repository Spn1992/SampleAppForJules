package com.mysmsapp.privatesms

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Required default-SMS `SEND` / `SENDTO` activity (`SPEC.md` Section 4.1).
 * Forwards incoming `sms:` / `smsto:` / `mms:` / `mmsto:` intents safely to [MainActivity].
 */
class ComposeSmsEntryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(launch)
        finish()
    }
}
