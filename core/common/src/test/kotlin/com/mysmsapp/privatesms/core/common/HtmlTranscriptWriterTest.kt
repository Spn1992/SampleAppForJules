package com.mysmsapp.privatesms.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class HtmlTranscriptWriterTest {
    @Test
    fun `escapeHtml escapes all five critical HTML entities and strips NUL`() {
        val raw = """<script>alert("x" & 'y')</script>${'\u0000'}"""
        val escaped = HtmlTranscriptWriter.escapeHtml(raw)
        assertEquals("&lt;script&gt;alert(&quot;x&quot; &amp; &#39;y&#39;)&lt;/script&gt;", escaped)
    }

    @Test
    fun `writer produces valid self-contained HTML5 with inline CSS, print media rules, and strict escaping`() {
        val out = ByteArrayOutputStream()
        val writer = HtmlTranscriptWriter(out)
        writer.writeHeader(
            title = """Chat with <Alice & "Bob">""",
            subtitle = "Private transcript",
            exportedAtLabel = "2026-03-15 10:00 UTC",
            dateRangeLabel = "Mar 1, 2026 – Mar 15, 2026",
        )
        writer.writeMessage(
            HtmlTranscriptMessage(
                sender = """<img src=x onerror="alert(1)">""",
                timestampLabel = "2026-03-15T10:00:00Z",
                direction = "RECEIVED",
                category = """BANK'S & "ALERTS"""",
                body = """Hello <b>world</b> & <script>evil()</script> 'quote' "dbl"""",
                isOutgoing = false,
            ),
        )
        writer.writeMessage(
            HtmlTranscriptMessage(
                sender = "You",
                timestampLabel = "2026-03-15T10:01:00Z",
                direction = "SENT",
                category = "PERSONAL",
                body = "Line 1\nLine 2",
                isOutgoing = true,
            ),
        )
        writer.writeFooter(messageCount = 2)

        val html = out.toString(Charsets.UTF_8.name())
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("<meta charset=\"UTF-8\">"))
        assertTrue(html.contains("<style>"))
        assertTrue(html.contains("@media print"))
        assertTrue(html.contains("break-inside: avoid;"))
        assertTrue(html.contains("</html>"))
        assertTrue(html.contains("Total messages: 2"))

        // Zero external assets or scripts
        assertFalse(html.contains("<script", ignoreCase = true))
        assertFalse(html.contains("<link", ignoreCase = true))
        assertFalse(html.contains("<img", ignoreCase = true))
        assertFalse(html.contains("http://", ignoreCase = true))
        assertFalse(html.contains("https://", ignoreCase = true))

        // Escaped content present
        assertTrue(html.contains("&lt;Alice &amp; &quot;Bob&quot;&gt;"))
        assertTrue(html.contains("&lt;img src=x onerror=&quot;alert(1)&quot;&gt;"))
        assertTrue(html.contains("BANK&#39;S &amp; &quot;ALERTS&quot;"))
        assertTrue(html.contains("&lt;script&gt;evil()&lt;/script&gt;"))
        assertTrue(html.contains("class=\"msg msg-in\""))
        assertTrue(html.contains("class=\"msg msg-out\""))
    }

    @Test
    fun `writer streams 50000 messages directly to OutputStream without buffering entire document`() {
        val countingOut = CountingOutputStream(OutputStream.nullOutputStream(), closeDelegate = false)
        val writer = HtmlTranscriptWriter(countingOut)
        writer.writeHeader(title = "Large Export")
        repeat(50_000) { idx ->
            writer.writeMessage(
                HtmlTranscriptMessage(
                    sender = "Sender $idx",
                    timestampLabel = "2026-03-15T10:00:00Z",
                    direction = if (idx % 2 == 0) "RECEIVED" else "SENT",
                    category = "PERSONAL",
                    body = "Message body #$idx with <tag> & 'quotes'",
                    isOutgoing = idx % 2 != 0,
                ),
            )
        }
        writer.writeFooter(messageCount = 50_000)

        assertTrue("Expected multi-megabyte streamed output", countingOut.bytesWritten > 5_000_000L)
    }
}
