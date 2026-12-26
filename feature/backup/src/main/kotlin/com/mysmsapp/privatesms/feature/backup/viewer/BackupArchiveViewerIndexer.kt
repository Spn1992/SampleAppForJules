@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.provider.Telephony
import android.util.Xml
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecordClassifier
import com.mysmsapp.privatesms.feature.backup.PreparedStreamingRestore
import com.mysmsapp.privatesms.feature.backup.RestoreDatasetBucket
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.readBytesBounded
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummaryAccumulator
import com.mysmsapp.privatesms.feature.backup.restore.RestorePreviewMessageTracker
import com.mysmsapp.privatesms.feature.backup.restore.RestoreSnippetFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicReference
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

data class IndexedArchiveViewerResult(
    val store: EphemeralArchiveViewerStore,
    val preview: RestoreArchivePreview,
    val verifiedPayloadSha256: String = "",
    val preparedStreamingRestore: PreparedStreamingRestore<RestoreArchivePreview>? = null,
    val stagingDirToDelete: File? = null,
) : Closeable {
    override fun close() {
        try {
            store.close()
        } finally {
            runCatching { preparedStreamingRestore?.close() }
            stagingDirToDelete?.let { dir ->
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
            }
        }
    }
}

/**
 * Single-pass streaming indexer that decrypts `.psmsbak` archives or parses SyncTech `.xml`
 * exports into an [EphemeralArchiveViewerStore] without writing to live Telephony or primary
 * Room tables.
 */
