package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.RemoteException
import android.provider.Telephony
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resource-scoped lazy [Sequence] whose underlying cursor or I/O handle is guaranteed to be
 * released on [close] even when iteration terminates early or throws.
 */
interface CloseableSequence<out T> : AutoCloseable {
    fun asSequence(): Sequence<T>

    companion object {
        fun <T> from(iterable: Iterable<T>): CloseableSequence<T> =
            object : CloseableSequence<T> {
                override fun asSequence(): Sequence<T> = iterable.asSequence()

                override fun close() = Unit
            }
    }
}

data class ProviderMmsPartDescriptor(
    val partId: Long,
    val seqOrder: Int,
    val seq: Int,
    val contentType: String,
    val name: String? = null,
    val charset: Int? = null,
    val contentDisposition: String? = null,
    val fileName: String? = null,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val contentTransferEncoding: String? = null,
    val textContent: String? = null,
    val dataPath: String? = null,
) {
    val hasBinaryDataStream: Boolean
        get() =
            !dataPath.isNullOrBlank() ||
                (
                    textContent == null &&
                        !contentType.equals("application/smil", ignoreCase = true) &&
                        !contentType.startsWith("text/plain", ignoreCase = true)
                )
}

data class ProviderMmsRecord(
    val pdu: MmsPduHeader,
    val addresses: List<MmsAddressEntry>,
    val parts: List<ProviderMmsPartDescriptor>,
)

data class ProviderMessageMetadata(
    val providerId: Long,
    val dateEpochMillis: Long,
    val isRead: Boolean,
    val status: Int? = null,
    val subId: Int = -1,
    val isOutbound: Boolean? = null,
)

data class ProviderSyncDelta(
    val newRows: List<ProviderMessageMetadata>,
    val totalProviderRowCount: Int? = null,
    val hasMore: Boolean = false,
    val unreadProviderIds: Set<Long>? = null,
)

data class InsertedProviderMessage(
    val providerId: Long,
    val threadId: Long,
    val providerUri: String,
)

class PartialSmsBatchInsertException(
    val insertedByIndex: Map<Int, InsertedProviderMessage>,
    val failedIndex: Int,
    cause: Throwable,
) : IOException(
        "Failed to insert SMS batch at index $failedIndex after inserting ${insertedByIndex.size} row(s).",
        cause,
    )

/**
 * Abstraction over Android's `TelephonyProvider` (`content://sms`, `content://mms`,
 * `content://mms/<id>/addr`, `content://mms/<id>/part`).
 */
@Suppress("TooManyFunctions")
interface TelephonyProviderGateway {
    fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope?

    fun readMmsRecord(providerPduId: Long): ProviderMmsRecord?

    fun openMmsPartInputStream(partId: Long): InputStream

    fun listAllSmsEnvelopes(): List<SmsEnvelope>

    fun listAllMmsRecords(): List<ProviderMmsRecord>

    fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(listAllMmsRecords())

    fun openMmsRecordStream(
        selection: String?,
        selectionArgs: Array<String>?,
    ): CloseableSequence<ProviderMmsRecord> = openMmsRecordStream()

    fun listSmsMetadata(): List<ProviderMessageMetadata> =
        listAllSmsEnvelopes().map { sms ->
            ProviderMessageMetadata(
                providerId = sms.originalProviderId,
                dateEpochMillis = sms.dateMillis,
                isRead = sms.read,
                status = sms.status,
                subId = sms.subId,
                isOutbound = ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(sms.smsType),
            )
        }

    fun listMmsMetadata(): List<ProviderMessageMetadata> =
        listAllMmsRecords().map { mms ->
            ProviderMessageMetadata(
                providerId = mms.pdu.originalPduId,
                dateEpochMillis = EpochMillis.fromMmsProvider(mms.pdu.dateSeconds).value,
                isRead = mms.pdu.read,
                status = mms.pdu.status,
                subId = mms.pdu.subId,
                isOutbound = ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(mms.pdu.msgBox),
            )
        }

