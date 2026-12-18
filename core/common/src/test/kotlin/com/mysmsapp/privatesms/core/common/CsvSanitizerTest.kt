package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CsvSanitizerTest {
    @Test
    fun `empty and plain text cells remain unchanged`() {
        assertEquals("", CsvSanitizer.escapeCsvCell(""))
        assertEquals("Hello world", CsvSanitizer.escapeCsvCell("Hello world"))
        assertEquals("1499.50", CsvSanitizer.escapeCsvCell("1499.50"))
        assertEquals("HDFC Bank", escapeCsvCell("HDFC Bank"))
    }

    @Test
    fun `rfc 4180 quoting escapes commas, embedded quotes, and newlines`() {
        assertEquals("\"hello, world\"", CsvSanitizer.escapeCsvCell("hello, world"))
        assertEquals("\"say \"\"hi\"\"\"", CsvSanitizer.escapeCsvCell("say \"hi\""))
        assertEquals("\"line1\nline2\"", CsvSanitizer.escapeCsvCell("line1\nline2"))
        assertEquals("\"line1\r\nline2\"", CsvSanitizer.escapeCsvCell("line1\r\nline2"))
    }

    @Test
    fun `unquoted formula payloads are neutralized with leading apostrophe`() {
        assertEquals("'=1+1", CsvSanitizer.escapeCsvCell("=1+1"))
        assertEquals("'+1+1", CsvSanitizer.escapeCsvCell("+1+1"))
        assertEquals("'-1+1", CsvSanitizer.escapeCsvCell("-1+1"))
        assertEquals("'@SUM(A1:A2)", CsvSanitizer.escapeCsvCell("@SUM(A1:A2)"))
    }

    @Test
    fun `comma-quoted and embedded-quote formula payloads are neutralized before rfc 4180 quoting`() {
        assertEquals("\"'@SUM(1,1)\"", CsvSanitizer.escapeCsvCell("@SUM(1,1)"))
        assertEquals("\"'=1+1,quoted_marker\"", CsvSanitizer.escapeCsvCell("=1+1,quoted_marker"))
        assertEquals(
            "\"'=HYPERLINK(\"\"https://example.test\"\",\"\"click\"\")\"",
            CsvSanitizer.escapeCsvCell("=HYPERLINK(\"https://example.test\",\"click\")"),
        )
    }

    @Test
    fun `tab, carriage return, and whitespace-prefixed formula payloads are neutralized`() {
        assertEquals("'\t=1+1", CsvSanitizer.escapeCsvCell("\t=1+1"))
        assertEquals("\"'\r=1+1\"", CsvSanitizer.escapeCsvCell("\r=1+1"))
        assertEquals("'  =1+1", CsvSanitizer.escapeCsvCell("  =1+1"))
        assertEquals("'  +1+1", CsvSanitizer.escapeCsvCell("  +1+1"))
        assertEquals("'  -1+1", CsvSanitizer.escapeCsvCell("  -1+1"))
        assertEquals("'  @SUM(A1)", CsvSanitizer.escapeCsvCell("  @SUM(A1)"))
        assertEquals("\"'\n=1+1\"", CsvSanitizer.escapeCsvCell("\n=1+1"))
        assertEquals("'\tplain", CsvSanitizer.escapeCsvCell("\tplain"))
        assertEquals("\"'\rplain\"", CsvSanitizer.escapeCsvCell("\rplain"))
    }

    @Test
    fun `unquoted cell value never starts with formula trigger after escaping`() {
        val payloads =
            listOf(
                "=1+1",
                "+1+1",
                "-1+1",
                "@SUM(1,1)",
                "\t=1+1",
                "\r=1+1",
                "  =1+1",
                "=1+1,quoted_marker",
            )
        payloads.forEach { payload ->
            val escaped = CsvSanitizer.escapeCsvCell(payload)
            assertFalse(
                startsWithFormulaTrigger(escaped),
                "Escaped cell [$escaped] for payload [$payload] must not start with a formula trigger",
            )
        }
    }

    @Test
    fun `bom and unicode whitespace prefixed formula payloads are neutralized`() {
        assertEquals("'\uFEFF=1+1", CsvSanitizer.escapeCsvCell("\uFEFF=1+1"))
        assertEquals("'\uFEFF  +cmd|' /C calc'!A0", CsvSanitizer.escapeCsvCell("\uFEFF  +cmd|' /C calc'!A0"))
        assertEquals("'\u00A0-1+1", CsvSanitizer.escapeCsvCell("\u00A0-1+1"))
        assertEquals("'\u00A0@SUM(A1:A2)", CsvSanitizer.escapeCsvCell("\u00A0@SUM(A1:A2)"))
        assertEquals("\uFEFFplain text", CsvSanitizer.escapeCsvCell("\uFEFFplain text"))
    }

    @Test
    fun `isFormulaTrigger accurately classifies formula and benign cells`() {
        assertTrue(CsvSanitizer.isFormulaTrigger("=1+1"))
        assertTrue(CsvSanitizer.isFormulaTrigger("  +1"))
        assertTrue(CsvSanitizer.isFormulaTrigger("\uFEFF=HYPERLINK(\"https://example.test\")"))
        assertTrue(CsvSanitizer.isFormulaTrigger("\tvalue"))
        assertTrue(CsvSanitizer.isFormulaTrigger("\rvalue"))
        assertFalse(CsvSanitizer.isFormulaTrigger(""))
        assertFalse(CsvSanitizer.isFormulaTrigger("   "))
        assertFalse(CsvSanitizer.isFormulaTrigger("Normal merchant"))
        assertFalse(CsvSanitizer.isFormulaTrigger("1499.50"))
    }

    @Test
    fun `escapeCsvRow sanitizes and joins cells per RFC 4180`() {
        val row =
            CsvSanitizer.escapeCsvRow(
                "2026-12-18",
                "=CMD|' /C calc'!A0",
                "Cafe, \"Bistro\"",
                "450.00",
            )
        assertEquals("2026-12-18,'=CMD|' /C calc'!A0,\"Cafe, \"\"Bistro\"\"\",450.00", row)
        assertEquals(
            row,
            CsvSanitizer.escapeCsvRow(listOf("2026-12-18", "=CMD|' /C calc'!A0", "Cafe, \"Bistro\"", "450.00")),
        )
    }

    private fun startsWithFormulaTrigger(cell: String): Boolean {
        val unquoted =
            if (cell.length >= 2 && cell.startsWith("\"") && cell.endsWith("\"")) {
                cell.substring(1, cell.length - 1).replace("\"\"", "\"")
            } else {
                cell
            }
        if (unquoted.isEmpty()) return false
        val first = unquoted[0]
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r'
    }
}
