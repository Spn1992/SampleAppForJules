package com.mysmsapp.privatesms.core.common

/**
 * Shared CSV cell sanitizer and RFC 4180 escaper that neutralizes spreadsheet formula injection
 * payloads (CWE-1236) before applying RFC 4180 quoting.
 */
object CsvSanitizer {
    private val LEADING_FORMULA_TRIGGERS: Set<Char> = setOf('=', '+', '-', '@', '\t', '\r')
    private val NON_WHITESPACE_FORMULA_TRIGGERS: Set<Char> = setOf('=', '+', '-', '@')

    /**
     * Returns `true` if [value] begins with a spreadsheet formula trigger (`=`, `+`, `-`, `@`,
     * `\t`, `\r`) or begins with leading whitespace / Unicode BOM (`\uFEFF`) followed by a
     * formula trigger (`=`, `+`, `-`, `@`).
     */
    fun isFormulaTrigger(value: String): Boolean {
        if (value.isEmpty()) return false
        val firstChar = value[0]
        if (firstChar in LEADING_FORMULA_TRIGGERS) return true
        val firstContentChar = value.firstOrNull { !isIgnorableLeadingChar(it) }
        return firstContentChar != null && firstContentChar in NON_WHITESPACE_FORMULA_TRIGGERS
    }

    /**
     * Neutralizes any cell whose first character or first non-whitespace/non-BOM character is a
     * spreadsheet formula trigger (`=`, `+`, `-`, `@`, `\t`, `\r`) by prefixing a single quote (`'`).
     */
    fun neutralizeFormula(value: String): String = if (isFormulaTrigger(value)) "'$value" else value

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

    /**
     * Sanitizes and RFC 4180-escapes each cell in [cells] and joins them with commas into a
     * single CSV row (without a trailing line break).
     */
    fun escapeCsvRow(cells: Iterable<String>): String = cells.joinToString(separator = ",") { escapeCsvCell(it) }

    /**
     * Vararg convenience overload of [escapeCsvRow].
     */
    fun escapeCsvRow(vararg cells: String): String = cells.joinToString(separator = ",") { escapeCsvCell(it) }

    private fun isIgnorableLeadingChar(ch: Char): Boolean = ch.isWhitespace() || ch == '\uFEFF'
}

/**
 * Convenience top-level alias for [CsvSanitizer.escapeCsvCell].
 */
fun escapeCsvCell(value: String): String = CsvSanitizer.escapeCsvCell(value)
