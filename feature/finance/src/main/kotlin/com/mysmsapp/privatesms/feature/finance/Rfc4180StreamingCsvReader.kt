package com.mysmsapp.privatesms.feature.finance

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

data class CsvStreamRecord(
    val lineNumber: Int,
    val fields: List<String>,
    val rawRecord: String,
)

/**
 * Streaming RFC 4180 UTF-8 CSV reader supporting:
 * - Optional leading UTF-8 BOM (`\uFEFF`)
 * - Quoted fields containing commas, escaped double quotes (`""`), and embedded newlines
 * - CRLF (`\r\n`), LF (`\n`), and legacy CR (`\r`) line terminators
 * - Accurate 1-based physical starting line numbers for per-row error reporting
 */
object Rfc4180StreamingCsvReader {
    private const val UTF8_BOM: Char = '\uFEFF'
    private const val DEFAULT_BUFFER_SIZE: Int = 8192
    const val MAX_ROWS: Int = 50_000
    private const val MAX_FIELD_CHARS: Int = 16_384
    private const val MAX_RAW_RECORD_CHARS: Int = 65_536

    fun readAll(
        inputStream: InputStream,
        maxRows: Int = MAX_ROWS,
    ): List<CsvStreamRecord> {
        val records = ArrayList<CsvStreamRecord>()
        streamRecords(inputStream = inputStream, maxRows = maxRows) { record ->
            records.add(record)
        }
        return records
    }

    fun streamRecords(
        inputStream: InputStream,
        maxRows: Int = MAX_ROWS,
        onRecord: (CsvStreamRecord) -> Unit,
    ) {
        BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8), DEFAULT_BUFFER_SIZE).use { reader ->
            streamRecords(reader = reader, maxRows = maxRows, onRecord = onRecord)
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    fun streamRecords(
        reader: Reader,
        maxRows: Int = MAX_ROWS,
        onRecord: (CsvStreamRecord) -> Unit,
    ) {
        val buffered = if (reader is BufferedReader) reader else BufferedReader(reader, DEFAULT_BUFFER_SIZE)
        var emittedCount = 0
        var physicalLine = 1
        var recordStartLine = 1
        var atStartOfFile = true
        var inQuotes = false
        var atFieldStart = true
        val currentField = StringBuilder()
        val currentRaw = StringBuilder()
        val currentFields = ArrayList<String>()

        fun emitIfNonEmpty(): Boolean {
            val isBlankRecord =
                currentFields.isEmpty() && currentField.isEmpty() && currentRaw.isEmpty()
            if (!isBlankRecord) {
                currentFields.add(currentField.toString())
                val isAllEmptySingleCell = currentFields.size == 1 && currentFields[0].isEmpty()
                if (!isAllEmptySingleCell) {
                    onRecord(
                        CsvStreamRecord(
                            lineNumber = recordStartLine,
                            fields = currentFields.toList(),
                            rawRecord = currentRaw.toString(),
                        ),
                    )
                    emittedCount++
                }
            }
            currentField.setLength(0)
            currentRaw.setLength(0)
            currentFields.clear()
            atFieldStart = true
            inQuotes = false
            return emittedCount < maxRows
        }

        var nextCharInt = buffered.read()
        while (nextCharInt != -1) {
            var ch = nextCharInt.toChar()
            if (atStartOfFile) {
                atStartOfFile = false
                if (ch == UTF8_BOM) {
                    nextCharInt = buffered.read()
                    continue
                }
            }
            val isAtFreshRecord = currentFields.isEmpty() && currentField.isEmpty() && currentRaw.isEmpty()
            if (isAtFreshRecord && !inQuotes) {
                recordStartLine = physicalLine
            }

            if (inQuotes) {
                when (ch) {
                    '"' -> {
                        val peek = buffered.read()
                        if (peek == '"'.code) {
                            appendBounded(currentField, '"', MAX_FIELD_CHARS)
                            appendBounded(currentRaw, "\"\"", MAX_RAW_RECORD_CHARS)
                            nextCharInt = buffered.read()
                            continue
                        } else {
                            inQuotes = false
                            appendBounded(currentRaw, '"', MAX_RAW_RECORD_CHARS)
                            nextCharInt = peek
                            continue
                        }
                    }
                    '\r' -> {
                        val peek = buffered.read()
                        physicalLine++
                        appendBounded(currentField, '\n', MAX_FIELD_CHARS)
                        appendBounded(currentRaw, '\n', MAX_RAW_RECORD_CHARS)
                        nextCharInt = if (peek == '\n'.code) buffered.read() else peek
                        continue
                    }
                    '\n' -> {
                        physicalLine++
                        appendBounded(currentField, '\n', MAX_FIELD_CHARS)
                        appendBounded(currentRaw, '\n', MAX_RAW_RECORD_CHARS)
                    }
                    else -> {
                        appendBounded(currentField, ch, MAX_FIELD_CHARS)
                        appendBounded(currentRaw, ch, MAX_RAW_RECORD_CHARS)
                    }
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (atFieldStart) {
                            inQuotes = true
                            atFieldStart = false
                            appendBounded(currentRaw, '"', MAX_RAW_RECORD_CHARS)
                        } else {
                            appendBounded(currentField, '"', MAX_FIELD_CHARS)
                            appendBounded(currentRaw, '"', MAX_RAW_RECORD_CHARS)
                        }
                    }
                    ',' -> {
                        currentFields.add(currentField.toString())
                        currentField.setLength(0)
                        atFieldStart = true
                        appendBounded(currentRaw, ',', MAX_RAW_RECORD_CHARS)
                    }
                    '\r' -> {
                        val peek = buffered.read()
                        physicalLine++
                        val keepGoing = emitIfNonEmpty()
                        if (!keepGoing) return
                        nextCharInt = if (peek == '\n'.code) buffered.read() else peek
                        continue
                    }
                    '\n' -> {
                        physicalLine++
                        val keepGoing = emitIfNonEmpty()
                        if (!keepGoing) return
                    }
                    else -> {
                        atFieldStart = false
                        appendBounded(currentField, ch, MAX_FIELD_CHARS)
                        appendBounded(currentRaw, ch, MAX_RAW_RECORD_CHARS)
                    }
                }
            }
            nextCharInt = buffered.read()
        }

        if (emittedCount < maxRows) {
            emitIfNonEmpty()
        }
    }

    private fun appendBounded(
        builder: StringBuilder,
        ch: Char,
        limit: Int,
    ) {
        if (builder.length < limit) {
            builder.append(ch)
        }
    }

    private fun appendBounded(
        builder: StringBuilder,
        text: String,
        limit: Int,
    ) {
        val remaining = limit - builder.length
        if (remaining > 0) {
            builder.append(text, 0, minOf(text.length, remaining))
        }
    }
}
