@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.provider.Telephony
import android.util.JsonReader
import android.util.JsonToken
import android.util.Xml
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecordClassifier
import com.mysmsapp.privatesms.feature.backup.PreparedStreamingRestore
import com.mysmsapp.privatesms.feature.backup.RestoreDatasetBucket
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.export.JsonBackupFieldReader
import com.mysmsapp.privatesms.feature.backup.export.PlaintextBackupStreamFormat
import com.mysmsapp.privatesms.feature.backup.export.detectPlaintextBackupStreamFormat
import com.mysmsapp.privatesms.feature.backup.export.isFossifyMmsRecord
import com.mysmsapp.privatesms.feature.backup.readBytesBounded
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummaryAccumulator
import com.mysmsapp.privatesms.feature.backup.restore.RestoreMetadataKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestorePreviewMessageTracker
import com.mysmsapp.privatesms.feature.backup.restore.RestoreSnippetFormatter
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.GeneralSecurityException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

data class DeferredSidecarPreviewWork(
    val publicPendingBlobImages: Map<String, String>,
    val protectedPendingBlobImages: Map<String, String> = emptyMap(),
    val blobTable: Map<String, SidecarBlobReference>,
    val blobSource: SidecarBlobSource,
    val previewBudget: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
)

data class IndexedArchiveViewerResult(
    val store: EphemeralArchiveViewerStore,
    val preview: RestoreArchivePreview,
    val verifiedPayloadSha256: String = "",
    val preparedStreamingRestore: PreparedStreamingRestore<RestoreArchivePreview>? = null,
    val stagingDirToDelete: File? = null,
    val deferredSidecarPreviewWork: DeferredSidecarPreviewWork? = null,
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
    private val previewBudget: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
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
        blobSource: SidecarBlobSource? = null,
        deferSidecarPreviewCaching: Boolean = false,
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
                        blobSource = blobSource,
                        deferSidecarPreviewCaching = deferSidecarPreviewCaching,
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

    @Suppress("LongParameterList")
    suspend fun indexNdjsonStream(
        context: Context,
        cacheRoot: File,
        ndjsonInputStream: InputStream,
        existingPreview: RestoreArchivePreview? = null,
        verifiedPayloadSha256: String = "",
        includeProtectedVaultInPreview: Boolean = false,
        blobSource: SidecarBlobSource? = null,
        deferSidecarPreviewCaching: Boolean = false,
    ): IndexedArchiveViewerResult {
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var completed = false
        try {
            val deferredWorkRef = AtomicReference<DeferredSidecarPreviewWork?>(null)
            val computedPreview =
                populateStoreFromNdjson(
                    store = store,
                    inputStream = ndjsonInputStream,
                    includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                    blobSource = blobSource,
                    deferSidecarPreviewCaching = deferSidecarPreviewCaching,
                    onDeferredSidecarPreviewWork = deferredWorkRef::set,
                )
            return IndexedArchiveViewerResult(
                store = store,
                preview = existingPreview ?: computedPreview,
                verifiedPayloadSha256 = verifiedPayloadSha256,
                deferredSidecarPreviewWork = deferredWorkRef.get(),
            ).also { completed = true }
        } finally {
            if (!completed) {
                store.close()
            }
        }
    }

    suspend fun indexPlaintextBackupStream(
        context: Context,
        cacheRoot: File,
        inputStream: InputStream,
    ): IndexedArchiveViewerResult {
        val (format, stream) = detectPlaintextBackupStreamFormat(inputStream)
        return when (format) {
            PlaintextBackupStreamFormat.XML -> indexSyncTechXmlStream(context, cacheRoot, stream)
            PlaintextBackupStreamFormat.JSON -> indexJsonStream(context, cacheRoot, stream)
        }
    }

    suspend fun indexJsonStream(
        context: Context,
        cacheRoot: File,
        jsonInputStream: InputStream,
    ): IndexedArchiveViewerResult {
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var completed = false
        try {
            val preview = JsonArchiveViewerIndexer.populateStoreFromJson(store, jsonInputStream)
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

    suspend fun indexSyncTechXmlStream(
        context: Context,
        cacheRoot: File,
        xmlInputStream: InputStream,
    ): IndexedArchiveViewerResult {
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var completed = false
        try {
            val preview = XmlArchiveViewerIndexer.populateStoreFromXml(store, xmlInputStream, previewBudget)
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
        blobSource: SidecarBlobSource?,
        deferSidecarPreviewCaching: Boolean,
    ): IndexedArchiveViewerResult {
        val createdTempDir = stagingDirectory == null
        val effectiveStagingDir =
            stagingDirectory ?: File(cacheRoot, "viewer_staging_${System.nanoTime()}").apply { mkdirs() }
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, factoryProvider)
        var prepared: PreparedStreamingRestore<RestoreArchivePreview>? = null
        val deferredWorkRef = AtomicReference<DeferredSidecarPreviewWork?>(null)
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
                    populateStoreFromNdjson(
                        store = store,
                        inputStream = decryptedStream,
                        includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                        blobSource = blobSource,
                        deferSidecarPreviewCaching = deferSidecarPreviewCaching,
                        onDeferredSidecarPreviewWork = deferredWorkRef::set,
                    )
                }
            return IndexedArchiveViewerResult(
                store = store,
                preview = prepared.scanResult,
                verifiedPayloadSha256 = prepared.metadata.plaintextSha256Hex,
                preparedStreamingRestore = prepared,
                stagingDirToDelete = if (createdTempDir) effectiveStagingDir else null,
                deferredSidecarPreviewWork = deferredWorkRef.get(),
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

    @Suppress("LongParameterList")
    private suspend fun populateStoreFromNdjson(
        store: EphemeralArchiveViewerStore,
        inputStream: InputStream,
        includeProtectedVaultInPreview: Boolean = false,
        blobSource: SidecarBlobSource? = null,
        deferSidecarPreviewCaching: Boolean = false,
        onDeferredSidecarPreviewWork: (DeferredSidecarPreviewWork) -> Unit = {},
    ): RestoreArchivePreview {
        val state =
            NdjsonIndexingState(
                includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                previewBudget = previewBudget,
            )
        BackupArchiveNdjsonCodec.forEachRecordSuspend(inputStream) { record ->
            currentCoroutineContext().ensureActive()
            processNdjsonRecord(record, state, store, blobSource)
        }
        if (state.batch.isNotEmpty()) {
            store.insertMessageBatch(state.batch)
            state.batch.clear()
        }
        if (state.failClosedVaultMetadata && !state.includeProtectedVaultInPreview) {
            store.markAllConversationsAsVault()
        } else if (state.vaultedThreadKeys.isNotEmpty()) {
            val keysToMark = LinkedHashSet<String>(state.vaultedThreadKeys)
            for (publicKey in state.seenPublicConversationKeys) {
                if (RestoreMetadataKeyNormalizer.isBlockedByVaultKeys(publicKey, state.vaultedThreadKeys)) {
                    keysToMark += publicKey
                }
            }
            store.markConversationsAsVault(keysToMark)
        }
        val shouldSkipSidecarPreviewCaching = state.failClosedVaultMetadata && !state.includeProtectedVaultInPreview
        if (!shouldSkipSidecarPreviewCaching && blobSource != null && state.pendingBlobImages.isNotEmpty()) {
            scheduleOrCacheSidecarPreviews(
                store = store,
                state = state,
                blobSource = blobSource,
                deferSidecarPreviewCaching = deferSidecarPreviewCaching,
                onDeferredSidecarPreviewWork = onDeferredSidecarPreviewWork,
            )
        }
        return state.buildPreview()
    }

    private suspend fun scheduleOrCacheSidecarPreviews(
        store: EphemeralArchiveViewerStore,
        state: NdjsonIndexingState,
        blobSource: SidecarBlobSource,
        deferSidecarPreviewCaching: Boolean,
        onDeferredSidecarPreviewWork: (DeferredSidecarPreviewWork) -> Unit,
    ) {
        val (publicPendingBlobImages, protectedPendingBlobImages) =
            partitionPendingSidecarBlobImages(store, state.pendingBlobImages)
        if (deferSidecarPreviewCaching) {
            onDeferredSidecarPreviewWork(
                DeferredSidecarPreviewWork(
                    publicPendingBlobImages = publicPendingBlobImages,
                    protectedPendingBlobImages = protectedPendingBlobImages,
                    blobTable = LinkedHashMap(state.blobTable),
                    blobSource = blobSource,
                    previewBudget = previewBudget,
                ),
            )
            return
        }
        cacheSidecarPreviewQueue(store, publicPendingBlobImages, state.blobTable, blobSource, state.mediaBudget)
        if (state.includeProtectedVaultInPreview) {
            cacheSidecarPreviewQueue(store, protectedPendingBlobImages, state.blobTable, blobSource, state.mediaBudget)
        }
    }

    private suspend fun cacheSidecarPreviewQueue(
        store: EphemeralArchiveViewerStore,
        pendingBlobImages: Map<String, String>,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource,
        budget: ArchiveMediaPreviewSessionBudget,
    ) {
        if (pendingBlobImages.isEmpty()) return
        cachePendingSidecarImagePreviewsForViewer(
            store = store,
            request =
                SidecarPreviewWorkRequest(
                    pendingBlobImages = pendingBlobImages,
                    blobTable = blobTable,
                    blobSource = blobSource,
                ),
            budget = budget,
        )
    }

    private fun partitionPendingSidecarBlobImages(
        store: EphemeralArchiveViewerStore,
        pendingBlobImages: Map<String, String>,
    ): Pair<Map<String, String>, Map<String, String>> {
        val protectedOnlyKeys = store.queryProtectedOnlyMediaKeys()
        val publicPending = LinkedHashMap<String, String>(pendingBlobImages.size)
        val protectedPending = LinkedHashMap<String, String>()
        for ((sha, contentType) in pendingBlobImages) {
            if (sha in protectedOnlyKeys) {
                protectedPending[sha] = contentType
            } else {
                publicPending[sha] = contentType
            }
        }
        return publicPending to protectedPending
    }

    private fun processNdjsonRecord(
        record: NdjsonArchiveRecord,
        state: NdjsonIndexingState,
        store: EphemeralArchiveViewerStore,
        blobSource: SidecarBlobSource?,
    ) {
        when (record) {
            is NdjsonArchiveRecord.Header -> {
                state.schemaVersion = record.schemaVersion
                val headerCounts =
                    NdjsonArchiveRecordClassifier.countHeaderSettings(
                        settings = record.settings,
                        includeProtectedVault = state.includeProtectedVaultInPreview,
                    )
                state.financeCount += headerCounts.financeCount
                state.settingsCount += headerCounts.settingsCount
                state.simSubscriptions = record.simSubscriptions
                state.simLabelsBySlot = buildSimLabelsBySlot(record.simSubscriptions)
                collectHeaderPreRegisteredVaultContacts(record.settings, state)
            }

            is NdjsonArchiveRecord.BlobRef -> {
                val normalizedSha =
                    record.record.sha256Hex
                        .trim()
                        .lowercase(Locale.ROOT)
                if (normalizedSha.isNotEmpty()) {
                    state.blobTable[normalizedSha] = record.record.copy(sha256Hex = normalizedSha)
                }
            }

            is NdjsonArchiveRecord.Sms -> {
                val row = mapSmsRecord(record.record, state.simLabelsBySlot)
                state.recordPublicMessage(row, RestoreSnippetFormatter.smsSnippet(record.record), isMms = false, store = store)
            }

            is NdjsonArchiveRecord.Mms -> {
                val row =
                    mapMmsRecord(
                        record = record.record,
                        simLabelsBySlot = state.simLabelsBySlot,
                        resolvePreviewKey = { contentType, blobSha256 ->
                            resolveNdjsonPreviewMediaKey(contentType, blobSha256, state, blobSource)
                        },
                    )
                state.attachmentCount += row.attachments.size
                state.recordPublicMessage(row, RestoreSnippetFormatter.mmsSnippet(record.record), isMms = true, store = store)
            }

            is NdjsonArchiveRecord.VaultTrashSms ->
                recordNdjsonVaultTrashSms(record.record, state, store)

            is NdjsonArchiveRecord.VaultTrashMms ->
                recordNdjsonVaultTrashMms(record.record, state, store, blobSource)

            is NdjsonArchiveRecord.VaultedThread -> {
                val key = RestoreConversationKeyNormalizer.vaultedThreadKey(record.record)
                state.vaultedThreadKeys += key
                state.messageTracker.recordVaultedThread(key)
            }

            else -> recordClassifiedCount(record, state)
        }
    }

    private fun collectHeaderPreRegisteredVaultContacts(
        settings: Map<String, String>,
        state: NdjsonIndexingState,
    ) {
        val rawJson = settings[BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY] ?: return
        if (rawJson.isBlank()) return
        try {
            val normalizedAddresses = VaultPreRegisteredContactsStore.decodeNormalizedAddressesStrict(rawJson)
            for (address in normalizedAddresses) {
                val canonical = RestoreMetadataKeyNormalizer.normalizeAddressOrGroupKeyOrNull(address) ?: address
                if (canonical.isNotEmpty()) {
                    state.vaultedThreadKeys += canonical
                    state.messageTracker.recordVaultedThread(canonical)
                }
            }
        } catch (_: JSONException) {
            state.failClosedVaultMetadata = true
            state.messageTracker.markVaultMetadataFailClosed()
        } catch (_: IllegalArgumentException) {
            state.failClosedVaultMetadata = true
            state.messageTracker.markVaultMetadataFailClosed()
        }
    }

    private fun resolveNdjsonPreviewMediaKey(
        contentType: String,
        blobSha256: String?,
        state: NdjsonIndexingState,
        blobSource: SidecarBlobSource?,
    ): String? {
        if (blobSource == null || blobSha256.isNullOrBlank()) return null
        if (!ArchiveMediaPreviewTranscoder.isSupportedPreviewImageMimeType(contentType)) return null
        val normalizedSha = blobSha256.trim().lowercase(Locale.ROOT)
        if (normalizedSha.isEmpty()) return null
        if (state.mediaBudget.isCached(normalizedSha)) return normalizedSha
        if (state.mediaBudget.isFailed(normalizedSha)) return null
        state.pendingBlobImages.putIfAbsent(normalizedSha, contentType)
        return normalizedSha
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
        blobSource: SidecarBlobSource?,
    ) {
        val row =
            mapVaultTrashMmsRecord(
                record = record,
                simLabelsBySlot = state.simLabelsBySlot,
                resolvePreviewKey = { contentType, blobSha256 ->
                    resolveNdjsonPreviewMediaKey(contentType, blobSha256, state, blobSource)
                },
            )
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
}

private object XmlArchiveViewerIndexer {
    suspend fun populateStoreFromXml(
        store: EphemeralArchiveViewerStore,
        inputStream: InputStream,
        previewBudget: ArchiveMediaPreviewBudget,
    ): RestoreArchivePreview {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, Charsets.UTF_8.name())

        val state = XmlIndexingState(previewBudget = previewBudget)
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

        val mmsState = readXmlMmsChildren(parser, state, store)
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

    private fun readXmlMmsChildren(
        parser: XmlPullParser,
        state: XmlIndexingState,
        store: EphemeralArchiveViewerStore,
    ): XmlMmsParseState {
        val mmsState = XmlMmsParseState()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    parseXmlMmsChild(parser, mmsState, state, store)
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
        state: XmlIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        when (parser.name.lowercase()) {
            "addr" -> parseXmlMmsAddr(parser, mmsState)
            "part" -> parseXmlMmsPart(parser, mmsState, state, store)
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
        state: XmlIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val ct = parser.getAttributeValue(null, "ct")?.trim().orEmpty()
        if (ct.isEmpty() || ct.equals("application/smil", ignoreCase = true)) return
        mmsState.hasAnyPart = true
        val rawData = parser.optionalNonBlankAttr("data")
        if (rawData != null) {
            val fileName = parser.optionalNonBlankAttr("name") ?: parser.optionalNonBlankAttr("cl").orEmpty()
            val estimatedBytes = (rawData.length.toLong() * BASE64_BYTES_NUMERATOR) / BASE64_BYTES_DENOMINATOR
            val previewMediaKey =
                cacheXmlImagePreviewForViewer(
                    contentType = ct,
                    rawBase64 = rawData,
                    mediaKey = "xml-${state.nextMediaIndex++}",
                    budget = state.mediaBudget,
                    store = store,
                )
            mmsState.attachments +=
                ArchiveAttachmentMetadata(
                    contentType = ct,
                    fileName = fileName,
                    byteSize = estimatedBytes,
                    previewMediaKey = previewMediaKey,
                )
        } else if (ct.startsWith("text/plain", ignoreCase = true)) {
            parser.optionalNonBlankAttr("text")?.let { mmsState.textParts += it }
        }
    }

    private fun XmlPullParser.optionalNonBlankAttr(name: String): String? =
        getAttributeValue(null, name)?.takeIf { it.isNotBlank() && it != "null" }

    private fun XmlPullParser.optionalPositiveIntAttr(name: String): Int? = getAttributeValue(null, name)?.toIntOrNull()?.takeIf { it > 0 }
}

private const val MAGIC_HEADER_LENGTH = 8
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
    resolvePreviewKey: (contentType: String, blobSha256: String?) -> String? = { _, _ -> null },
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
                    previewMediaKey = resolvePreviewKey(part.contentType, part.blobSha256),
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
    resolvePreviewKey: (contentType: String, blobSha256: String?) -> String? = { _, _ -> null },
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
                    previewMediaKey = resolvePreviewKey(part.contentType, part.blobSha256),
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

private object JsonArchiveViewerIndexer {
    private const val INDEX_BATCH_SIZE = 500
    private const val MAX_MMS_SECONDS_TIMESTAMP = 99_999_999_999L
    private const val MILLIS_PER_SECOND = 1_000L

    private class JsonIndexingState {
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

    private class FossifyRecordState {
        var explicitKind: String? = null
        var hasMmsFields: Boolean = false
        var address: String? = null
        var contactName: String? = null
        var body: String? = null
        var rawDate: Long? = null
        var smsType: Int? = null
        var simSlot: Int? = null
        var messageBox: Int? = null
        var subject: String? = null
        val addresses = mutableListOf<MmsAddressRecord>()
        val textParts = mutableListOf<String>()
        val attachments = mutableListOf<ArchiveAttachmentMetadata>()
        var hasAnyPart: Boolean = false
    }

    suspend fun populateStoreFromJson(
        store: EphemeralArchiveViewerStore,
        inputStream: InputStream,
    ): RestoreArchivePreview {
        val reader = JsonReader(inputStream.reader(Charsets.UTF_8))
        val state = JsonIndexingState()
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> indexFossifyArray(reader, state, store)
            JsonToken.BEGIN_OBJECT ->
                JsonBackupFieldReader.readPlaintextMessagesEnvelope(reader) {
                    indexPlaintextMessagesArray(reader, state, store)
                }
            else -> throw IOException("Unsupported JSON backup root element. Expected array or object.")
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

    private suspend fun indexFossifyArray(
        reader: JsonReader,
        state: JsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val record = readFossifyRecord(reader)
            if (isFossifyMmsRecord(record.explicitKind, record.hasMmsFields)) {
                recordFossifyMms(record, state, store)
            } else {
                recordFossifySms(record, state, store)
            }
        }
        reader.endArray()
    }

    private fun readFossifyRecord(reader: JsonReader): FossifyRecordState {
        val record = FossifyRecordState()
        reader.beginObject()
        while (reader.hasNext()) {
            readFossifyField(reader.nextName(), reader, record)
        }
        reader.endObject()
        return record
    }

    private fun readFossifyField(
        name: String,
        reader: JsonReader,
        record: FossifyRecordState,
    ) {
        if (readFossifyCommonField(name, reader, record)) return
        readFossifyMmsField(name, reader, record)
    }

    private fun readFossifyCommonField(
        name: String,
        reader: JsonReader,
        record: FossifyRecordState,
    ): Boolean {
        when (name) {
            "backup_type", "backupType" -> record.explicitKind = JsonBackupFieldReader.readNullableString(reader)
            "type" -> readFossifyTypeField(reader, record)
            "address" -> record.address = JsonBackupFieldReader.readNullableString(reader)
            "contact_name", "contactName" -> record.contactName = readOptionalNonBlank(reader)
            "body" -> record.body = JsonBackupFieldReader.readNullableString(reader)
            "date" -> record.rawDate = JsonBackupFieldReader.readNullableLong(reader)
            "subscription_id", "sub_id", "subscriptionId", "sim_slot" -> {
                record.simSlot = JsonBackupFieldReader.readNullableInt(reader)?.takeIf { it > 0 }
            }
            else -> return false
        }
        return true
    }

    private fun readFossifyMmsField(
        name: String,
        reader: JsonReader,
        record: FossifyRecordState,
    ) {
        when (name) {
            "msg_box", "messageBox" -> {
                record.hasMmsFields = true
                record.messageBox = JsonBackupFieldReader.readNullableInt(reader)
            }
            "sub", "subject" -> record.subject = readOptionalNonBlank(reader)
            "addresses" -> {
                record.hasMmsFields = true
                JsonBackupFieldReader.readFossifyAddressList(reader, record.addresses)
            }
            "parts" -> {
                record.hasMmsFields = true
                JsonBackupFieldReader.forEachJsonObjectInArray(reader) {
                    readSingleFossifyPart(reader, record)
                }
            }
            else -> reader.skipValue()
        }
    }

    private fun readFossifyTypeField(
        reader: JsonReader,
        record: FossifyRecordState,
    ) {
        val raw = JsonBackupFieldReader.readNullableString(reader)?.trim() ?: return
        val asInt = raw.toIntOrNull()
        if (asInt != null) {
            record.smsType = asInt
        } else {
            record.explicitKind = raw
        }
    }

    private fun readSingleFossifyPart(
        reader: JsonReader,
        record: FossifyRecordState,
    ) {
        var contentType = ""
        var fileName: String? = null
        var text: String? = null
        var hasBinaryData = false
        var byteSize = 0L

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "ct", "contentType", "content_type" -> {
                    contentType = JsonBackupFieldReader.readNullableString(reader)?.trim().orEmpty()
                }
                "name", "cl", "contentLocation", "content_location", "fn" -> {
                    val candidate = readOptionalNonBlank(reader)
                    if (fileName == null && candidate != null) {
                        fileName = candidate
                    }
                }
                "text" -> text = JsonBackupFieldReader.readNullableString(reader)?.takeIf { it != "null" }
                "size", "byteSize", "byte_size" -> {
                    byteSize = JsonBackupFieldReader.readNullableLong(reader)?.takeIf { it >= 0L } ?: byteSize
                }
                "data" -> {
                    // Never decode or allocate large base64 payloads into RAM when indexing for viewing.
                    if (reader.peek() == JsonToken.STRING) {
                        hasBinaryData = true
                    }
                    reader.skipValue()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        appendFossifyPart(record, contentType, fileName, text, hasBinaryData, byteSize)
    }

    @Suppress("LongParameterList")
    private fun appendFossifyPart(
        record: FossifyRecordState,
        contentType: String,
        fileName: String?,
        text: String?,
        hasBinaryData: Boolean,
        byteSize: Long,
    ) {
        if (contentType.isEmpty() || contentType.equals("application/smil", ignoreCase = true)) return
        record.hasAnyPart = true
        val isPlainText = contentType.startsWith("text/plain", ignoreCase = true)
        if (hasBinaryData && !(isPlainText && !text.isNullOrBlank())) {
            record.attachments +=
                ArchiveAttachmentMetadata(
                    contentType = contentType,
                    fileName = fileName.orEmpty(),
                    byteSize = byteSize,
                )
        } else if (isPlainText && !text.isNullOrBlank()) {
            record.textParts += text
        }
    }

    private fun recordFossifySms(
        record: FossifyRecordState,
        state: JsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val address = record.address?.trim().orEmpty()
        val timestampMs = record.rawDate ?: return
        if (address.isEmpty() || timestampMs <= 0L) return
        val smsType = record.smsType?.takeIf { it > 0 } ?: Telephony.Sms.MESSAGE_TYPE_INBOX
        val convKey = RestoreConversationKeyNormalizer.smsKey(address)
        val displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(address, record.contactName)
        val body = record.body.orEmpty()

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
                isIncoming = smsType == Telephony.Sms.MESSAGE_TYPE_INBOX,
                protocol = ArchiveMessageProtocol.SMS,
                body = body,
                simSlot = record.simSlot,
                simLabel = record.simSlot?.let { "SIM $it" },
                storageScope = ArchiveMessageScope.INBOX,
            ),
            store,
        )
    }

    private fun recordFossifyMms(
        record: FossifyRecordState,
        state: JsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val timestampMs = record.rawDate?.let(::normalizeMmsTimestamp) ?: return
        val messageBox = record.messageBox?.takeIf { it > 0 } ?: Telephony.Mms.MESSAGE_BOX_INBOX
        val addressPairs = resolveMmsAddressPairs(record, messageBox)
        if (timestampMs <= 0L || (addressPairs.isEmpty() && !record.hasAnyPart)) return

        val convKey = RestoreConversationKeyNormalizer.mmsKey(messageBox, addressPairs)
        val displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(messageBox, addressPairs, record.contactName)
        val fullBody = record.textParts.joinToString("\n").ifBlank { record.subject.orEmpty() }

        state.mmsCount++
        state.attachmentCount += record.attachments.size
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
                senderAddress = addressPairs.firstOrNull()?.second ?: convKey,
                timestampEpochMs = timestampMs,
                isIncoming = messageBox == Telephony.Mms.MESSAGE_BOX_INBOX,
                protocol = ArchiveMessageProtocol.MMS,
                body = fullBody,
                subject = record.subject,
                simSlot = record.simSlot,
                simLabel = record.simSlot?.let { "SIM $it" },
                storageScope = ArchiveMessageScope.INBOX,
                attachments = record.attachments,
            ),
            store,
        )
    }

    private fun resolveMmsAddressPairs(
        record: FossifyRecordState,
        messageBox: Int,
    ): List<Pair<Int, String>> {
        if (record.addresses.isNotEmpty()) {
            return record.addresses.map { it.type to it.address }
        }
        val rawFallback = record.address?.trim().orEmpty()
        if (rawFallback.isEmpty()) return emptyList()
        val defaultType =
            if (messageBox == Telephony.Mms.MESSAGE_BOX_INBOX) MmsAddressRole.TYPE_FROM else MmsAddressRole.TYPE_TO
        return rawFallback
            .split('~')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("insert-address-token", ignoreCase = true) }
            .map { defaultType to it }
    }

    private suspend fun indexPlaintextMessagesArray(
        reader: JsonReader,
        state: JsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        reader.beginArray()
        while (reader.hasNext()) {
            currentCoroutineContext().ensureActive()
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            val record = JsonBackupFieldReader.readPlaintextSmsRecord(reader) ?: continue
            recordPlaintextSms(record, state, store)
        }
        reader.endArray()
    }

    private fun recordPlaintextSms(
        record: SmsMessageRecord,
        state: JsonIndexingState,
        store: EphemeralArchiveViewerStore,
    ) {
        val convKey = RestoreConversationKeyNormalizer.smsKey(record.address)
        val displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(record.address)
        val simSlot = record.simSlot.takeIf { it > 0 }
        val isIncoming =
            record.smsType?.let { it == Telephony.Sms.MESSAGE_TYPE_INBOX } ?: record.isIncoming

        state.smsCount++
        state.accumulator.recordMessage(
            conversationKey = convKey,
            displayLabel = displayLabel,
            timestampEpochMs = record.timestampEpochMs,
            rawSnippet = record.body,
        )
        state.appendRow(
            ArchiveMessageInsertRow(
                conversationKey = convKey,
                senderLabel = displayLabel,
                senderAddress = record.address,
                timestampEpochMs = record.timestampEpochMs,
                isIncoming = isIncoming,
                protocol = ArchiveMessageProtocol.SMS,
                body = record.body,
                simSlot = simSlot,
                simLabel = simSlot?.let { "SIM $it" },
                storageScope = ArchiveMessageScope.INBOX,
            ),
            store,
        )
    }

    private fun readOptionalNonBlank(reader: JsonReader): String? =
        JsonBackupFieldReader.readNullableString(reader)?.takeIf { it.isNotBlank() && it != "null" }

    private fun normalizeMmsTimestamp(rawDate: Long): Long =
        if (rawDate in 1L..MAX_MMS_SECONDS_TIMESTAMP) rawDate * MILLIS_PER_SECOND else rawDate
}

private const val ARCHIVE_INDEX_BATCH_SIZE = 500

private class NdjsonIndexingState(
    val includeProtectedVaultInPreview: Boolean = false,
    previewBudget: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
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
    val seenPublicConversationKeys = HashSet<String>()
    var failClosedVaultMetadata: Boolean = false
    val blobTable = LinkedHashMap<String, SidecarBlobReference>()
    val pendingBlobImages = LinkedHashMap<String, String>()
    val mediaBudget = ArchiveMediaPreviewSessionBudget(previewBudget)
    val messageTracker = RestorePreviewMessageTracker(includeProtectedVaultInPreview)
    val batch = ArrayList<ArchiveMessageInsertRow>(ARCHIVE_INDEX_BATCH_SIZE)

    fun recordPublicMessage(
        row: ArchiveMessageInsertRow,
        rawSnippet: String,
        isMms: Boolean,
        store: EphemeralArchiveViewerStore,
    ) {
        seenPublicConversationKeys += row.conversationKey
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
        if (batch.size >= ARCHIVE_INDEX_BATCH_SIZE) {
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

private class XmlIndexingState(
    previewBudget: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
) {
    var smsCount: Int = 0
    var mmsCount: Int = 0
    var attachmentCount: Int = 0
    var nextMediaIndex: Int = 0
    val mediaBudget = ArchiveMediaPreviewSessionBudget(previewBudget)
    val accumulator = RestoreConversationSummaryAccumulator()
    val batch = ArrayList<ArchiveMessageInsertRow>(ARCHIVE_INDEX_BATCH_SIZE)

    fun appendRow(
        row: ArchiveMessageInsertRow,
        store: EphemeralArchiveViewerStore,
    ) {
        batch += row
        if (batch.size >= ARCHIVE_INDEX_BATCH_SIZE) {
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
