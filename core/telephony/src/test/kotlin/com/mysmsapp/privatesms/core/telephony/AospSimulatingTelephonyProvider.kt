package com.mysmsapp.privatesms.core.telephony

import android.net.Uri
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Realistic AOSP-faithful fake `TelephonyProvider` for integration tests.
 *
 * Faithfully reproduces AOSP `SmsProvider`, `MmsProvider`, and `MmsSmsDatabaseHelper` behavior:
 * - Deleting an SMS permanently removes the row from `sms`.
 * - Deleting an MMS `pdu` cascades (`part_cleanup` + `addr_cleanup` SQLite triggers) to erase
 *   all `addr` and `part` rows AND unlinks `_data` attachment files on disk!
 * - Fires registered change callbacks (`ContentObserver` simulation) synchronously on every
 *   insert and delete so race conditions against `TelephonySyncReconciler` are exercised.
 */
class AospSimulatingTelephonyProvider(
    private val providerMediaDir: File,
) : TelephonyProviderGateway {
    private val nextSmsId = AtomicLong(1000L)
    private val nextPduId = AtomicLong(5000L)
    private val nextPartId = AtomicLong(9000L)
    private val nextThreadId = AtomicLong(100L)

    private val smsRows = linkedMapOf<Long, SmsEnvelope>()
    private val mmsPduRows = linkedMapOf<Long, MmsPduHeader>()
    private val mmsAddrRows = linkedMapOf<Long, List<MmsAddressEntry>>()
    private val mmsPartRows = linkedMapOf<Long, List<ProviderMmsPartDescriptor>>()
    private val partFilesById = linkedMapOf<Long, File>()
    private val threadIdsByParticipantKey = linkedMapOf<String, Long>()

    var failDeletes: Boolean = false
    var totalInteractionsCount: Int = 0
        private set

    private val changeListeners = mutableListOf<(Uri) -> Unit>()

    fun addChangeListener(listener: (Uri) -> Unit) {
        changeListeners += listener
    }

    @Suppress("LongParameterList")
    fun seedSms(
        address: String,
        body: String,
        dateMillis: Long = 1_730_000_000_000L,
        smsType: Int = 1,
        subId: Int = 2,
        serviceCenter: String = "+919845087001",
        read: Boolean = true,
    ): Long {
        val threadId = resolveThread(setOf(address))
        val id = nextSmsId.incrementAndGet()
        smsRows[id] =
            SmsEnvelope(
                originalProviderId = id,
                originalThreadId = threadId,
                address = address,
                body = body,
                dateMillis = dateMillis,
                dateSentMillis = dateMillis - 1000L,
                smsType = smsType,
                read = read,
                seen = read,
                status = 0,
                subject = null,
                serviceCenter = serviceCenter,
                protocolId = 0,
                replyPathPresent = false,
                locked = false,
                subId = subId,
                errorCode = 0,
                creator = "com.google.android.apps.messaging",
            )
        return id
    }

    data class SeedPartSpec(
        val seq: Int,
        val contentType: String,
        val fileName: String? = null,
        val contentId: String? = null,
        val contentLocation: String? = null,
        val textContent: String? = null,
        val binaryBytes: ByteArray? = null,
    )

    @Suppress("LongParameterList")
    fun seedGroupMms(
        subject: String?,
        addresses: List<MmsAddressEntry>,
        parts: List<SeedPartSpec>,
        dateSeconds: Long = 1_730_000_500L,
        transactionId: String = "T-GROUP-MMS-001",
        messageIdHeader: String = "<msg-id-001@mms.carrier.in>",
        read: Boolean = true,
        pduMessageType: Int = 132,
        status: Int? = null,
    ): Long {
        if (!providerMediaDir.exists()) providerMediaDir.mkdirs()
        val participants = addresses.map { it.address }.toSet()
        val threadId = resolveThread(participants)
        val pduId = nextPduId.incrementAndGet()

        mmsPduRows[pduId] =
            MmsPduHeader(
                originalPduId = pduId,
                originalThreadId = threadId,
                msgBox = 1,
                dateSeconds = dateSeconds,
                dateSentSeconds = dateSeconds - 2L,
                read = read,
                seen = read,
                messageIdHeader = messageIdHeader,
                subject = subject,
                subjectCharset = 106,
                contentType = "application/vnd.wap.multipart.related",
                pduMessageType = pduMessageType,
                mmsVersion = 18,
                priority = 129,
                status = status,
                transactionId = transactionId,
                subId = 1,
                textOnly = parts.none { it.binaryBytes != null },
            )
        mmsAddrRows[pduId] = addresses.mapIndexed { idx, entry -> entry.copy(seqOrder = idx) }

        val descriptors =
            parts.mapIndexed { idx, spec ->
                val partId = nextPartId.incrementAndGet()
                val dataPath =
                    if (spec.binaryBytes != null) {
                        val diskFile = File(providerMediaDir, "PART_${pduId}_${partId}_${spec.fileName ?: "blob.bin"}")
                        diskFile.writeBytes(spec.binaryBytes)
                        partFilesById[partId] = diskFile
                        diskFile.absolutePath
                    } else {
                        null
                    }
                ProviderMmsPartDescriptor(
                    partId = partId,
                    seqOrder = idx,
                    seq = spec.seq,
                    contentType = spec.contentType,
                    name = spec.fileName,
                    charset = if (spec.binaryBytes == null) 106 else null,
                    fileName = spec.fileName,
                    contentId = spec.contentId,
                    contentLocation = spec.contentLocation ?: spec.fileName,
                    textContent = spec.textContent,
                    dataPath = dataPath,
                )
            }
        mmsPartRows[pduId] = descriptors
        return pduId
    }

    fun setSmsRead(
        smsId: Long,
        read: Boolean,
    ) {
        val existing = smsRows[smsId] ?: return
        smsRows[smsId] = existing.copy(read = read, seen = read)
    }

    fun setMmsRead(
        pduId: Long,
        read: Boolean,
    ) {
        val existing = mmsPduRows[pduId] ?: return
        mmsPduRows[pduId] = existing.copy(read = read, seen = read)
    }

    fun readPartBytes(partId: Long): ByteArray? = partFilesById[partId]?.takeIf { it.exists() }?.readBytes()

    fun currentSmsCount(): Int = smsRows.size

    fun currentMmsPduCount(): Int = mmsPduRows.size

    fun currentMmsAddrTotalCount(): Int = mmsAddrRows.values.sumOf { it.size }

    fun currentMmsPartTotalCount(): Int = mmsPartRows.values.sumOf { it.size }

    fun currentProviderMediaFilesOnDisk(): List<File> = providerMediaDir.listFiles()?.filter { it.isFile }.orEmpty()

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String =
        when (protocol) {
            MessageProtocol.SMS -> "content://sms/$providerId"
            MessageProtocol.MMS -> "content://mms/$providerId"
        }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
        totalInteractionsCount += 1
        return smsRows[providerSmsId]
    }

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? {
        totalInteractionsCount += 1
        val pdu = mmsPduRows[providerPduId] ?: return null
        return ProviderMmsRecord(
            pdu = pdu,
            addresses = mmsAddrRows[providerPduId].orEmpty(),
            parts = mmsPartRows[providerPduId].orEmpty(),
        )
    }

    override fun openMmsPartInputStream(partId: Long): InputStream {
        totalInteractionsCount += 1
        val file =
            partFilesById[partId]
                ?: throw IOException("No _data file registered for MMS part $partId")
        if (!file.exists()) {
            throw IOException("Provider _data file was unlinked: ${file.absolutePath}")
        }
        return FileInputStream(file)
    }

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> {
        totalInteractionsCount += 1
        return smsRows.values.sortedByDescending { it.dateMillis }
    }

    override fun listAllMmsRecords(): List<ProviderMmsRecord> {
        totalInteractionsCount += 1
        return mmsPduRows.keys.mapNotNull { readMmsRecord(it) }.sortedByDescending { it.pdu.dateSeconds }
    }

    override fun listSmsMetadata(): List<ProviderMessageMetadata> {
        totalInteractionsCount += 1
        return smsRows.values
            .sortedByDescending { it.dateMillis }
            .map { sms ->
                ProviderMessageMetadata(
                    providerId = sms.originalProviderId,
                    dateEpochMillis = sms.dateMillis,
                    isRead = sms.read,
                    status = sms.status,
                    subId = sms.subId,
                )
            }
    }

    override fun listMmsMetadata(): List<ProviderMessageMetadata> {
        totalInteractionsCount += 1
        return mmsPduRows.values
            .sortedByDescending { it.dateSeconds }
            .map { pdu ->
                ProviderMessageMetadata(
                    providerId = pdu.originalPduId,
                    dateEpochMillis = EpochMillis.fromMmsProvider(pdu.dateSeconds).value,
                    isRead = pdu.read,
                    status = pdu.status,
                    subId = pdu.subId,
                )
            }
    }

    override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> {
        val distinctIds = providerSmsIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val chunks = distinctIds.chunked(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)
        totalInteractionsCount += chunks.size
        return distinctIds.mapNotNull { smsRows[it] }.sortedByDescending { it.dateMillis }
    }

    override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> {
        val distinctIds = providerPduIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        val chunks = distinctIds.chunked(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)
        // 1 PDU chunk query + 1 batched /part chunk query + 1 /addr query per MMS row
        totalInteractionsCount += chunks.size * 2 + distinctIds.size
        return distinctIds
            .mapNotNull { id ->
                val pdu = mmsPduRows[id] ?: return@mapNotNull null
                ProviderMmsRecord(
                    pdu = pdu,
                    addresses = mmsAddrRows[id].orEmpty(),
                    parts = mmsPartRows[id].orEmpty(),
                )
            }.sortedByDescending { it.pdu.dateSeconds }
    }

    override fun deleteSms(providerSmsId: Long): Boolean {
        totalInteractionsCount += 1
        if (failDeletes) return false
        val removed = smsRows.remove(providerSmsId) != null
        if (removed) {
            notifyChange(Uri.parse("content://sms/$providerSmsId"))
        }
        return removed
    }

    override fun deleteSmsBatch(providerSmsIds: Collection<Long>): Int {
        val distinctIds = providerSmsIds.distinct()
        if (distinctIds.isEmpty()) return 0
        val chunks = distinctIds.chunked(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)
        totalInteractionsCount += chunks.size
        if (failDeletes) return 0
        var totalDeleted = 0
        for (chunk in chunks) {
            var chunkDeleted = 0
            for (smsId in chunk) {
                if (smsRows.remove(smsId) != null) {
                    chunkDeleted += 1
                }
            }
            if (chunkDeleted > 0) {
                notifyChange(Uri.parse("content://sms"))
            }
            totalDeleted += chunkDeleted
        }
        return totalDeleted
    }

    override fun deleteMms(providerPduId: Long): Boolean {
        totalInteractionsCount += 1
        if (failDeletes) return false
        val removedPdu = removeMmsRowAndCascade(providerPduId)
        if (removedPdu) {
            notifyChange(Uri.parse("content://mms/$providerPduId"))
        }
        return removedPdu
    }

    override fun deleteMmsBatch(providerPduIds: Collection<Long>): Int {
        val distinctIds = providerPduIds.distinct()
        if (distinctIds.isEmpty()) return 0
        val chunks = distinctIds.chunked(AndroidTelephonyProviderGateway.MAX_IN_CLAUSE_CHUNK_SIZE)
        totalInteractionsCount += chunks.size
        if (failDeletes) return 0
        var totalDeleted = 0
        for (chunk in chunks) {
            var chunkDeleted = 0
            for (pduId in chunk) {
                if (removeMmsRowAndCascade(pduId)) {
                    chunkDeleted += 1
                }
            }
            if (chunkDeleted > 0) {
                notifyChange(Uri.parse("content://mms"))
            }
            totalDeleted += chunkDeleted
        }
        return totalDeleted
    }

    private fun removeMmsRowAndCascade(providerPduId: Long): Boolean {
        val removedPdu = mmsPduRows.remove(providerPduId) != null
        // AOSP MmsSmsDatabaseHelper cascade triggers: addr_cleanup + part_cleanup + MmsProvider file unlink!
        mmsAddrRows.remove(providerPduId)
        val removedParts = mmsPartRows.remove(providerPduId).orEmpty()
        removedParts.forEach { part ->
            partFilesById.remove(part.partId)?.delete()
        }
        return removedPdu
    }

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        totalInteractionsCount += 1
        val threadId = resolveThread(setOf(envelope.address))
        val newId = nextSmsId.incrementAndGet()
        smsRows[newId] =
            envelope.copy(
                originalProviderId = newId,
                originalThreadId = threadId,
            )
        val uri = "content://sms/$newId"
        notifyChange(Uri.parse(uri))
        return InsertedProviderMessage(newId, threadId, uri)
    }

    override fun insertSmsBatch(envelopes: List<SmsEnvelope>): List<InsertedProviderMessage> {
        if (envelopes.isEmpty()) return emptyList()
        if (envelopes.size == 1) return listOf(insertSms(envelopes.first()))
        totalInteractionsCount += 1
        val threadIdCache = HashMap<String, Long>()
        val results = ArrayList<InsertedProviderMessage>(envelopes.size)
        for (envelope in envelopes) {
            val threadId = threadIdCache.getOrPut(envelope.address) { resolveThread(setOf(envelope.address)) }
            val newId = nextSmsId.incrementAndGet()
            smsRows[newId] =
                envelope.copy(
                    originalProviderId = newId,
                    originalThreadId = threadId,
                )
            results += InsertedProviderMessage(newId, threadId, "content://sms/$newId")
        }
        notifyChange(Uri.parse("content://sms"))
        return results
    }

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage {
        totalInteractionsCount += 1
        if (!providerMediaDir.exists()) providerMediaDir.mkdirs()
        val participants = envelope.addresses.map { it.address }.toSet()
        val threadId = resolveThread(participants)
        val newPduId = nextPduId.incrementAndGet()
        val stagedPartFiles = mutableListOf<Pair<Long, File>>()

        try {
            val descriptors =
                envelope.parts.sortedBy { it.seqOrder }.map { part ->
                    val partId = nextPartId.incrementAndGet()
                    val diskPath =
                        if (part.isBinaryMediaPart) {
                            val buffer = ByteArrayOutputStream()
                            writeBinaryPart(part, buffer)
                            val diskFile = File(providerMediaDir, "PART_${newPduId}_${partId}_${part.fileName ?: "restored.bin"}")
                            diskFile.writeBytes(buffer.toByteArray())
                            stagedPartFiles += partId to diskFile
                            diskFile.absolutePath
                        } else {
                            null
                        }
                    ProviderMmsPartDescriptor(
                        partId = partId,
                        seqOrder = part.seqOrder,
                        seq = part.seq,
                        contentType = part.contentType,
                        name = part.name,
                        charset = part.charset,
                        contentDisposition = part.contentDisposition,
                        fileName = part.fileName,
                        contentId = part.contentId,
                        contentLocation = part.contentLocation,
                        contentTransferEncoding = part.contentTransferEncoding,
                        textContent = if (part.isBinaryMediaPart) null else part.textContent,
                        dataPath = diskPath,
                    )
                }

            mmsPduRows[newPduId] =
                envelope.pdu.copy(
                    originalPduId = newPduId,
                    originalThreadId = threadId,
                )
            mmsAddrRows[newPduId] = envelope.addresses.sortedBy { it.seqOrder }
            mmsPartRows[newPduId] = descriptors
            stagedPartFiles.forEach { (pid, file) -> partFilesById[pid] = file }

            val uri = "content://mms/$newPduId"
            notifyChange(Uri.parse(uri))
            return InsertedProviderMessage(newPduId, threadId, uri)
        } catch (t: Throwable) {
            stagedPartFiles.forEach { (_, file) -> file.delete() }
            throw if (t is IOException) t else IOException("Failed inserting MMS into fake provider.", t)
        }
    }

    private fun resolveThread(participants: Set<String>): Long {
        val key =
            participants
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .joinToString("|")
        return threadIdsByParticipantKey.getOrPut(key) { nextThreadId.incrementAndGet() }
    }

    private fun notifyChange(uri: Uri) {
        changeListeners.toList().forEach { it(uri) }
    }
}