    fun querySmsSyncDelta(
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta {
        val all = listSmsMetadata()
        val newer = all.filter { it.providerId > afterProviderId }.sortedBy { it.providerId }
        val page = newer.take(limit)
        return ProviderSyncDelta(
            newRows = page,
            totalProviderRowCount = all.size,
            hasMore = newer.size > limit,
            unreadProviderIds =
                all
                    .asSequence()
                    .filter { !it.isRead }
                    .map { it.providerId }
                    .toHashSet(),
        )
    }

    fun queryMmsSyncDelta(
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta {
        val all = listMmsMetadata()
        val newer = all.filter { it.providerId > afterProviderId }.sortedBy { it.providerId }
        val page = newer.take(limit)
        return ProviderSyncDelta(
            newRows = page,
            totalProviderRowCount = all.size,
            hasMore = newer.size > limit,
            unreadProviderIds =
                all
                    .asSequence()
                    .filter { !it.isRead }
                    .map { it.providerId }
                    .toHashSet(),
        )
    }

    fun listUnreadSmsProviderIds(): Set<Long>? =
        listSmsMetadata()
            .asSequence()
            .filter { !it.isRead }
            .map { it.providerId }
            .toHashSet()

    fun listUnreadMmsProviderIds(): Set<Long>? =
        listMmsMetadata()
            .asSequence()
            .filter { !it.isRead }
            .map { it.providerId }
            .toHashSet()

    fun listSmsMetadataByIds(providerSmsIds: Collection<Long>): List<ProviderMessageMetadata> {
        val idSet = providerSmsIds.toHashSet()
        if (idSet.isEmpty()) return emptyList()
        return listSmsMetadata().filter { it.providerId in idSet }
    }

    fun listMmsMetadataByIds(providerPduIds: Collection<Long>): List<ProviderMessageMetadata> {
        val idSet = providerPduIds.toHashSet()
        if (idSet.isEmpty()) return emptyList()
        return listMmsMetadata().filter { it.providerId in idSet }
    }

    fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> = providerSmsIds.mapNotNull { readSmsEnvelope(it) }

    fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> = providerPduIds.mapNotNull { readMmsRecord(it) }

    fun deleteSms(providerSmsId: Long): Boolean

    fun deleteMms(providerPduId: Long): Boolean

    fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int = providerSmsIds.distinct().count { deleteSms(it) }

    fun deleteMmsBatch(providerPduIds: Collection<Long>): Int = providerPduIds.distinct().count { deleteMms(it) }

    fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage

    @Suppress("TooGenericExceptionCaught")
    fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> {
        if (envelopes.isEmpty()) return emptyList()
        val inserted = ArrayList<InsertedProviderMessage>(envelopes.size)
        val insertedByIndex = LinkedHashMap<Int, InsertedProviderMessage>(envelopes.size)
        for (index in envelopes.indices) {
            try {
                val item = insertSms(envelopes[index])
                inserted += item
                insertedByIndex[index] = item
            } catch (t: Throwable) {
                if (insertedByIndex.isNotEmpty()) {
                    throw PartialSmsBatchInsertException(insertedByIndex, index, t)
                }
                throw t
            }
        }
        return inserted
    }

    fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage

    fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String
}

/**
 * Production Android `ContentResolver` implementation reading and writing `Telephony.Sms`
 * and `Telephony.Mms` (`pdu`, `addr`, `part`, and `_data` attachment streams).
 */
class AndroidTelephonyProviderGateway(
    private val context: Context,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
) : TelephonyProviderGateway {
    private val resolver: ContentResolver
        get() = context.contentResolver

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String =
        when (protocol) {
            MessageProtocol.SMS -> ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId).toString()
            MessageProtocol.MMS -> ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerId).toString()
        }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
        val uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerSmsId)
        return resolver.query(uri, SMS_ENVELOPE_PROJECTION, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.toSmsEnvelope() else null
        }
    }

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> {
        val results = mutableListOf<SmsEnvelope>()
        resolver
            .query(
                Telephony.Sms.CONTENT_URI,
                SMS_ENVELOPE_PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    results += cursor.toSmsEnvelope()
                }
            }
        return results
    }

    override fun listSmsMetadata(): List<ProviderMessageMetadata> {
        val results = mutableListOf<ProviderMessageMetadata>()
        resolver
            .query(
                Telephony.Sms.CONTENT_URI,
                SMS_METADATA_PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLongOrDefault(Telephony.Sms._ID, -1L)
                    if (id <= 0L) continue
                    results += ProviderMetadataQueries.run { cursor.toSmsProviderMetadata(id) }
                }
            }
        return results
    }

    override fun listMmsMetadata(): List<ProviderMessageMetadata> {
        val results = mutableListOf<ProviderMessageMetadata>()
        resolver
            .query(
                Telephony.Mms.CONTENT_URI,
                MMS_METADATA_PROJECTION,
                null,
                null,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLongOrDefault(Telephony.Mms._ID, -1L)
                    if (id <= 0L) continue
                    results += ProviderMetadataQueries.run { cursor.toMmsProviderMetadata(id) }
                }
            }
        return results
    }

    override fun querySmsSyncDelta(
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta = ProviderMetadataQueries.querySmsDelta(resolver, afterProviderId, limit)

    override fun queryMmsSyncDelta(
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta = ProviderMetadataQueries.queryMmsDelta(resolver, afterProviderId, limit)

    override fun listSmsMetadataByIds(providerSmsIds: Collection<Long>): List<ProviderMessageMetadata> =
        ProviderMetadataQueries.querySmsByIds(resolver, providerSmsIds)

    override fun listMmsMetadataByIds(providerPduIds: Collection<Long>): List<ProviderMessageMetadata> =
        ProviderMetadataQueries.queryMmsByIds(resolver, providerPduIds)

    override fun listUnreadSmsProviderIds(): Set<Long>? =
        ProviderMetadataQueries.queryUnreadIds(
            resolver = resolver,
            uri = Telephony.Sms.CONTENT_URI,
            idColumn = Telephony.Sms._ID,
            readColumn = Telephony.Sms.READ,
        )

    override fun listUnreadMmsProviderIds(): Set<Long>? =
        ProviderMetadataQueries.queryUnreadIds(
            resolver = resolver,
            uri = Telephony.Mms.CONTENT_URI,
            idColumn = Telephony.Mms._ID,
            readColumn = Telephony.Mms.READ,
        )

    override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> {
        val distinctIds = providerSmsIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val results = ArrayList<SmsEnvelope>(distinctIds.size)
        for (chunk in distinctIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
            readSmsEnvelopesChunk(chunk, results)
        }
        return results
    }

    private fun readSmsEnvelopesChunk(
        chunk: List<Long>,
        results: MutableList<SmsEnvelope>,
    ) {
        val chunkSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${Telephony.Sms._ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        resolver
            .query(
                Telephony.Sms.CONTENT_URI,
                SMS_ENVELOPE_PROJECTION,
                selection,
                selectionArgs,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val envelope = cursor.toSmsEnvelope()
                    if (envelope.originalProviderId in chunkSet) {
                        results += envelope
                    }
                }
            }
    }

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? {
        val pduUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerPduId)
        val header =
            resolver.query(pduUri, MMS_PDU_PROJECTION, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.toMmsPduHeader() else null
            } ?: return null

        val addrs = readMmsAddresses(providerPduId)
        val parts = readMmsParts(providerPduId)
        return ProviderMmsRecord(pdu = header, addresses = addrs, parts = parts)
    }

    override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> {
        val distinctIds = providerPduIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()

        val headers = ArrayList<MmsPduHeader>(distinctIds.size)
        for (chunk in distinctIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
            readMmsHeadersChunk(chunk, headers)
        }
        if (headers.isEmpty()) return emptyList()

        val pduIds = headers.map { it.originalPduId }
        val addrsByPduId = readMmsAddressesBatch(pduIds)
        val partsByPduId = readMmsPartsBatch(pduIds)
        return headers.map { header ->
            ProviderMmsRecord(
                pdu = header,
                addresses = addrsByPduId[header.originalPduId].orEmpty(),
                parts = partsByPduId[header.originalPduId].orEmpty(),
            )
        }
    }

    private fun readMmsHeadersChunk(
        chunk: List<Long>,
        headers: MutableList<MmsPduHeader>,
    ) {
        val chunkSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${Telephony.Mms._ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        resolver
            .query(
                Telephony.Mms.CONTENT_URI,
                MMS_PDU_PROJECTION,
                selection,
                selectionArgs,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val header = cursor.toMmsPduHeader()
                    if (header.originalPduId in chunkSet) {
                        headers += header
                    }
                }
            }
    }

    override fun listAllMmsRecords(): List<ProviderMmsRecord> {
        val headers = mutableListOf<MmsPduHeader>()
        resolver
            .query(
                Telephony.Mms.CONTENT_URI,
                MMS_PDU_PROJECTION,
                null,
                null,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val header = cursor.toMmsPduHeader()
                    if (header.originalPduId > 0L) {
                        headers += header
                    }
                }
            }
        if (headers.isEmpty()) return emptyList()

        val pduIds = headers.map { it.originalPduId }
        val addrsByPduId = readMmsAddressesBatch(pduIds)
        val partsByPduId = readMmsPartsBatch(pduIds)
        return headers.map { header ->
            ProviderMmsRecord(
                pdu = header,
                addresses = addrsByPduId[header.originalPduId].orEmpty(),
                parts = partsByPduId[header.originalPduId].orEmpty(),
            )
        }
    }

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = openMmsRecordStream(selection = null, selectionArgs = null)

    override fun openMmsRecordStream(
        selection: String?,
        selectionArgs: Array<String>?,
    ): CloseableSequence<ProviderMmsRecord> {
        val cursor = queryMmsStreamCursor(resolver, MMS_PDU_PROJECTION, selection, selectionArgs)
        val addrCollectionSupported = AtomicBoolean(true)
        val partCollectionSupported = AtomicBoolean(true)
        return CursorBackedMmsRecordStream(
            cursor = cursor,
            readAddressesBatch = { pduIds -> readMmsAddressesBatch(pduIds, addrCollectionSupported) },
            readPartsBatch = { pduIds -> readMmsPartsBatch(pduIds, partCollectionSupported) },
            batchSize = MMS_STREAM_PREFETCH_BATCH_SIZE,
        )
    }

    override fun openMmsPartInputStream(partId: Long): InputStream {
        val partUri = MmsUris.singlePartUri(partId)
        return resolver.openInputStream(partUri)
            ?: throw IOException("TelephonyProvider returned null InputStream for $partUri")
    }

    override fun deleteSms(providerSmsId: Long): Boolean {
        val uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerSmsId)
        return resolver.delete(uri, null, null) > 0
    }

    override fun deleteMms(providerPduId: Long): Boolean {
        val uri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerPduId)
        return resolver.delete(uri, null, null) > 0
    }

    override fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int =
        deleteProviderRowsByIdsBatch(resolver, Telephony.Sms.CONTENT_URI, Telephony.Sms._ID, providerSmsIds)

    override fun deleteMmsBatch(providerPduIds: Collection<Long>): Int =
        deleteProviderRowsByIdsBatch(resolver, Telephony.Mms.CONTENT_URI, Telephony.Mms._ID, providerPduIds)

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val resolvedThreadId =
            resolveThreadIdOrFallback(
                recipients = setOf(envelope.address),
                fallbackThreadId = envelope.originalThreadId,
            )
        val values = buildSmsContentValues(envelope, resolvedThreadId)
        val insertedUri =
            resolver.insert(Telephony.Sms.CONTENT_URI, values)
                ?: throw IOException("Failed to insert archived SMS into TelephonyProvider.")
        val newId = ContentUris.parseId(insertedUri)
        return InsertedProviderMessage(
            providerId = newId,
            threadId = resolvedThreadId,
            providerUri = insertedUri.toString(),
        )
    }

    @Suppress("TooGenericExceptionCaught")
    override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> {
        if (envelopes.isEmpty()) return emptyList()
        if (envelopes.size == 1) return listOf(insertSms(envelopes.first()))

        val threadIdCache = HashMap<String, Long>()
        val resolvedThreadIds = LongArray(envelopes.size)
        val valuesList =
            envelopes.mapIndexed { index, envelope ->
                val resolvedThreadId =
                    threadIdCache.getOrPut(envelope.address) {
                        resolveThreadIdOrFallback(
                            recipients = setOf(envelope.address),
                            fallbackThreadId = envelope.originalThreadId,
                        )
                    }
                resolvedThreadIds[index] = resolvedThreadId
                buildSmsContentValues(envelope, resolvedThreadId)
            }

        val batchResults = tryApplySmsInsertBatch(resolver, valuesList)
        val insertedByIndex = extractValidSmsBatchResults(batchResults, envelopes.size, resolvedThreadIds)
        if (insertedByIndex.size < envelopes.size) {
            fillMissingSmsBatchRowsSequentially(envelopes, insertedByIndex, ::insertSms)
        }
        return envelopes.indices.map { index -> insertedByIndex.getValue(index) }
    }

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage {
        val participantAddresses = resolveMmsThreadParticipants(envelope.addresses)
        val resolvedThreadId =
            resolveThreadIdOrFallback(
                recipients = participantAddresses,
                fallbackThreadId = envelope.pdu.originalThreadId,
            )

        val pdu = envelope.pdu
        val pduValues =
            ContentValues().apply {
                put(Telephony.Mms.THREAD_ID, resolvedThreadId)
                put(Telephony.Mms.MESSAGE_BOX, pdu.msgBox)
                put(Telephony.Mms.DATE, pdu.dateSeconds)
                put(Telephony.Mms.DATE_SENT, pdu.dateSentSeconds)
                put(Telephony.Mms.READ, if (pdu.read) 1 else 0)
                put(Telephony.Mms.SEEN, if (pdu.seen) 1 else 0)
                pdu.messageIdHeader?.let { put(Telephony.Mms.MESSAGE_ID, it) }
                pdu.subject?.let { put(Telephony.Mms.SUBJECT, it) }
                pdu.subjectCharset?.let { put(Telephony.Mms.SUBJECT_CHARSET, it) }
                put(Telephony.Mms.CONTENT_TYPE, pdu.contentType)
                pdu.contentLocation?.let { put(Telephony.Mms.CONTENT_LOCATION, it) }
                pdu.expiry?.let { put(Telephony.Mms.EXPIRY, it) }
                pdu.messageClass?.let { put(Telephony.Mms.MESSAGE_CLASS, it) }
                put(Telephony.Mms.MESSAGE_TYPE, pdu.pduMessageType)
                put(Telephony.Mms.MMS_VERSION, pdu.mmsVersion)
                pdu.messageSize?.let { put(Telephony.Mms.MESSAGE_SIZE, it) }
                put(Telephony.Mms.PRIORITY, pdu.priority)
                pdu.readReport?.let { put(Telephony.Mms.READ_REPORT, it) }
                pdu.reportAllowed?.let { put(Telephony.Mms.REPORT_ALLOWED, it) }
                pdu.responseStatus?.let { put(Telephony.Mms.RESPONSE_STATUS, it) }
                pdu.status?.let { put(Telephony.Mms.STATUS, it) }
                pdu.transactionId?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
                pdu.retrieveStatus?.let { put(Telephony.Mms.RETRIEVE_STATUS, it) }
                pdu.retrieveText?.let { put(Telephony.Mms.RETRIEVE_TEXT, it) }
                pdu.retrieveTextCharset?.let { put(Telephony.Mms.RETRIEVE_TEXT_CHARSET, it) }
                pdu.readStatus?.let { put(Telephony.Mms.READ_STATUS, it) }
                pdu.contentClass?.let { put(Telephony.Mms.CONTENT_CLASS, it) }
                pdu.responseText?.let { put(Telephony.Mms.RESPONSE_TEXT, it) }
                pdu.deliveryTime?.let { put(Telephony.Mms.DELIVERY_TIME, it) }
                pdu.deliveryReport?.let { put(Telephony.Mms.DELIVERY_REPORT, it) }
                put(Telephony.Mms.LOCKED, if (pdu.locked) 1 else 0)
                put(Telephony.Mms.SUBSCRIPTION_ID, pdu.subId)
                put(Telephony.Mms.TEXT_ONLY, if (pdu.textOnly) 1 else 0)
                pdu.creator?.let { put(Telephony.Mms.CREATOR, it) }
            }

        val insertedPduUri =
            resolver.insert(Telephony.Mms.CONTENT_URI, pduValues)
                ?: throw IOException("Failed to insert archived MMS PDU into TelephonyProvider.")
        val newPduId = ContentUris.parseId(insertedPduUri)

        try {
            val addrUri = MmsUris.addrUriForMessage(newPduId)
            envelope.addresses.sortedBy { it.seqOrder }.forEach { addr ->
                val addrValues =
                    contentValuesOf(
                        Telephony.Mms.Addr.MSG_ID to newPduId,
                        Telephony.Mms.Addr.ADDRESS to addr.address,
                        Telephony.Mms.Addr.TYPE to addr.addrType,
                        Telephony.Mms.Addr.CHARSET to addr.charset,
                    )
                resolver.insert(addrUri, addrValues)
                    ?: throw IOException("Failed to insert MMS addr row for PDU $newPduId")
            }

            val partContainerUri = MmsUris.partUriForMessage(newPduId)
            envelope.parts.sortedBy { it.seqOrder }.forEach { part ->
                val partValues =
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
                val insertedPartUri =
                    resolver.insert(partContainerUri, partValues)
                        ?: throw IOException("Failed to insert MMS part row for PDU $newPduId")
                if (part.isBinaryMediaPart) {
                    val out =
                        resolver.openOutputStream(insertedPartUri)
                            ?: throw IOException("Failed to open OutputStream for MMS part $insertedPartUri")
                    out.use { stream ->
                        writeBinaryPart(part, stream)
                    }
                }
            }
        } catch (e: IOException) {
            // Roll back incomplete PDU row so no broken/partial message remains in TelephonyProvider
            runCatching { deleteMms(newPduId) }
            throw e
        } catch (t: Throwable) {
            // Roll back incomplete PDU row so no broken/partial message remains in TelephonyProvider
            runCatching { deleteMms(newPduId) }
            throw IOException("Failed to restore MMS parts/addresses.", t)
        }

        return InsertedProviderMessage(
            providerId = newPduId,
            threadId = resolvedThreadId,
            providerUri = insertedPduUri.toString(),
        )
    }

    private fun resolveMmsThreadParticipants(addresses: List<MmsAddressEntry>): Set<String> {
        val rawParticipants =
            addresses
                .sortedBy { it.seqOrder }
                .mapNotNull { entry ->
                    entry.address
                        .trim()
                        .takeIf {
                            it.isNotEmpty() && !it.equals(INSERT_ADDRESS_TOKEN_SENTINEL, ignoreCase = true)
                        }
                }
        val selfNumbers =
            if (activeSimProvider.hasReadPhoneStatePermission()) {
                activeSimProvider.getActiveSimPhoneNumbers()
            } else {
                emptySet()
            }
        return ActiveSimProvider
            .filterOutSelfNumbers(rawParticipants, selfNumbers)
            .ifEmpty { rawParticipants.distinct() }
            .toSet()
    }

    private fun resolveThreadIdOrFallback(
        recipients: Set<String>,
        fallbackThreadId: Long,
    ): Long {
        if (recipients.isEmpty()) return fallbackThreadId
        return try {
            Telephony.Threads.getOrCreateThreadId(context, recipients)
        } catch (_: Throwable) {
            fallbackThreadId
        }
    }

    private fun readMmsAddresses(pduId: Long): List<MmsAddressEntry> {
        val addrUri = MmsUris.addrUriForMessage(pduId)
        val results = mutableListOf<MmsAddressEntry>()
        resolver
            .query(
                addrUri,
                MMS_ADDR_PROJECTION,
                null,
                null,
                "${Telephony.Mms.Addr._ID} ASC",
            )?.use { cursor ->
                var order = 0
                while (cursor.moveToNext()) {
                    results +=
                        MmsAddressEntry(
                            seqOrder = order++,
                            address = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS),
                            addrType = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, MmsAddressEntry.PDU_HEADER_FROM),
                            charset = cursor.getIntOrDefault(Telephony.Mms.Addr.CHARSET, 106),
                        )
                }
            }
        return results
    }

    private fun readMmsParts(pduId: Long): List<ProviderMmsPartDescriptor> {
        val partUri = MmsUris.partUriForMessage(pduId)
        val results = mutableListOf<ProviderMmsPartDescriptor>()
        resolver
            .query(
                partUri,
                MMS_PART_PROJECTION,
                null,
                null,
                "${Telephony.Mms.Part.SEQ} ASC, ${Telephony.Mms.Part._ID} ASC",
            )?.use { cursor ->
                var order = 0
                while (cursor.moveToNext()) {
                    results += cursor.toProviderMmsPartDescriptor(seqOrder = order++)
                }
            }
        return results
    }

    private fun readMmsAddressesBatch(
        pduIds: List<Long>,
        allowCollectionQuery: AtomicBoolean = AtomicBoolean(true),
    ): Map<Long, List<MmsAddressEntry>> {
        val distinctIds = pduIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()

        val addrsByPduId = HashMap<Long, MutableList<MmsAddressEntry>>(distinctIds.size)
        for (chunk in distinctIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
            if (allowCollectionQuery.get() && tryReadMmsAddressesBatchChunk(chunk, addrsByPduId)) {
                continue
            }
            allowCollectionQuery.set(false)
            for (pduId in chunk) {
                addrsByPduId[pduId] = readMmsAddresses(pduId).toMutableList()
            }
        }
        return addrsByPduId
    }

    private fun tryReadMmsAddressesBatchChunk(
        chunk: List<Long>,
        addrsByPduId: MutableMap<Long, MutableList<MmsAddressEntry>>,
    ): Boolean {
        val chunkSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${Telephony.Mms.Addr.MSG_ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()

        return try {
            resolver
                .query(
                    MmsUris.allAddrUri(),
                    MMS_ADDR_BATCH_PROJECTION,
                    selection,
                    selectionArgs,
                    "${Telephony.Mms.Addr._ID} ASC",
                )?.use { cursor ->
                    readBatchAddressesCursor(cursor, chunkSet, addrsByPduId)
                } ?: false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun readBatchAddressesCursor(
        cursor: Cursor,
        chunkSet: Set<Long>,
        addrsByPduId: MutableMap<Long, MutableList<MmsAddressEntry>>,
    ): Boolean {
        if (cursor.getColumnIndex(Telephony.Mms.Addr.MSG_ID) < 0) {
            return false
        }
        while (cursor.moveToNext()) {
            val mid = cursor.getLongOrDefault(Telephony.Mms.Addr.MSG_ID, -1L)
            if (mid !in chunkSet) continue
            val list = addrsByPduId.getOrPut(mid) { mutableListOf() }
            list +=
                MmsAddressEntry(
                    seqOrder = list.size,
                    address = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS),
                    addrType = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, MmsAddressEntry.PDU_HEADER_FROM),
                    charset = cursor.getIntOrDefault(Telephony.Mms.Addr.CHARSET, 106),
                )
        }
        return true
    }

    private fun readMmsPartsBatch(
        pduIds: List<Long>,
        allowCollectionQuery: AtomicBoolean = AtomicBoolean(true),
    ): Map<Long, List<ProviderMmsPartDescriptor>> {
        val distinctIds = pduIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()

        val partsByPduId = HashMap<Long, MutableList<ProviderMmsPartDescriptor>>(distinctIds.size)
        for (chunk in distinctIds.chunked(MAX_IN_CLAUSE_CHUNK_SIZE)) {
            if (allowCollectionQuery.get() && tryReadMmsPartsBatchChunk(chunk, partsByPduId)) {
                continue
            }
            allowCollectionQuery.set(false)
            for (pduId in chunk) {
                partsByPduId[pduId] = readMmsParts(pduId).toMutableList()
            }
        }

        return partsByPduId
    }

    private fun tryReadMmsPartsBatchChunk(
        chunk: List<Long>,
        partsByPduId: MutableMap<Long, MutableList<ProviderMmsPartDescriptor>>,
    ): Boolean {
        val chunkSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${Telephony.Mms.Part.MSG_ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()

        return try {
            resolver
                .query(
                    MmsUris.allPartUri(),
                    MMS_PART_BATCH_PROJECTION,
                    selection,
                    selectionArgs,
                    "${Telephony.Mms.Part.SEQ} ASC, ${Telephony.Mms.Part._ID} ASC",
                )?.use { cursor ->
                    readBatchPartsCursor(cursor, chunkSet, partsByPduId)
                } ?: false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun readBatchPartsCursor(
        cursor: Cursor,
        chunkSet: Set<Long>,
        partsByPduId: MutableMap<Long, MutableList<ProviderMmsPartDescriptor>>,
    ): Boolean {
        if (cursor.getColumnIndex(Telephony.Mms.Part.MSG_ID) < 0) {
            return false
        }
        while (cursor.moveToNext()) {
            val mid = cursor.getLongOrDefault(Telephony.Mms.Part.MSG_ID, -1L)
            if (mid !in chunkSet) continue
            val list = partsByPduId.getOrPut(mid) { mutableListOf() }
            list += cursor.toProviderMmsPartDescriptor(seqOrder = list.size)
        }
        return true
    }

    companion object {
        private const val INSERT_ADDRESS_TOKEN_SENTINEL = "insert-address-token"
        const val MAX_IN_CLAUSE_CHUNK_SIZE = 500
        const val MMS_STREAM_PREFETCH_BATCH_SIZE = 100

        internal val SMS_METADATA_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.DATE,
                Telephony.Sms.READ,
                Telephony.Sms.STATUS,
                Telephony.Sms.SUBSCRIPTION_ID,
                Telephony.Sms.TYPE,
            )

        internal val MMS_METADATA_PROJECTION =
            arrayOf(
                Telephony.Mms._ID,
                Telephony.Mms.DATE,
                Telephony.Mms.READ,
                Telephony.Mms.STATUS,
                Telephony.Mms.SUBSCRIPTION_ID,
                Telephony.Mms.MESSAGE_BOX,
            )

        private val SMS_ENVELOPE_PROJECTION =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.STATUS,
                Telephony.Sms.SUBJECT,
                Telephony.Sms.SERVICE_CENTER,
                Telephony.Sms.PROTOCOL,
                Telephony.Sms.REPLY_PATH_PRESENT,
                Telephony.Sms.LOCKED,
                Telephony.Sms.SUBSCRIPTION_ID,
                Telephony.Sms.ERROR_CODE,
                Telephony.Sms.CREATOR,
                Telephony.Sms.PERSON,
            )

        private val MMS_PDU_PROJECTION =
            arrayOf(
                Telephony.Mms._ID,
                Telephony.Mms.THREAD_ID,
                Telephony.Mms.MESSAGE_BOX,
                Telephony.Mms.DATE,
                Telephony.Mms.DATE_SENT,
                Telephony.Mms.READ,
                Telephony.Mms.SEEN,
                Telephony.Mms.MESSAGE_ID,
                Telephony.Mms.SUBJECT,
                Telephony.Mms.SUBJECT_CHARSET,
                Telephony.Mms.CONTENT_TYPE,
                Telephony.Mms.CONTENT_LOCATION,
                Telephony.Mms.EXPIRY,
                Telephony.Mms.MESSAGE_CLASS,
                Telephony.Mms.MESSAGE_TYPE,
                Telephony.Mms.MMS_VERSION,
                Telephony.Mms.MESSAGE_SIZE,
                Telephony.Mms.PRIORITY,
                Telephony.Mms.READ_REPORT,
                Telephony.Mms.REPORT_ALLOWED,
                Telephony.Mms.RESPONSE_STATUS,
                Telephony.Mms.STATUS,
                Telephony.Mms.TRANSACTION_ID,
                Telephony.Mms.RETRIEVE_STATUS,
                Telephony.Mms.RETRIEVE_TEXT,
                Telephony.Mms.RETRIEVE_TEXT_CHARSET,
                Telephony.Mms.READ_STATUS,
                Telephony.Mms.CONTENT_CLASS,
                Telephony.Mms.RESPONSE_TEXT,
                Telephony.Mms.DELIVERY_TIME,
                Telephony.Mms.DELIVERY_REPORT,
                Telephony.Mms.LOCKED,
                Telephony.Mms.SUBSCRIPTION_ID,
                Telephony.Mms.TEXT_ONLY,
                Telephony.Mms.CREATOR,
            )

        private val MMS_ADDR_PROJECTION =
            arrayOf(
                Telephony.Mms.Addr._ID,
                Telephony.Mms.Addr.ADDRESS,
                Telephony.Mms.Addr.TYPE,
                Telephony.Mms.Addr.CHARSET,
            )

        private val MMS_ADDR_BATCH_PROJECTION =
            arrayOf(
                Telephony.Mms.Addr.MSG_ID,
                Telephony.Mms.Addr._ID,
                Telephony.Mms.Addr.ADDRESS,
                Telephony.Mms.Addr.TYPE,
                Telephony.Mms.Addr.CHARSET,
            )

        private val MMS_PART_PROJECTION =
            arrayOf(
                Telephony.Mms.Part._ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part.CHARSET,
                Telephony.Mms.Part.CONTENT_DISPOSITION,
                Telephony.Mms.Part.FILENAME,
                Telephony.Mms.Part.CONTENT_ID,
                Telephony.Mms.Part.CONTENT_LOCATION,
                Telephony.Mms.Part.CT_TYPE,
                Telephony.Mms.Part.TEXT,
                Telephony.Mms.Part._DATA,
            )

        private val MMS_PART_BATCH_PROJECTION =
            arrayOf(
                Telephony.Mms.Part.MSG_ID,
                Telephony.Mms.Part._ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part.CHARSET,
                Telephony.Mms.Part.CONTENT_DISPOSITION,
                Telephony.Mms.Part.FILENAME,
                Telephony.Mms.Part.CONTENT_ID,
                Telephony.Mms.Part.CONTENT_LOCATION,
                Telephony.Mms.Part.CT_TYPE,
                Telephony.Mms.Part.TEXT,
                Telephony.Mms.Part._DATA,
            )
    }
}

private class CursorBackedMmsRecordStream(
    private val cursor: Cursor?,
    private val readAddressesBatch: (List<Long>) -> Map<Long, List<MmsAddressEntry>>,
    private val readPartsBatch: (List<Long>) -> Map<Long, List<ProviderMmsPartDescriptor>>,
    private val batchSize: Int = AndroidTelephonyProviderGateway.MMS_STREAM_PREFETCH_BATCH_SIZE,
) : CloseableSequence<ProviderMmsRecord> {
    private val closed = AtomicBoolean(false)

    override fun asSequence(): Sequence<ProviderMmsRecord> =
        if (cursor == null) {
            emptySequence()
        } else {
            Sequence { MmsCursorIterator() }
        }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            cursor?.let { c -> runCatching { if (!c.isClosed) c.close() } }
        }
    }

    private inner class MmsCursorIterator : Iterator<ProviderMmsRecord> {
        private val buffer = ArrayDeque<ProviderMmsRecord>()
        private var exhausted = false

        private fun ensureBufferFilled() {
            if (buffer.isNotEmpty() || exhausted) return
            val c = cursor
            if (c == null || closed.get() || c.isClosed) {
                exhausted = true
                return
            }
            var stepSucceeded = false
            try {
                val headers = ArrayList<MmsPduHeader>(batchSize)
                while (headers.size < batchSize && c.moveToNext()) {
                    val header = c.toMmsPduHeader()
                    if (header.originalPduId > 0L) {
                        headers += header
                    }
                }
                if (headers.isEmpty()) {
                    exhausted = true
                    close()
                    stepSucceeded = true
                    return
                }
                val pduIds = headers.map { it.originalPduId }
                val addrsByPduId = readAddressesBatch(pduIds)
                val partsByPduId = readPartsBatch(pduIds)
                for (header in headers) {
                    buffer.addLast(
                        ProviderMmsRecord(
                            pdu = header,
                            addresses = addrsByPduId[header.originalPduId].orEmpty(),
                            parts = partsByPduId[header.originalPduId].orEmpty(),
                        ),
                    )
                }
                if (headers.size < batchSize) {
                    exhausted = true
                    close()
                }
                stepSucceeded = true
            } finally {
                if (!stepSucceeded) {
                    exhausted = true
                    close()
                }
            }
        }

        override fun hasNext(): Boolean {
            ensureBufferFilled()
            return buffer.isNotEmpty()
        }

        override fun next(): ProviderMmsRecord {
            ensureBufferFilled()
            if (buffer.isEmpty()) throw NoSuchElementException()
            return buffer.removeFirst()
        }
    }
}

