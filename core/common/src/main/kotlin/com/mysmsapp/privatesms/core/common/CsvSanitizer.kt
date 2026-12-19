package com.mysmsapp.privatesms.core.common

/**
 * Shared CSV cell sanitizer and RFC 4180 escaper that neutralizes spreadsheet formula injection
 * payloads (CWE-1236) before applying RFC 4180 quoting.
 */
object CsvSanitizer {
    private const val BOM_CODE_POINT: Int = 0xFEFF
    private val LEADING_FORMULA_TRIGGERS: Set<Char> = setOf('=', '+', '-', '@', '\t', '\r')
    private val NON_WHITESPACE_FORMULA_TRIGGERS: Set<Char> = setOf('=', '+', '-', '@')

    /**
     * Returns `true` if [value] begins with a spreadsheet formula trigger (`=`, `+`, `-`, `@`,
     * `\t`, `\r`) or begins with leading invisible/zero-width Unicode format characters
     * (`Character.FORMAT`, BOM `\uFEFF`, ISO control / identifier-ignorable characters) and/or
     * whitespace followed by a formula trigger.
     */
    fun isFormulaTrigger(value: String): Boolean {
        if (value.isEmpty()) return false
        if (value[0] in LEADING_FORMULA_TRIGGERS) return true

        var index = 0
        var seenNonInvisible = false
        var triggerFound = false
        var done = false
        while (index < value.length && !done) {
            val codePoint = value.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            if (charCount == 1) {
                val ch = value[index]
                when {
                    (!seenNonInvisible && ch in LEADING_FORMULA_TRIGGERS) ||
                        ch in NON_WHITESPACE_FORMULA_TRIGGERS -> {
                        triggerFound = true
                        done = true
                    }

                    !isIgnorableLeadingCodePoint(codePoint) -> done = true
                    !isInvisibleLeadingCodePoint(codePoint) -> seenNonInvisible = true
                }
            } else if (!isIgnorableLeadingCodePoint(codePoint)) {
                done = true
            }
            index += charCount
        }
        return triggerFound
    }

    /**
     * Neutralizes any cell whose first character or first non-ignorable character (skipping
     * leading whitespace, BOM, zero-width / Unicode format, and control characters) is a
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

    private fun isInvisibleLeadingCodePoint(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return codePoint == BOM_CODE_POINT ||
            type == Character.FORMAT.toInt() ||
            (Character.isISOControl(codePoint) && !isLineOrTabControl(codePoint)) ||
            Character.isIdentifierIgnorable(codePoint)
    }

    private fun isIgnorableLeadingCodePoint(codePoint: Int): Boolean =
        Character.isWhitespace(codePoint) ||
            Character.isSpaceChar(codePoint) ||
            isInvisibleLeadingCodePoint(codePoint) ||
            Character.isISOControl(codePoint)

    private fun isLineOrTabControl(codePoint: Int): Boolean = codePoint == '\t'.code || codePoint == '\r'.code || codePoint == '\n'.code
}

/**
 * Convenience top-level alias for [CsvSanitizer.escapeCsvCell].
 */
fun escapeCsvCell(value: String): String = CsvSanitizer.escapeCsvCell(value)
