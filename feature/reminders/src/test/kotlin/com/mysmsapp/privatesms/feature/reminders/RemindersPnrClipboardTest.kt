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
    fun copyReferenceCodeToClipboard_returnsCopiedOnSuccessAndTypedFailureOnError() {
        val base = ApplicationProvider.getApplicationContext<Context>()

        val success = copyReferenceCodeToClipboard(base, CopyableReferenceCode(CopyableCodeKind.PNR, "ABC123"))
        assertEquals(ClipboardCopyResult.Copied, success)
        assertTrue(success.isSuccess)

        val failingClipboard = mockk<ClipboardManager>()
        every { failingClipboard.setPrimaryClip(any()) } throws SecurityException("Clipboard blocked")
        val restrictedContext =
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) failingClipboard else super.getSystemService(name)
            }
        val denied = copyReferenceCodeToClipboard(restrictedContext, CopyableReferenceCode(CopyableCodeKind.PNR, "ABC123"))
        assertEquals(ClipboardCopyResult.SecurityDenied, denied)
        assertFalse(denied.isSuccess)

        val noClipboardContext =
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
            }
        val unavailable = copyReferenceCodeToClipboard(noClipboardContext, CopyableReferenceCode(CopyableCodeKind.PNR, "ABC123"))
        assertEquals(ClipboardCopyResult.ClipboardUnavailable, unavailable)
        assertFalse(unavailable.isSuccess)
    }

    @Test
    fun copyReferenceCodeToClipboard_copiesTrackingAndBookingCodesWithDistinctLabels() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = base.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        val trackingResult =
            copyReferenceCodeToClipboard(
                base,
                CopyableReferenceCode(CopyableCodeKind.TRACKING, "AWB99887766"),
            )
        assertEquals(ClipboardCopyResult.Copied, trackingResult)
        assertEquals(
            "AWB99887766",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        assertEquals(
            base.getString(R.string.reminders_copy_tracking_clipboard_label),
            clipboard.primaryClip
                ?.description
                ?.label
                ?.toString(),
        )

        val bookingResult =
            copyReferenceCodeToClipboard(
                base,
                CopyableReferenceCode(CopyableCodeKind.BOOKING, "BMS77889"),
            )
        assertEquals(ClipboardCopyResult.Copied, bookingResult)
        assertEquals(
            "BMS77889",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        assertEquals(
            base.getString(R.string.reminders_copy_booking_clipboard_label),
            clipboard.primaryClip
                ?.description
                ?.label
                ?.toString(),
        )
    }
}
