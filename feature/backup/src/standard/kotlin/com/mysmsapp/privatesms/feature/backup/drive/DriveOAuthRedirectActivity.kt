package com.mysmsapp.privatesms.feature.backup.drive

import android.app.Activity
import android.content.Intent
import android.os.Bundle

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
        DriveOAuthRedirectBridge.deliverRedirect(uri.toString(), context = this)
        if (isTaskRoot) {
            packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
                startActivity(launchIntent)
            }
        }
    }
}
