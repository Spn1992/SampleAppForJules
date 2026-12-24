package com.mysmsapp.privatesms.convention

internal object KotlinCommentStripper {
    fun strip(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            val literalEnd = skipLiteralIfAt(source, i)
            if (literalEnd > i) {
                out.append(source, i, literalEnd)
                i = literalEnd
            } else if (source.startsWith("//", i)) {
                i = skipLineComment(source, i, out)
            } else if (source.startsWith("/*", i)) {
                i = skipBlockComment(source, i, out)
            } else {
                out.append(source[i])
                i++
            }
        }
        return out.toString()
    }

    fun skipLiteralIfAt(
        source: String,
        index: Int,
    ): Int {
        if (index !in source.indices) return index
        if (source.startsWith("\"\"\"", index)) {
            val end = source.indexOf("\"\"\"", index + 3)
            return if (end == -1) source.length else end + 3
        }
        val quote = source[index]
        if (quote == '"' || quote == '\'') {
            var i = index + 1
            while (i < source.length) {
                val ch = source[i]
                if (ch == '\\') {
                    i = (i + 2).coerceAtMost(source.length)
                } else if (ch == quote) {
                    return i + 1
                } else {
                    i++
                }
            }
            return source.length
        }
        return index
    }

    private fun skipLineComment(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var i = start + 2
        while (i < source.length && source[i] != '\n') {
            i++
        }
        if (i < source.length) {
            out.append('\n')
            i++
        }
        return i
    }

    private fun skipBlockComment(
        source: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var depth = 1
        var i = start + 2
        var sawNewline = false
        while (i < source.length && depth > 0) {
            when {
                source.startsWith("/*", i) -> {
                    depth++
                    i += 2
                }
                source.startsWith("*/", i) -> {
                    depth--
                    i += 2
                }
                source[i] == '\n' -> {
                    out.append('\n')
                    sawNewline = true
                    i++
                }
                else -> i++
            }
        }
        if (!sawNewline) {
            out.append(' ')
        }
        return i
    }
}
