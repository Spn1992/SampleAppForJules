package com.mysmsapp.privatesms.core.telephony.mms.persistence

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.NormalizedMessageTimestamps
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.putMmsDate
import com.mysmsapp.privatesms.core.telephony.putMmsDateSent
import com.mysmsapp.privatesms.core.telephony.readMmsTimestamps
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class PersistedMmsAddress(
    val address: String,
    val addrType: Int,
    val charsetMibEnum: Int,
)

data class PersistedMmsPart(
    val partId: Long,
    val contentType: String,
    val charsetMibEnum: Int?,
    val contentId: String?,
    val contentLocation: String?,
    val name: String?,
    val filename: String?,
    val text: String?,
    val binaryBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PersistedMmsPart) return false
        return partId == other.partId &&
            contentType == other.contentType &&
            charsetMibEnum == other.charsetMibEnum &&
            contentId == other.contentId &&
            contentLocation == other.contentLocation &&
            name == other.name &&
            filename == other.filename &&
            text == other.text &&
            (
                (binaryBytes == null && other.binaryBytes == null) ||
                    (binaryBytes != null && other.binaryBytes != null && binaryBytes.contentEquals(other.binaryBytes))
            )
    }

    override fun hashCode(): Int {
        var result = partId.hashCode()
        result = 31 * result + contentType.hashCode()
        result = 31 * result + (text?.hashCode() ?: 0)
        result = 31 * result + (binaryBytes?.contentHashCode() ?: 0)
        return result
    }
}

data class PersistedMmsRecord(
    val mmsId: Long,
    val messageBox: Int,
    val messageType: Int,
    val subscriptionId: Int,
    val threadId: Long,
    val transactionId: String?,
    val messageId: String?,
    val contentLocation: String?,
    val subject: String?,
    val subjectCharset: Int?,
    val deliveryStatus: Int?,
    val responseStatus: Int?,
    val timestamps: NormalizedMessageTimestamps,
    val addresses: List<PersistedMmsAddress>,
    val parts: List<PersistedMmsPart>,
)

data class PersistedMmsTransferRow(
    val mmsId: Long,
    val messageBox: Int,
    val messageType: Int,
    val subscriptionId: Int,
    val threadId: Long,
    val transactionId: String?,
    val contentLocation: String?,
    val subject: String?,
    val deliveryStatus: Int?,
    val senderAddress: String?,
    val recipientAddresses: List<String>,
)

@Suppress("TooManyFunctions")
interface MmsProviderPersistenceAdapter {
    fun persistOutboundSendReq(
        pdu: SendReqPdu,
        encodedSizeBytes: Int,
        subscriptionId: Int,
        now: EpochMillis,
    ): Long

    fun markOutboundSent(
        mmsId: Long,
        serverMessageId: String?,
        responseStatus: MmsResponseStatus = MmsResponseStatus.OK,
        sentAt: EpochMillis,
    ): Boolean

    fun markOutboundFailed(
        mmsId: Long,
        responseStatus: MmsResponseStatus? = null,
    ): Boolean

    fun markInboundDownloadFailed(
        mmsId: Long,
        retryable: Boolean = true,
    ): Boolean = false

    fun resetOutboundToOutbox(
        mmsId: Long,
        subscriptionId: Int,
        transactionId: String,
        encodedSizeBytes: Int,
        now: EpochMillis,
    ): Boolean

    fun persistNotificationInd(
        pdu: NotificationIndPdu,
        subscriptionId: Int,
        receivedAt: EpochMillis,
    ): Long

    fun persistRetrievedMms(
        pdu: RetrieveConfPdu,
        subscriptionId: Int,
        receivedAt: EpochMillis,
        supersededNotificationMmsId: Long? = null,
    ): Long

    fun applyDeliveryReport(pdu: DeliveryIndPdu): Int

    fun readPersistedMessage(mmsId: Long): PersistedMmsRecord?

