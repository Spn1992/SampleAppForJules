package com.mysmsapp.privatesms.feature.reminders

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RemindersPnrClipboardTest {
    @Test
    fun copyPnrToClipboard_returnsCopiedOnSuccessAndTypedFailureOnError() {
        val base = ApplicationProvider.getApplicationContext<Context>()

        val success = copyPnrToClipboard(base, "ABC123")
        assertEquals(ClipboardCopyResult.Copied, success)
        assertTrue(success.isSuccess)

        val failingClipboard = mockk<ClipboardManager>()
        every { failingClipboard.setPrimaryClip(any()) } throws SecurityException("Clipboard blocked")
        val restrictedContext =
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) failingClipboard else super.getSystemService(name)
            }
        val denied = copyPnrToClipboard(restrictedContext, "ABC123")
        assertEquals(ClipboardCopyResult.SecurityDenied, denied)
        assertFalse(denied.isSuccess)

        val noClipboardContext =
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
            }
        val unavailable = copyPnrToClipboard(noClipboardContext, "ABC123")
        assertEquals(ClipboardCopyResult.ClipboardUnavailable, unavailable)
        assertFalse(unavailable.isSuccess)
    }
}
