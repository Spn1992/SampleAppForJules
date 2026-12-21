package com.mysmsapp.privatesms.core.common

import android.util.Xml
import org.xmlpull.v1.XmlSerializer
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Shared XML 1.0 sanitization and streaming [XmlSerializer] factory used by backup and per-chat
 * exporters across feature modules.
 */
object XmlExportSupport {
    private const val XML_VALID_TAB = 0x09
    private const val XML_VALID_LF = 0x0A
    private const val XML_VALID_CR = 0x0D
    private const val XML_VALID_BMP_MIN = 0x20
    private const val XML_VALID_BMP_MAX = 0xD7FF
    private const val XML_VALID_PRIVATE_MIN = 0xE000
    private const val XML_VALID_PRIVATE_MAX = 0xFFFD

    /**
     * Strips characters illegal in XML 1.0 (control characters other than TAB/LF/CR, lone
     * UTF-16 surrogates, and U+FFFE/U+FFFF) while preserving all valid Unicode including emoji
     * surrogate pairs.
     */
    fun sanitizeXmlText(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        var index = 0
        while (index < input.length) {
            val ch = input[index]
            if (Character.isHighSurrogate(ch)) {
                if (index + 1 < input.length && Character.isLowSurrogate(input[index + 1])) {
                    sb.append(ch)
                    sb.append(input[index + 1])
                    index += 2
                } else {
                    index += 1
                }
                continue
            }
            if (Character.isLowSurrogate(ch)) {
                index += 1
                continue
            }
            if (isValidXml10BmpCodePoint(ch.code)) {
                sb.append(ch)
            }
            index += 1
        }
        return sb.toString()
    }

    /**
     * Creates a streaming [XmlSerializer], preferring Android's [Xml.newSerializer] and falling
     * back to [FallbackStreamingXmlSerializer] when running plain non-Robolectric JVM unit tests.
     */
    fun createXmlSerializer(): XmlSerializer = runCatching { Xml.newSerializer() }.getOrNull() ?: createFallbackXmlSerializer()

    internal fun createFallbackXmlSerializer(): XmlSerializer = FallbackStreamingXmlSerializer()

    private fun isValidXml10BmpCodePoint(code: Int): Boolean =
        code == XML_VALID_TAB ||
            code == XML_VALID_LF ||
            code == XML_VALID_CR ||
            code in XML_VALID_BMP_MIN..XML_VALID_BMP_MAX ||
            code in XML_VALID_PRIVATE_MIN..XML_VALID_PRIVATE_MAX
}

/**
 * Minimal UTF-8 streaming [XmlSerializer] fallback used ONLY when running plain non-Robolectric
 * JVM unit tests where `android.util.Xml.newSerializer()` is stubbed out. On Android devices and
 * Robolectric tests, `Xml.newSerializer()` is always used directly.
 */
@Suppress("TooManyFunctions")
private class FallbackStreamingXmlSerializer : XmlSerializer {
    private var writer: BufferedWriter? = null
    private var openTagPending = false

    override fun setOutput(
        os: OutputStream,
        encoding: String?,
    ) {
        val charset = encoding?.let { Charset.forName(it) } ?: StandardCharsets.UTF_8
        writer = BufferedWriter(OutputStreamWriter(os, charset))
    }

    override fun setOutput(writer: Writer) {
        this.writer = if (writer is BufferedWriter) writer else BufferedWriter(writer)
    }

    override fun startDocument(
        encoding: String?,
        standalone: Boolean?,
    ) {
        val enc = encoding ?: StandardCharsets.UTF_8.name()
        val standaloneAttr = standalone?.let { if (it) " standalone='yes'" else " standalone='no'" }.orEmpty()
        writer?.write("<?xml version='1.0' encoding='$enc'$standaloneAttr ?>")
    }

    override fun endDocument() {
        closeOpenTagIfNeeded()
        writer?.flush()
    }

    override fun startTag(
        namespace: String?,
        name: String,
    ): XmlSerializer {
        closeOpenTagIfNeeded()
        writer?.write("<")
        writer?.write(name)
        openTagPending = true
        return this
    }

    override fun attribute(
        namespace: String?,
        name: String,
        value: String,
    ): XmlSerializer {
        writer?.write(" ")
        writer?.write(name)
        writer?.write("=\"")
        writeEscapedAttribute(value)
        writer?.write("\"")
        return this
    }

    override fun endTag(
        namespace: String?,
        name: String,
    ): XmlSerializer {
        if (openTagPending) {
            writer?.write(" />")
            openTagPending = false
        } else {
            writer?.write("</")
            writer?.write(name)
            writer?.write(">")
        }
        return this
    }

    override fun text(text: String): XmlSerializer {
        closeOpenTagIfNeeded()
        for (ch in text) {
            when (ch) {
                '&' -> writer?.write("&amp;")
                '<' -> writer?.write("&lt;")
                '>' -> writer?.write("&gt;")
                else -> writer?.write(ch.code)
            }
        }
        return this
    }

    override fun flush() {
        writer?.flush()
    }

    private fun closeOpenTagIfNeeded() {
        if (openTagPending) {
            writer?.write(">")
            openTagPending = false
        }
    }

    private fun writeEscapedAttribute(value: String) {
        for (ch in value) {
            when (ch) {
                '&' -> writer?.write("&amp;")
                '<' -> writer?.write("&lt;")
                '>' -> writer?.write("&gt;")
                '"' -> writer?.write("&quot;")
                '\'' -> writer?.write("&apos;")
                '\n' -> writer?.write("&#10;")
                '\r' -> writer?.write("&#13;")
                '\t' -> writer?.write("&#9;")
                else -> writer?.write(ch.code)
            }
        }
    }

    override fun setFeature(
        name: String,
        state: Boolean,
    ) = Unit

    override fun getFeature(name: String): Boolean = false

    override fun setProperty(
        name: String,
        value: Any?,
    ) = Unit

    override fun getProperty(name: String): Any? = null

    override fun setPrefix(
        prefix: String,
        namespace: String,
    ) = Unit

    override fun getPrefix(
        namespace: String,
        generatePrefix: Boolean,
    ): String? = null

    override fun getDepth(): Int = 0

    override fun getNamespace(): String? = null

    override fun getName(): String? = null

    override fun text(
        buf: CharArray,
        start: Int,
        len: Int,
    ): XmlSerializer = text(String(buf, start, len))

    override fun cdsect(text: String) = Unit

    override fun entityRef(text: String) = Unit

    override fun processingInstruction(text: String) = Unit

    override fun comment(text: String) = Unit

    override fun docdecl(text: String) = Unit

    override fun ignorableWhitespace(text: String) = Unit
}