    fun readTransferRowForCustody(mmsId: Long): PersistedMmsTransferRow? = null

    fun reconcileAbandonedTransfer(
        mmsId: Long,
        isOutbound: Boolean,
    ): Boolean = false
}

/**
 * Clean-room Kotlin persistence adapter translating decoded `WAP-209` MMS PDUs into
 * Android's system `Telephony.Mms` (`content://mms`, `content://mms/<id>/addr`,
 * and `content://mms/<id>/part`) provider tables.
 *
 * Enforces [TelephonyAccessGuard] before touching any provider URI and writes timestamps
 * in whole epoch seconds via `putMmsDate` / `putMmsDateSent` (`MmsProvider.java:L479`).
 */
@Singleton
class AndroidMmsProviderPersistenceAdapter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val accessGuard: TelephonyAccessGuard,
        private val activeSimProvider: ActiveSimProvider,
    ) : MmsProviderPersistenceAdapter {
        constructor(
            context: Context,
            accessGuard: TelephonyAccessGuard,
        ) : this(
            context = context,
            accessGuard = accessGuard,
            activeSimProvider = EmptyActiveSimProvider,
        )

        private val resolver: ContentResolver
            get() = context.contentResolver

        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long {
            requireHistoricalTelephonyAuthorized()
            val recipients = (pdu.to + pdu.cc + pdu.bcc).map { it.address }.filter { it.isNotBlank() }.toSet()
            val threadId = resolveOrFallbackThreadId(recipients)

            val values =
                ContentValues().apply {
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_OUTBOX)
                    put(Telephony.Mms.MESSAGE_TYPE, MmsMessageType.SEND_REQ.wireOctet)
                    put(Telephony.Mms.MMS_VERSION, pdu.mmsVersion.wireOctet)
                    put(Telephony.Mms.TRANSACTION_ID, pdu.transactionId)
                    put(Telephony.Mms.CONTENT_TYPE, pdu.contentType.normalizedMimeType)
                    put(Telephony.Mms.MESSAGE_SIZE, encodedSizeBytes)
                    put(Telephony.Mms.PRIORITY, pdu.priority.wireOctet)
                    put(Telephony.Mms.EXPIRY, pdu.expirySeconds)
                    put(
                        Telephony.Mms.DELIVERY_REPORT,
                        if (pdu.deliveryReport) Wap209Headers.BOOL_YES else Wap209Headers.BOOL_NO,
                    )
                    put(
                        Telephony.Mms.READ_REPORT,
                        if (pdu.readReport) Wap209Headers.BOOL_YES else Wap209Headers.BOOL_NO,
                    )
                    put(Telephony.Mms.READ, 1)
                    put(Telephony.Mms.SEEN, 1)
                    put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
                    if (threadId > 0L) {
                        put(Telephony.Mms.THREAD_ID, threadId)
                    }
                    putSubjectIfPresent(pdu.subject)
                    putMmsDate(now)
                    putMmsDateSent(now)
                }

            val mmsUri =
                resolver.insert(Telephony.Mms.CONTENT_URI, values)
                    ?: throw IOException("Failed to insert outbound MMS row into Telephony.Mms")
            val mmsId = ContentUris.parseId(mmsUri)

            val fromAddr = pdu.from ?: MmsAddress(INSERT_ADDRESS_TOKEN_SENTINEL)
            insertAddressRow(mmsId, fromAddr, Wap209Headers.FROM)
            pdu.to.forEach { insertAddressRow(mmsId, it, Wap209Headers.TO) }
            pdu.cc.forEach { insertAddressRow(mmsId, it, Wap209Headers.CC) }
            pdu.bcc.forEach { insertAddressRow(mmsId, it, Wap209Headers.BCC) }

            pdu.parts.forEachIndexed { index, part ->
                insertPartRow(mmsId, index, part)
            }
            return mmsId
        }

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean {
            requireInboundCustodyAuthorized()
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val updates =
                ContentValues().apply {
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_SENT)
                    put(Telephony.Mms.RESPONSE_STATUS, responseStatus.wireOctet)
                    if (!serverMessageId.isNullOrBlank()) {
                        put(Telephony.Mms.MESSAGE_ID, serverMessageId)
                    }
                    putMmsDateSent(sentAt)
                }
            return resolver.update(rowUri, updates, null, null) > 0
        }

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean {
            requireInboundCustodyAuthorized()
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val updates =
                ContentValues().apply {
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_FAILED)
                    if (responseStatus != null) {
                        put(Telephony.Mms.RESPONSE_STATUS, responseStatus.wireOctet)
                    }
                }
            return resolver.update(rowUri, updates, null, null) > 0
        }

        override fun markInboundDownloadFailed(
            mmsId: Long,
            retryable: Boolean,
        ): Boolean {
            requireInboundCustodyAuthorized()
            if (mmsId <= 0L) return false
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val status =
                if (retryable) {
                    TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE
                } else {
                    TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE
                }
            val updates =
                ContentValues().apply {
                    put(Telephony.Mms.STATUS, status)
                }
            return resolver.update(rowUri, updates, null, null) > 0
        }

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean {
            requireHistoricalTelephonyAuthorized()
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val updates =
                ContentValues().apply {
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_OUTBOX)
                    put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
                    put(Telephony.Mms.TRANSACTION_ID, transactionId)
                    put(Telephony.Mms.MESSAGE_SIZE, encodedSizeBytes)
                    putNull(Telephony.Mms.RESPONSE_STATUS)
                    putMmsDate(now)
                    putMmsDateSent(now)
                }
            return resolver.update(rowUri, updates, null, null) > 0
        }

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long {
            requireInboundCustodyAuthorized()
            val senderSet = listOfNotNull(pdu.from?.address).filter { it.isNotBlank() }.toSet()
            val threadId = resolveOrFallbackThreadId(senderSet)

            val values =
                ContentValues().apply {
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                    put(Telephony.Mms.MESSAGE_TYPE, MmsMessageType.NOTIFICATION_IND.wireOctet)
                    put(Telephony.Mms.MMS_VERSION, pdu.mmsVersion.wireOctet)
                    put(Telephony.Mms.TRANSACTION_ID, pdu.transactionId)
                    put(Telephony.Mms.CONTENT_LOCATION, pdu.contentLocation)
                    put(Telephony.Mms.MESSAGE_SIZE, pdu.messageSizeBytes)
                    put(Telephony.Mms.EXPIRY, pdu.expirySeconds)
                    put(Telephony.Mms.MESSAGE_CLASS, pdu.messageClass.tokenName)
                    put(Telephony.Mms.READ, 0)
                    put(Telephony.Mms.SEEN, 0)
                    put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
                    if (threadId > 0L) {
                        put(Telephony.Mms.THREAD_ID, threadId)
                    }
                    putSubjectIfPresent(pdu.subject)
                    putMmsDate(receivedAt)
                    putMmsDateSent(EpochMillis.ZERO)
                }

            val mmsUri =
                resolver.insert(Telephony.Mms.CONTENT_URI, values)
                    ?: throw IOException("Failed to insert Notification.ind row into Telephony.Mms")
            val mmsId = ContentUris.parseId(mmsUri)
            pdu.from?.let { insertAddressRow(mmsId, it, Wap209Headers.FROM) }
            return mmsId
        }

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long {
            requireInboundCustodyAuthorized()
            val threadId =
                resolveOrFallbackThreadId(
                    resolveInboundMmsGroupParticipants(pdu = pdu, activeSimProvider = activeSimProvider),
                )

            val carrierSentAt =
                if (pdu.dateEpochSeconds > 0L) {
                    EpochMillis.fromMmsProvider(pdu.dateEpochSeconds)
                } else {
                    EpochMillis.ZERO
                }

            val values =
                buildRetrievedMmsContentValues(
                    pdu = pdu,
                    subscriptionId = subscriptionId,
                    threadId = threadId,
                    receivedAt = receivedAt,
                    carrierSentAt = carrierSentAt,
                )

            val mmsUri =
                resolver.insert(Telephony.Mms.CONTENT_URI, values)
                    ?: throw IOException("Failed to insert Retrieve.conf row into Telephony.Mms")
            val mmsId = ContentUris.parseId(mmsUri)

            pdu.from?.let { insertAddressRow(mmsId, it, Wap209Headers.FROM) }
            pdu.to.forEach { insertAddressRow(mmsId, it, Wap209Headers.TO) }
            pdu.cc.forEach { insertAddressRow(mmsId, it, Wap209Headers.CC) }

            pdu.parts.forEachIndexed { index, part ->
                insertPartRow(mmsId, index, part)
            }

            if (supersededNotificationMmsId != null && supersededNotificationMmsId > 0L) {
                val notifUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, supersededNotificationMmsId)
                runCatching { resolver.delete(notifUri, null, null) }
            }
            return mmsId
        }

        private fun buildRetrievedMmsContentValues(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            threadId: Long,
            receivedAt: EpochMillis,
            carrierSentAt: EpochMillis,
        ): ContentValues =
            ContentValues().apply {
                put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                put(Telephony.Mms.MESSAGE_TYPE, MmsMessageType.RETRIEVE_CONF.wireOctet)
                put(Telephony.Mms.MMS_VERSION, pdu.mmsVersion.wireOctet)
                pdu.transactionId?.takeIf { it.isNotBlank() }?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
                pdu.messageId?.takeIf { it.isNotBlank() }?.let { put(Telephony.Mms.MESSAGE_ID, it) }
                put(Telephony.Mms.CONTENT_TYPE, pdu.contentType.normalizedMimeType)
                put(Telephony.Mms.PRIORITY, pdu.priority.wireOctet)
                put(Telephony.Mms.RETRIEVE_STATUS, pdu.retrieveStatus.wireOctet)
                put(Telephony.Mms.MESSAGE_SIZE, pdu.parts.sumOf { it.payload.size })
                put(Telephony.Mms.READ, 0)
                put(Telephony.Mms.SEEN, 0)
                put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
                if (threadId > 0L) {
                    put(Telephony.Mms.THREAD_ID, threadId)
                }
                putSubjectIfPresent(pdu.subject)
                putMmsDate(receivedAt)
                putMmsDateSent(carrierSentAt)
            }

        /**
         * Updates carrier delivery status on matching sent MMS rows ONLY when an authentic
         * `M-Delivery.ind` (`0x86`) arrives from the carrier MMSC (`SPEC.md` Section 4.1).
         */
        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int {
            requireInboundCustodyAuthorized()
            val updates =
                ContentValues().apply {
                    put(Telephony.Mms.STATUS, pdu.status.wireOctet)
                }
            return resolver.update(
                Telephony.Mms.CONTENT_URI,
                updates,
                "${Telephony.Mms.MESSAGE_ID} = ?",
                arrayOf(pdu.messageId),
            )
        }

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? {
            requireHistoricalTelephonyAuthorized()
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val headerCursor = resolver.query(rowUri, MMS_HEADER_PROJECTION, null, null, null) ?: return null
            headerCursor.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val timestamps = cursor.readMmsTimestamps()
                val messageBox = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                val messageType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                val subId = cursor.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
                val threadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                val txId = cursor.getStringOrNull(Telephony.Mms.TRANSACTION_ID)
                val msgId = cursor.getStringOrNull(Telephony.Mms.MESSAGE_ID)
                val contentLocation = cursor.getStringOrNull(Telephony.Mms.CONTENT_LOCATION)
                val subjectRaw = cursor.getStringOrNull(Telephony.Mms.SUBJECT)
                val subjectCharset = cursor.getIntOrNull(Telephony.Mms.SUBJECT_CHARSET)
                val deliveryStatus = cursor.getIntOrNull(Telephony.Mms.STATUS)
                val responseStatus = cursor.getIntOrNull(Telephony.Mms.RESPONSE_STATUS)

                val addresses = readAddressRows(mmsId)
                val parts = readPartRows(mmsId)

                return PersistedMmsRecord(
                    mmsId = mmsId,
                    messageBox = messageBox,
                    messageType = messageType,
                    subscriptionId = subId,
                    threadId = threadId,
                    transactionId = txId,
                    messageId = msgId,
                    contentLocation = contentLocation,
                    subject = subjectRaw,
                    subjectCharset = subjectCharset,
                    deliveryStatus = deliveryStatus,
                    responseStatus = responseStatus,
                    timestamps = timestamps,
                    addresses = addresses,
                    parts = parts,
                )
            }
        }

        override fun readTransferRowForCustody(mmsId: Long): PersistedMmsTransferRow? {
            requireInboundCustodyAuthorized()
            if (mmsId <= 0L) return null
            val rowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            val headerCursor = resolver.query(rowUri, MMS_HEADER_PROJECTION, null, null, null) ?: return null
            return headerCursor.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val addresses = readAddressRows(mmsId)
                val sender =
                    addresses
                        .firstOrNull {
                            it.addrType == Wap209Headers.FROM &&
                                it.address.isNotBlank() &&
                                !it.address.equals(INSERT_ADDRESS_TOKEN_SENTINEL, ignoreCase = true)
                        }?.address
                val recipients =
                    addresses
                        .filter { it.addrType == Wap209Headers.TO || it.addrType == Wap209Headers.CC }
                        .map { it.address.trim() }
                        .filter { it.isNotEmpty() }
                PersistedMmsTransferRow(
                    mmsId = mmsId,
                    messageBox = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX),
                    messageType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0),
                    subscriptionId = cursor.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1),
                    threadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L),
                    transactionId = cursor.getStringOrNull(Telephony.Mms.TRANSACTION_ID),
                    contentLocation = cursor.getStringOrNull(Telephony.Mms.CONTENT_LOCATION),
                    subject = cursor.getStringOrNull(Telephony.Mms.SUBJECT),
                    deliveryStatus = cursor.getIntOrNull(Telephony.Mms.STATUS),
                    senderAddress = sender,
                    recipientAddresses = recipients,
                )
            }
        }

        override fun reconcileAbandonedTransfer(
            mmsId: Long,
            isOutbound: Boolean,
        ): Boolean {
            val row = readTransferRowForCustody(mmsId) ?: return false
            return if (isOutbound) {
                row.messageBox == Telephony.Mms.MESSAGE_BOX_OUTBOX && markOutboundFailed(mmsId)
            } else {
                row.messageType == MmsMessageType.NOTIFICATION_IND.wireOctet &&
                    markInboundDownloadFailed(mmsId, retryable = true)
            }
        }

        private fun insertAddressRow(
            mmsId: Long,
            address: MmsAddress,
            addrType: Int,
        ) {
            val addrValues =
                ContentValues().apply {
                    put(Telephony.Mms.Addr.MSG_ID, mmsId)
                    put(Telephony.Mms.Addr.ADDRESS, address.address)
                    put(Telephony.Mms.Addr.TYPE, addrType)
                    put(Telephony.Mms.Addr.CHARSET, address.charsetMibEnum)
                }
            resolver.insert(MmsUris.addrUriForMessage(mmsId), addrValues)
        }

        private fun insertPartRow(
            mmsId: Long,
            seqOrder: Int,
            part: MmsPart,
        ) {
            val normalizedMime = part.contentType.lowercase(Locale.ROOT)
            val isInlineText = isInlineTextPart(normalizedMime)
            val partValues =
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

            val insertedPartUri =
                resolver.insert(MmsUris.partUriForMessage(mmsId), partValues)
                    ?: throw IOException("Failed to insert MMS part into Telephony.Mms.Part")

            if (!isInlineText && part.payload.isNotEmpty()) {
                resolver.openOutputStream(insertedPartUri)?.use { output ->
                    output.write(part.payload)
                    output.flush()
                }
            }
        }

        private fun readAddressRows(mmsId: Long): List<PersistedMmsAddress> {
            val addrUri = MmsUris.addrUriForMessage(mmsId)
            val cursor = resolver.query(addrUri, ADDR_PROJECTION, null, null, null) ?: return emptyList()
            return cursor.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val addr = c.getStringOrNull(Telephony.Mms.Addr.ADDRESS) ?: continue
                        val type = c.getIntOrDefault(Telephony.Mms.Addr.TYPE, Wap209Headers.TO)
                        val charset = c.getIntOrDefault(Telephony.Mms.Addr.CHARSET, MmsCharset.MIB_UTF_8)
                        add(PersistedMmsAddress(address = addr, addrType = type, charsetMibEnum = charset))
                    }
                }
            }
        }

        private fun readPartRows(mmsId: Long): List<PersistedMmsPart> {
            val partUri = MmsUris.partUriForMessage(mmsId)
            val cursor = resolver.query(partUri, PART_PROJECTION, null, null, null) ?: return emptyList()
            return cursor.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val partId = c.getLongOrDefault(BaseColumns._ID, 0L)
                        val ct = c.getStringOrNull(Telephony.Mms.Part.CONTENT_TYPE) ?: "application/octet-stream"
                        val charset = c.getIntOrNull(Telephony.Mms.Part.CHARSET)
                        val cid = c.getStringOrNull(Telephony.Mms.Part.CONTENT_ID)
                        val cl = c.getStringOrNull(Telephony.Mms.Part.CONTENT_LOCATION)
                        val name = c.getStringOrNull(Telephony.Mms.Part.NAME)
                        val fn = c.getStringOrNull(Telephony.Mms.Part.FILENAME)
                        val text = c.getStringOrNull(Telephony.Mms.Part.TEXT)
                        val binary =
                            if (!isInlineTextPart(ct) && partId > 0L) {
                                runCatching {
                                    resolver.openInputStream(MmsUris.singlePartUri(partId))?.use { it.readBytes() }
                                }.getOrNull()
                            } else {
                                null
                            }
                        add(
                            PersistedMmsPart(
                                partId = partId,
                                contentType = ct,
                                charsetMibEnum = charset,
                                contentId = cid,
                                contentLocation = cl,
                                name = name,
                                filename = fn,
                                text = text,
                                binaryBytes = binary,
                            ),
                        )
                    }
                }
            }
        }

        private fun ContentValues.putSubjectIfPresent(subject: MmsEncodedText?) {
            if (subject != null && subject.text.isNotEmpty()) {
                put(Telephony.Mms.SUBJECT, subject.text)
                put(Telephony.Mms.SUBJECT_CHARSET, subject.charsetMibEnum)
            }
        }

        private fun isInlineTextPart(mimeType: String): Boolean {
            val lower = mimeType.lowercase(Locale.ROOT)
            return lower == "text/plain" || lower == "text/html" || lower == WspContentTypeCodec.MIME_SMIL
        }

        private fun resolveOrFallbackThreadId(recipients: Set<String>): Long {
            if (recipients.isEmpty()) return 0L
            return runCatching {
                Telephony.Threads.getOrCreateThreadId(context, recipients)
            }.getOrDefault(0L)
        }

        private fun requireInboundCustodyAuthorized() {
            if (!accessGuard.canAcceptInboundCustody()) {
                throw IllegalStateException(
                    "Blocked Telephony.Mms custody access while ROLE_SMS is not held",
                )
            }
        }

        private fun requireHistoricalTelephonyAuthorized() {
            if (!accessGuard.canReadHistoricalTelephony()) {
                throw IllegalStateException(
                    "Blocked Telephony.Mms access while onboarding is incomplete or ROLE_SMS is not held",
                )
            }
        }

        private fun Cursor.getStringOrNull(column: String): String? {
            val idx = getColumnIndex(column)
            return if (idx >= 0 && !isNull(idx)) getString(idx) else null
        }

        private fun Cursor.getIntOrNull(column: String): Int? {
            val idx = getColumnIndex(column)
            return if (idx >= 0 && !isNull(idx)) getInt(idx) else null
        }

        private fun Cursor.getIntOrDefault(
            column: String,
            default: Int,
        ): Int = getIntOrNull(column) ?: default

        private fun Cursor.getLongOrDefault(
            column: String,
            default: Long,
        ): Long {
            val idx = getColumnIndex(column)
            return if (idx >= 0 && !isNull(idx)) getLong(idx) else default
        }

        companion object {
            const val INSERT_ADDRESS_TOKEN_SENTINEL: String = "insert-address-token"

            private val MMS_HEADER_PROJECTION =
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.DATE_SENT,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.MESSAGE_TYPE,
                    Telephony.Mms.SUBSCRIPTION_ID,
                    Telephony.Mms.THREAD_ID,
                    Telephony.Mms.TRANSACTION_ID,
                    Telephony.Mms.MESSAGE_ID,
                    Telephony.Mms.CONTENT_LOCATION,
                    Telephony.Mms.SUBJECT,
                    Telephony.Mms.SUBJECT_CHARSET,
                    Telephony.Mms.STATUS,
                    Telephony.Mms.RESPONSE_STATUS,
                )

            private val ADDR_PROJECTION =
                arrayOf(
                    Telephony.Mms.Addr.ADDRESS,
                    Telephony.Mms.Addr.TYPE,
                    Telephony.Mms.Addr.CHARSET,
                )

            private val PART_PROJECTION =
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.CHARSET,
                    Telephony.Mms.Part.CONTENT_ID,
                    Telephony.Mms.Part.CONTENT_LOCATION,
                    Telephony.Mms.Part.NAME,
                    Telephony.Mms.Part.FILENAME,
                    Telephony.Mms.Part.TEXT,
                )

            fun isConfirmedDelivered(record: PersistedMmsRecord): Boolean = record.deliveryStatus == MmsDeliveryStatus.RETRIEVED.wireOctet
        }
    }

internal fun resolveActiveSimSelfNumbers(activeSimProvider: ActiveSimProvider): Set<String> =
    runCatching {
        if (activeSimProvider.hasReadPhoneStatePermission()) {
            activeSimProvider.getActiveSimPhoneNumbers()
        } else {
            emptySet()
        }
    }.getOrDefault(emptySet())

internal fun resolveInboundMmsGroupParticipants(
    pdu: RetrieveConfPdu,
    activeSimProvider: ActiveSimProvider,
): Set<String> {
    val rawParticipants =
        buildList {
            listOfNotNull(pdu.from)
                .plus(pdu.to)
                .plus(pdu.cc)
                .forEach { addr ->
                    addr.address
                        .trim()
                        .takeIf {
                            it.isNotEmpty() &&
                                !it.equals(
                                    AndroidMmsProviderPersistenceAdapter.INSERT_ADDRESS_TOKEN_SENTINEL,
                                    ignoreCase = true,
                                )
                        }?.let(::add)
                }
        }
    val selfNumbers = resolveActiveSimSelfNumbers(activeSimProvider)
    return ActiveSimProvider
        .filterOutSelfNumbers(rawParticipants, selfNumbers)
        .ifEmpty { rawParticipants.distinct() }
        .toSet()
}
