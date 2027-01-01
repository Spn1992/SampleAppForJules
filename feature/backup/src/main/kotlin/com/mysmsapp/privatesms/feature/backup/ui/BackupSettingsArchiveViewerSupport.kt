@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.SuspendRestoreTransactionRunner
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMediaPreviewCache
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMediaPreviewSessionBudget
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer
import com.mysmsapp.privatesms.feature.backup.viewer.DeferredSidecarPreviewWork
import com.mysmsapp.privatesms.feature.backup.viewer.EphemeralArchiveViewerStore
import com.mysmsapp.privatesms.feature.backup.viewer.IndexedArchiveViewerResult
import com.mysmsapp.privatesms.feature.backup.viewer.SidecarPreviewCachingOptions
import com.mysmsapp.privatesms.feature.backup.viewer.SidecarPreviewWorkRequest
import com.mysmsapp.privatesms.feature.backup.viewer.SidecarPreviewWriteBuffer
import com.mysmsapp.privatesms.feature.backup.viewer.SqlCipherArchiveViewerFactoryProvider
import com.mysmsapp.privatesms.feature.backup.viewer.cachePendingSidecarImagePreviewsForViewer
import com.mysmsapp.privatesms.feature.backup.viewer.flushBufferedPreviewBatch
import com.mysmsapp.privatesms.feature.backup.viewer.retrySingleSidecarImagePreviewForViewer
import com.mysmsapp.privatesms.feature.backup.viewer.streamConversationMessages
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Runtime dependencies for opening an ephemeral archive viewer database.
 * Injectable in tests so JVM Robolectric suites can supply a framework SQLite factory
 * while production uses SQLCipher with a random 256-bit in-memory key.
 */
class ArchiveViewerEnvironment(
    val context: Context,
    val cacheRoot: File = context.cacheDir,
    val factoryProvider: ArchiveViewerOpenHelperFactoryProvider = SqlCipherArchiveViewerFactoryProvider,
) {
    companion object {
        fun fromContext(context: Context): ArchiveViewerEnvironment {
            val appContext = context.applicationContext ?: context
            return ArchiveViewerEnvironment(
                context = appContext,
                cacheRoot = appContext.cacheDir,
                factoryProvider = SqlCipherArchiveViewerFactoryProvider,
            )
        }
    }
}

internal class ActiveArchiveViewerSession(
    val indexed: IndexedArchiveViewerResult,
    val handoffPreviewTemplate: PendingRestorePreview?,
    val displayName: String,
    ioDispatcher: CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
    initialVaultUnlocked: Boolean = false,
) {
    private val closed = AtomicBoolean(false)
    private val resourcesClosed = AtomicBoolean(false)
    private val previewCoordinator: DeferredSidecarPreviewCoordinator? =
        indexed.deferredSidecarPreviewWork?.let { work ->
            DeferredSidecarPreviewCoordinator(
                store = indexed.store,
                work = work,
                ioDispatcher = ioDispatcher,
                initialVaultUnlocked = initialVaultUnlocked,
            )
        }
    val previewCache: ArchiveMediaPreviewCache =
        ArchiveMediaPreviewCache(
            store = indexed.store,
            ioDispatcher = ioDispatcher,
            awaitPendingMediaKey = previewCoordinator?.let { coordinator -> { key -> coordinator.awaitOrRetryMediaKey(key) } },
            onCacheCleared = previewCoordinator?.let { coordinator -> coordinator::onVaultLocked },
        )

    val isClosed: Boolean
        get() = closed.get()

    internal val isDeferredPreviewCachingActiveForTesting: Boolean
        get() = previewCoordinator?.isActive == true

    internal val isPublicPreviewCachingActiveForTesting: Boolean
        get() = previewCoordinator?.isPublicActive == true

    internal val isProtectedPreviewCachingActiveForTesting: Boolean
        get() = previewCoordinator?.isProtectedActive == true

    internal suspend fun awaitDeferredPreviewCachingForTesting() {
        previewCoordinator?.awaitCompletion()
    }

    fun onVaultUnlocked() {
        if (closed.get()) return
        previewCoordinator?.onVaultUnlocked()
    }

    fun onVaultLocked() {
        previewCoordinator?.onVaultLocked()
        previewCache.clear()
    }

    fun invalidate(preserveHandoff: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        previewCoordinator?.cancel()
        indexed.store.markClosed()
        previewCache.clear()
        if (!preserveHandoff) {
            zeroizeBackupCredential(handoffPreviewTemplate?.credential)
        }
    }

    fun closeResources(preserveHandoff: Boolean) {
        invalidate(preserveHandoff = preserveHandoff)
        if (!resourcesClosed.compareAndSet(false, true)) return
        try {
            previewCache.clear()
            indexed.close()
        } finally {
            if (!preserveHandoff) {
                clearPendingRestorePreview(handoffPreviewTemplate)
            }
        }
    }

    fun close(preserveHandoff: Boolean) {
        closeResources(preserveHandoff = preserveHandoff)
    }
}

