package com.mysmsapp.privatesms.feature.backup.drive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract

/**
 * Standard-flavor only translucent redirect handler for browser PKCE Google Drive OAuth.
 * Delivers the authorization callback URI to [DriveOAuthRedirectBridge] and finishes immediately.
 */
class DriveOAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        finish()
    }

    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != packageName || uri.path != "/oauth2redirect") return
        DriveOAuthRedirectBridge.deliverRedirect(uri.toString(), context = applicationContext)
        if (isTaskRoot) {
            val launchIntent =
                AppLaunchIntentContract.buildMainActivityIntent(
                    context = this,
                    flags = AppLaunchIntentContract.STANDARD_LAUNCH_ACTIVITY_FLAGS,
                )
            startActivity(launchIntent)
        }
    }
}
