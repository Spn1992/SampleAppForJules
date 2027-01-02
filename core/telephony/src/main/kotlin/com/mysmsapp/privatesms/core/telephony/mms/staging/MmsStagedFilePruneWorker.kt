package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.AndroidActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyReceiverFallbackFactory
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.manifest.TelephonyReceiverEntryPoint
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.NoOpMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface DraftAttachmentPruneEntryPoint {
    fun appMetadataDao(): AppMetadataDao

    fun vaultTrashDaoLazy(): dagger.Lazy<VaultTrashDao>
}

/**
 * Offline-safe [CoroutineWorker] that sweeps orphaned staged MMS PDU files from
 * `cacheDir/mms_pdu_staging/`, orphaned encrypted draft attachments from
 * `filesDir/draft_mms_attachments/`, and reconciles stale/abandoned in-flight MMS transfers
 * if a carrier `PendingIntent` never returned or the process died mid-transfer.
 *
 * Uses [NetworkType.NOT_REQUIRED] and zero foreground services so it executes identically
 * in both `standard` and `offline` builds without `INTERNET` or `FOREGROUND_SERVICE`.
 */
class MmsStagedFilePruneWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    private data class PersistenceDependencies(
        val accessGuard: TelephonyAccessGuard,
        val persistenceAdapter: MmsProviderPersistenceAdapter,
        val lifecycleHooks: MmsTransferLifecycleHooks,
    )

    override suspend fun doWork(): Result {
        val maxAgeMs =
            inputData
                .getLong(
                    KEY_MAX_AGE_MS,
                    MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS,
                ).coerceAtLeast(0L)

        return runCatching {
            val nowMs = testClockEpochMsOverride?.invoke() ?: System.currentTimeMillis()
            val store = MmsPduStagingStore(applicationContext)
            val journal = testTransferJournalOverride ?: SharedPreferencesMmsTransferJournal(applicationContext)
            val reconciled = reconcileStaleTransfers(store, journal, maxAgeMs, nowMs)
            val activeThumbnailUris = resolveActiveThumbnailUris()
            val pruned =
                store.pruneOrphanedFiles(
                    maxAgeMillis = maxAgeMs,
                    nowEpochMs = nowMs,
                    activeThumbnailUris = activeThumbnailUris,
                )
            val prunedDraftAttachments = pruneOrphanedDraftAttachments(maxAgeMs = maxAgeMs, nowMs = nowMs)
            Result.success(
                workDataOf(
                    KEY_PRUNED_COUNT to pruned,
                    KEY_RECONCILED_COUNT to reconciled,
                    KEY_PRUNED_DRAFT_ATTACHMENTS_COUNT to prunedDraftAttachments,
                ),
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) {
                throw throwable
            }
            Result.retry()
        }
    }

    private suspend fun reconcileStaleTransfers(
        store: MmsPduStagingStore,
        journal: MmsTransferJournal,
        maxAgeMs: Long,
        nowMs: Long,
    ): Int {
        val staleEntries = journal.listOlderThan(cutoffEpochMs = nowMs - maxAgeMs)
        if (staleEntries.isEmpty()) return 0

        val dependencies = resolvePersistenceDependencies()
        val reconciler =
            MmsStaleTransferReconciler(
                transferJournal = journal,
                stagingStore = store,
                accessGuard = dependencies.accessGuard,
                persistenceAdapter = dependencies.persistenceAdapter,
                lifecycleHooks = dependencies.lifecycleHooks,
                vaultTrashDaoProvider = ::resolveVaultTrashDao,
                trackerStore = testTrackerStoreOverride ?: SharedPreferencesOutboundSmsTrackerStore(applicationContext),
            )
        return reconciler
            .reconcileStaleEntries(
                staleEntries = staleEntries,
                nowEpochMs = nowMs,
                storageErrorPolicy = MmsStaleStorageErrorPolicy.PROPAGATE,
            ).totalReconciledCount
    }

    private suspend fun pruneOrphanedDraftAttachments(
        maxAgeMs: Long,
        nowMs: Long,
    ): Int {
        val dao = resolveAppMetadataDao() ?: return 0
        val activeUris = collectActiveDraftAttachmentUris(dao)
        return DraftMmsAttachmentStore.pruneOrphanedFilesInDirectory(
            appFilesDir = applicationContext.filesDir,
            activeAttachmentUris = activeUris,
            maxAgeMillis = maxAgeMs,
            nowEpochMs = nowMs,
        )
    }

    private suspend fun collectActiveDraftAttachmentUris(dao: AppMetadataDao): Set<String> {
        val activeUris = HashSet<String>()
        val packageName = applicationContext.packageName
        val replyRows = dao.getByKeyPrefix(REPLY_DRAFT_ATTACHMENTS_KEY_PREFIX)
        for (row in replyRows) {
            MmsDraftAttachmentCodec
                .decodeAttachments(row.metadataValue, appPackageName = packageName)
                .forEach { activeUris += it.uri }
        }
        val composeRow = dao.getByKey(COMPOSE_DRAFT_ATTACHMENTS_KEY)
        if (composeRow != null) {
            MmsDraftAttachmentCodec
                .decodeAttachments(composeRow.metadataValue, appPackageName = packageName)
                .forEach { activeUris += it.uri }
        }
        return activeUris
    }

    private fun resolveAppMetadataDao(): AppMetadataDao? {
        val overrideDao = testAppMetadataDaoOverride
        if (overrideDao != null) return overrideDao
        val app = applicationContext
        if (app is GeneratedComponentManagerHolder) {
            return runCatching {
                EntryPointAccessors.fromApplication(app, DraftAttachmentPruneEntryPoint::class.java).appMetadataDao()
            }.getOrNull()
        }
        return null
    }

    private fun resolveVaultTrashDao(): VaultTrashDao? {
        val overrideDao = testVaultTrashDaoOverride
        if (overrideDao != null) return overrideDao
        val app = applicationContext
        if (app is GeneratedComponentManagerHolder) {
            return runCatching {
                EntryPointAccessors
                    .fromApplication(app, DraftAttachmentPruneEntryPoint::class.java)
                    .vaultTrashDaoLazy()
                    .get()
            }.onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }
        return null
    }

    private fun resolveActiveThumbnailUris(): Set<Uri> {
        val overrideDispatcher = testNotificationDispatcherOverride
        if (overrideDispatcher != null) {
            return runCatching { overrideDispatcher.activeStagedThumbnailUris() }.getOrDefault(emptySet())
        }
        val app = applicationContext
        if (app is GeneratedComponentManagerHolder) {
            return runCatching {
                val ep = EntryPointAccessors.fromApplication(app, TelephonyReceiverEntryPoint::class.java)
                ep.smsNotificationDispatcher().activeStagedThumbnailUris()
            }.getOrDefault(emptySet())
        }
        return emptySet()
    }

    private fun resolvePersistenceDependencies(): PersistenceDependencies {
        val overrideGuard = testAccessGuardOverride
        val overrideAdapter = testPersistenceAdapterOverride
        val overrideHooks = testLifecycleHooksOverride
        if (overrideGuard != null && overrideAdapter != null && overrideHooks != null) {
            return PersistenceDependencies(
                accessGuard = overrideGuard,
                persistenceAdapter = overrideAdapter,
                lifecycleHooks = overrideHooks,
            )
        }
        val app = applicationContext
        if (app is GeneratedComponentManagerHolder) {
            val ep = EntryPointAccessors.fromApplication(app, TelephonyReceiverEntryPoint::class.java)
            return PersistenceDependencies(
                accessGuard = overrideGuard ?: ep.accessGuard(),
                persistenceAdapter = overrideAdapter ?: ep.mmsProviderPersistenceAdapter(),
                lifecycleHooks = overrideHooks ?: ep.mmsTransferLifecycleHooks(),
            )
        }
        val fallbackGuard = overrideGuard ?: TelephonyReceiverFallbackFactory.create(app).accessGuard
        val fallbackAdapter =
            overrideAdapter ?: AndroidMmsProviderPersistenceAdapter(
                context = app,
                accessGuard = fallbackGuard,
                activeSimProvider = AndroidActiveSimProvider(app),
            )
        val fallbackHooks = overrideHooks ?: NoOpMmsTransferLifecycleHooks
        return PersistenceDependencies(
            accessGuard = fallbackGuard,
            persistenceAdapter = fallbackAdapter,
            lifecycleHooks = fallbackHooks,
        )
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "privatesms_mms_staged_pdu_prune"
        const val KEY_MAX_AGE_MS: String = "max_age_ms"
        const val KEY_PRUNED_COUNT: String = "pruned_count"
        const val KEY_RECONCILED_COUNT: String = "reconciled_count"
        const val KEY_PRUNED_DRAFT_ATTACHMENTS_COUNT: String = "pruned_draft_attachments_count"
        const val DEFAULT_INITIAL_DELAY_MINUTES: Long = 35L
        private const val REPLY_DRAFT_ATTACHMENTS_KEY_PREFIX: String =
            ThreadReplyDraftMetadataKeys.REPLY_ATTACHMENTS_DRAFT_KEY_PREFIX
        private const val COMPOSE_DRAFT_ATTACHMENTS_KEY: String = "compose_draft_attachments_v1"

        @Volatile
        internal var testAccessGuardOverride: TelephonyAccessGuard? = null

        @Volatile
        internal var testPersistenceAdapterOverride: MmsProviderPersistenceAdapter? = null

        @Volatile
        internal var testLifecycleHooksOverride: MmsTransferLifecycleHooks? = null

        @Volatile
        internal var testTransferJournalOverride: MmsTransferJournal? = null

        @Volatile
        internal var testClockEpochMsOverride: (() -> Long)? = null

        @Volatile
        internal var testNotificationDispatcherOverride: SmsNotificationDispatcher? = null

        @Volatile
        internal var testAppMetadataDaoOverride: AppMetadataDao? = null

        @Volatile
        internal var testVaultTrashDaoOverride: VaultTrashDao? = null

        @Volatile
        internal var testTrackerStoreOverride: OutboundSmsTrackerStore? = null
    }
}

interface MmsStagedFilePruneScheduler {
    fun scheduleOrphanPrune(
        initialDelayMinutes: Long = MmsStagedFilePruneWorker.DEFAULT_INITIAL_DELAY_MINUTES,
        maxAgeMillis: Long = MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS,
    )
}

@Singleton
class WorkManagerMmsStagedFilePruneScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) {
            val constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .build()

            val request =
                OneTimeWorkRequestBuilder<MmsStagedFilePruneWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(initialDelayMinutes.coerceAtLeast(1L), TimeUnit.MINUTES)
                    .setInputData(workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to maxAgeMillis))
                    .build()

            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    MmsStagedFilePruneWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }
    }
