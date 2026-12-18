package com.mysmsapp.privatesms.core.security

import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * Opaque per-holder token returned by [FlagSecureWindowController.acquireFlagSecureToken] and
 * consumed by [FlagSecureWindowController.releaseFlagSecure] so overlapping sensitive screens and
 * overlays cannot prematurely clear `FLAG_SECURE`.
 */
class FlagSecureToken internal constructor()

/**
 * Enforces `WindowManager.LayoutParams.FLAG_SECURE` on Private Conversations, Vault screens,
 * Finance, and OTP views (`SPEC.md` Section 5.3) to block screenshots, screen recording,
 * and Recents thumbnails.
 *
 * Tracks active holders per [Window] in a synchronized [WeakHashMap] so overlapping sensitive
 * surfaces never clear `FLAG_SECURE` while another holder remains active, and externally set
 * `FLAG_SECURE` flags are preserved after all managed holders dispose.
 */
object FlagSecureWindowController {
    private class WindowFlagState(
        val wasExternallySet: Boolean,
        val activeTokens: MutableSet<FlagSecureToken> = mutableSetOf(),
    ) {
        val hasActiveHolders: Boolean
            get() = activeTokens.isNotEmpty()
    }

    private val lock = Any()
    private val windowStates = WeakHashMap<Window, WindowFlagState>()

    fun acquireFlagSecureToken(window: Window): FlagSecureToken =
        synchronized(lock) {
            val token = FlagSecureToken()
            val state = getOrCreateStateLocked(window)
            state.activeTokens.add(token)
            ensureFlagSecureAppliedLocked(window)
            token
        }

    fun releaseFlagSecure(
        window: Window,
        token: FlagSecureToken,
    ) {
        synchronized(lock) {
            val state = windowStates[window] ?: return
            if (!state.activeTokens.remove(token)) return
            finalizeReleaseIfEmptyLocked(window, state)
        }
    }

    fun isFlagSecureActive(window: Window): Boolean = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    private fun getOrCreateStateLocked(window: Window): WindowFlagState =
        windowStates.getOrPut(window) {
            WindowFlagState(wasExternallySet = isFlagSecureActive(window))
        }

    private fun ensureFlagSecureAppliedLocked(window: Window) {
        if (!isFlagSecureActive(window)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun finalizeReleaseIfEmptyLocked(
        window: Window,
        state: WindowFlagState,
    ) {
        if (state.hasActiveHolders) return
        windowStates.remove(window)
        if (!state.wasExternallySet) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

@Composable
fun FlagSecureScreenEffect(enabled: Boolean = true) {
    val context = LocalContext.current
    DisposableEffect(context, enabled) {
        val window = context.findHostActivity()?.window
        val token =
            if (enabled && window != null) {
                FlagSecureWindowController.acquireFlagSecureToken(window)
            } else {
                null
            }
        onDispose {
            if (window != null && token != null) {
                FlagSecureWindowController.releaseFlagSecure(window, token)
            }
        }
    }
}
