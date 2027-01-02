package com.mysmsapp.privatesms

import android.app.Application
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.UserManager
import androidx.core.content.ContextCompat
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import com.mysmsapp.privatesms.core.database.ActiveBillReminderSummary
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.PassbookRecurringRenewalNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorkerFactory
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeLifecycleReconciler
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.blocking.BlockRuleItem
import com.mysmsapp.privatesms.feature.blocking.BlockingRepository
import com.mysmsapp.privatesms.feature.blocking.BlockingRuleKind
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetStore
import com.mysmsapp.privatesms.feature.finance.PassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.PassbookLocalMetadataStore
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidApp
class PrivateSmsApplication :
    Application(),
    Configuration.Provider {
    @Inject
    lateinit var scheduleCoordinator: DirectBootScheduleCoordinator

    @Inject
    lateinit var onboardingStateStoreProvider: Provider<OnboardingStateStore>

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var backupWorkerFactory: Lazy<BackupWorkerFactory>

    @Inject
    lateinit var trashPurgeWorkerFactory: Lazy<TrashPurgeWorkerFactory>

    @Inject
    lateinit var retentionCleanupWorkerFactory: Lazy<RetentionCleanupWorkerFactory>

    @Inject
    lateinit var passbookRecurringRenewalWorkerFactory: Lazy<PassbookRecurringRenewalWorkerFactory>

    @Inject
    lateinit var mmsColdStartRecoveryCoordinator: Lazy<MmsColdStartRecoveryCoordinator>

    @Inject
    lateinit var vaultAuthSessionManager: Lazy<VaultAuthSessionManager>

    @Inject
    lateinit var financeAuthSessionManager: Lazy<FinanceAuthSessionManager>

    @Inject
    lateinit var backgroundInboxSorter: Lazy<BackgroundInboxSorter>

    @Inject
    lateinit var foregroundActivityTracker: AppForegroundActivityTracker

    @Inject
    lateinit var launcherAliasManager: Lazy<LauncherAliasManager>

    @Inject
    lateinit var notificationPreviewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>

    @Inject
    lateinit var awayModeLifecycleReconciler: Lazy<AwayModeLifecycleReconciler>

    @Inject
    lateinit var blockingRepository: Lazy<BlockingRepository>

    @Inject
    lateinit var passbookLedgerEngine: Lazy<PassbookLedgerEngine>

    @Inject
    lateinit var reminderScheduleDao: Lazy<ReminderScheduleDao>

    @Inject
    lateinit var vaultMembershipResolver: Lazy<VaultMembershipResolver>

    @Inject
    lateinit var passbookPrivacyPreferencesStore: Lazy<PassbookPrivacyPreferencesStore>

    @Inject
    lateinit var passbookLocalMetadataStore: Lazy<PassbookLocalMetadataStore>

    @Inject
    lateinit var passbookCustomCategoryStore: Lazy<PassbookCustomCategoryStore>

    @Inject
    lateinit var offlinePassbookRepository: Lazy<OfflinePassbookRepository>

    @Inject
    lateinit var passbookBudgetStore: Lazy<PassbookBudgetStore>

    override val workManagerConfiguration: Configuration
        get() {
            val compositeFactory =
                DelegatingWorkerFactory().apply {
                    addFactory(backupWorkerFactory.get())
                    addFactory(trashPurgeWorkerFactory.get())
                    addFactory(retentionCleanupWorkerFactory.get())
                    addFactory(passbookRecurringRenewalWorkerFactory.get())
                }
            return Configuration
                .Builder()
                .setWorkerFactory(compositeFactory)
                .build()
        }

    internal var startupCleanupExecutor: Executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "privatesms-legacy-temp-sweeper").apply { isDaemon = true }
        }

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appLockObserverStarted = AtomicBoolean(false)

    internal val widgetObserverCoordinator: WidgetObserverCoordinator by lazy {
        WidgetObserverCoordinator(
            context = this,
            scope = applicationScope,
            collectors = createWidgetObserverCollectors(),
        )
    }

    private val userUnlockedReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent?,
            ) {
                if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                    startAppLockWidgetObserverIfNeeded()
                    widgetObserverCoordinator.syncObserversForActiveWidgetsAsync()
                    applicationScope.launch(Dispatchers.IO) {
                        if (::onboardingStateStoreProvider.isInitialized) {
                            runCatching { onboardingStateStoreProvider.get() }
                        }
                        runCatching {
                            scheduleCoordinator.reconcileAll(ReconcileReason.USER_UNLOCKED)
                        }.onFailure { if (it is CancellationException) throw it }
                        if (::mmsColdStartRecoveryCoordinator.isInitialized) {
                            runCatching {
                                mmsColdStartRecoveryCoordinator.get().recoverInterruptedTransfersIfNeeded()
                            }.onFailure { if (it is CancellationException) throw it }
                        }
                        if (::launcherAliasManager.isInitialized) {
                            runCatching { launcherAliasManager.get().reconcileOnStartup() }
                        }
                        if (::awayModeLifecycleReconciler.isInitialized) {
                            runCatching { awayModeLifecycleReconciler.get().reconcile() }
                                .onFailure { if (it is CancellationException) throw it }
                        }
                        runCatching {
                            PassbookRecurringRenewalWorker.schedulePeriodicCheck(this@PrivateSmsApplication)
                        }
                        InboxUnreadWidgetProvider.requestRefresh(context)
                        UpcomingBillsWidgetProvider.requestRefresh(context)
                        PassbookQuickAddWidgetProvider.requestRefresh(context)
                    }
                    scheduleLegacyBackupTempSweep()
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        if (::foregroundActivityTracker.isInitialized) {
            registerActivityLifecycleCallbacks(foregroundActivityTracker)
        }
        if (::notificationDispatcher.isInitialized) {
            applicationScope.launch(Dispatchers.IO) {
                runCatching { notificationDispatcher.ensureChannelsRegistered() }
            }
        }
        val userUnlocked =
            runCatching {
                getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
            }.getOrDefault(true)
        if (userUnlocked) {
            scheduleLegacyBackupTempSweep()
            applicationScope.launch(Dispatchers.IO) {
                if (::onboardingStateStoreProvider.isInitialized) {
                    runCatching { onboardingStateStoreProvider.get() }
                }
                runCatching { TrashPurgeWorker.scheduleDailyPurge(this@PrivateSmsApplication) }
                runCatching { RetentionCleanupWorker.scheduleDailyCleanup(this@PrivateSmsApplication) }
                runCatching { PassbookRecurringRenewalWorker.schedulePeriodicCheck(this@PrivateSmsApplication) }
                if (::mmsColdStartRecoveryCoordinator.isInitialized) {
                    runCatching {
                        mmsColdStartRecoveryCoordinator.get().recoverInterruptedTransfersIfNeeded()
                    }.onFailure { if (it is CancellationException) throw it }
                }
                if (::launcherAliasManager.isInitialized) {
                    runCatching { launcherAliasManager.get().reconcileOnStartup() }
                }
                if (::awayModeLifecycleReconciler.isInitialized) {
                    runCatching { awayModeLifecycleReconciler.get().reconcile() }
                        .onFailure { if (it is CancellationException) throw it }
                }
            }
            startAppLockWidgetObserverIfNeeded()
            widgetObserverCoordinator.syncObserversForActiveWidgetsAsync()
        }
        registerUserUnlockedHydrationReceiver()
        registerDataErasureCleanupListener()
        if (::scheduleCoordinator.isInitialized) {
            applicationScope.launch {
                runCatching {
                    scheduleCoordinator.reconcileAll(ReconcileReason.APP_STARTUP)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private fun scheduleLegacyBackupTempSweep() {
        startupCleanupExecutor.execute {
            val dirsToSweep = runCatching { listOfNotNull(cacheDir, filesDir) }.getOrDefault(emptyList())
            if (dirsToSweep.isNotEmpty()) {
                sweepLegacyBackupTempFiles(dirsToSweep)
            }
        }
    }

    private fun registerDataErasureCleanupListener() {
        DatabaseDataErasureNotifier.registerListener {
            AppDataErasureCleaner.eraseAppManagedSecurityAndBackupState(
                context = this,
                vaultAuthSessionManager =
                    if (::vaultAuthSessionManager.isInitialized) {
                        runCatching { vaultAuthSessionManager.get() }.getOrNull()
                    } else {
                        null
                    },
                financeAuthSessionManager =
                    if (::financeAuthSessionManager.isInitialized) {
                        runCatching { financeAuthSessionManager.get() }.getOrNull()
                    } else {
                        null
                    },
            )
            InboxUnreadWidgetProvider.clearWidgetsForErasure(this)
            UpcomingBillsWidgetProvider.clearWidgetsForErasure(this)
            PassbookQuickAddWidgetProvider.clearWidgetsForErasure(this)
            ConversationShortcutManager.clearAllShortcuts(this)
            if (::launcherAliasManager.isInitialized) {
                runCatching { launcherAliasManager.get().resetToDefaultForErasure() }
            }
            if (::passbookLedgerEngine.isInitialized) {
                runCatching { passbookLedgerEngine.get().clearAllForErasure() }
            }
            PassbookRecurringRenewalNotificationHelper.cancelAllRenewalNotifications(this)
        }
    }

    private fun startAppLockWidgetObserverIfNeeded() {
        if (!::vaultAuthSessionManager.isInitialized) return
        if (!appLockObserverStarted.compareAndSet(false, true)) return
        applicationScope.launch {
            runCatching {
                collectAppLockWidgetRefreshes(
                    isAppLockEnabledFlow = vaultAuthSessionManager.get().isAppLockEnabled,
                    onClearShortcuts = {
                        ConversationShortcutManager.clearAllShortcuts(this@PrivateSmsApplication)
                    },
                    onRefreshWidget = {
                        InboxUnreadWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                        UpcomingBillsWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                appLockObserverStarted.set(false)
            }
        }
    }

    internal fun onWidgetProviderEnabled(providerClass: Class<out AppWidgetProvider>) {
        if (!isUserUnlockedSafely()) return
        widgetObserverCoordinator.onWidgetEnabled(providerClass)
    }

    internal fun onWidgetProviderDisabled(providerClass: Class<out AppWidgetProvider>) {
        widgetObserverCoordinator.onWidgetDisabled(providerClass)
    }

    private fun isUserUnlockedSafely(): Boolean =
        runCatching {
            getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)

    private fun createWidgetObserverCollectors(): WidgetObserverCollectors =
        object : WidgetObserverCollectors {
            override suspend fun collectInboxThreads() {
                if (!::backgroundInboxSorter.isInitialized) return
                collectInboxUnreadWidgetRefreshes(
                    threadsFlow = backgroundInboxSorter.get().threads,
                    debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                    onRefresh = {
                        InboxUnreadWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectBlockingRules() {
                if (!::blockingRepository.isInitialized) return
                val repo = blockingRepository.get()
                collectBlockingRulesWidgetRefreshes(
                    rulesFlow = repo.observeRules(),
                    trustedSendersFlow = repo.observeTrustedSenders(),
                    debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                    onRefresh = {
                        InboxUnreadWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectPreviewPrivacy() {
                if (!::notificationPreviewPreferencesStore.isInitialized) return
                collectPreviewPrivacyWidgetRefreshes(
                    previewPrivacyModeFlow = notificationPreviewPreferencesStore.get().observeMode(),
                    onRefreshWidget = {
                        InboxUnreadWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                        UpcomingBillsWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectUpcomingBills() {
                if (!::reminderScheduleDao.isInitialized) return
                val vaultSnapshotFlow =
                    if (::vaultMembershipResolver.isInitialized) {
                        vaultMembershipResolver.get().observeSnapshot()
                    } else {
                        flowOf(VaultMembershipSnapshot.EMPTY)
                    }
                collectUpcomingBillsWidgetRefreshes(
                    remindersFlow = reminderScheduleDao.get().observeActiveBillSummaries(),
                    vaultSnapshotFlow = vaultSnapshotFlow,
                    debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                    onRefresh = {
                        UpcomingBillsWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectFinanceLock() {
                if (!::financeAuthSessionManager.isInitialized) return
                collectFinanceLockWidgetRefreshes(
                    isFinanceLockEnabledFlow = financeAuthSessionManager.get().isFinanceLockEnabled,
                    onRefreshWidget = {
                        UpcomingBillsWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectHideBalances() {
                if (!::passbookPrivacyPreferencesStore.isInitialized) return
                collectHideBalancesWidgetRefreshes(
                    hideBalancesFlow = passbookPrivacyPreferencesStore.get().observeHideBalancesDefault(),
                    onRefreshWidget = {
                        UpcomingBillsWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectPassbookManualCash() {
                if (!::passbookLocalMetadataStore.isInitialized) return
                val metadataStore = passbookLocalMetadataStore.get()
                val customCategoryStore =
                    if (::passbookCustomCategoryStore.isInitialized) {
                        passbookCustomCategoryStore.get()
                    } else {
                        null
                    }
                collectPassbookQuickAddWidgetRefreshes(
                    manualCashExpensesFlow = metadataStore.manualCashExpenses,
                    annotationsFlow = metadataStore.annotations,
                    offlineFxRatesFlow = metadataStore.offlineFxRates,
                    financialMonthStartDayFlow = metadataStore.financialMonthStartDay,
                    mergedDuplicateLinksFlow = metadataStore.mergedDuplicateLinks,
                    refundLinksFlow = metadataStore.refundLinks,
                    merchantCategoryRulesFlow = customCategoryStore?.merchantRules ?: flowOf(emptyMap()),
                    merchantPatternRulesFlow = customCategoryStore?.merchantPatternRules ?: flowOf(emptyList()),
                    exactMerchantRuleActionsFlow = customCategoryStore?.exactMerchantRuleActions ?: flowOf(emptyMap()),
                    hiddenAccountIdsFlow = metadataStore.hiddenAccountIds,
                    debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                    onRefresh = {
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectPassbookSmsTransactions() {
                if (!::offlinePassbookRepository.isInitialized) return
                collectPassbookSmsTransactionsWidgetRefreshes(
                    transactionsFlow = offlinePassbookRepository.get().observeTransactions(),
                    debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                    onRefresh = {
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }

            override suspend fun collectPassbookBudgets() {
                if (!::passbookBudgetStore.isInitialized) return
                val budgetStore = passbookBudgetStore.get()
                collectPassbookBudgetsWidgetRefreshes(
                    budgetsFlow = budgetStore.budgets,
                    warningThresholdsFlow = budgetStore.warningThresholdsByScope,
                    debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                    onRefresh = {
                        PassbookQuickAddWidgetProvider.requestRefresh(this@PrivateSmsApplication)
                    },
                )
            }
        }

    private fun registerUserUnlockedHydrationReceiver() {
        runCatching {
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            ContextCompat.registerReceiver(
                this,
                userUnlockedReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    companion object {
        private const val LEGACY_RESTORE_PREFIX = "verified-restore-"
        private const val CIPHERTEXT_CACHE_PREFIX = "ciphertext-cache-"
        private const val ARCHIVE_VIEWER_CACHE_DIR = "archive_viewer"
        private const val ARCHIVE_VIEWER_DB_PREFIX = "backup-viewer-"
        private const val RESTORE_STAGING_DIR = "restore_staging"
        private const val BACKUP_STAGING_DIR = "backup_staging"
        private const val VIEWER_STAGING_DIR_PREFIX = "viewer_staging_"
        private const val TMP_SUFFIX = ".tmp"

        /**
         * Deletes legacy `verified-restore-*.tmp` and `ciphertext-cache-*.tmp` staging artifacts,
         * crash-orphaned `psms-blob-stage-*.tink.tmp` sidecar blob staging files, and stale
         * ephemeral backup archive viewer SQLCipher databases (`archive_viewer/` and
         * `backup-viewer-*` files) within bounded top-level and backup/viewer staging directories
         * (`restore_staging`, `backup_staging`, and `viewer_staging_*`) without walking unrelated
         * user media trees.
         */
        fun sweepLegacyBackupTempFiles(directories: List<File>): Int {
            var deletedCount = 0
            for (root in directories) {
                if (!root.exists() || !root.isDirectory) continue
                deletedCount += sweepArchiveViewerDirectory(File(root, ARCHIVE_VIEWER_CACHE_DIR))
                deletedCount += sweepBoundedRootEntries(root)
            }
            return deletedCount
        }

        private fun sweepBoundedRootEntries(root: File): Int {
            val entries = root.listFiles() ?: return 0
            var deletedCount = 0
            for (entry in entries) {
                if (entry.isFile && isSweepableTempFile(entry.name) && entry.delete()) {
                    deletedCount++
                } else if (entry.isDirectory && isBoundedStagingDirectory(entry.name)) {
                    deletedCount +=
                        sweepStagingDirectory(
                            stagingDir = entry,
                            removeIfEmpty = entry.name.startsWith(VIEWER_STAGING_DIR_PREFIX),
                        )
                }
            }
            return deletedCount
        }

        private fun sweepStagingDirectory(
            stagingDir: File,
            removeIfEmpty: Boolean,
        ): Int {
            val children = stagingDir.listFiles() ?: return 0
            var deletedCount = 0
            for (child in children) {
                if (child.isFile && isSweepableTempFile(child.name) && child.delete()) {
                    deletedCount++
                }
            }
            if (removeIfEmpty && stagingDir.listFiles()?.isEmpty() == true) {
                stagingDir.delete()
            }
            return deletedCount
        }

        private fun sweepArchiveViewerDirectory(viewerDir: File): Int {
            if (!viewerDir.exists() || !viewerDir.isDirectory) return 0
            var deletedCount = 0
            viewerDir
                .walkBottomUp()
                .forEach { entry ->
                    if (entry.delete() && entry != viewerDir) {
                        deletedCount++
                    }
                }
            return deletedCount
        }

        private fun isBoundedStagingDirectory(dirName: String): Boolean =
            dirName == RESTORE_STAGING_DIR ||
                dirName == BACKUP_STAGING_DIR ||
                dirName.startsWith(VIEWER_STAGING_DIR_PREFIX)

        private fun isSweepableTempFile(fileName: String): Boolean =
            isLegacyBackupTempFile(fileName) ||
                isStaleArchiveViewerFile(fileName) ||
                isOrphanedSidecarBlobStagingFile(fileName)

        internal fun isLegacyBackupTempFile(fileName: String): Boolean =
            fileName.endsWith(TMP_SUFFIX) &&
                (fileName.startsWith(LEGACY_RESTORE_PREFIX) || fileName.startsWith(CIPHERTEXT_CACHE_PREFIX))

        internal fun isStaleArchiveViewerFile(fileName: String): Boolean = fileName.startsWith(ARCHIVE_VIEWER_DB_PREFIX)

        internal fun isOrphanedSidecarBlobStagingFile(fileName: String): Boolean =
            fileName.startsWith(SidecarBlobCipher.STAGE_TEMP_FILE_PREFIX) &&
                fileName.endsWith(SidecarBlobCipher.STAGE_TEMP_FILE_SUFFIX)
    }
}

internal const val WIDGET_THREADS_DEBOUNCE_MS = 300L

internal data class WidgetUnreadThreadSignature(
    val threadKey: String,
    val unreadCount: Int,
    val snippet: String,
    val timestampEpochMs: Long,
)

internal fun projectWidgetUnreadSignature(threads: List<InboxThreadSummary>): List<WidgetUnreadThreadSignature> =
    threads
        .asSequence()
        .filter { it.unreadCount > 0 }
        .map { thread ->
            WidgetUnreadThreadSignature(
                threadKey = thread.threadKey,
                unreadCount = thread.unreadCount,
                snippet = thread.snippet,
                timestampEpochMs = thread.timestampEpochMs,
            )
        }.toList()

internal suspend fun collectAppLockWidgetRefreshes(
    isAppLockEnabledFlow: Flow<Boolean>,
    onClearShortcuts: () -> Unit,
    onRefreshWidget: () -> Unit,
) {
    isAppLockEnabledFlow
        .drop(1)
        .collect { appLockEnabled ->
            if (appLockEnabled) {
                onClearShortcuts()
            }
            onRefreshWidget()
        }
}

internal suspend fun collectPreviewPrivacyWidgetRefreshes(
    previewPrivacyModeFlow: Flow<NotificationPreviewPrivacyMode>,
    onRefreshWidget: () -> Unit,
) {
    previewPrivacyModeFlow
        .distinctUntilChanged()
        .drop(1)
        .collect {
            onRefreshWidget()
        }
}

@OptIn(FlowPreview::class)
internal suspend fun collectInboxUnreadWidgetRefreshes(
    threadsFlow: Flow<List<InboxThreadSummary>>,
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    onRefresh: () -> Unit,
) {
    threadsFlow
        .map(::projectWidgetUnreadSignature)
        .distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}

internal data class WidgetBlockingStateSignature(
    val enabledRules: List<Pair<BlockingRuleKind, String>>,
    val trustedSenders: List<String>,
)

internal fun projectWidgetBlockingStateSignature(
    rules: List<BlockRuleItem>,
    trustedSenders: List<String>,
): WidgetBlockingStateSignature =
    WidgetBlockingStateSignature(
        enabledRules =
            rules
                .asSequence()
                .filter { it.isEnabled }
                .map { it.kind to it.pattern.trim() }
                .distinct()
                .sortedWith(compareBy<Pair<BlockingRuleKind, String>> { it.first.ordinal }.thenBy { it.second })
                .toList(),
        trustedSenders =
            trustedSenders
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .toList(),
    )

@OptIn(FlowPreview::class)
internal suspend fun collectBlockingRulesWidgetRefreshes(
    rulesFlow: Flow<List<BlockRuleItem>>,
    trustedSendersFlow: Flow<List<String>>,
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    onRefresh: () -> Unit,
) {
    combine(rulesFlow, trustedSendersFlow, ::projectWidgetBlockingStateSignature)
        .distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}

internal data class WidgetUpcomingBillSignature(
    val reminderId: String,
    val title: String,
    val providerName: String?,
    val eventEpochMillis: Long,
    val amountPaise: Long?,
    val remainingAmountPaise: Long?,
)

internal fun projectWidgetUpcomingBillsSignature(reminders: List<ActiveBillReminderSummary>): List<WidgetUpcomingBillSignature> =
    reminders.map { bill ->
        WidgetUpcomingBillSignature(
            reminderId = bill.reminderId,
            title = bill.title,
            providerName = bill.providerName,
            eventEpochMillis = bill.eventEpochMillis,
            amountPaise = bill.amountPaise,
            remainingAmountPaise = bill.remainingAmountPaise,
        )
    }

internal suspend fun collectFinanceLockWidgetRefreshes(
    isFinanceLockEnabledFlow: Flow<Boolean>,
    onRefreshWidget: () -> Unit,
) {
    isFinanceLockEnabledFlow
        .distinctUntilChanged()
        .drop(1)
        .collect {
            onRefreshWidget()
        }
}

internal suspend fun collectHideBalancesWidgetRefreshes(
    hideBalancesFlow: Flow<Boolean>,
    onRefreshWidget: () -> Unit,
) {
    hideBalancesFlow
        .distinctUntilChanged()
        .drop(1)
        .collect {
            onRefreshWidget()
        }
}

internal data class WidgetUpcomingBillsRefreshSignature(
    val isVaultSnapshotUnavailable: Boolean,
    val vaultedThreadIds: Set<Long>,
    val vaultedNormalizedAddresses: Set<String>,
    val visibleBills: List<WidgetUpcomingBillSignature>,
) {
    companion object {
        fun from(
            reminders: List<ActiveBillReminderSummary>,
            vaultSnapshot: VaultMembershipSnapshot?,
        ): WidgetUpcomingBillsRefreshSignature {
            if (vaultSnapshot == null) {
                return WidgetUpcomingBillsRefreshSignature(
                    isVaultSnapshotUnavailable = true,
                    vaultedThreadIds = emptySet(),
                    vaultedNormalizedAddresses = emptySet(),
                    visibleBills = emptyList(),
                )
            }
            val visibleReminders =
                if (vaultSnapshot.isEmpty || reminders.isEmpty()) {
                    reminders
                } else {
                    reminders.filterNot { bill ->
                        vaultSnapshot.isVaulted(
                            threadId = bill.sourceThreadId,
                            normalizedSenderKey = bill.normalizedSenderKey,
                            senderAddress = bill.conversationSender,
                        )
                    }
                }
            return WidgetUpcomingBillsRefreshSignature(
                isVaultSnapshotUnavailable = false,
                vaultedThreadIds = vaultSnapshot.vaultedThreadIds,
                vaultedNormalizedAddresses = vaultSnapshot.vaultedNormalizedAddresses,
                visibleBills = projectWidgetUpcomingBillsSignature(visibleReminders),
            )
        }
    }
}

@OptIn(FlowPreview::class)
internal suspend fun collectUpcomingBillsWidgetRefreshes(
    remindersFlow: Flow<List<ActiveBillReminderSummary>>,
    vaultSnapshotFlow: Flow<VaultMembershipSnapshot> = flowOf(VaultMembershipSnapshot.EMPTY),
    debounceMs: Long = WIDGET_THREADS_DEBOUNCE_MS,
    onRefresh: () -> Unit,
) {
    val safeVaultSnapshotFlow: Flow<VaultMembershipSnapshot?> =
        vaultSnapshotFlow
            .map<VaultMembershipSnapshot, VaultMembershipSnapshot?> { it }
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(null)
            }
    combine(remindersFlow, safeVaultSnapshotFlow, WidgetUpcomingBillsRefreshSignature::from)
        .distinctUntilChanged()
        .drop(1)
        .debounce(debounceMs)
        .collect {
            onRefresh()
        }
}
