package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.Xml
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.nio.charset.StandardCharsets

data class XmlImportProgress(
    val processedElements: Int = 0,
    val importedSms: Int = 0,
    val importedMms: Int = 0,
    val skippedDuplicates: Int = 0,
)

data class XmlImportReport(
    val importedSms: Int = 0,
    val importedMms: Int = 0,
    val skippedDuplicates: Int = 0,
    val skippedMalformed: Int = 0,
) {
    val totalImported: Int
        get() = importedSms + importedMms
}

/**
 * Streaming pull-based (`XmlPullParser`) importer for *SMS Backup & Restore* `.xml` files.
 *
 * Parses `<sms>` and `<mms>` elements in bounded memory, deduplicates against existing messages
 * using canonical [RestoreFingerprinter] digests, and never overwrites existing messages unless
 * [overwriteExisting] is explicitly confirmed.
 */
class SmsBackupRestoreXmlImporter(
    private val fingerprinter: RestoreFingerprinter = RestoreFingerprinter(),
) {
    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    suspend fun importStream(
        inputStream: InputStream,
        restoreStore: SmsRestoreStore,
        overwriteExisting: Boolean = false,
        onProgress: ((XmlImportProgress) -> Unit)? = null,
    ): XmlImportReport {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, StandardCharsets.UTF_8.name())

        val conflictPolicy =
            if (overwriteExisting) {
                ConflictResolutionPolicy.OVERWRITE_CONFIRMED
            } else {
                ConflictResolutionPolicy.KEEP_EXISTING
            }

        val seenSmsFingerprints = HashSet<String>()
        val useStreamingMms = restoreStore.supportsStreamingMmsPersistence()
        val existingMmsRecords = if (useStreamingMms) emptyList() else restoreStore.currentMmsMessages()
        val seenMmsFingerprints = HashSet<String>(existingMmsRecords.size)
        existingMmsRecords.forEach { seenMmsFingerprints.add(fingerprintMmsRecord(it)) }
        val newMmsRecords = mutableListOf<MmsMessageRecord>()
        val smsBatch = ArrayList<SmsMessageRecord>(SMS_BATCH_SIZE)

        var importedSms = 0
        var importedMms = 0
        var skippedDuplicates = 0
        var skippedMalformed = 0
        var processed = 0

        restoreStore.openSmsRestoreSession().use { smsSession ->
            // Preload existing SMS fingerprints only if in-memory store is small; session handles provider dedup.
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                currentCoroutineContext().ensureActive()
                if (eventType == XmlPullParser.START_TAG) {
                    when (parser.name.lowercase()) {
                        "sms" -> {
                            processed++
                            val record = parseSmsElement(parser)
                            if (record == null) {
                                skippedMalformed++
                            } else {
                                val fp =
                                    fingerprinter
                                        .fingerprintSms(
                                            address = record.address,
                                            timestamp = EpochMillis(record.timestampEpochMs),
                                            body = record.body,
                                            messageType = record.smsType ?: if (record.isIncoming) 1 else 2,
                                        ).value
                                if (!seenSmsFingerprints.add(fp)) {
                                    skippedDuplicates++
                                } else {
                                    smsBatch.add(record)
                                    if (smsBatch.size >= SMS_BATCH_SIZE) {
                                        val stats = smsSession.mergeSmsBatch(smsBatch, conflictPolicy)
                                        importedSms += stats.inserted + stats.conflictsOverwritten
                                        skippedDuplicates += stats.duplicatesSkipped + stats.conflictsPreserved
                                        smsBatch.clear()
                                        onProgress?.invoke(
                                            XmlImportProgress(
                                                processedElements = processed,
                                                importedSms = importedSms,
                                                importedMms = importedMms,
                                                skippedDuplicates = skippedDuplicates,
                                            ),
                                        )
                                    }
                                }
                            }
                        }

                        "mms" -> {
                            processed++
                            val mmsRecord = parseMmsElement(parser)
                            if (mmsRecord == null) {
                                skippedMalformed++
                            } else {
                                val fp = fingerprintMmsRecord(mmsRecord)
                                if (!seenMmsFingerprints.add(fp)) {
                                    skippedDuplicates++
                                } else if (useStreamingMms) {
                                    val result =
                                        restoreStore.insertRestoredMms(
                                            record = mmsRecord,
                                            blobTable = emptyMap(),
                                            blobSource = null,
                                        )
                                    if (result.inserted) {
                                        importedMms++
                                    } else if (result.duplicateSkipped) {
                                        skippedDuplicates++
                                    }
                                } else {
                                    newMmsRecords += mmsRecord
                                    importedMms++
                                }
                            }
                            if (processed % PROGRESS_INTERVAL == 0) {
                                onProgress?.invoke(
                                    XmlImportProgress(
                                        processedElements = processed,
                                        importedSms = importedSms,
                                        importedMms = importedMms,
                                        skippedDuplicates = skippedDuplicates,
                                    ),
                                )
                            }
                        }
                    }
                }
                eventType = parser.next()
            }

            if (smsBatch.isNotEmpty()) {
                val stats = smsSession.mergeSmsBatch(smsBatch, conflictPolicy)
                importedSms += stats.inserted + stats.conflictsOverwritten
                skippedDuplicates += stats.duplicatesSkipped + stats.conflictsPreserved
                smsBatch.clear()
            }
        }

        if (!useStreamingMms && newMmsRecords.isNotEmpty()) {
            restoreStore.replaceAllMmsMessages(existingMmsRecords + newMmsRecords)
        }

        onProgress?.invoke(
            XmlImportProgress(
                processedElements = processed,
                importedSms = importedSms,
                importedMms = importedMms,
                skippedDuplicates = skippedDuplicates,
            ),
        )

        return XmlImportReport(
            importedSms = importedSms,
            importedMms = importedMms,
            skippedDuplicates = skippedDuplicates,
            skippedMalformed = skippedMalformed,
        )
    }

    private fun parseSmsElement(parser: XmlPullParser): SmsMessageRecord? {
        val address = parser.getAttributeValue(null, "address")?.trim().orEmpty()
        val dateRaw = parser.getAttributeValue(null, "date")?.trim()
        val timestampMs = dateRaw?.toLongOrNull() ?: return null
        if (address.isEmpty() || timestampMs <= 0L) return null

        val body = parser.getAttributeValue(null, "body").orEmpty()
        val type =
            parser
                .getAttributeValue(null, "type")
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: Telephony.Sms.MESSAGE_TYPE_INBOX
        val simSlot = parser.getAttributeValue(null, "sub_id")?.toIntOrNull()?.takeIf { it > 0 } ?: 1

        return SmsMessageRecord(
            address = address,
            body = body,
            timestampEpochMs = timestampMs,
            isIncoming = type == Telephony.Sms.MESSAGE_TYPE_INBOX,
            simSlot = simSlot,
            smsType = type,
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    private fun parseMmsElement(parser: XmlPullParser): MmsMessageRecord? {
        val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull() ?: return null
        // SMS Backup & Restore writes MMS date in epoch milliseconds (or occasionally seconds if < 1e11)
        val timestampMs = if (rawDate in 1L..99_999_999_999L) rawDate * 1000L else rawDate
        if (timestampMs <= 0L) return null

        val messageBox =
            parser
                .getAttributeValue(null, "msg_box")
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: Telephony.Mms.MESSAGE_BOX_INBOX
        val messageId = parser.getAttributeValue(null, "m_id")?.takeIf { it.isNotBlank() && it != "null" }
        val subject = parser.getAttributeValue(null, "sub")?.takeIf { it.isNotBlank() && it != "null" }
        val simSlot = parser.getAttributeValue(null, "sub_id")?.toIntOrNull()?.takeIf { it > 0 } ?: 1

        val addresses = mutableListOf<MmsAddressRecord>()
        val parts = mutableListOf<MmsPartRecord>()
        var depth = 1
        var seqCounter = 0

        while (depth > 0) {
            val next = parser.next()
            when (next) {
                XmlPullParser.START_TAG -> {
                    depth++
                    when (parser.name.lowercase()) {
                        "addr" -> {
                            val addr = parser.getAttributeValue(null, "address")?.trim().orEmpty()
                            val addrType =
                                parser
                                    .getAttributeValue(null, "type")
                                    ?.toIntOrNull()
                                    ?: MmsAddressRole.TYPE_FROM
                            if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
                                addresses += MmsAddressRecord(type = addrType, address = addr)
                            }
                        }

                        "part" -> {
                            val ct = parser.getAttributeValue(null, "ct")?.trim().orEmpty()
                            val seq = parser.getAttributeValue(null, "seq")?.toIntOrNull() ?: seqCounter
                            val name =
                                parser.getAttributeValue(null, "name")?.takeIf { it.isNotBlank() && it != "null" }
                                    ?: parser.getAttributeValue(null, "cl")?.takeIf { it.isNotBlank() && it != "null" }
                            val text = parser.getAttributeValue(null, "text")?.takeIf { it != "null" }
                            if (ct.isNotEmpty() && !ct.equals("application/smil", ignoreCase = true)) {
                                val textBytes = text?.toByteArray(StandardCharsets.UTF_8)?.size?.toLong() ?: 0L
                                parts +=
                                    MmsPartRecord(
                                        seq = seq,
                                        contentType = ct,
                                        fileName = name.orEmpty(),
                                        inlineText = text,
                                        blobSha256 = null,
                                        byteSize = textBytes,
                                    )
                                seqCounter++
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }

        if (addresses.isEmpty() && parts.isEmpty()) return null

        return MmsMessageRecord(
            timestampEpochMs = timestampMs,
            messageBox = messageBox,
            messageId = messageId,
            subject = subject,
            addresses = addresses,
            parts = parts,
            simSlot = simSlot,
        )
    }

    private fun fingerprintMmsRecord(record: MmsMessageRecord): String {
        val partDigests =
            record.parts.map { part ->
                val textBytes = (part.inlineText ?: "").toByteArray(StandardCharsets.UTF_8)
                val hashed = PartPayloadHasher.hashBytes(textBytes)
                MmsPartDigest(
                    contentType = part.contentType,
                    payloadSha256Hex = hashed.sha256Hex,
                    fileName = part.fileName.orEmpty(),
                    byteSize = hashed.byteSize,
                )
            }
        return fingerprinter
            .fingerprintMms(
                MmsFingerprintInput(
                    messageId = record.messageId,
                    transactionId = null,
                    timestamp = EpochMillis(record.timestampEpochMs),
                    messageBox = record.messageBox,
                    subject = record.subject,
                    addresses = record.addresses.map { MmsAddressRole(type = it.type, address = it.address) },
                    parts = partDigests,
                ),
            ).value
    }

    companion object {
        private const val SMS_BATCH_SIZE = 200
        private const val PROGRESS_INTERVAL = 50
    }
}
