package com.mysmsapp.privatesms.core.telephony.mms.codec

import java.util.Locale

/**
 * High-level input attachment before SMIL + `multipart.related` assembly.
 */
data class MmsAttachmentInput(
    val contentType: String,
    val bytes: ByteArray,
    val filename: String,
    val contentId: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MmsAttachmentInput) return false
        return contentType == other.contentType &&
            filename == other.filename &&
            contentId == other.contentId &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = contentType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + filename.hashCode()
        result = 31 * result + (contentId?.hashCode() ?: 0)
        return result
    }
}

data class SmilSlideElement(
    val mediaTag: SmilMediaTag,
    val src: String,
    val regionId: String? = null,
)

enum class SmilMediaTag(
    val xmlTag: String,
) {
    IMG("img"),
    VIDEO("video"),
    AUDIO("audio"),
    TEXT("text"),
    REF("ref"),
}

data class SmilSlide(
    val durationMillis: Int = DEFAULT_SLIDE_DURATION_MS,
    val elements: List<SmilSlideElement>,
) {
    companion object {
        const val DEFAULT_SLIDE_DURATION_MS: Int = 5_000
    }
}

/**
 * Clean-room OMA MMS SMIL 2.0 XML builder and `application/vnd.wap.multipart.related` assembler.
 * Escapes all attribute values against XML entity / tag injection.
 */
object SmilDocumentBuilder {
    const val SMIL_CONTENT_ID: String = "<smil>"
    const val SMIL_CONTENT_LOCATION: String = "smil.xml"
    const val REGION_IMAGE: String = "Image"
    const val REGION_TEXT: String = "Text"

    private val UNSAFE_FILENAME_CHARS_REGEX = Regex("[^A-Za-z0-9._-]")

    fun buildSmilXml(
        slides: List<SmilSlide>,
        rootWidth: Int = 1080,
        rootHeight: Int = 1920,
    ): String {
        val safeWidth = rootWidth.coerceAtLeast(1)
        val safeHeight = rootHeight.coerceAtLeast(1)
        val sb = StringBuilder(256)
        sb.append("<smil><head><layout>")
        sb
            .append("<root-layout width=\"")
            .append(safeWidth)
            .append("px\" height=\"")
            .append(safeHeight)
            .append("px\"/>")
        sb
            .append("<region id=\"")
            .append(REGION_IMAGE)
            .append("\" left=\"0\" top=\"0\" width=\"100%\" height=\"80%\" fit=\"meet\"/>")
        sb
            .append("<region id=\"")
            .append(REGION_TEXT)
            .append("\" left=\"0\" top=\"80%\" width=\"100%\" height=\"20%\" fit=\"scroll\"/>")
        sb.append("</layout></head><body>")
        for (slide in slides) {
            val dur = slide.durationMillis.coerceAtLeast(1_000)
            sb.append("<par dur=\"").append(dur).append("ms\">")
            for (element in slide.elements) {
                sb.append('<').append(element.mediaTag.xmlTag)
                sb.append(" src=\"").append(escapeXmlAttribute(element.src)).append('"')
                if (element.regionId != null) {
                    sb.append(" region=\"").append(escapeXmlAttribute(element.regionId)).append('"')
                }
                sb.append("/>")
            }
            sb.append("</par>")
        }
        sb.append("</body></smil>")
        return sb.toString()
    }

    /**
     * Packages optional Unicode text (UTF-8 or UTF-16) and media/vCard attachments into
     * an OMA MMS `multipart.related` part list headed by the `<smil>` presentation part.
     */
    fun assembleMultipartRelatedParts(
        textBody: String?,
        textCharsetMibEnum: Int = MmsCharset.MIB_UTF_8,
        attachments: List<MmsAttachmentInput> = emptyList(),
    ): List<MmsPart> {
        val parts = mutableListOf<MmsPart>()
        val slideElements = mutableListOf<SmilSlideElement>()

        attachments.forEachIndexed { index, attachment ->
            val sanitizedFilename = sanitizePartFilename(attachment.filename, fallback = "part_${index + 1}")
            val rawCid =
                (attachment.contentId ?: "att_${index + 1}")
                    .removePrefix("<")
                    .removeSuffix(">")
                    .ifBlank { "att_${index + 1}" }
            val bracketedCid = "<$rawCid>"
            val normalizedMime = attachment.contentType.lowercase(Locale.ROOT)
            val tag = classifyMediaTag(normalizedMime)
            val region =
                when (tag) {
                    SmilMediaTag.IMG, SmilMediaTag.VIDEO -> REGION_IMAGE
                    SmilMediaTag.TEXT -> REGION_TEXT
                    SmilMediaTag.AUDIO, SmilMediaTag.REF -> null
                }
            slideElements +=
                SmilSlideElement(
                    mediaTag = tag,
                    src = "cid:$rawCid",
                    regionId = region,
                )

            val charsetForPart =
                if (normalizedMime.startsWith("text/")) {
                    MmsCharset.MIB_UTF_8
                } else {
                    null
                }

            parts +=
                MmsPart(
                    contentId = bracketedCid,
                    contentLocation = sanitizedFilename,
                    contentType = normalizedMime,
                    charsetMibEnum = charsetForPart,
                    name = sanitizedFilename,
                    filename = sanitizedFilename,
                    payload = attachment.bytes.copyOf(),
                )
        }

        if (!textBody.isNullOrEmpty()) {
            val textFilename = "text_0.txt"
            val textCid = "text_0"
            slideElements +=
                SmilSlideElement(
                    mediaTag = SmilMediaTag.TEXT,
                    src = "cid:$textCid",
                    regionId = REGION_TEXT,
                )
            val encodedTextBytes = MmsCharset.encodeText(textBody, textCharsetMibEnum)
            parts +=
                MmsPart(
                    contentId = "<$textCid>",
                    contentLocation = textFilename,
                    contentType = "text/plain",
                    charsetMibEnum = textCharsetMibEnum,
                    name = textFilename,
                    filename = textFilename,
                    payload = encodedTextBytes,
                )
        }

        val slides =
            if (slideElements.isEmpty()) {
                emptyList()
            } else {
                listOf(SmilSlide(elements = slideElements))
            }
        val smilXml = buildSmilXml(slides)
        val smilPart =
            MmsPart(
                contentId = SMIL_CONTENT_ID,
                contentLocation = SMIL_CONTENT_LOCATION,
                contentType = WspContentTypeCodec.MIME_SMIL,
                charsetMibEnum = MmsCharset.MIB_UTF_8,
                name = SMIL_CONTENT_LOCATION,
                filename = SMIL_CONTENT_LOCATION,
                payload = smilXml.toByteArray(Charsets.UTF_8),
            )

        return buildList(parts.size + 1) {
            add(smilPart)
            addAll(parts)
        }
    }

    fun classifyMediaTag(mimeType: String): SmilMediaTag {
        val lower = mimeType.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("image/") -> SmilMediaTag.IMG
            lower.startsWith("video/") -> SmilMediaTag.VIDEO
            lower.startsWith("audio/") -> SmilMediaTag.AUDIO
            lower == "text/x-vcard" || lower == "text/vcard" || lower == "text/x-vcalendar" -> SmilMediaTag.REF
            lower.startsWith("text/") -> SmilMediaTag.TEXT
            else -> SmilMediaTag.REF
        }
    }

    fun escapeXmlAttribute(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                '\u0000' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun sanitizePartFilename(
        raw: String,
        fallback: String,
    ): String {
        val cleaned =
            raw
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(UNSAFE_FILENAME_CHARS_REGEX, "_")
                .trim('_')
        return cleaned.ifBlank { fallback }
    }
}
