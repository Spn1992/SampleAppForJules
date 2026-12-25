package com.mysmsapp.privatesms.core.designsystem

import android.content.Context
import android.content.res.Configuration
import android.text.format.Formatter
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttachmentMetadataFormattersTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun attachmentMediaLabelRes_mapsKnownMimeTypesAndFallbacks() {
        assertEquals("Image", context.formatAttachmentMediaLabel("image/jpeg"))
        assertEquals("Image", context.formatAttachmentMediaLabel("IMAGE/PNG; charset=utf-8"))
        assertEquals("Video", context.formatAttachmentMediaLabel("video/mp4"))
        assertEquals("Audio", context.formatAttachmentMediaLabel("audio/mpeg"))
        assertEquals("PDF document", context.formatAttachmentMediaLabel("application/pdf"))
        assertEquals("Contact card", context.formatAttachmentMediaLabel("text/vcard"))
        assertEquals("Contact card", context.formatAttachmentMediaLabel("text/x-vcard; charset=utf-8"))
        assertEquals("File", context.formatAttachmentMediaLabel("application/octet-stream"))
        assertEquals("File", context.formatAttachmentMediaLabel(""))
        assertEquals("File", context.formatAttachmentMediaLabel(null))
    }

    @Test
    fun formatLocalizedAttachmentSize_handlesNullNegativeAndKnownSizes() {
        assertNull(formatLocalizedAttachmentSize(context, null))
        assertNull(formatLocalizedAttachmentSize(context, -1L))

        val zeroBytes = formatLocalizedAttachmentSize(context, 0L)
        val twoKb = formatLocalizedAttachmentSize(context, 2_048L)
        val twoMb = formatLocalizedAttachmentSize(context, 2_500_000L)

        assertEquals(Formatter.formatShortFileSize(context, 0L), zeroBytes)
        assertEquals(Formatter.formatShortFileSize(context, 2_048L), twoKb)
        assertEquals(Formatter.formatShortFileSize(context, 2_500_000L), twoMb)
    }

    @Test
    fun formatLocalizedAttachmentSize_honorsLocaleChangesBetweenEnglishAndFrench() {
        val usContext =
            context.createConfigurationContext(
                Configuration(context.resources.configuration).apply {
                    setLocale(Locale.US)
                },
            )
        val frContext =
            context.createConfigurationContext(
                Configuration(context.resources.configuration).apply {
                    setLocale(Locale.FRANCE)
                },
            )

        val usSize = formatLocalizedAttachmentSize(usContext, 2_500_000L)
        val frSize = formatLocalizedAttachmentSize(frContext, 2_500_000L)

        assertEquals(Formatter.formatShortFileSize(usContext, 2_500_000L), usSize)
        assertEquals(Formatter.formatShortFileSize(frContext, 2_500_000L), frSize)
        assertNotEquals("French and English short file sizes should reflect locale formatting", usSize, frSize)
    }
}
