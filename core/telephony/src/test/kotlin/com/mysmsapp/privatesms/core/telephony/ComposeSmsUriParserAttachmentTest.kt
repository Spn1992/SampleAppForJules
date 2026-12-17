package com.mysmsapp.privatesms.core.telephony

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeSmsUriParserAttachmentTest {
    @Test
    fun `extracts single EXTRA_STREAM URI from ACTION_SEND intent`() {
        val uri = Uri.parse("content://media/external/images/media/101")
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, "Check this photo")
            }

        assertEquals(listOf(uri.toString()), ComposeSmsUriParser.parseComposeAttachmentUris(intent))
        val draft = ComposeSmsUriParser.parseComposeIntent(intent)
        assertEquals("Check this photo", draft.body)
    }

    @Test
    fun `extracts multiple EXTRA_STREAM URIs from ACTION_SEND_MULTIPLE preserving order`() {
        val uri1 = Uri.parse("content://media/external/images/media/201")
        val uri2 = Uri.parse("content://media/external/images/media/202")
        val uri3 = Uri.parse("content://com.example.files/docs/3")
        val intent =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2, uri3))
            }

        assertEquals(
            listOf(uri1.toString(), uri2.toString(), uri3.toString()),
            ComposeSmsUriParser.parseComposeAttachmentUris(intent),
        )
    }

    @Test
    fun `extracts ClipData URIs and deduplicates across EXTRA_STREAM and ClipData preserving order`() {
        val uriA = Uri.parse("content://media/external/images/media/301")
        val uriB = Uri.parse("content://media/external/images/media/302")
        val uriC = Uri.parse("content://media/external/images/media/303")
        val clipData =
            ClipData.newRawUri("attachments", uriB).apply {
                addItem(ClipData.Item(uriA))
                addItem(ClipData.Item(uriC))
                addItem(ClipData.Item(uriB))
            }
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uriA)
                this.clipData = clipData
            }

        assertEquals(
            listOf(uriA.toString(), uriB.toString(), uriC.toString()),
            ComposeSmsUriParser.parseComposeAttachmentUris(intent),
        )
    }

    @Test
    fun `supports ACTION_SENDTO with mms and mmsto URIs without breaking parseComposeIntent`() {
        val clipUri = Uri.parse("content://com.example.provider/attachments/card.vcf")
        val mmsIntent =
            Intent(Intent.ACTION_SENDTO, Uri.parse("mms:+919876543210?body=Hello%20MMS")).apply {
                putExtra(Intent.EXTRA_STREAM, clipUri)
            }
        val mmstoIntent =
            Intent(Intent.ACTION_SENDTO, Uri.parse("mmsto:+919811122233,+919822233344")).apply {
                clipData = ClipData.newRawUri("mms", clipUri)
            }

        assertEquals(listOf(clipUri.toString()), ComposeSmsUriParser.parseComposeAttachmentUris(mmsIntent))
        val mmsDraft = ComposeSmsUriParser.parseComposeIntent(mmsIntent)
        assertEquals("+919876543210", mmsDraft.recipients)
        assertEquals("Hello MMS", mmsDraft.body)

        assertEquals(listOf(clipUri.toString()), ComposeSmsUriParser.parseComposeAttachmentUris(mmstoIntent))
        val mmstoDraft = ComposeSmsUriParser.parseComposeIntent(mmstoIntent)
        assertEquals("+919811122233, +919822233344", mmstoDraft.recipients)
    }

    @Test
    fun `filters out invalid, blank, missing-authority, and unsafe URI schemes`() {
        val validUri = Uri.parse("content://com.example.provider/safe/image.jpg")
        val clipData =
            ClipData.newRawUri("mixed", Uri.parse("file:///etc/passwd")).apply {
                addItem(ClipData.Item(Uri.parse("http://example.com/pic.jpg")))
                addItem(ClipData.Item(Uri.parse("https://example.com/pic.jpg")))
                addItem(ClipData.Item(Uri.parse("javascript:alert(1)")))
                addItem(ClipData.Item(Uri.parse("content:///no-authority")))
                addItem(ClipData.Item(Uri.EMPTY))
                addItem(ClipData.Item(validUri))
            }
        val intent =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM,
                    arrayListOf(
                        Uri.parse("file:///data/data/secret.db"),
                        Uri.EMPTY,
                    ),
                )
                this.clipData = clipData
            }

        assertEquals(listOf(validUri.toString()), ComposeSmsUriParser.parseComposeAttachmentUris(intent))
        assertTrue(ComposeSmsUriParser.parseComposeAttachmentUris(null).isEmpty())
    }
}
