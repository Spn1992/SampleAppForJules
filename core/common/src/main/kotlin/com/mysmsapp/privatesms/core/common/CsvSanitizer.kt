package com.mysmsapp.privatesms.core.common

/**
 * Shared CSV cell sanitizer and RFC 4180 escaper that neutralizes spreadsheet formula injection
 * payloads (CWE-1236) before applying RFC 4180 quoting.
 */
object CsvSanitizer {
    private val LEADING_FORMULA_TRIGGERS: Set<Char> = setOf('=', '+', '-', '@', '\t', '\r')
    private val NON_WHITESPACE_FORMULA_TRIGGERS: Set<Char> = setOf('=', '+', '-', '@')

    /**
     * Neutralizes any cell whose first character or first non-whitespace character is a
     * spreadsheet formula trigger (`=`, `+`, `-`, `@`, `\t`, `\r`) by prefixing a single quote (`'`).
     */
    fun neutralizeFormula(value: String): String {
        if (value.isEmpty()) return value
        val firstChar = value[0]
        val firstNonWhitespace = value.firstOrNull { !it.isWhitespace() }
        val isTrigger =
            firstChar in LEADING_FORMULA_TRIGGERS ||
                (firstNonWhitespace != null && firstNonWhitespace in NON_WHITESPACE_FORMULA_TRIGGERS)
        return if (isTrigger) "'$value" else value
    }

    /**
     * Neutralizes leading formula triggers and then applies RFC 4180 double-quoting and embedded
     * quote doubling (`"` -> `""`) whenever the neutralized string contains `,`, `"`, `\n`, or `\r`.
     */
    fun escapeCsvCell(value: String): String {
        val neutralized = neutralizeFormula(value)
        val needsQuoting = neutralized.any { ch -> ch == ',' || ch == '"' || ch == '\n' || ch == '\r' }
        return if (needsQuoting) {
            "\"${neutralized.replace("\"", "\"\"")}\""
        } else {
            neutralized
        }
    }
}

/**
 * Convenience top-level alias for [CsvSanitizer.escapeCsvCell].
 */
fun escapeCsvCell(value: String): String = CsvSanitizer.escapeCsvCell(value)