private fun Cursor.toProviderMmsPartDescriptor(seqOrder: Int): ProviderMmsPartDescriptor =
    ProviderMmsPartDescriptor(
        partId = getLongOrDefault(Telephony.Mms.Part._ID, 0L),
        seqOrder = seqOrder,
        seq = getIntOrDefault(Telephony.Mms.Part.SEQ, 0),
        contentType = getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE),
        name = getStringOrNull(Telephony.Mms.Part.NAME),
        charset = getIntOrNull(Telephony.Mms.Part.CHARSET),
        contentDisposition = getStringOrNull(Telephony.Mms.Part.CONTENT_DISPOSITION),
        fileName = getStringOrNull(Telephony.Mms.Part.FILENAME),
        contentId = getStringOrNull(Telephony.Mms.Part.CONTENT_ID),
        contentLocation = getStringOrNull(Telephony.Mms.Part.CONTENT_LOCATION),
        contentTransferEncoding = getStringOrNull(Telephony.Mms.Part.CT_TYPE),
        textContent = getStringOrNull(Telephony.Mms.Part.TEXT),
        dataPath = getStringOrNull(Telephony.Mms.Part._DATA),
    )

private fun Cursor.toSmsEnvelope(): SmsEnvelope =
    SmsEnvelope(
        originalProviderId = getLongOrDefault(Telephony.Sms._ID, 0L),
        originalThreadId = getLongOrDefault(Telephony.Sms.THREAD_ID, 0L),
        address = getStringOrEmpty(Telephony.Sms.ADDRESS),
        body = getStringOrEmpty(Telephony.Sms.BODY),
        dateMillis = getLongOrDefault(Telephony.Sms.DATE, 0L),
        dateSentMillis = getLongOrDefault(Telephony.Sms.DATE_SENT, 0L),
        smsType = getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX),
        read = getIntOrDefault(Telephony.Sms.READ, 0) != 0,
        seen = getIntOrDefault(Telephony.Sms.SEEN, 0) != 0,
        status = getIntOrDefault(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE),
        subject = getStringOrNull(Telephony.Sms.SUBJECT),
        serviceCenter = getStringOrNull(Telephony.Sms.SERVICE_CENTER),
        protocolId = getIntOrNull(Telephony.Sms.PROTOCOL),
        replyPathPresent = getIntOrDefault(Telephony.Sms.REPLY_PATH_PRESENT, 0) != 0,
        locked = getIntOrDefault(Telephony.Sms.LOCKED, 0) != 0,
        subId = getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1),
        errorCode = getIntOrDefault(Telephony.Sms.ERROR_CODE, 0),
        creator = getStringOrNull(Telephony.Sms.CREATOR),
        person = getIntOrNull(Telephony.Sms.PERSON),
    )

