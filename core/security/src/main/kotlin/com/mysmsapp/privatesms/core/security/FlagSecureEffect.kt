package com.mysmsapp.privatesms.core.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

/**
 * Enforces `WindowManager.LayoutParams.FLAG_SECURE` on Private Conversations, Vault screens,
 * Finance, and OTP views (`SPEC.md` Section 5.3) to block screenshots, screen recording,
 * and Recents thumbnails.
 */
object FlagSecureWindowController {
    fun acquireFlagSecure(window: Window): Boolean {
        val alreadySet = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (!alreadySet) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        return alreadySet
    }

    fun releaseFlagSecure(
        window: Window,
        wasPreviouslySet: Boolean,
    ) {
        if (!wasPreviouslySet) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun isFlagSecureActive(window: Window): Boolean = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
}

@Composable
fun FlagSecureScreenEffect(enabled: Boolean = true) {
    val context = LocalContext.current
    DisposableEffect(context, enabled) {
        val window = context.findActivity()?.window
        val wasSet =
            if (enabled && window != null) {
                FlagSecureWindowController.acquireFlagSecure(window)
            } else {
                false
            }
        onDispose {
            if (enabled && window != null) {
                FlagSecureWindowController.releaseFlagSecure(window, wasSet)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
