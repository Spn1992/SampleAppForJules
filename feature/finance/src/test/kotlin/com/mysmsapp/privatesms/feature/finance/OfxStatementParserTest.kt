package com.mysmsapp.privatesms.feature.finance

import org.junit.Assert.assertEquals
import org.junit.Test

class OfxStatementParserTest {
    @Test
    fun unescapeXmlEntities_returnsPlainInputUnchangedWhenNoAmpersandPresent() {
        assertEquals("HDFC Bank Savings 1234", OfxStatementParser.unescapeXmlEntities("HDFC Bank Savings 1234"))
        assertEquals("", OfxStatementParser.unescapeXmlEntities(""))
    }

    @Test
    fun unescapeXmlEntities_decodesNamedEntitiesAndLeavesUnknownEntitiesUnchanged() {
        assertEquals(
            "A & B < C > D \"E\" 'F'",
            OfxStatementParser.unescapeXmlEntities("A &amp; B &lt; C &gt; D &quot;E&quot; &apos;F&apos;"),
        )
        assertEquals(
            "Keep &nbsp; and &unknown; intact",
            OfxStatementParser.unescapeXmlEntities("Keep &nbsp; and &unknown; intact"),
        )
    }

    @Test
    fun unescapeXmlEntities_decodesValidDecimalBmpBoundaries() {
        assertEquals("\u0000", OfxStatementParser.unescapeXmlEntities("&#0;"))
        assertEquals("&", OfxStatementParser.unescapeXmlEntities("&#38;"))
        assertEquals("A", OfxStatementParser.unescapeXmlEntities("&#65;"))
        assertEquals("\u20B9", OfxStatementParser.unescapeXmlEntities("&#8377;"))
        assertEquals("\uFFFF", OfxStatementParser.unescapeXmlEntities("&#65535;"))
    }

    @Test
    fun unescapeXmlEntities_decodesValidHexBmpBoundariesCaseInsensitively() {
        assertEquals("\u0000", OfxStatementParser.unescapeXmlEntities("&#x0;"))
        assertEquals("&", OfxStatementParser.unescapeXmlEntities("&#x26;"))
        assertEquals("A", OfxStatementParser.unescapeXmlEntities("&#x41;"))
        assertEquals("\u20B9", OfxStatementParser.unescapeXmlEntities("&#x20b9;"))
        assertEquals("\u20B9", OfxStatementParser.unescapeXmlEntities("&#x20B9;"))
        assertEquals("\uFFFF", OfxStatementParser.unescapeXmlEntities("&#xffff;"))
        assertEquals("\uFFFF", OfxStatementParser.unescapeXmlEntities("&#xFFFF;"))
    }

    @Test
    fun unescapeXmlEntities_preservesNumericEntitiesAboveBmpMaxWithoutThrowing() {
        assertEquals("&#65536;", OfxStatementParser.unescapeXmlEntities("&#65536;"))
        assertEquals("&#128512;", OfxStatementParser.unescapeXmlEntities("&#128512;"))
        assertEquals("&#2147483647;", OfxStatementParser.unescapeXmlEntities("&#2147483647;"))
        assertEquals("&#x10000;", OfxStatementParser.unescapeXmlEntities("&#x10000;"))
        assertEquals("&#x1F600;", OfxStatementParser.unescapeXmlEntities("&#x1F600;"))
        assertEquals("&#x7FFFFFFF;", OfxStatementParser.unescapeXmlEntities("&#x7FFFFFFF;"))
    }

    @Test
    fun unescapeXmlEntities_preservesNumericEntitiesThatOverflowIntWithoutThrowing() {
        assertEquals("&#2147483648;", OfxStatementParser.unescapeXmlEntities("&#2147483648;"))
        assertEquals("&#99999999999999999999;", OfxStatementParser.unescapeXmlEntities("&#99999999999999999999;"))
        assertEquals("&#x80000000;", OfxStatementParser.unescapeXmlEntities("&#x80000000;"))
        assertEquals("&#xFFFFFFFFFFFFFFFF;", OfxStatementParser.unescapeXmlEntities("&#xFFFFFFFFFFFFFFFF;"))
    }

    @Test
    fun unescapeXmlEntities_handlesMixedValidOutOfRangeAndOverflowEntitiesInSingleString() {
        val input = "Coffee &amp; Tea &#x20b9;250 &#65536; &#x10000; &#99999999999999999999; &#xFFFFFFFF; &#65;"
        val expected = "Coffee & Tea \u20B9250 &#65536; &#x10000; &#99999999999999999999; &#xFFFFFFFF; A"
        assertEquals(expected, OfxStatementParser.unescapeXmlEntities(input))
    }
}