private fun Cursor.toMmsPduHeader(): MmsPduHeader =
    MmsPduHeader(
        originalPduId = getLongOrDefault(Telephony.Mms._ID, 0L),
        originalThreadId = getLongOrDefault(Telephony.Mms.THREAD_ID, 0L),
        msgBox = getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX),
        dateSeconds = getLongOrDefault(Telephony.Mms.DATE, 0L),
        dateSentSeconds = getLongOrDefault(Telephony.Mms.DATE_SENT, 0L),
        read = getIntOrDefault(Telephony.Mms.READ, 0) != 0,
        seen = getIntOrDefault(Telephony.Mms.SEEN, 0) != 0,
        messageIdHeader = getStringOrNull(Telephony.Mms.MESSAGE_ID),
        subject = getStringOrNull(Telephony.Mms.SUBJECT),
        subjectCharset = getIntOrNull(Telephony.Mms.SUBJECT_CHARSET),
        contentType =
            getStringOrNull(Telephony.Mms.CONTENT_TYPE)
                ?: "application/vnd.wap.multipart.related",
        contentLocation = getStringOrNull(Telephony.Mms.CONTENT_LOCATION),
        expiry = getLongOrNull(Telephony.Mms.EXPIRY),
        messageClass = getStringOrNull(Telephony.Mms.MESSAGE_CLASS),
        pduMessageType = getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 132),
        mmsVersion = getIntOrDefault(Telephony.Mms.MMS_VERSION, 18),
        messageSize = getLongOrNull(Telephony.Mms.MESSAGE_SIZE),
        priority = getIntOrDefault(Telephony.Mms.PRIORITY, 129),
        readReport = getIntOrNull(Telephony.Mms.READ_REPORT),
        reportAllowed = getIntOrNull(Telephony.Mms.REPORT_ALLOWED),
        responseStatus = getIntOrNull(Telephony.Mms.RESPONSE_STATUS),
        status = getIntOrNull(Telephony.Mms.STATUS),
        transactionId = getStringOrNull(Telephony.Mms.TRANSACTION_ID),
        retrieveStatus = getIntOrNull(Telephony.Mms.RETRIEVE_STATUS),
        retrieveText = getStringOrNull(Telephony.Mms.RETRIEVE_TEXT),
        retrieveTextCharset = getIntOrNull(Telephony.Mms.RETRIEVE_TEXT_CHARSET),
        readStatus = getIntOrNull(Telephony.Mms.READ_STATUS),
        contentClass = getIntOrNull(Telephony.Mms.CONTENT_CLASS),
        responseText = getStringOrNull(Telephony.Mms.RESPONSE_TEXT),
        deliveryTime = getLongOrNull(Telephony.Mms.DELIVERY_TIME),
        deliveryReport = getIntOrNull(Telephony.Mms.DELIVERY_REPORT),
        locked = getIntOrDefault(Telephony.Mms.LOCKED, 0) != 0,
        subId = getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1),
        textOnly = getIntOrDefault(Telephony.Mms.TEXT_ONLY, 0) != 0,
        creator = getStringOrNull(Telephony.Mms.CREATOR),
    )

