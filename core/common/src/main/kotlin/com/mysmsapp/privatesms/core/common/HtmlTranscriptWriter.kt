package com.mysmsapp.privatesms.core.common

import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter

/**
 * Single message entry streamed to [HtmlTranscriptWriter].
 * Callers must redact OTP codes from [body] before constructing this record.
 */
data class HtmlTranscriptMessage(
    val sender: String,
    val timestampLabel: String,
    val direction: String,
    val category: String,
    val body: String,
    val isOutgoing: Boolean = false,
)

/**
 * Streaming, self-contained UTF-8 HTML5 transcript writer shared by full-database backup exports
 * and per-conversation inbox exports.
 *
 * Security & offline-first guarantees:
 * - Inline `<style>` CSS only: zero external stylesheets, zero external fonts, zero remote image
 *   URLs, and zero `<script>` tags.
 * - Strict HTML entity escaping (`&`, `<`, `>`, `"`, `'`) on every user/message-derived string.
 * - Constant-memory streaming directly to [OutputStream] (safe for 50,000+ messages).
 * - `@media print` styling prevents clipped message bubbles during browser printing.
 */
class HtmlTranscriptWriter(
    outputStream: OutputStream,
    bufferSizeBytes: Int = DEFAULT_BUFFER_BYTES,
) {
    private val writer = BufferedWriter(OutputStreamWriter(outputStream, Charsets.UTF_8), bufferSizeBytes)
    private var headerWritten = false
    private var footerWritten = false

    fun writeHeader(
        title: String,
        subtitle: String? = null,
        exportedAtLabel: String? = null,
        dateRangeLabel: String? = null,
    ) {
        if (headerWritten) return
        headerWritten = true
        val safeTitle = escapeHtml(title)
        writer.write("<!DOCTYPE html>\n")
        writer.write("<html lang=\"en\">\n")
        writer.write("<head>\n")
        writer.write("<meta charset=\"UTF-8\">\n")
        writer.write("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n")
        writer.write("<title>")
        writer.write(safeTitle)
        writer.write("</title>\n")
        writer.write("<style>\n")
        writer.write(INLINE_CSS)
        writer.write("</style>\n")
        writer.write("</head>\n")
        writer.write("<body>\n")
        writer.write("<main class=\"container\">\n")
        writer.write("<header class=\"doc-header\">\n")
        writer.write("<h1>")
        writer.write(safeTitle)
        writer.write("</h1>\n")
        if (!subtitle.isNullOrBlank()) {
            writer.write("<p class=\"meta\">")
            writer.write(escapeHtml(subtitle))
            writer.write("</p>\n")
        }
        if (!exportedAtLabel.isNullOrBlank()) {
            writer.write("<p class=\"meta\">Exported: ")
            writer.write(escapeHtml(exportedAtLabel))
            writer.write("</p>\n")
        }
        if (!dateRangeLabel.isNullOrBlank()) {
            writer.write("<p class=\"meta\">Date range: ")
            writer.write(escapeHtml(dateRangeLabel))
            writer.write("</p>\n")
        }
        writer.write("<p class=\"notice\">One-time passwords (OTPs) are redacted for security.</p>\n")
        writer.write("</header>\n")
        writer.write("<section class=\"messages\" aria-label=\"Messages\">\n")
    }

    fun writeMessage(message: HtmlTranscriptMessage) {
        val roleClass = if (message.isOutgoing) "msg msg-out" else "msg msg-in"
        writer.write("<article class=\"")
        writer.write(roleClass)
        writer.write("\">\n")
        writer.write("<div class=\"msg-meta\">\n")
        writer.write("<span class=\"sender\">")
        writer.write(escapeHtml(message.sender))
        writer.write("</span>\n")
        if (message.direction.isNotBlank()) {
            writer.write("<span class=\"direction\">")
            writer.write(escapeHtml(message.direction))
            writer.write("</span>\n")
        }
        if (message.category.isNotBlank()) {
            writer.write("<span class=\"badge\">")
            writer.write(escapeHtml(message.category))
            writer.write("</span>\n")
        }
        writer.write("<time class=\"ts\">")
        writer.write(escapeHtml(message.timestampLabel))
        writer.write("</time>\n")
        writer.write("</div>\n")
        writer.write("<div class=\"body\">")
        writer.write(escapeHtml(message.body))
        writer.write("</div>\n")
        writer.write("</article>\n")
    }

    fun writeFooter(messageCount: Int) {
        if (footerWritten) return
        footerWritten = true
        writer.write("</section>\n")
        writer.write("<footer class=\"doc-footer\">Total messages: ")
        writer.write(messageCount.toString())
        writer.write("</footer>\n")
        writer.write("</main>\n")
        writer.write("</body>\n")
        writer.write("</html>\n")
        writer.flush()
    }

    companion object {
        private const val DEFAULT_BUFFER_BYTES = 16 * 1024

        private val INLINE_CSS =
            """
            :root {
              color-scheme: light;
              --bg: #f6f7f9;
              --surface: #ffffff;
              --in-bg: #ffffff;
              --out-bg: #e7f0fe;
              --border: #d8dee6;
              --text: #1a1f29;
              --muted: #526072;
              --badge-bg: #eef2f6;
              --badge-text: #2c3a4b;
            }
            * { box-sizing: border-box; }
            body {
              margin: 0;
              padding: 0;
              background: var(--bg);
              color: var(--text);
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
              font-size: 15px;
              line-height: 1.45;
            }
            .container {
              max-width: 780px;
              margin: 0 auto;
              padding: 20px 16px 32px;
            }
            .doc-header {
              background: var(--surface);
              border: 1px solid var(--border);
              border-radius: 12px;
              padding: 16px 20px;
              margin-bottom: 16px;
            }
            .doc-header h1 {
              margin: 0 0 8px;
              font-size: 20px;
              line-height: 1.3;
            }
            .meta {
              margin: 2px 0;
              color: var(--muted);
              font-size: 13px;
            }
            .notice {
              margin: 8px 0 0;
              color: var(--muted);
              font-size: 12px;
              font-style: italic;
            }
            .messages {
              display: flex;
              flex-direction: column;
              gap: 10px;
            }
            .msg {
              max-width: 88%;
              padding: 12px 14px;
              border-radius: 12px;
              border: 1px solid var(--border);
              background: var(--in-bg);
            }
            .msg-in {
              align-self: flex-start;
              background: var(--in-bg);
            }
            .msg-out {
              align-self: flex-end;
              background: var(--out-bg);
            }
            .msg-meta {
              display: flex;
              flex-wrap: wrap;
              align-items: center;
              gap: 6px 8px;
              margin-bottom: 6px;
              font-size: 12px;
              color: var(--muted);
            }
            .sender {
              font-weight: 600;
              color: var(--text);
            }
            .direction {
              text-transform: uppercase;
              font-size: 11px;
              letter-spacing: 0.03em;
            }
            .badge {
              display: inline-block;
              padding: 1px 7px;
              border-radius: 999px;
              background: var(--badge-bg);
              color: var(--badge-text);
              font-size: 11px;
              font-weight: 500;
            }
            .ts {
              margin-left: auto;
              white-space: nowrap;
            }
            .body {
              white-space: pre-wrap;
              overflow-wrap: anywhere;
              word-break: break-word;
            }
            .doc-footer {
              margin-top: 16px;
              text-align: center;
              color: var(--muted);
              font-size: 12px;
            }
            @media print {
              body {
                background: #ffffff;
                color: #000000;
                font-size: 11pt;
              }
              .container {
                max-width: none;
                padding: 0;
              }
              .doc-header {
                border: 1px solid #999999;
                border-radius: 0;
              }
              .messages {
                display: block;
              }
              .msg {
                max-width: 100%;
                width: 100%;
                margin: 0 0 8pt 0;
                border: 1px solid #cccccc;
                background: #ffffff;
                break-inside: avoid;
                page-break-inside: avoid;
                overflow: visible;
              }
              .msg-out {
                background: #f4f6fa;
              }
              .body {
                overflow: visible;
              }
            }
            """.trimIndent() + "\n"

        /**
         * Strictly escapes `&`, `<`, `>`, `"`, and `'` for safe HTML5 text and attribute output,
         * and strips NUL control characters.
         */
        fun escapeHtml(input: String): String {
            if (input.isEmpty()) return input
            val sb = StringBuilder(input.length + 16)
            for (ch in input) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&#39;")
                    '\u0000' -> Unit
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }
    }
}
