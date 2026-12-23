package com.mysmsapp.privatesms.core.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SafeActivityLauncherTest {
    @Test
    fun `startActivity returns LaunchedPrimary when primary intent succeeds`() {
        val context = mockk<Context>()
        val primary = mockk<Intent>()
        val fallback = mockk<Intent>()
        every { context.startActivity(primary) } just runs

        val result = SafeActivityLauncher.startActivity(context, primary, fallback)

        assertEquals(ActivityLaunchResult.LaunchedPrimary, result)
        assertTrue(result.isSuccess)
        verify(exactly = 1) { context.startActivity(primary) }
        verify(exactly = 0) { context.startActivity(fallback) }
    }

    @Test
    fun `startActivity falls back when primary throws ActivityNotFoundException`() {
        val context = mockk<Context>()
        val primary = mockk<Intent>()
        val fallback = mockk<Intent>()
        every { context.startActivity(primary) } throws ActivityNotFoundException("No handler")
        every { context.startActivity(fallback) } just runs

        val result = SafeActivityLauncher.startActivity(context, primary, fallback)

        assertEquals(ActivityLaunchResult.LaunchedFallback, result)
        assertTrue(result.isSuccess)
        verify(exactly = 1) { context.startActivity(primary) }
        verify(exactly = 1) { context.startActivity(fallback) }
    }

    @Test
    fun `startActivity falls back when primary throws SecurityException`() {
        val context = mockk<Context>()
        val primary = mockk<Intent>()
        val fallback = mockk<Intent>()
        every { context.startActivity(primary) } throws SecurityException("Denied")
        every { context.startActivity(fallback) } just runs

        val result = SafeActivityLauncher.startActivity(context, primary, fallback)

        assertEquals(ActivityLaunchResult.LaunchedFallback, result)
        assertTrue(result.isSuccess)
    }

    @Test
    fun `startActivity returns Unavailable when primary and fallback both fail with ActivityNotFoundException`() {
        val context = mockk<Context>()
        val primary = mockk<Intent>()
        val fallback = mockk<Intent>()
        every { context.startActivity(primary) } throws ActivityNotFoundException("No primary")
        every { context.startActivity(fallback) } throws ActivityNotFoundException("No fallback")

        val result = SafeActivityLauncher.startActivity(context, primary, fallback)

        assertEquals(ActivityLaunchResult.Unavailable, result)
        assertFalse(result.isSuccess)
    }

    @Test
    fun `startActivity returns SecurityDenied when primary fails with SecurityException and no fallback`() {
        val context = mockk<Context>()
        val primary = mockk<Intent>()
        every { context.startActivity(primary) } throws SecurityException("Restricted")

        val result = SafeActivityLauncher.startActivity(context, primary)

        assertEquals(ActivityLaunchResult.SecurityDenied, result)
        assertFalse(result.isSuccess)
    }

    @Test
    fun `launchActivityResult returns LaunchedPrimary on success and typed errors on failure`() {
        assertEquals(
            ActivityLaunchResult.LaunchedPrimary,
            SafeActivityLauncher.launchActivityResult { },
        )
        assertEquals(
            ActivityLaunchResult.Unavailable,
            SafeActivityLauncher.launchActivityResult { throw ActivityNotFoundException("Missing") },
        )
        assertEquals(
            ActivityLaunchResult.SecurityDenied,
            SafeActivityLauncher.launchActivityResult { throw SecurityException("Blocked") },
        )
        assertEquals(
            ActivityLaunchResult.Unavailable,
            SafeActivityLauncher.launchActivityResult { throw IllegalStateException("Unregistered") },
        )
    }
}