class BackupArchiveViewerIndexer(
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
    private val factoryProvider: ArchiveViewerOpenHelperFactoryProvider = SqlCipherArchiveViewerFactoryProvider,
) {
    @Suppress("LongParameterList")
    suspend fun indexPsmsbakArchive(
        context: Context,
        cacheRoot: File,
        openArchiveStream: suspend () -> InputStream,
        credential: CoreBackupUnlockCredential,
        storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF,
        stagingDirectory: File? = null,
        includeProtectedVaultInPreview: Boolean = false,
    ): IndexedArchiveViewerResult {
        val rawFirstStream = openArchiveStream()
        val initialStream = PushbackInputStream(rawFirstStream, MAGIC_HEADER_LENGTH)
        val unclaimedFirstStream = AtomicReference<PushbackInputStream?>(initialStream)
        try {
            val magic = ByteArray(MAGIC_HEADER_LENGTH)
            var readCount = 0
            while (readCount < MAGIC_HEADER_LENGTH) {
                val n = initialStream.read(magic, readCount, MAGIC_HEADER_LENGTH - readCount)
                if (n < 0) break
                readCount += n
            }
            if (readCount < MAGIC_HEADER_LENGTH) {
                throw GeneralSecurityException("Truncated or invalid .psmsbak archive")
            }
            initialStream.unread(magic, 0, readCount)
            val reusableOpener: suspend () -> InputStream = {
                unclaimedFirstStream.getAndSet(null) ?: openArchiveStream()
            }

            return when {
                PsmsbakArchiveCodec.hasStreamingMagic(magic) ->
                    indexStreamingPsmsbk01(
                        context = context,
                        cacheRoot = cacheRoot,
                        openArchiveStream = reusableOpener,
                        credential = credential,
                        storageKind = storageKind,
                        stagingDirectory = stagingDirectory,
                        includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                    )

                PsmsbakArchiveCodec.hasLegacyMagic(magic) ->
                    indexLegacyPsmsbak1(
                        context = context,
                        cacheRoot = cacheRoot,
                        stream = reusableOpener(),
                        credential = credential,
                    )

                else -> throw GeneralSecurityException("Unrecognized .psmsbak magic header")
            }
        } finally {
            unclaimedFirstStream.getAndSet(null)?.close()
        }
    }

    suspend fun indexNdjsonStream(
        context: Context,
        cacheRoot: File,
        ndjsonInputStream: InputStream,
        existingPreview: RestoreArchivePreview? = null,
        verifiedPayloadSha256: String = "",
    ): IndexedArchiveViewerResult {
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var completed = false
        try {
            val computedPreview =
                populateStoreFromNdjson(
                    store = store,
                    inputStream = ndjsonInputStream,
                    includeProtectedVaultInPreview = false,
                )
            return IndexedArchiveViewerResult(
                store = store,
                preview = existingPreview ?: computedPreview,
                verifiedPayloadSha256 = verifiedPayloadSha256,
            ).also { completed = true }
        } finally {
            if (!completed) {
                store.close()
            }
        }
    }

    suspend fun indexSyncTechXmlStream(
        context: Context,
        cacheRoot: File,
        xmlInputStream: InputStream,
    ): IndexedArchiveViewerResult {
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var completed = false
        try {
            val preview = populateStoreFromXml(store, xmlInputStream)
            return IndexedArchiveViewerResult(
                store = store,
                preview = preview,
            ).also { completed = true }
        } finally {
            if (!completed) {
                store.close()
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun indexStreamingPsmsbk01(
        context: Context,
        cacheRoot: File,
        openArchiveStream: suspend () -> InputStream,
        credential: CoreBackupUnlockCredential,
        storageKind: BackupStorageKind,
        stagingDirectory: File?,
        includeProtectedVaultInPreview: Boolean,
    ): IndexedArchiveViewerResult {
        val createdTempDir = stagingDirectory == null
        val effectiveStagingDir =
            stagingDirectory ?: File(cacheRoot, "viewer_staging_${System.nanoTime()}").apply { mkdirs() }
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var prepared: PreparedStreamingRestore<RestoreArchivePreview>? = null
        var completed = false
        try {
            val artifactStore = ReadOnlyStreamArtifactStore(storageKind, openArchiveStream)
            val streamingCred = toStreamingCredential(credential)
            prepared =
                streamingEngine.beginRestorePass1Suspend(
                    sourceStore = artifactStore,
                    credential = streamingCred,
                    stagingDirectory = effectiveStagingDir,
                ) { decryptedStream, _ ->
                    populateStoreFromNdjson(store, decryptedStream, includeProtectedVaultInPreview)
                }
            return IndexedArchiveViewerResult(
                store = store,
                preview = prepared.scanResult,
                verifiedPayloadSha256 = prepared.metadata.plaintextSha256Hex,
                preparedStreamingRestore = prepared,
                stagingDirToDelete = if (createdTempDir) effectiveStagingDir else null,
            ).also { completed = true }
        } finally {
            if (!completed) {
                runCatching { prepared?.close() }
                store.close()
                if (createdTempDir && effectiveStagingDir.exists()) {
                    effectiveStagingDir.deleteRecursively()
                }
            }
        }
    }

    private suspend fun indexLegacyPsmsbak1(
        context: Context,
        cacheRoot: File,
        stream: InputStream,
        credential: CoreBackupUnlockCredential,
    ): IndexedArchiveViewerResult {
        val archiveBytes =
            stream.use { input ->
                input.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES)
            }
        val verified = PsmsbakArchiveCodec.decryptAndVerify(archiveBytes, credential)
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var completed = false
        try {
            val preview = populateStoreFromLegacyPayload(store, verified.payload)
            return IndexedArchiveViewerResult(
                store = store,
                preview = preview,
                verifiedPayloadSha256 = verified.header.payloadSha256Hex,
            ).also { completed = true }
        } finally {
            if (!completed) {
                store.close()
            }
        }
    }

    private suspend fun populateStoreFromNdjson(
        store: EphemeralArchiveViewerStore,
        inputStream: InputStream,
        includeProtectedVaultInPreview: Boolean = false,
    ): RestoreArchivePreview {
        val state = NdjsonIndexingState(includeProtectedVaultInPreview = includeProtectedVaultInPreview)
        BackupArchiveNdjsonCodec.forEachRecordSuspend(inputStream) { record ->
            currentCoroutineContext().ensureActive()
            processNdjsonRecord(record, state, store)
        }
        if (state.batch.isNotEmpty()) {
            store.insertMessageBatch(state.batch)
            state.batch.clear()
        }
        if (state.vaultedThreadKeys.isNotEmpty()) {
            store.markConversationsAsVault(state.vaultedThreadKeys)
        }
        return state.buildPreview()
    }

    private fun processNdjsonRecord(
        record: NdjsonArchiveRecord,
        state: NdjsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        when (record) {
            is NdjsonArchiveRecord.Header -> {
                state.schemaVersion = record.schemaVersion
                val headerCounts = NdjsonArchiveRecordClassifier.countHeaderSettings(record.settings)
                state.financeCount += headerCounts.financeCount
                state.settingsCount += headerCounts.settingsCount
                state.simSubscriptions = record.simSubscriptions
                state.simLabelsBySlot = buildSimLabelsBySlot(record.simSubscriptions)
            }

            is NdjsonArchiveRecord.Sms -> {
                val row = mapSmsRecord(record.record, state.simLabelsBySlot)
                state.recordPublicMessage(row, RestoreSnippetFormatter.smsSnippet(record.record), isMms = false, store = store)
            }

            is NdjsonArchiveRecord.Mms -> {
                val row = mapMmsRecord(record.record, state.simLabelsBySlot)
                state.attachmentCount += row.attachments.size
                state.recordPublicMessage(row, RestoreSnippetFormatter.mmsSnippet(record.record), isMms = true, store = store)
            }

            is NdjsonArchiveRecord.VaultTrashSms ->
                recordNdjsonVaultTrashSms(record.record, state, store)

            is NdjsonArchiveRecord.VaultTrashMms ->
                recordNdjsonVaultTrashMms(record.record, state, store)

            is NdjsonArchiveRecord.VaultedThread -> {
                val key = RestoreConversationKeyNormalizer.vaultedThreadKey(record.record)
                state.vaultedThreadKeys += key
                state.messageTracker.recordVaultedThread(key)
            }

            else -> recordClassifiedCount(record, state)
        }
    }

    private fun recordClassifiedCount(
        record: NdjsonArchiveRecord,
        state: NdjsonIndexingState,
    ) {
        when (NdjsonArchiveRecordClassifier.classify(record)) {
            RestoreDatasetBucket.RULES -> state.rulesCount++
            RestoreDatasetBucket.REMINDERS -> state.remindersCount++
            RestoreDatasetBucket.FINANCE -> state.financeCount++
            RestoreDatasetBucket.SETTINGS -> state.settingsCount++
            RestoreDatasetBucket.MESSAGES,
            RestoreDatasetBucket.NON_COUNTED_METADATA,
            -> Unit
        }
    }

    private fun recordNdjsonVaultTrashSms(
        record: VaultTrashSmsRecord,
        state: NdjsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val row = mapVaultTrashSmsRecord(record, state.simLabelsBySlot)
        state.messageTracker.recordVaultTrash(
            conversationKey = row.conversationKey,
            displayLabel = row.senderLabel,
            timestampEpochMs = row.timestampEpochMs,
            rawSnippet = RestoreSnippetFormatter.vaultTrashSmsSnippet(record),
            storageState = record.storageState,
            originBeforeTrash = record.originBeforeTrash,
        )
        state.appendRow(row, store)
    }

    private fun recordNdjsonVaultTrashMms(
        record: VaultTrashMmsRecord,
        state: NdjsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val row = mapVaultTrashMmsRecord(record, state.simLabelsBySlot)
        val isProtected =
            state.messageTracker.recordVaultTrash(
                conversationKey = row.conversationKey,
                displayLabel = row.senderLabel,
                timestampEpochMs = row.timestampEpochMs,
                rawSnippet = RestoreSnippetFormatter.vaultTrashMmsSnippet(record),
                storageState = record.storageState,
                originBeforeTrash = record.originBeforeTrash,
            )
        if (!isProtected || state.includeProtectedVaultInPreview) {
            state.attachmentCount += row.attachments.size
        }
        state.appendRow(row, store)
    }

    private suspend fun populateStoreFromLegacyPayload(
        store: EphemeralArchiveViewerStore,
        payload: BackupPayload,
    ): RestoreArchivePreview {
        val state = NdjsonIndexingState(includeProtectedVaultInPreview = false)
        state.schemaVersion = payload.schemaVersion
        state.settingsCount = payload.settings.size
        state.rulesCount = payload.senderRules.size
        state.remindersCount = payload.reminders.size
        state.financeCount = payload.financeTransactions.size

        for (sms in payload.messages) {
            currentCoroutineContext().ensureActive()
            val row = mapSmsRecord(sms, emptyMap())
            state.messageTracker.recordSms(
                conversationKey = row.conversationKey,
                displayLabel = row.senderLabel,
                timestampEpochMs = row.timestampEpochMs,
                rawSnippet = RestoreSnippetFormatter.smsSnippet(sms),
            )
            state.appendRow(row, store)
        }
        for (mms in payload.mmsMessages) {
            currentCoroutineContext().ensureActive()
            val row = mapMmsRecord(mms, emptyMap())
            state.attachmentCount += row.attachments.size
            state.messageTracker.recordMms(
                conversationKey = row.conversationKey,
                displayLabel = row.senderLabel,
                timestampEpochMs = row.timestampEpochMs,
                rawSnippet = RestoreSnippetFormatter.mmsSnippet(mms),
            )
            state.appendRow(row, store)
        }
        if (state.batch.isNotEmpty()) {
            store.insertMessageBatch(state.batch)
            state.batch.clear()
        }
        return state.buildPreview()
    }

    private suspend fun populateStoreFromXml(
        store: EphemeralArchiveViewerStore,
        inputStream: InputStream,
    ): RestoreArchivePreview {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, Charsets.UTF_8.name())

        val state = XmlIndexingState()
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            currentCoroutineContext().ensureActive()
            if (eventType == XmlPullParser.START_TAG) {
                when (parser.name.lowercase()) {
                    "sms" -> parseXmlSms(parser, state, store)
                    "mms" -> parseXmlMms(parser, state, store)
                }
            }
            eventType = parser.next()
        }
        if (state.batch.isNotEmpty()) {
            store.insertMessageBatch(state.batch)
            state.batch.clear()
        }
        return RestoreArchivePreview(
            smsCount = state.smsCount,
            mmsCount = state.mmsCount,
            attachmentCount = state.attachmentCount,
            conversations = state.accumulator.buildSummaries(),
            earliestTimestampEpochMs = state.accumulator.earliestTimestampEpochMs,
            latestTimestampEpochMs = state.accumulator.latestTimestampEpochMs,
        )
    }

    private fun parseXmlSms(
        parser: XmlPullParser,
        state: XmlIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val address = parser.getAttributeValue(null, "address")?.trim().orEmpty()
        val timestampMs = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull() ?: return
        if (address.isEmpty() || timestampMs <= 0L) return
        val contactName = parser.getAttributeValue(null, "contact_name")
        val body = parser.getAttributeValue(null, "body").orEmpty()
        val type = parser.getAttributeValue(null, "type")?.toIntOrNull() ?: Telephony.Sms.MESSAGE_TYPE_INBOX
        val isIncoming = type == Telephony.Sms.MESSAGE_TYPE_INBOX
        val simSlot =
            parser
                .getAttributeValue(null, "sim_slot")
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
        val convKey = RestoreConversationKeyNormalizer.smsKey(address)
        val displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(address, contactName)

        state.smsCount++
        state.accumulator.recordMessage(
            conversationKey = convKey,
            displayLabel = displayLabel,
            timestampEpochMs = timestampMs,
            rawSnippet = body,
        )
        state.appendRow(
            ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = displayLabel,
                senderAddress = address,
                timestampEpochMs = timestampMs,
                isIncoming = isIncoming,
                protocol = ArchiveMessageProtocol.SMS,
                body = body,
                simSlot = simSlot,
                simLabel = simSlot?.let { "SIM $it" },
                storageScope = ArchiveMessageScope.INBOX,
            ),
            store,
        )
    }

    private fun parseXmlMms(
        parser: XmlPullParser,
        state: XmlIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val timestampMs =
            parser
                .getAttributeValue(null, "date")
                ?.trim()
                ?.toLongOrNull()
                ?.let(::normalizeMmsTimestamp) ?: -1L
        val messageBox = parser.optionalPositiveIntAttr("msg_box") ?: Telephony.Mms.MESSAGE_BOX_INBOX
        val contactName = parser.getAttributeValue(null, "contact_name")
        val subject = parser.optionalNonBlankAttr("sub")
        val simSlot = parser.optionalPositiveIntAttr("sim_slot")
        val mmsAddressAttr = parser.getAttributeValue(null, "address")?.trim().orEmpty()

        val mmsState = readXmlMmsChildren(parser)
        populateXmlMmsFallbackAddresses(mmsState, mmsAddressAttr, messageBox)
        if (timestampMs <= 0L || (mmsState.addresses.isEmpty() && !mmsState.hasAnyPart)) return

        val convKey = RestoreConversationKeyNormalizer.mmsKey(messageBox, mmsState.addresses)
        val displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(messageBox, mmsState.addresses, contactName)
        val fullBody = mmsState.textParts.joinToString("\n").ifBlank { subject.orEmpty() }

        state.mmsCount++
        state.attachmentCount += mmsState.attachments.size
        state.accumulator.recordMessage(
            conversationKey = convKey,
            displayLabel = displayLabel,
            timestampEpochMs = timestampMs,
            rawSnippet = fullBody,
        )
        state.appendRow(
            ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = displayLabel,
                senderAddress = mmsState.addresses.firstOrNull()?.second ?: convKey,
                timestampEpochMs = timestampMs,
                isIncoming = messageBox == Telephony.Mms.MESSAGE_BOX_INBOX,
                protocol = ArchiveMessageProtocol.MMS,
                body = fullBody,
                subject = subject,
                simSlot = simSlot,
                simLabel = simSlot?.let { "SIM $it" },
                storageScope = ArchiveMessageScope.INBOX,
                attachments = mmsState.attachments,
            ),
            store,
        )
    }

    private fun readXmlMmsChildren(parser: XmlPullParser): XmlMmsParseState {
        val mmsState = XmlMmsParseState()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    parseXmlMmsChild(parser, mmsState)
                }

                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return mmsState
    }

    private fun populateXmlMmsFallbackAddresses(
        mmsState: XmlMmsParseState,
        mmsAddressAttr: String,
        messageBox: Int,
    ) {
        if (mmsState.addresses.isNotEmpty() || mmsAddressAttr.isEmpty()) return
        val defaultType =
            if (messageBox == Telephony.Mms.MESSAGE_BOX_INBOX) MmsAddressRole.TYPE_FROM else MmsAddressRole.TYPE_TO
        mmsAddressAttr
            .split('~')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("insert-address-token", ignoreCase = true) }
            .forEach { addr -> mmsState.addresses += defaultType to addr }
    }

    private fun parseXmlMmsChild(
        parser: XmlPullParser,
        mmsState: XmlMmsParseState,
    ) {
        when (parser.name.lowercase()) {
            "addr" -> parseXmlMmsAddr(parser, mmsState)
            "part" -> parseXmlMmsPart(parser, mmsState)
        }
    }

    private fun parseXmlMmsAddr(
        parser: XmlPullParser,
        mmsState: XmlMmsParseState,
    ) {
        val addr = parser.getAttributeValue(null, "address")?.trim().orEmpty()
        val addrType = parser.getAttributeValue(null, "type")?.toIntOrNull() ?: MmsAddressRole.TYPE_FROM
        if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
            mmsState.addresses += addrType to addr
        }
    }

    private fun parseXmlMmsPart(
        parser: XmlPullParser,
        mmsState: XmlMmsParseState,
    ) {
        val ct = parser.getAttributeValue(null, "ct")?.trim().orEmpty()
        if (ct.isEmpty() || ct.equals("application/smil", ignoreCase = true)) return
        mmsState.hasAnyPart = true
        val rawData = parser.optionalNonBlankAttr("data")
        if (rawData != null) {
            val fileName = parser.optionalNonBlankAttr("name") ?: parser.optionalNonBlankAttr("cl").orEmpty()
            val estimatedBytes = (rawData.length.toLong() * BASE64_BYTES_NUMERATOR) / BASE64_BYTES_DENOMINATOR
            mmsState.attachments +=
                ArchiveAttachmentMetadata(
                    contentType = ct,
                    fileName = fileName,
                    byteSize = estimatedBytes,
                )
        } else if (ct.startsWith("text/plain", ignoreCase = true)) {
            parser.optionalNonBlankAttr("text")?.let { mmsState.textParts += it }
        }
    }

    private fun XmlPullParser.optionalNonBlankAttr(name: String): String? =
        getAttributeValue(null, name)?.takeIf { it.isNotBlank() && it != "null" }

    private fun XmlPullParser.optionalPositiveIntAttr(name: String): Int? = getAttributeValue(null, name)?.toIntOrNull()?.takeIf { it > 0 }

    private class NdjsonIndexingState(
        val includeProtectedVaultInPreview: Boolean = false,
    ) {
        var schemaVersion: Int = BackupPayload.CURRENT_SCHEMA_VERSION
        var attachmentCount: Int = 0
        var rulesCount: Int = 0
        var remindersCount: Int = 0
        var financeCount: Int = 0
        var settingsCount: Int = 0
        var simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList()
        var simLabelsBySlot: Map<Int, String> = emptyMap()
        val vaultedThreadKeys = LinkedHashSet<String>()
        val messageTracker = RestorePreviewMessageTracker(includeProtectedVaultInPreview)
        val batch = ArrayList<ArchiveMessageInsertRow>(INDEX_BATCH_SIZE)

        fun recordPublicMessage(
            row: ArchiveMessageInsertRow,
            rawSnippet: String,
            isMms: Boolean,
            store: EphemeralArchiveViewerStore,
        ) {
            if (isMms) {
                messageTracker.recordMms(row.conversationKey, row.senderLabel, row.timestampEpochMs, rawSnippet)
            } else {
                messageTracker.recordSms(row.conversationKey, row.senderLabel, row.timestampEpochMs, rawSnippet)
            }
            appendRow(row, store)
        }

        fun appendRow(
            row: ArchiveMessageInsertRow,
            store: EphemeralArchiveViewerStore,
        ) {
            batch += row
            if (batch.size >= INDEX_BATCH_SIZE) {
                store.insertMessageBatch(batch)
                batch.clear()
            }
        }

        fun buildPreview(): RestoreArchivePreview {
            val snapshot = messageTracker.buildSnapshot()
            return RestoreArchivePreview(
                smsCount = snapshot.smsCount,
                mmsCount = snapshot.mmsCount,
                attachmentCount = attachmentCount,
                rulesCount = rulesCount,
                remindersCount = remindersCount,
                financeCount = financeCount,
                settingsCount = settingsCount,
                vaultAndTrashCount = snapshot.vaultAndTrashCount,
                protectedVaultCount = snapshot.protectedVaultCount,
                includesProtectedVault = snapshot.includesProtectedVault,
                schemaVersion = schemaVersion,
                simSubscriptions = simSubscriptions,
                conversations = snapshot.conversations,
                earliestTimestampEpochMs = snapshot.earliestTimestampEpochMs,
                latestTimestampEpochMs = snapshot.latestTimestampEpochMs,
            )
        }
    }

    private class XmlIndexingState {
        var smsCount: Int = 0
        var mmsCount: Int = 0
        var attachmentCount: Int = 0
        val accumulator = RestoreConversationSummaryAccumulator()
        val batch = ArrayList<ArchiveMessageInsertRow>(INDEX_BATCH_SIZE)

        fun appendRow(
            row: ArchiveMessageInsertRow,
            store: EphemeralArchiveViewerStore,
        ) {
            batch += row
            if (batch.size >= INDEX_BATCH_SIZE) {
                store.insertMessageBatch(batch)
                batch.clear()
            }
        }
    }

    private class XmlMmsParseState {
        val addresses = mutableListOf<Pair<Int, String>>()
        val textParts = mutableListOf<String>()
        val attachments = mutableListOf<ArchiveAttachmentMetadata>()
        var hasAnyPart: Boolean = false
    }

    private class ReadOnlyStreamArtifactStore(
        override val storageKind: BackupStorageKind,
        private val openStream: suspend () -> InputStream,
    ) : BackupArtifactStore {
        override fun openOutputStream(): OutputStream = throw UnsupportedOperationException("Archive viewer is strictly read-only")

        override fun openInputStream(): InputStream = throw UnsupportedOperationException("Use openInputStreamSuspend")

        override suspend fun openInputStreamSuspend(): InputStream = openStream()
    }

    companion object {
        private const val MAGIC_HEADER_LENGTH = 8
        private const val INDEX_BATCH_SIZE = 500
        private const val BASE64_BYTES_NUMERATOR = 3L
        private const val BASE64_BYTES_DENOMINATOR = 4L
        private const val MAX_MMS_SECONDS_TIMESTAMP = 99_999_999_999L
        private const val MILLIS_PER_SECOND = 1_000L

        private fun normalizeMmsTimestamp(rawDate: Long): Long =
            if (rawDate in 1L..MAX_MMS_SECONDS_TIMESTAMP) rawDate * MILLIS_PER_SECOND else rawDate

        private fun buildSimLabelsBySlot(subs: List<SimSubscriptionBackupRecord>): Map<Int, String> {
            val map = LinkedHashMap<Int, String>()
            for (sub in subs) {
                val slot1Based = if (sub.simSlotIndex >= 0) sub.simSlotIndex + 1 else continue
                val label =
                    sub.displayName.takeIf { it.isNotBlank() }
                        ?: sub.carrierName.takeIf { it.isNotBlank() }
                        ?: "SIM $slot1Based"
                map[slot1Based] = "SIM $slot1Based · $label".takeIf { label != "SIM $slot1Based" } ?: label
            }
            return map
        }

        private fun resolveSimLabel(
            simSlot: Int?,
            simLabelsBySlot: Map<Int, String>,
        ): String? {
            if (simSlot == null || simSlot <= 0) return null
            return simLabelsBySlot[simSlot] ?: "SIM $simSlot"
        }

        private fun resolveVaultTrashScope(storageState: String): ArchiveMessageScope =
            if (storageState.equals("TRASH_OWNED", ignoreCase = true)) {
                ArchiveMessageScope.TRASH
            } else {
                ArchiveMessageScope.VAULT
            }

        private fun mapSmsRecord(
            record: SmsMessageRecord,
            simLabelsBySlot: Map<Int, String>,
        ): ArchiveMessageInsertRow {
            val convKey = RestoreConversationKeyNormalizer.smsKey(record.address)
            val label = RestoreConversationKeyNormalizer.smsDisplayLabel(record.address)
            val simSlot = record.simSlot.takeIf { it > 0 }
            val isIncoming =
                record.smsType?.let { it == Telephony.Sms.MESSAGE_TYPE_INBOX } ?: record.isIncoming
            return ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = label,
                senderAddress = record.address,
                timestampEpochMs = record.timestampEpochMs,
                isIncoming = isIncoming,
                protocol = ArchiveMessageProtocol.SMS,
                body = record.body,
                simSlot = simSlot,
                simLabel = resolveSimLabel(simSlot, simLabelsBySlot),
                storageScope = ArchiveMessageScope.INBOX,
            )
        }

        private fun mapMmsRecord(
            record: MmsMessageRecord,
            simLabelsBySlot: Map<Int, String>,
        ): ArchiveMessageInsertRow {
            val convKey = RestoreConversationKeyNormalizer.mmsKey(record)
            val label = RestoreConversationKeyNormalizer.mmsDisplayLabel(record)
            val senderAddress = record.addresses.firstOrNull()?.address ?: convKey
            val textBody =
                record.parts
                    .filter { it.contentType.startsWith("text/plain", ignoreCase = true) && !it.inlineText.isNullOrBlank() }
                    .joinToString("\n") { it.inlineText.orEmpty() }
                    .ifBlank { record.subject.orEmpty() }
            val attachments =
                record.parts
                    .filter { part ->
                        !part.contentType.equals("application/smil", ignoreCase = true) &&
                            (!part.contentType.startsWith("text/plain", ignoreCase = true) || !part.blobSha256.isNullOrBlank())
                    }.map { part ->
                        ArchiveAttachmentMetadata(
                            contentType = part.contentType,
                            fileName = part.fileName,
                            byteSize = part.byteSize,
                        )
                    }
            val simSlot = record.simSlot.takeIf { it > 0 }
            return ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = label,
                senderAddress = senderAddress,
                timestampEpochMs = record.timestampEpochMs,
                isIncoming = record.messageBox == Telephony.Mms.MESSAGE_BOX_INBOX,
                protocol = ArchiveMessageProtocol.MMS,
                body = textBody,
                subject = record.subject,
                simSlot = simSlot,
                simLabel = resolveSimLabel(simSlot, simLabelsBySlot),
                storageScope = ArchiveMessageScope.INBOX,
                attachments = attachments,
            )
        }

        private fun mapVaultTrashSmsRecord(
            record: VaultTrashSmsRecord,
            simLabelsBySlot: Map<Int, String>,
        ): ArchiveMessageInsertRow {
            val convKey = RestoreConversationKeyNormalizer.vaultTrashSmsKey(record)
            val label = RestoreConversationKeyNormalizer.smsDisplayLabel(record.address, record.displayTitle)
            val simSlot = record.simSlot?.takeIf { it > 0 }
            return ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = label,
                senderAddress = record.address,
                timestampEpochMs = record.timestampMillis,
                isIncoming = record.smsType == Telephony.Sms.MESSAGE_TYPE_INBOX,
                protocol = ArchiveMessageProtocol.SMS,
                body = record.body.ifBlank { record.previewSummary },
                subject = record.subject,
                simSlot = simSlot,
                simLabel = resolveSimLabel(simSlot, simLabelsBySlot),
                storageScope = resolveVaultTrashScope(record.storageState),
            )
        }

        private fun mapVaultTrashMmsRecord(
            record: VaultTrashMmsRecord,
            simLabelsBySlot: Map<Int, String>,
        ): ArchiveMessageInsertRow {
            val convKey = RestoreConversationKeyNormalizer.vaultTrashMmsKey(record)
            val label =
                RestoreConversationKeyNormalizer.mmsDisplayLabel(
                    messageBox = record.pdu.msgBox,
                    addresses = record.addresses.map { it.addrType to it.address },
                    contactName = record.displayTitle,
                    fallbackAddress = record.address,
                )
            val senderAddress = record.addresses.firstOrNull()?.address ?: record.address
            val textBody =
                record.parts
                    .filter { it.contentType.startsWith("text/plain", ignoreCase = true) && !it.textContent.isNullOrBlank() }
                    .joinToString("\n") { it.textContent.orEmpty() }
                    .ifBlank { record.previewSummary.ifBlank { record.pdu.subject.orEmpty() } }
            val attachments =
                record.parts
                    .filter { part ->
                        !part.contentType.equals("application/smil", ignoreCase = true) &&
                            (!part.contentType.startsWith("text/plain", ignoreCase = true) || !part.blobSha256.isNullOrBlank())
                    }.map { part ->
                        ArchiveAttachmentMetadata(
                            contentType = part.contentType,
                            fileName = part.fileName ?: part.name.orEmpty(),
                            byteSize = part.plaintextByteSize ?: 0L,
                        )
                    }
            val simSlot = record.simSlot?.takeIf { it > 0 }
            return ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = label,
                senderAddress = senderAddress,
                timestampEpochMs = record.timestampMillis,
                isIncoming = record.pdu.msgBox == Telephony.Mms.MESSAGE_BOX_INBOX,
                protocol = ArchiveMessageProtocol.MMS,
                body = textBody,
                subject = record.pdu.subject,
                simSlot = simSlot,
                simLabel = resolveSimLabel(simSlot, simLabelsBySlot),
                storageScope = resolveVaultTrashScope(record.storageState),
                attachments = attachments,
            )
        }

        private fun toStreamingCredential(credential: CoreBackupUnlockCredential): StreamingUnlockCredential =
            when (credential) {
                is CoreBackupUnlockCredential.Passphrase ->
                    StreamingUnlockCredential.Passphrase(credential.value.copyOf())

                is CoreBackupUnlockCredential.RecoveryKey ->
                    StreamingUnlockCredential.PrintableRecoveryKey(credential.formattedKey)
            }
    }
}