private object ProviderMetadataQueries {
    private data class Spec(
        val uri: Uri,
        val projection: Array<String>,
        val idColumn: String,
        val rowMapper: (Cursor, Long) -> ProviderMessageMetadata,
    )

    private val smsSpec =
        Spec(
            uri = Telephony.Sms.CONTENT_URI,
            projection = AndroidTelephonyProviderGateway.SMS_METADATA_PROJECTION,
            idColumn = Telephony.Sms._ID,
            rowMapper = { cursor, id -> cursor.toSmsProviderMetadata(id) },
        )

    private val mmsSpec =
        Spec(
            uri = Telephony.Mms.CONTENT_URI,
            projection = AndroidTelephonyProviderGateway.MMS_METADATA_PROJECTION,
            idColumn = Telephony.Mms._ID,
            rowMapper = { cursor, id -> cursor.toMmsProviderMetadata(id) },
        )

    fun querySmsDelta(
        resolver: ContentResolver,
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta = queryDelta(resolver, smsSpec, afterProviderId, limit)

    fun queryMmsDelta(
        resolver: ContentResolver,
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta = queryDelta(resolver, mmsSpec, afterProviderId, limit)

    fun querySmsByIds(
        resolver: ContentResolver,
        ids: Collection<Long>,
    ): List<ProviderMessageMetadata> = queryByIds(resolver, smsSpec, ids)

    fun queryMmsByIds(
        resolver: ContentResolver,
        ids: Collection<Long>,
    ): List<ProviderMessageMetadata> = queryByIds(resolver, mmsSpec, ids)

    fun queryUnreadIds(
        resolver: ContentResolver,
        uri: Uri,
        idColumn: String,
        readColumn: String,
    ): Set<Long>? =
        runCatching {
            resolver.query(uri, arrayOf(idColumn), "$readColumn = 0", null, null)?.use { cursor ->
                val ids = HashSet<Long>()
                while (cursor.moveToNext()) {
                    val id = cursor.getLongOrDefault(idColumn, -1L)
                    if (id > 0L) ids += id
                }
                ids
            }
        }.getOrNull()

    private fun queryDelta(
        resolver: ContentResolver,
        spec: Spec,
        afterProviderId: Long,
        limit: Int,
    ): ProviderSyncDelta {
        val cap = limit.coerceAtMost(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)
        val results = ArrayList<ProviderMessageMetadata>(cap)
        resolver
            .query(
                spec.uri,
                spec.projection,
                "${spec.idColumn} > ?",
                arrayOf(afterProviderId.toString()),
                "${spec.idColumn} ASC LIMIT $limit",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLongOrDefault(spec.idColumn, -1L)
                    if (id > afterProviderId) results += spec.rowMapper(cursor, id)
                }
            }
        return ProviderSyncDelta(newRows = results, totalProviderRowCount = null, hasMore = results.size >= limit)
    }

    private fun queryByIds(
        resolver: ContentResolver,
        spec: Spec,
        ids: Collection<Long>,
    ): List<ProviderMessageMetadata> {
        val distinctIds = ids.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val results = ArrayList<ProviderMessageMetadata>(distinctIds.size)
        for (chunk in distinctIds.chunked(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)) {
            appendChunk(resolver, spec, chunk, results)
        }
        return results
    }

    private fun appendChunk(
        resolver: ContentResolver,
        spec: Spec,
        chunk: List<Long>,
        results: MutableList<ProviderMessageMetadata>,
    ) {
        val chunkSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()
        resolver.query(spec.uri, spec.projection, "${spec.idColumn} IN ($placeholders)", selectionArgs, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLongOrDefault(spec.idColumn, -1L)
                if (id in chunkSet) results += spec.rowMapper(cursor, id)
            }
        }
    }