@Suppress("TooManyFunctions")
internal class DeferredSidecarPreviewCoordinator(
    private val store: EphemeralArchiveViewerStore,
    private val work: DeferredSidecarPreviewWork,
    private val ioDispatcher: CoroutineDispatcher,
    initialVaultUnlocked: Boolean = false,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val budget = ArchiveMediaPreviewSessionBudget(work.previewBudget)
    private val publicPendingDeferreds = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val protectedPendingDeferreds = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val waitingKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val stateLock = Any()
    private val inFlightPublicRetries = HashMap<String, Deferred<Boolean>>()
    private val inFlightProtectedRetries = HashMap<String, Deferred<Boolean>>()
    private val publicWriteBuffer = SidecarPreviewWriteBuffer()

    @Volatile
    private var protectedWriteBuffer = SidecarPreviewWriteBuffer()
    private val vaultUnlocked = AtomicBoolean(initialVaultUnlocked)
    private val protectedGeneration = AtomicLong(0L)
    private val protectedQueueCompleted = AtomicBoolean(false)
    private val publicCachingJob: Job?

    @Volatile
    private var protectedCachingJob: Job? = null

    init {
        for (sha in work.publicPendingBlobImages.keys) {
            publicPendingDeferreds[sha] = CompletableDeferred()
        }
        publicCachingJob =
            if (work.publicPendingBlobImages.isEmpty()) {
                null
            } else {
                launchPublicCachingJob()
            }
        if (initialVaultUnlocked) {
            onVaultUnlocked()
        }
    }

    val isActive: Boolean
        get() = isPublicActive || isProtectedActive

    val isPublicActive: Boolean
        get() = publicCachingJob?.isActive == true

    val isProtectedActive: Boolean
        get() = protectedCachingJob?.isActive == true

    internal val remainingBudgetBytesForTesting: Long
        get() = budget.remainingBytes

    fun onVaultUnlocked() {
        synchronized(stateLock) {
            if (store.isClosed) return
            vaultUnlocked.set(true)
            if (work.protectedPendingBlobImages.isEmpty() ||
                protectedQueueCompleted.get() ||
                protectedCachingJob?.isActive == true
            ) {
                return
            }
            val remainingProtected = LinkedHashMap<String, String>()
            for ((sha, contentType) in work.protectedPendingBlobImages) {
                if (budget.isCached(sha)) {
                    protectedPendingDeferreds[sha] = CompletableDeferred(true)
                } else {
                    protectedPendingDeferreds[sha] = CompletableDeferred()
                    remainingProtected[sha] = contentType
                }
            }
            if (remainingProtected.isEmpty()) {
                protectedQueueCompleted.set(true)
                return
            }
            val generation = protectedGeneration.get()
            val writeBuffer = protectedWriteBuffer
            protectedCachingJob = launchProtectedCachingJob(remainingProtected, generation, writeBuffer)
        }
    }

    fun onVaultLocked() {
        val jobToCancel: Job?
        val retriesToCancel: List<Deferred<Boolean>>
        val bufferToDrain: SidecarPreviewWriteBuffer
        synchronized(stateLock) {
            vaultUnlocked.set(false)
            protectedGeneration.incrementAndGet()
            jobToCancel = protectedCachingJob
            protectedCachingJob = null
            bufferToDrain = protectedWriteBuffer
            protectedWriteBuffer = SidecarPreviewWriteBuffer()
            retriesToCancel = inFlightProtectedRetries.values.toList()
            inFlightProtectedRetries.clear()
        }
        jobToCancel?.cancel()
        for (deferred in retriesToCancel) {
            deferred.cancel()
        }
        val discardedProtected = bufferToDrain.drainAll()
        if (discardedProtected.isNotEmpty()) {
            budget.releaseAll(discardedProtected.map { it.mediaKey })
        }
        completePendingWaiters(protectedPendingDeferreds)
    }

    suspend fun awaitMediaKey(mediaKey: String) {
        val isProtected = isProtectedKey(mediaKey)
        if (isProtected && (!vaultUnlocked.get() || store.isClosed)) return
        val deferred =
            if (isProtected) {
                protectedPendingDeferreds[mediaKey]
            } else {
                publicPendingDeferreds[mediaKey]
            } ?: return
        if (deferred.isCompleted) return
        waitingKeys += mediaKey
        try {
            if (isProtected) {
                flushBufferedPreviewBatch(
                    store = store,
                    batch = protectedWriteBuffer.drainAll(),
                    budget = budget,
                    onKeysReady = ::markProtectedKeysReady,
                    shouldFlush = { !store.isClosed && vaultUnlocked.get() },
                )
            } else {
                flushBufferedPreviewBatch(
                    store = store,
                    batch = publicWriteBuffer.drainAll(),
                    budget = budget,
                    onKeysReady = ::markPublicKeysReady,
                )
            }
            deferred.await()
        } finally {
            waitingKeys -= mediaKey
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun awaitOrRetryMediaKey(mediaKey: String): Boolean {
        val isProtected = isProtectedKey(mediaKey)
        if (!isKeyAccessAllowed(isProtected)) return false
        val deferred =
            pendingDeferredFor(mediaKey, isProtected)
                ?: return isProtected && (flushIfCached(mediaKey, isProtected = true) || retryMediaKey(mediaKey))
        if (!deferred.isCompleted) {
            awaitMediaKey(mediaKey)
            return isKeyAccessAllowed(isProtected) && isCompletedSuccessfully(deferred)
        }
        if (isCompletedSuccessfully(deferred)) {
            return isKeyAccessAllowed(isProtected)
        }
        return retryMediaKey(mediaKey)
    }

    suspend fun retryMediaKey(mediaKey: String): Boolean {
        val isProtected = isProtectedKey(mediaKey)
        if (!isRetryEligible(mediaKey, isProtected)) return false
        if (flushIfCached(mediaKey, isProtected)) return isKeyAccessAllowed(isProtected)
        val retryDeferred = getOrStartRetryDeferred(mediaKey, isProtected) ?: return false
        return try {
            val succeeded = retryDeferred.await()
            val stillAuthorized = isKeyAccessAllowed(isProtected)
            if (succeeded && stillAuthorized) {
                pendingDeferredMapFor(isProtected)[mediaKey] = CompletableDeferred(true)
            }
            succeeded && stillAuthorized
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            false
        }
    }

    private fun isKeyAccessAllowed(isProtected: Boolean): Boolean = !store.isClosed && (!isProtected || vaultUnlocked.get())

    private fun isRetryEligible(
        mediaKey: String,
        isProtected: Boolean,
    ): Boolean = isKeyAccessAllowed(isProtected) && (isProtected || work.publicPendingBlobImages.containsKey(mediaKey))

    private fun pendingDeferredMapFor(isProtected: Boolean): ConcurrentHashMap<String, CompletableDeferred<Boolean>> =
        if (isProtected) protectedPendingDeferreds else publicPendingDeferreds

    private fun pendingDeferredFor(
        mediaKey: String,
        isProtected: Boolean,
    ): CompletableDeferred<Boolean>? = pendingDeferredMapFor(isProtected)[mediaKey]

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun isCompletedSuccessfully(deferred: CompletableDeferred<Boolean>): Boolean =
        deferred.isCompleted && !deferred.isCancelled && deferred.getCompleted()

    private fun flushIfCached(
        mediaKey: String,
        isProtected: Boolean,
    ): Boolean {
        if (!budget.isCached(mediaKey)) return false
        if (isProtected) {
            flushBufferedPreviewBatch(
                store = store,
                batch = protectedWriteBuffer.drainAll(),
                budget = budget,
                onKeysReady = ::markProtectedKeysReady,
                shouldFlush = { !store.isClosed && vaultUnlocked.get() },
            )
        } else {
            flushBufferedPreviewBatch(
                store = store,
                batch = publicWriteBuffer.drainAll(),
                budget = budget,
                onKeysReady = ::markPublicKeysReady,
            )
        }
        return budget.isCached(mediaKey)
    }

    fun cancelInFlightRetries() {
        val activeRetries =
            synchronized(stateLock) {
                val snapshot = inFlightPublicRetries.values.toList() + inFlightProtectedRetries.values.toList()
                inFlightPublicRetries.clear()
                inFlightProtectedRetries.clear()
                snapshot
            }
        for (deferred in activeRetries) {
            deferred.cancel()
        }
    }

    suspend fun awaitCompletion() {
        publicCachingJob?.join()
        protectedCachingJob?.join()
    }

    fun cancel() {
        onVaultLocked()
        cancelInFlightRetries()
        scope.cancel()
        completePendingWaiters(publicPendingDeferreds)
        completePendingWaiters(protectedPendingDeferreds)
    }

    private fun launchPublicCachingJob(): Job =
        scope.launch {
            try {
                cachePendingSidecarImagePreviewsForViewer(
                    store = store,
                    request =
                        SidecarPreviewWorkRequest(
                            pendingBlobImages = work.publicPendingBlobImages,
                            blobTable = work.blobTable,
                            blobSource = work.blobSource,
                        ),
                    budget = budget,
                    options =
                        SidecarPreviewCachingOptions(
                            ioDispatcher = ioDispatcher,
                            writeBuffer = publicWriteBuffer,
                            onKeysReady = ::markPublicKeysReady,
                            onKeyFailed = ::markPublicKeyFailed,
                            hasActiveWaiter = { key -> key in waitingKeys },
                        ),
                )
            } finally {
                completePendingWaiters(publicPendingDeferreds)
            }
        }

    private fun launchProtectedCachingJob(
        remainingProtected: Map<String, String>,
        generation: Long,
        writeBuffer: SidecarPreviewWriteBuffer,
    ): Job =
        scope.launch {
            try {
                publicCachingJob?.join()
                currentCoroutineContext().ensureActive()
                if (!isProtectedWorkAuthorized(generation)) return@launch
                cachePendingSidecarImagePreviewsForViewer(
                    store = store,
                    request =
                        SidecarPreviewWorkRequest(
                            pendingBlobImages = remainingProtected,
                            blobTable = work.blobTable,
                            blobSource = work.blobSource,
                        ),
                    budget = budget,
                    options =
                        SidecarPreviewCachingOptions(
                            ioDispatcher = ioDispatcher,
                            writeBuffer = writeBuffer,
                            onKeysReady = ::markProtectedKeysReady,
                            onKeyFailed = ::markProtectedKeyFailed,
                            hasActiveWaiter = { key -> key in waitingKeys },
                            shouldContinue = { isProtectedWorkAuthorized(generation) },
                        ),
                )
                if (isProtectedWorkAuthorized(generation)) {
                    protectedQueueCompleted.set(true)
                }
            } finally {
                if (!isProtectedWorkAuthorized(generation)) {
                    val discardedProtected = writeBuffer.drainAll()
                    if (discardedProtected.isNotEmpty()) {
                        budget.releaseAll(discardedProtected.map { it.mediaKey })
                    }
                }
                if (protectedGeneration.get() == generation) {
                    completePendingWaiters(protectedPendingDeferreds)
                }
            }
        }

    private fun getOrStartRetryDeferred(
        mediaKey: String,
        isProtected: Boolean,
    ): Deferred<Boolean>? =
        synchronized(stateLock) {
            if (isProtected && !vaultUnlocked.get()) return null
            val retryMap = if (isProtected) inFlightProtectedRetries else inFlightPublicRetries
            retryMap[mediaKey]?.takeIf { it.isActive } ?: run {
                val generation = protectedGeneration.get()
                val sourceMap = if (isProtected) work.protectedPendingBlobImages else work.publicPendingBlobImages
                val created =
                    scope.async(ioDispatcher) {
                        if (isProtected) {
                            publicCachingJob?.join()
                            currentCoroutineContext().ensureActive()
                            if (!isProtectedWorkAuthorized(generation)) return@async false
                        }
                        if (store.isClosed) return@async false
                        retrySingleSidecarImagePreviewForViewer(
                            store = store,
                            sha256Hex = mediaKey,
                            request =
                                SidecarPreviewWorkRequest(
                                    pendingBlobImages = sourceMap,
                                    blobTable = work.blobTable,
                                    blobSource = work.blobSource,
                                ),
                            budget = budget,
                            shouldContinue = {
                                if (isProtected) {
                                    isProtectedWorkAuthorized(generation)
                                } else {
                                    !store.isClosed
                                }
                            },
                        )
                    }
                retryMap[mediaKey] = created
                created.invokeOnCompletion {
                    synchronized(stateLock) {
                        if (retryMap[mediaKey] === created) {
                            retryMap.remove(mediaKey)
                        }
                    }
                }
                created
            }
        }

    private fun isProtectedKey(mediaKey: String): Boolean = work.protectedPendingBlobImages.containsKey(mediaKey)

    private fun isProtectedWorkAuthorized(generation: Long): Boolean =
        !store.isClosed && vaultUnlocked.get() && protectedGeneration.get() == generation

    private fun markPublicKeysReady(keys: Collection<String>) {
        for (key in keys) {
            publicPendingDeferreds[key]?.complete(true)
        }
    }

    private fun markPublicKeyFailed(key: String) {
        publicPendingDeferreds[key]?.complete(false)
    }

    private fun markProtectedKeysReady(keys: Collection<String>) {
        for (key in keys) {
            protectedPendingDeferreds[key]?.complete(true)
        }
    }

    private fun markProtectedKeyFailed(key: String) {
        protectedPendingDeferreds[key]?.complete(false)
    }

    private fun completePendingWaiters(deferreds: ConcurrentHashMap<String, CompletableDeferred<Boolean>>) {
        for (deferred in deferreds.values) {
            deferred.complete(false)
        }
    }
}

internal const val ARCHIVE_VIEWER_CONVERSATION_PAGE_SIZE = 30
internal const val ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE = 60
internal const val ARCHIVE_VIEWER_SEARCH_PAGE_SIZE = 30
private const val MAX_EXPORT_FILENAME_STEM_LENGTH = 48
private val UNSAFE_EXPORT_FILENAME_CHARS = Regex("[^A-Za-z0-9._-]+")
private val REPEATED_UNDERSCORES = Regex("_+")

internal val ARCHIVE_VIEWER_THREAD_EXPORT_FORMATS: List<PlaintextExportFormat> =
    listOf(
        PlaintextExportFormat.HTML,
        PlaintextExportFormat.CSV,
        PlaintextExportFormat.PDF,
        PlaintextExportFormat.TXT,
        PlaintextExportFormat.JSON,
    )

data class PendingArchiveViewerThreadExportRequest(
    val conversationKey: String,
    val conversationLabel: String,
    val format: PlaintextExportFormat,
    val includeProtected: Boolean,
    val generation: Long,
    val suggestedFileName: String,
)

internal class ArchiveViewerExportVaultLockedException :
    CancellationException("Private Vault locked during archive viewer thread export")

internal fun buildArchiveViewerExportFileName(
    conversationLabel: String,
    conversationKey: String,
    format: PlaintextExportFormat,
): String {
    val rawStem = conversationLabel.trim().ifBlank { conversationKey.trim() }
    val sanitized =
        rawStem
            .replace(UNSAFE_EXPORT_FILENAME_CHARS, "_")
            .replace(REPEATED_UNDERSCORES, "_")
            .trim('_', '.', '-')
            .take(MAX_EXPORT_FILENAME_STEM_LENGTH)
            .ifBlank { "conversation" }
    return "thread-$sanitized.${format.extension}"
}

internal fun formatArchiveViewerMessageBodyForExport(message: ArchiveViewerMessage): String {
    val parts = ArrayList<String>(3)
    val subject = message.subject?.trim().orEmpty()
    if (subject.isNotEmpty() && !message.body.contains(subject)) {
        parts += "Subject: $subject"
    }
    if (message.body.isNotBlank()) {
        parts += message.body
    }
    if (message.attachments.isNotEmpty()) {
        val summary =
            message.attachments.joinToString(separator = ", ") { attachment ->
                val label = attachment.fileName.ifBlank { attachment.contentType.ifBlank { "attachment" } }
                if (attachment.fileName.isNotBlank() && attachment.contentType.isNotBlank()) {
                    "$label (${attachment.contentType})"
                } else {
                    label
                }
            }
        parts += "[Attachments: $summary]"
    }
    return parts.joinToString(separator = "\n")
}

internal fun mapArchiveViewerMessageToExportRecord(message: ArchiveViewerMessage): SmsMessageRecord {
    val sender =
        message.senderLabel
            .trim()
            .ifBlank { message.senderAddress.trim() }
            .ifBlank { message.conversationKey }
    val category =
        when (message.storageScope) {
            ArchiveMessageScope.INBOX ->
                if (message.protocol == ArchiveMessageProtocol.MMS) "MMS" else "Personal"
            ArchiveMessageScope.VAULT -> "VAULT"
            ArchiveMessageScope.TRASH -> "TRASH"
        }
    return SmsMessageRecord(
        address = sender,
        body = formatArchiveViewerMessageBodyForExport(message),
        timestampEpochMs = message.timestampEpochMs,
        isIncoming = message.isIncoming,
        simSlot = message.simSlot ?: 1,
        category = category,
        smsType = if (message.isIncoming) 1 else 2,
    )
}

internal fun buildArchiveViewerThreadExportDataSource(
    store: EphemeralArchiveViewerStore,
    conversationKey: String,
    includeProtected: Boolean,
    createdAtEpochMs: Long,
    isExportAuthorized: () -> Boolean,
): StreamingBackupDataSource =
    object : StreamingBackupDataSource {
        override val createdAtEpochMs: Long = createdAtEpochMs

        override fun smsMessages(): Flow<SmsMessageRecord> =
            flow {
                store
                    .streamConversationMessages(
                        conversationKey = conversationKey,
                        includeProtected = includeProtected,
                        batchSize = EphemeralArchiveViewerStore.DEFAULT_EXPORT_BATCH_SIZE,
                    ).collect { message ->
                        currentCoroutineContext().ensureActive()
                        if (!isExportAuthorized()) {
                            throw ArchiveViewerExportVaultLockedException()
                        }
                        if (!includeProtected && message.storageScope.isProtected) {
                            return@collect
                        }
                        emit(mapArchiveViewerMessageToExportRecord(message))
                    }
            }
    }

internal fun needsUnlockedPreviewHydration(
    preview: RestoreArchivePreview,
    conversationKey: String,
    includeProtectedVault: Boolean,
): Boolean =
    includeProtectedVault &&
        !preview.includesProtectedVault &&
        (preview.protectedVaultCount > 0 || preview.conversations.none { it.conversationKey == conversationKey })

internal fun buildSingleConversationRestorePreview(
    template: PendingRestorePreview,
    conversationKey: String,
    includeProtectedVault: Boolean = false,
): PendingRestorePreview {
    val gatedPreview = template.preview.withProtectedVaultGating(includeProtected = includeProtectedVault)
    val isConversationAllowed =
        includeProtectedVault || gatedPreview.conversations.any { it.conversationKey == conversationKey }
    val allowedConversationKeys = if (isConversationAllowed) setOf(conversationKey) else emptySet()
    val includeMessages = isConversationAllowed && gatedPreview.totalMessageCount > 0
    val selection =
        RestoreContentSelection(
            includeSms = includeMessages,
            includeMmsAttachments = includeMessages && gatedPreview.attachmentCount > 0,
            includeRules = false,
            includeReminders = false,
            includeFinance = false,
            includeSettings = false,
            selectedConversationKeys = allowedConversationKeys,
            includeProtectedVault = includeProtectedVault,
        )
    return template.copy(preview = gatedPreview, selection = selection)
}

internal fun buildArchiveViewerOverviewState(
    session: ActiveArchiveViewerSession,
    isVaultUnlocked: Boolean,
    showVaultUnlockBanner: Boolean,
    existingSearchQuery: String = "",
): BackupArchiveViewerUiState {
    val store = session.indexed.store
    val conversationsPage =
        store.getConversationsPage(
            includeProtected = isVaultUnlocked,
            offset = 0,
            limit = ARCHIVE_VIEWER_CONVERSATION_PAGE_SIZE,
        )
    val stats = store.getStats(includeProtected = isVaultUnlocked)
    val hiddenCount = if (isVaultUnlocked) 0 else stats.protectedMessageCount
    val totalMessages = stats.totalMessages
    val searchPage =
        if (existingSearchQuery.isNotBlank()) {
            store.searchMessages(
                query = existingSearchQuery,
                includeProtected = isVaultUnlocked,
                offset = 0,
                limit = ARCHIVE_VIEWER_SEARCH_PAGE_SIZE,
            )
        } else {
            null
        }
    return BackupArchiveViewerUiState(
        archiveDisplayName = session.displayName,
        isIndexing = false,
        errorMessage = null,
        isVaultUnlocked = isVaultUnlocked,
        showVaultUnlockBanner = showVaultUnlockBanner && !isVaultUnlocked && hiddenCount > 0,
        hiddenProtectedMessageCount = hiddenCount,
        totalConversations = conversationsPage.totalCount,
        totalMessages = totalMessages,
        conversations = conversationsPage.items,
        hasMoreConversations = conversationsPage.hasMore,
        isLoadingMoreConversations = false,
        searchQuery = existingSearchQuery,
        searchHits = searchPage?.items.orEmpty(),
        searchTotalCount = searchPage?.totalCount ?: 0,
        hasMoreSearchHits = searchPage?.hasMore ?: false,
        isSearching = false,
        selectedConversationKey = null,
        selectedConversationLabel = "",
        threadHighlightQuery = "",
        threadMessages = emptyList(),
        threadTotalMessageCount = 0,
        hasMoreThreadMessages = false,
        isLoadingMoreMessages = false,
        canRestoreConversation = session.handoffPreviewTemplate != null,
    )
}

@Suppress("LongParameterList")
internal suspend fun indexArchiveForViewerFromUnlock(
    environment: ArchiveViewerEnvironment,
    pendingUnlock: PendingRestoreUnlock,
    credential: BackupUnlockCredential,
    archiveStreamOpener: BackupArchiveStreamOpener,
    restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider,
    ioDispatcher: CoroutineDispatcher,
    safStorage: SafBackupStorage? = null,
    configuredSafTreeUri: String? = null,
    driveSyncClient: DriveSyncClient = NoOpDriveSyncClient,
    driveOAuthClient: DriveOAuthClient = NoOpDriveOAuthClient,
    configRepository: BackupConfigRepository? = null,
    clockEpochMs: () -> Long = { System.currentTimeMillis() },
    resources: Resources? = null,
    includeProtectedVaultInPreview: Boolean = false,
): ActiveArchiveViewerSession {
    val resolvedSource =
        pendingUnlock.toArchiveSource()
            ?: throw IOException(
                resources?.getString(R.string.backup_restore_no_archive_source) ?: "No archive source available",
            )
    val (indexed, resolvedBlobTreeUri) =
        indexPsmsbakArchiveForViewer(
            environment = environment,
            archiveSource = resolvedSource,
            explicitBlobTreeUri = pendingUnlock.blobTreeUri,
            credential = credential,
            archiveStreamOpener = archiveStreamOpener,
            restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
            ioDispatcher = ioDispatcher,
            safStorage = safStorage,
            configuredSafTreeUri = configuredSafTreeUri,
            driveSyncClient = driveSyncClient,
            driveOAuthClient = driveOAuthClient,
            configRepository = configRepository,
            clockEpochMs = clockEpochMs,
            resources = resources,
            includeProtectedVaultInPreview = includeProtectedVaultInPreview,
        )
    val handoffPreview = indexed.preview.withProtectedVaultGating(includeProtected = includeProtectedVaultInPreview)
    val handoffTemplate =
        PendingRestorePreview(
            archiveSource = resolvedSource,
            displayName = pendingUnlock.displayName,
            verifiedPayloadSha256 = indexed.verifiedPayloadSha256,
            preview = handoffPreview,
            selection = handoffPreview.defaultSelection(),
            credential = credential,
            restoreSession = null,
            blobTreeUri = resolvedBlobTreeUri,
        )
    return ActiveArchiveViewerSession(
        indexed = indexed,
        handoffPreviewTemplate = handoffTemplate,
        displayName = pendingUnlock.displayName,
        ioDispatcher = ioDispatcher,
        initialVaultUnlocked = includeProtectedVaultInPreview,
    )
}

@Suppress("LongParameterList")
internal suspend fun indexArchiveForViewerFromPreview(
    environment: ArchiveViewerEnvironment,
    pendingPreview: PendingRestorePreview,
    archiveStreamOpener: BackupArchiveStreamOpener,
    restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider,
    ioDispatcher: CoroutineDispatcher,
    safStorage: SafBackupStorage? = null,
    configuredSafTreeUri: String? = null,
    driveSyncClient: DriveSyncClient = NoOpDriveSyncClient,
    driveOAuthClient: DriveOAuthClient = NoOpDriveOAuthClient,
    configRepository: BackupConfigRepository? = null,
    clockEpochMs: () -> Long = { System.currentTimeMillis() },
    resources: Resources? = null,
    includeProtectedVaultInPreview: Boolean = false,
): ActiveArchiveViewerSession {
    val indexer = BackupArchiveViewerIndexer(factoryProvider = environment.factoryProvider)
    val indexed =
        when {
            pendingPreview.archiveSource is RestoreArchiveSource.XmlStream ->
                indexXmlPreviewForViewer(environment, indexer, pendingPreview.archiveSource, ioDispatcher, resources)

            pendingPreview.restoreSession != null ->
                indexPreparedSessionForViewer(
                    environment = environment,
                    indexer = indexer,
                    pendingPreview = pendingPreview,
                    ioDispatcher = ioDispatcher,
                    safStorage = safStorage,
                    configuredSafTreeUri = configuredSafTreeUri,
                    driveSyncClient = driveSyncClient,
                    driveOAuthClient = driveOAuthClient,
                    configRepository = configRepository,
                    clockEpochMs = clockEpochMs,
                    resources = resources,
                    includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                )

            else -> {
                val credential =
                    pendingPreview.credential
                        ?: throw IOException(
                            resources?.getString(R.string.backup_viewer_load_error)
                                ?: "Could not open this backup archive for viewing.",
                        )
                indexPsmsbakArchiveForViewer(
                    environment = environment,
                    archiveSource = pendingPreview.archiveSource,
                    explicitBlobTreeUri = pendingPreview.blobTreeUri,
                    credential = credential,
                    archiveStreamOpener = archiveStreamOpener,
                    restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
                    ioDispatcher = ioDispatcher,
                    safStorage = safStorage,
                    configuredSafTreeUri = configuredSafTreeUri,
                    driveSyncClient = driveSyncClient,
                    driveOAuthClient = driveOAuthClient,
                    configRepository = configRepository,
                    clockEpochMs = clockEpochMs,
                    resources = resources,
                    includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                ).first
            }
        }
    return ActiveArchiveViewerSession(
        indexed = indexed,
        handoffPreviewTemplate = pendingPreview,
        displayName = pendingPreview.displayName,
        ioDispatcher = ioDispatcher,
        initialVaultUnlocked = includeProtectedVaultInPreview,
    )
}

private suspend fun indexXmlPreviewForViewer(
    environment: ArchiveViewerEnvironment,
    indexer: BackupArchiveViewerIndexer,
    xmlSource: RestoreArchiveSource.XmlStream,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources?,
): IndexedArchiveViewerResult =
    withContext(ioDispatcher) {
        val stream =
            xmlSource.openInputStream()
                ?: throw IOException(
                    resources?.getString(R.string.backup_xml_open_file_error)
                        ?: "Could not open selected backup file",
                )
        stream.use { input ->
            indexer.indexPlaintextBackupStream(
                context = environment.context,
                cacheRoot = environment.cacheRoot,
                inputStream = input,
            )
        }
    }

@Suppress("LongParameterList")
private suspend fun indexPreparedSessionForViewer(
    environment: ArchiveViewerEnvironment,
    indexer: BackupArchiveViewerIndexer,
    pendingPreview: PendingRestorePreview,
    ioDispatcher: CoroutineDispatcher,
    safStorage: SafBackupStorage?,
    configuredSafTreeUri: String?,
    driveSyncClient: DriveSyncClient,
    driveOAuthClient: DriveOAuthClient,
    configRepository: BackupConfigRepository?,
    clockEpochMs: () -> Long,
    resources: Resources?,
    includeProtectedVaultInPreview: Boolean,
): IndexedArchiveViewerResult =
    withContext(ioDispatcher) {
        val driveAccessToken =
            (pendingPreview.archiveSource as? RestoreArchiveSource.DriveFile)?.let {
                runCatching {
                    resolveDriveAccessTokenForRestore(
                        configRepository = configRepository,
                        driveOAuthClient = driveOAuthClient,
                        scopeMode = it.scopeMode,
                        clockEpochMs = clockEpochMs,
                        ioDispatcher = ioDispatcher,
                        resources = resources,
                    )
                }.getOrNull()
            }
        val resolvedBlobTreeUri =
            resolveEffectiveBlobTreeUri(
                explicitTreeUri = pendingPreview.blobTreeUri,
                archiveSource = pendingPreview.archiveSource,
                safStorage = safStorage,
                configuredSafTreeUri = configuredSafTreeUri,
                ioDispatcher = ioDispatcher,
            )
        val blobSource =
            resolveRestoreBlobSource(
                resolvedSource = pendingPreview.archiveSource,
                driveSyncClient = driveSyncClient,
                driveAccessToken = driveAccessToken,
                safStorage = safStorage,
                resolvedBlobTreeUri = resolvedBlobTreeUri,
            )
        val activeSession = checkNotNull(pendingPreview.restoreSession)
        activeSession.preparedRestore.executePass2Suspend(SuspendRestoreTransactionRunner.NO_OP) { ndjsonStream, _ ->
            indexer.indexNdjsonStream(
                context = environment.context,
                cacheRoot = environment.cacheRoot,
                ndjsonInputStream = ndjsonStream,
                existingPreview =
                    pendingPreview.preview.withProtectedVaultGating(
                        includeProtected = includeProtectedVaultInPreview,
                    ),
                verifiedPayloadSha256 = pendingPreview.verifiedPayloadSha256,
                includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                blobSource = blobSource,
                deferSidecarPreviewCaching = true,
            )
        }
    }

@Suppress("LongParameterList")
private suspend fun indexPsmsbakArchiveForViewer(
    environment: ArchiveViewerEnvironment,
    archiveSource: RestoreArchiveSource,
    explicitBlobTreeUri: String?,
    credential: BackupUnlockCredential,
    archiveStreamOpener: BackupArchiveStreamOpener,
    restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider,
    ioDispatcher: CoroutineDispatcher,
    safStorage: SafBackupStorage?,
    configuredSafTreeUri: String?,
    driveSyncClient: DriveSyncClient,
    driveOAuthClient: DriveOAuthClient,
    configRepository: BackupConfigRepository?,
    clockEpochMs: () -> Long,
    resources: Resources?,
    includeProtectedVaultInPreview: Boolean,
): Pair<IndexedArchiveViewerResult, String?> {
    val driveAccessToken =
        (archiveSource as? RestoreArchiveSource.DriveFile)?.let {
            resolveDriveAccessTokenForRestore(
                configRepository = configRepository,
                driveOAuthClient = driveOAuthClient,
                scopeMode = it.scopeMode,
                clockEpochMs = clockEpochMs,
                ioDispatcher = ioDispatcher,
                resources = resources,
            )
        }
    val resolvedBlobTreeUri =
        resolveEffectiveBlobTreeUri(
            explicitTreeUri = explicitBlobTreeUri,
            archiveSource = archiveSource,
            safStorage = safStorage,
            configuredSafTreeUri = configuredSafTreeUri,
            ioDispatcher = ioDispatcher,
        )
    val openStream =
        buildArchiveStreamOpener(
            archiveSource = archiveSource,
            streamOpener = archiveStreamOpener,
            safStorage = safStorage,
            blobTreeUri = resolvedBlobTreeUri,
            driveSyncClient = driveSyncClient,
            driveAccessToken = driveAccessToken,
            resources = resources,
        )
    val storageKind =
        if (archiveSource is RestoreArchiveSource.DriveFile) BackupStorageKind.GOOGLE_DRIVE_APPDATA else BackupStorageKind.LOCAL_SAF
    val blobSource = resolveRestoreBlobSource(archiveSource, driveSyncClient, driveAccessToken, safStorage, resolvedBlobTreeUri)
    val indexer = BackupArchiveViewerIndexer(factoryProvider = environment.factoryProvider)
    val indexed =
        withContext(ioDispatcher) {
            indexer.indexPsmsbakArchive(
                context = environment.context,
                cacheRoot = environment.cacheRoot,
                openArchiveStream = openStream,
                credential = credential,
                storageKind = storageKind,
                stagingDirectory = restoreStagingDirectoryProvider.getStagingDirectory(),
                includeProtectedVaultInPreview = includeProtectedVaultInPreview,
                blobSource = blobSource,
                deferSidecarPreviewCaching = true,
            )
        }
    return indexed to resolvedBlobTreeUri
}
