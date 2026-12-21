package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.nio.charset.StandardCharsets

class XmlExportSupportTest {
    @Test
    fun `sanitizeXmlText strips illegal XML 1_0 control characters while preserving tab, lf, and cr`() {
        val input = "A\u0000B\u0008C\tD\nE\u000BF\u000CG\rH\u001FI\uFFFEJ\uFFFFK"
        assertEquals("ABC\tD\nEFG\rHIJK", XmlExportSupport.sanitizeXmlText(input))
        assertEquals("", XmlExportSupport.sanitizeXmlText(""))
    }

    @Test
    fun `sanitizeXmlText preserves valid surrogate pairs and drops lone surrogates`() {
        val emoji = "\uD83D\uDE00"
        val loneHigh = "\uD83D"
        val loneLow = "\uDE00"
        val input = "Hi $emoji$loneHigh there $loneLow end$loneHigh"
        assertEquals("Hi $emoji there  end", XmlExportSupport.sanitizeXmlText(input))
    }

    @Test
    fun `fallback XML serializer streams valid escaped XML to OutputStream`() {
        val out = ByteArrayOutputStream()
        val serializer = XmlExportSupport.createFallbackXmlSerializer()
        serializer.setOutput(out, StandardCharsets.UTF_8.name())
        serializer.startDocument(StandardCharsets.UTF_8.name(), true)
        serializer.text("\n")
        serializer.startTag(null, "smses")
        serializer.attribute(null, "count", "1")
        serializer.text("\n  ")
        serializer.startTag(null, "sms")
        serializer.attribute(null, "body", "a & b < c > d \"e\" 'f'\nline2\r\tend")
        serializer.endTag(null, "sms")
        serializer.text("\n  ")
        serializer.startTag(null, "note")
        serializer.text("x < y & z > 0")
        serializer.text(" [extra]".toCharArray(), 1, 7)
        serializer.endTag(null, "note")
        serializer.text("\n")
        serializer.endTag(null, "smses")
        serializer.endDocument()
        serializer.flush()

        val xml = out.toString(StandardCharsets.UTF_8.name())
        assertEquals(
            "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n" +
                "<smses count=\"1\">\n" +
                "  <sms body=\"a &amp; b &lt; c &gt; d &quot;e&quot; &apos;f&apos;&#10;line2&#13;&#9;end\" />\n" +
                "  <note>x &lt; y &amp; z &gt; 0[extra]</note>\n" +
                "</smses>",
            xml,
        )
    }

    @Test
    fun `fallback XML serializer supports Writer output and createXmlSerializer returns usable instance`() {
        val writer = StringWriter()
        val serializer = XmlExportSupport.createFallbackXmlSerializer()
        serializer.setOutput(writer)
        serializer.startDocument(null, false)
        serializer.startTag(null, "root")
        serializer.endTag(null, "root")
        serializer.endDocument()

        assertEquals("<?xml version='1.0' encoding='UTF-8' standalone='no' ?><root />", writer.toString())
        assertNotNull(XmlExportSupport.createXmlSerializer())
    }
}