    internal fun Cursor.toSmsProviderMetadata(id: Long): ProviderMessageMetadata =
        ProviderMessageMetadata(
            providerId = id,
            dateEpochMillis = readSmsDate().value,
            isRead = getIntOrDefault(Telephony.Sms.READ, 0) != 0,
            status = getIntOrNull(Telephony.Sms.STATUS),
            subId = getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1),
            isOutbound = getIntOrNull(Telephony.Sms.TYPE)?.let { ContentResolverTelephonyInboxThreadLoader.isOutboundSmsType(it) },
        )

    internal fun Cursor.toMmsProviderMetadata(id: Long): ProviderMessageMetadata =
        ProviderMessageMetadata(
            providerId = id,
            dateEpochMillis = readMmsDate().value,
            isRead = getIntOrDefault(Telephony.Mms.READ, 0) != 0,
            status = getIntOrNull(Telephony.Mms.STATUS),
            subId = getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1),
            isOutbound = getIntOrNull(Telephony.Mms.MESSAGE_BOX)?.let { ContentResolverTelephonyInboxThreadLoader.isOutboundMmsBox(it) },
        )
}

private fun buildSmsContentValues(
    envelope: SmsEnvelope,
    resolvedThreadId: Long,
): ContentValues =
    ContentValues().apply {
        put(Telephony.Sms.THREAD_ID, resolvedThreadId)
        put(Telephony.Sms.ADDRESS, envelope.address)
        put(Telephony.Sms.BODY, envelope.body)
        put(Telephony.Sms.DATE, envelope.dateMillis)
        put(Telephony.Sms.DATE_SENT, envelope.dateSentMillis)
        put(Telephony.Sms.TYPE, envelope.smsType)
        put(Telephony.Sms.READ, if (envelope.read) 1 else 0)
        put(Telephony.Sms.SEEN, if (envelope.seen) 1 else 0)
        put(Telephony.Sms.STATUS, envelope.status)
        envelope.subject?.let { put(Telephony.Sms.SUBJECT, it) }
        envelope.serviceCenter?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
        envelope.protocolId?.let { put(Telephony.Sms.PROTOCOL, it) }
        put(Telephony.Sms.REPLY_PATH_PRESENT, if (envelope.replyPathPresent) 1 else 0)
        put(Telephony.Sms.LOCKED, if (envelope.locked) 1 else 0)
        put(Telephony.Sms.SUBSCRIPTION_ID, envelope.subId)
        put(Telephony.Sms.ERROR_CODE, envelope.errorCode)
        envelope.creator?.let { put(Telephony.Sms.CREATOR, it) }
    }

