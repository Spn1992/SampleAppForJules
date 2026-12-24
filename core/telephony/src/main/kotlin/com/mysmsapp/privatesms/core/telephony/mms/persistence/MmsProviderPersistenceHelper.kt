package com.mysmsapp.privatesms.core.telephony.mms.persistence

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.Telephony
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.putMmsDateSent
import java.io.IOException
import java.util.Locale

internal object MmsProviderPersistenceHelper {
    fun isInlineTextMime(mimeType: String): Boolean {
        val lower = mimeType.lowercase(Locale.ROOT)
        return lower == "text/plain" || lower == "text/html" || lower == WspContentTypeCodec.MIME_SMIL
    }

    fun insertAddressRow(
        resolver: ContentResolver,
        mmsId: Long,
        address: MmsAddress,
        addrType: Int,
    ): Uri {
        val values =
            contentValuesOf(
                Telephony.Mms.Addr.MSG_ID to mmsId,
                Telephony.Mms.Addr.ADDRESS to address.address,
                Telephony.Mms.Addr.TYPE to addrType,
                Telephony.Mms.Addr.CHARSET to address.charsetMibEnum,
            )
        return resolver.insert(MmsUris.addrUriForMessage(mmsId), values)
            ?: throw IOException("Failed to insert MMS address row into Telephony.Mms.Addr")
    }

    fun insertPartRow(
        resolver: ContentResolver,
        mmsId: Long,
        seqOrder: Int,
        part: MmsPart,
    ): Uri {
        val normalizedMime = part.contentType.lowercase(Locale.ROOT)
        val isInlineText = isInlineTextMime(normalizedMime)
        val partValues = buildPartValues(mmsId, seqOrder, part, normalizedMime, isInlineText)
        val insertedPartUri =
            resolver.insert(MmsUris.partUriForMessage(mmsId), partValues)
                ?: throw IOException("Failed to insert MMS part into Telephony.Mms.Part")
        if (!isInlineText && part.payload.isNotEmpty()) {
            writeBinaryPart(resolver, insertedPartUri, part.payload)
        }
        return insertedPartUri
    }

    private fun buildPartValues(
        mmsId: Long,
        seqOrder: Int,
        part: MmsPart,
        normalizedMime: String,
        isInlineText: Boolean,
    ): ContentValues =
        ContentValues().apply {
            put(Telephony.Mms.Part.MSG_ID, mmsId)
            put(Telephony.Mms.Part.SEQ, if (normalizedMime == WspContentTypeCodec.MIME_SMIL) -1 else seqOrder)
            put(Telephony.Mms.Part.CONTENT_TYPE, normalizedMime)
            val effectiveCharset = part.charsetMibEnum ?: if (isInlineText) MmsCharset.MIB_UTF_8 else null
            effectiveCharset?.let { put(Telephony.Mms.Part.CHARSET, it) }
            part.contentId?.let { put(Telephony.Mms.Part.CONTENT_ID, it) }
            part.contentLocation?.let { put(Telephony.Mms.Part.CONTENT_LOCATION, it) }
            part.name?.let { put(Telephony.Mms.Part.NAME, it) }
            part.filename?.let { put(Telephony.Mms.Part.FILENAME, it) }
            if (isInlineText) {
                put(Telephony.Mms.Part.TEXT, part.decodeTextPayload().orEmpty())
            }
        }

    private fun writeBinaryPart(
        resolver: ContentResolver,
        partUri: Uri,
        payload: ByteArray,
    ) {
        val output =
            resolver.openOutputStream(partUri)
                ?: throw IOException("Failed to open output stream for MMS binary part")
        output.use { stream ->
            stream.write(payload)
            stream.flush()
        }
    }

    fun ContentValues.putMmsExpiry(
        expirySeconds: Long,
        expiryIsRelative: Boolean,
        baseTimestamp: EpochMillis,
    ) {
        val resolvedExpirySeconds =
            if (expiryIsRelative) {
                val baseSeconds = baseTimestamp.toMmsProviderSeconds()
                val clampedOffset = expirySeconds.coerceAtLeast(0L)
                if (baseSeconds > Long.MAX_VALUE - clampedOffset) {
                    Long.MAX_VALUE
                } else {
                    baseSeconds + clampedOffset
                }
            } else {
                expirySeconds
            }
        put(Telephony.Mms.EXPIRY, resolvedExpirySeconds)
    }

    fun ContentValues.putMmsSubjectIfPresent(subject: MmsEncodedText?) {
        if (subject != null && subject.text.isNotBlank()) {
            put(Telephony.Mms.SUBJECT, subject.text)
            put(Telephony.Mms.SUBJECT_CHARSET, subject.charsetMibEnum)
        }
    }

    fun ContentValues.putRetrieveConfCommonMetadata(
        pdu: RetrieveConfPdu,
        threadId: Long? = null,
        writeZeroDateSent: Boolean = false,
    ) {
        put(Telephony.Mms.MESSAGE_TYPE, MmsMessageType.RETRIEVE_CONF.wireOctet)
        put(Telephony.Mms.CONTENT_TYPE, pdu.contentType.normalizedMimeType)
        put(Telephony.Mms.RETRIEVE_STATUS, pdu.retrieveStatus.wireOctet)
        put(Telephony.Mms.MESSAGE_SIZE, pdu.parts.sumOf { it.payload.size })
        if (threadId != null && threadId > 0L) {
            put(Telephony.Mms.THREAD_ID, threadId)
        }
        pdu.transactionId?.takeIf { it.isNotBlank() }?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
        pdu.messageId?.takeIf { it.isNotBlank() }?.let { put(Telephony.Mms.MESSAGE_ID, it) }
        putMmsSubjectIfPresent(pdu.subject)
        if (pdu.dateEpochSeconds > 0L) {
            putMmsDateSent(EpochMillis.fromMmsProvider(pdu.dateEpochSeconds))
        } else if (writeZeroDateSent) {
            putMmsDateSent(EpochMillis.ZERO)
        }
    }
}
