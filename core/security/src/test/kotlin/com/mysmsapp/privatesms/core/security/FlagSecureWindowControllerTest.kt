package com.mysmsapp.privatesms.core.security

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class FlagSecureWindowControllerTest {
    @Test
    fun nestedTokens_preserveFlagSecureUntilLastTokenReleased_evenOutOfOrder() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val window = activity.window
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))

        val outerToken = FlagSecureWindowController.acquireFlagSecureToken(window)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        val innerToken = FlagSecureWindowController.acquireFlagSecureToken(window)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Out-of-order release of outer token must NOT clear FLAG_SECURE while innerToken is active
        FlagSecureWindowController.releaseFlagSecure(window, outerToken)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Duplicate release of outerToken is idempotent and must not affect innerToken
        FlagSecureWindowController.releaseFlagSecure(window, outerToken)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Releasing final token clears FLAG_SECURE
        FlagSecureWindowController.releaseFlagSecure(window, innerToken)
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun externallySetFlagSecure_isPreservedAfterTokenAcquireAndRelease() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val window = activity.window
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        val token = FlagSecureWindowController.acquireFlagSecureToken(window)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        FlagSecureWindowController.releaseFlagSecure(window, token)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun legacyAcquireAndTokenInterop_preservesFlagSecureUntilBothReleased() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val window = activity.window

        val wasPreviouslySet = FlagSecureWindowController.acquireFlagSecure(window)
        assertFalse(wasPreviouslySet)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        val token = FlagSecureWindowController.acquireFlagSecureToken(window)
        FlagSecureWindowController.releaseFlagSecure(window, token)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        FlagSecureWindowController.releaseFlagSecure(window, wasPreviouslySet)
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun unmatchedRelease_doesNotClearExternallySetFlagSecure() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val window = activity.window
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        FlagSecureWindowController.releaseFlagSecure(window, wasPreviouslySet = false)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))
    }
}