private fun tryApplySmsInsertBatch(
    resolver: ContentResolver,
    valuesList: List<ContentValues>,
): Array<ContentProviderResult>? {
    val authority = Telephony.Sms.CONTENT_URI.authority ?: return null
    val ops = ArrayList<ContentProviderOperation>(valuesList.size)
    for (values in valuesList) {
        ops.add(
            ContentProviderOperation
                .newInsert(Telephony.Sms.CONTENT_URI)
                .withValues(values)
                .build(),
        )
    }
    return try {
        resolver.applyBatch(authority, ops)
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: OperationApplicationException) {
        null
    } catch (_: RemoteException) {
        null
    }
}

private fun extractValidSmsBatchResults(
    batchResults: Array<ContentProviderResult>?,
    expectedCount: Int,
    resolvedThreadIds: LongArray,
): MutableMap<Int, InsertedProviderMessage> {
    val insertedByIndex = LinkedHashMap<Int, InsertedProviderMessage>(expectedCount)
    if (batchResults == null) return insertedByIndex
    for (index in 0 until expectedCount) {
        val uri = batchResults.getOrNull(index)?.uri ?: continue
        val newId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0L } ?: continue
        insertedByIndex[index] =
            InsertedProviderMessage(
                providerId = newId,
                threadId = resolvedThreadIds[index],
                providerUri = uri.toString(),
            )
    }
    return insertedByIndex
}

