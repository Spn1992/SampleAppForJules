package com.mysmsapp.privatesms.feature.finance

import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader

class CsvInputLimitExceededException(
    message: String,
) : IllegalArgumentException(message)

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
    const val MAX_COLUMNS_PER_RECORD: Int = 128
    const val MAX_TOTAL_INPUT_BYTES: Long = 16L * 1024L * 1024L
    const val MAX_TOTAL_INPUT_CHARS: Long = 16L * 1024L * 1024L
    const val MAX_TOTAL_BUFFERED_CHARS: Long = 16L * 1024L * 1024L
    private const val MAX_FIELD_CHARS: Int = 16_384
    private const val MAX_RAW_RECORD_CHARS: Int = 65_536

    fun boundedInputStream(
        inputStream: InputStream,
        maxBytes: Long = MAX_TOTAL_INPUT_BYTES,
    ): InputStream {
        if (inputStream is BoundedCsvInputStream && inputStream.maxBytes <= maxBytes) {
            return inputStream
        }
        return BoundedCsvInputStream(inputStream = inputStream, maxBytes = maxBytes)
    }

    fun readAll(
        inputStream: InputStream,
        maxRows: Int = MAX_ROWS,
        maxBytes: Long = MAX_TOTAL_INPUT_BYTES,
        maxColumnsPerRecord: Int = MAX_COLUMNS_PER_RECORD,
        maxTotalBufferedChars: Long = MAX_TOTAL_BUFFERED_CHARS,
    ): List<CsvStreamRecord> {
        val records = ArrayList<CsvStreamRecord>()
        var totalBufferedChars = 0L
        streamRecords(
            inputStream = inputStream,
            maxRows = maxRows,
            maxBytes = maxBytes,
            maxColumnsPerRecord = maxColumnsPerRecord,
        ) { record ->
            totalBufferedChars += record.rawRecord.length.toLong() + record.fields.sumOf { it.length.toLong() }
            if (totalBufferedChars > maxTotalBufferedChars) {
                throw CsvInputLimitExceededException(
                    "CSV content exceeds maximum buffered character limit of $maxTotalBufferedChars",
                )
            }
            records.add(record)
        }
        return records
    }

    fun streamRecords(
        inputStream: InputStream,
        maxRows: Int = MAX_ROWS,
        maxBytes: Long = MAX_TOTAL_INPUT_BYTES,
        maxColumnsPerRecord: Int = MAX_COLUMNS_PER_RECORD,
        onRecord: (CsvStreamRecord) -> Unit,
    ) {
        val bounded = boundedInputStream(inputStream = inputStream, maxBytes = maxBytes)
        BufferedReader(InputStreamReader(bounded, Charsets.UTF_8), DEFAULT_BUFFER_SIZE).use { reader ->
            streamRecords(
                reader = reader,
                maxRows = maxRows,
                maxColumnsPerRecord = maxColumnsPerRecord,
                maxTotalInputChars = MAX_TOTAL_INPUT_CHARS,
                onRecord = onRecord,
            )
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    fun streamRecords(
        reader: Reader,
        maxRows: Int = MAX_ROWS,
        maxColumnsPerRecord: Int = MAX_COLUMNS_PER_RECORD,
        maxTotalInputChars: Long = MAX_TOTAL_INPUT_CHARS,
        onRecord: (CsvStreamRecord) -> Unit,
    ) {
        val buffered = if (reader is BufferedReader) reader else BufferedReader(reader, DEFAULT_BUFFER_SIZE)
        var emittedCount = 0
        var totalCharsRead = 0L
        var physicalLine = 1
        var recordStartLine = 1
        var atStartOfFile = true
        var inQuotes = false
        var atFieldStart = true
        val currentField = StringBuilder()
        val currentRaw = StringBuilder()
        val currentFields = ArrayList<String>()

        fun readNextChar(): Int {
            val ch = buffered.read()
            if (ch != -1) {
                totalCharsRead++
                if (totalCharsRead > maxTotalInputChars) {
                    throw CsvInputLimitExceededException(
                        "CSV input exceeds maximum character limit of $maxTotalInputChars",
                    )
                }
            }
            return ch
        }

        fun emitIfNonEmpty(): Boolean {
            val isBlankRecord =
                currentFields.isEmpty() && currentField.isEmpty() && currentRaw.isEmpty()
            if (!isBlankRecord) {
                if (currentFields.size >= maxColumnsPerRecord) {
                    throw CsvInputLimitExceededException(
                        "CSV row $recordStartLine exceeds maximum of $maxColumnsPerRecord columns",
                    )
                }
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

        var nextCharInt = readNextChar()
        while (nextCharInt != -1) {
            val ch = nextCharInt.toChar()
            if (atStartOfFile) {
                atStartOfFile = false
                if (ch == UTF8_BOM) {
                    nextCharInt = readNextChar()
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
                        val peek = readNextChar()
                        if (peek == '"'.code) {
                            appendBounded(currentField, '"', MAX_FIELD_CHARS)
                            appendBounded(currentRaw, "\"\"", MAX_RAW_RECORD_CHARS)
                            nextCharInt = readNextChar()
                            continue
                        } else {
                            inQuotes = false
                            appendBounded(currentRaw, '"', MAX_RAW_RECORD_CHARS)
                            nextCharInt = peek
                            continue
                        }
                    }
                    '\r' -> {
                        val peek = readNextChar()
                        physicalLine++
                        appendBounded(currentField, '\n', MAX_FIELD_CHARS)
                        appendBounded(currentRaw, '\n', MAX_RAW_RECORD_CHARS)
                        nextCharInt = if (peek == '\n'.code) readNextChar() else peek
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
                        if (currentFields.size + 1 >= maxColumnsPerRecord) {
                            throw CsvInputLimitExceededException(
                                "CSV row $recordStartLine exceeds maximum of $maxColumnsPerRecord columns",
                            )
                        }
                        currentFields.add(currentField.toString())
                        currentField.setLength(0)
                        atFieldStart = true
                        appendBounded(currentRaw, ',', MAX_RAW_RECORD_CHARS)
                    }
                    '\r' -> {
                        val peek = readNextChar()
                        physicalLine++
                        val keepGoing = emitIfNonEmpty()
                        if (!keepGoing) return
                        nextCharInt = if (peek == '\n'.code) readNextChar() else peek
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
            nextCharInt = readNextChar()
        }

        if (emittedCount < maxRows) {
            emitIfNonEmpty()
        }
    }

    private class BoundedCsvInputStream(
        inputStream: InputStream,
        val maxBytes: Long,
    ) : FilterInputStream(inputStream) {
        private var totalBytesRead: Long = 0L

        override fun read(): Int {
            val value = super.read()
            if (value != -1) {
                totalBytesRead++
                if (totalBytesRead > maxBytes) {
                    throw CsvInputLimitExceededException(
                        "CSV input exceeds maximum byte limit of $maxBytes bytes",
                    )
                }
            }
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            val remainingPlusOne = (maxBytes - totalBytesRead) + 1L
            val toRead = minOf(len.toLong(), remainingPlusOne.coerceAtLeast(1L)).toInt()
            val count = super.read(b, off, toRead)
            if (count > 0) {
                totalBytesRead += count.toLong()
                if (totalBytesRead > maxBytes) {
                    throw CsvInputLimitExceededException(
                        "CSV input exceeds maximum byte limit of $maxBytes bytes",
                    )
                }
            }
            return count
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
