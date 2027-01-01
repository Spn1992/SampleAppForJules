package com.mysmsapp.privatesms.core.telephony

import android.content.ContentValues
import android.provider.Telephony
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader

internal fun buildMmsPduContentValues(
    pdu: MmsPduHeader,
    resolvedThreadId: Long,
): ContentValues =
    ContentValues().apply {
        putMmsPduCoreFields(pdu, resolvedThreadId)
        putMmsPduOptionalMetadata(pdu)
        putMmsPduDeliveryAndStatusFields(pdu)
    }

private fun ContentValues.putMmsPduCoreFields(
    pdu: MmsPduHeader,
    resolvedThreadId: Long,
) {
    put(Telephony.Mms.THREAD_ID, resolvedThreadId)
    put(Telephony.Mms.MESSAGE_BOX, pdu.msgBox)
    put(Telephony.Mms.DATE, pdu.dateSeconds)
    put(Telephony.Mms.DATE_SENT, pdu.dateSentSeconds)
    put(Telephony.Mms.READ, if (pdu.read) 1 else 0)
    put(Telephony.Mms.SEEN, if (pdu.seen) 1 else 0)
    put(Telephony.Mms.CONTENT_TYPE, pdu.contentType)
    put(Telephony.Mms.MESSAGE_TYPE, pdu.pduMessageType)
    put(Telephony.Mms.MMS_VERSION, pdu.mmsVersion)
    put(Telephony.Mms.PRIORITY, pdu.priority)
    put(Telephony.Mms.LOCKED, if (pdu.locked) 1 else 0)
    put(Telephony.Mms.SUBSCRIPTION_ID, pdu.subId)
    put(Telephony.Mms.TEXT_ONLY, if (pdu.textOnly) 1 else 0)
}

private fun ContentValues.putMmsPduOptionalMetadata(pdu: MmsPduHeader) {
    pdu.messageIdHeader?.let { put(Telephony.Mms.MESSAGE_ID, it) }
    pdu.subject?.let { put(Telephony.Mms.SUBJECT, it) }
    pdu.subjectCharset?.let { put(Telephony.Mms.SUBJECT_CHARSET, it) }
    pdu.contentLocation?.let { put(Telephony.Mms.CONTENT_LOCATION, it) }
    pdu.expiry?.let { put(Telephony.Mms.EXPIRY, it) }
    pdu.messageClass?.let { put(Telephony.Mms.MESSAGE_CLASS, it) }
    pdu.messageSize?.let { put(Telephony.Mms.MESSAGE_SIZE, it) }
    pdu.transactionId?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
    pdu.contentClass?.let { put(Telephony.Mms.CONTENT_CLASS, it) }
    pdu.creator?.let { put(Telephony.Mms.CREATOR, it) }
}

private fun ContentValues.putMmsPduDeliveryAndStatusFields(pdu: MmsPduHeader) {
    pdu.readReport?.let { put(Telephony.Mms.READ_REPORT, it) }
    pdu.reportAllowed?.let { put(Telephony.Mms.REPORT_ALLOWED, it) }
    pdu.responseStatus?.let { put(Telephony.Mms.RESPONSE_STATUS, it) }
    pdu.status?.let { put(Telephony.Mms.STATUS, it) }
    pdu.retrieveStatus?.let { put(Telephony.Mms.RETRIEVE_STATUS, it) }
    pdu.retrieveText?.let { put(Telephony.Mms.RETRIEVE_TEXT, it) }
    pdu.retrieveTextCharset?.let { put(Telephony.Mms.RETRIEVE_TEXT_CHARSET, it) }
    pdu.readStatus?.let { put(Telephony.Mms.READ_STATUS, it) }
    pdu.responseText?.let { put(Telephony.Mms.RESPONSE_TEXT, it) }
    pdu.deliveryTime?.let { put(Telephony.Mms.DELIVERY_TIME, it) }
    pdu.deliveryReport?.let { put(Telephony.Mms.DELIVERY_REPORT, it) }
}

internal fun buildMmsAddrContentValues(
    newPduId: Long,
    addr: MmsAddressEntry,
): ContentValues =
    contentValuesOf(
        Telephony.Mms.Addr.MSG_ID to newPduId,
        Telephony.Mms.Addr.ADDRESS to addr.address,
        Telephony.Mms.Addr.TYPE to addr.addrType,
        Telephony.Mms.Addr.CHARSET to addr.charset,
    )

internal fun buildMmsPartContentValues(
    newPduId: Long,
    part: MmsPartEntry,
): ContentValues =
    ContentValues().apply {
        put(Telephony.Mms.Part.MSG_ID, newPduId)
        put(Telephony.Mms.Part.SEQ, part.seq)
        put(Telephony.Mms.Part.CONTENT_TYPE, part.contentType)
        part.name?.let { put(Telephony.Mms.Part.NAME, it) }
        part.charset?.let { put(Telephony.Mms.Part.CHARSET, it) }
        part.contentDisposition?.let { put(Telephony.Mms.Part.CONTENT_DISPOSITION, it) }
        part.fileName?.let { put(Telephony.Mms.Part.FILENAME, it) }
        part.contentId?.let { put(Telephony.Mms.Part.CONTENT_ID, it) }
        part.contentLocation?.let { put(Telephony.Mms.Part.CONTENT_LOCATION, it) }
        part.contentTransferEncoding?.let { put(Telephony.Mms.Part.CT_TYPE, it) }
        if (!part.isBinaryMediaPart && part.textContent != null) {
            put(Telephony.Mms.Part.TEXT, part.textContent)
        }
    }