@Suppress("TooGenericExceptionCaught")
private fun fillMissingSmsBatchRowsSequentially(
    envelopes: List<SmsEnvelope>,
    insertedByIndex: MutableMap<Int, InsertedProviderMessage>,
    insertSingle: (SmsEnvelope) -> InsertedProviderMessage,
) {
    for (index in envelopes.indices) {
        if (index in insertedByIndex) continue
        try {
            insertedByIndex[index] = insertSingle(envelopes[index])
        } catch (t: Throwable) {
            if (insertedByIndex.isNotEmpty()) {
                throw PartialSmsBatchInsertException(insertedByIndex, index, t)
            }
            throw t
        }
    }
}

private fun deleteProviderRowsByIdsBatch(
    resolver: ContentResolver,
    uri: Uri,
    idColumn: String,
    providerIds: Collection<Long>,
): Int {
    val distinctIds = providerIds.distinct()
    if (distinctIds.isEmpty()) return 0
    var totalDeleted = 0
    for (chunk in distinctIds.chunked(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)) {
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "$idColumn IN ($placeholders)"
        val selectionArgs = Array(chunk.size) { index -> chunk[index].toString() }
        totalDeleted += resolver.delete(uri, selection, selectionArgs)
    }
    return totalDeleted
}

private fun queryMmsStreamCursor(
    resolver: ContentResolver,
    projection: Array<String>,
    selection: String?,
    selectionArgs: Array<String>?,
): Cursor? {
    val sortOrder = "${Telephony.Mms.DATE} ASC"
    return try {
        resolver.query(Telephony.Mms.CONTENT_URI, projection, selection, selectionArgs, sortOrder)
    } catch (_: IllegalArgumentException) {
        queryMmsStreamCursorFallback(resolver, projection, hadSelection = selection != null, sortOrder = sortOrder)
    } catch (_: SQLiteException) {
        queryMmsStreamCursorFallback(resolver, projection, hadSelection = selection != null, sortOrder = sortOrder)
    }
}

private fun queryMmsStreamCursorFallback(
    resolver: ContentResolver,
    projection: Array<String>,
    hadSelection: Boolean,
    sortOrder: String,
): Cursor? {
    if (hadSelection) {
        try {
            return resolver.query(Telephony.Mms.CONTENT_URI, projection, null, null, sortOrder)
        } catch (_: IllegalArgumentException) {
            // Fall through to null projection fallback.
        } catch (_: SQLiteException) {
            // Fall through to null projection fallback.
        }
    }
    return try {
        resolver.query(Telephony.Mms.CONTENT_URI, null, null, null, null)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SQLiteException) {
        null
    }
}
