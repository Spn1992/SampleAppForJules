package com.mysmsapp.privatesms

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.settings.RetentionCleanupTrigger
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Summary returned by [RetentionCleanupCoordinator.runCleanup] for tests and telemetry-free
 * local diagnostics. Never contains raw message bodies, OTPs, or sender addresses.
 */
data class RetentionCleanupReport(
    val scannedCount: Int = 0,
    val movedToTrashCount: Int = 0,
    val skippedStarredCount: Int = 0,
    val skippedUnreadCount: Int = 0,
    val skippedNoRole: Boolean = false,
    val skippedAllDisabled: Boolean = false,
)

/**
 * Evaluates configured OTP, Promotions, Blocked, and Spam retention policies against
 * `PROVIDER_BACKED` rows in bounded SQLite pages and transitions expired items into
 * `TRASH_OWNED` (30-day Recycle Bin) via [VaultTrashStateMachine.moveToTrash].
 *
 * Safety invariants:
 * 1. Gated on `RoleManager.ROLE_SMS` via [isSmsRoleHeld] — never touches `TelephonyProvider`
 *    when the default SMS role is not held.
 * 2. Starred messages (`StarredMessageDao`) are never auto-deleted.
 * 3. `VAULT_OWNED` and `TRASH_OWNED` rows are never touched.
 * 4. Rows with unpopulated/non-positive timestamps (`<= 0L`) are never auto-deleted.
 */
@Suppress("LongParameterList")
class RetentionCleanupCoordinator(
    private val isSmsRoleHeld: () -> Boolean,
    private val retentionPreferencesStore: RetentionPreferencesStore,
    private val boundedMessageQueryDao: BoundedMessageQueryDao,
    private val classificationAuditDao: ClassificationAuditDao,
    private val starredMessageDao: StarredMessageDao,
    private val blockRuleMatcher: BlockRuleMatcher,
    private val vaultTrashStateMachine: VaultTrashStateMachine,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val singleMessageOverrideDao: SingleMessageOverrideDao? = null,
    private val trustedSenderDao: TrustedSenderDao? = null,
) {
    @Suppress("CyclomaticComplexMethod", "LongMethod")
    suspend fun runCleanup(): RetentionCleanupReport {
        if (!isSmsRoleHeld()) {
            return RetentionCleanupReport(skippedNoRole = true)
        }

        val preferences = retentionPreferencesStore.getPreferences()
        if (!preferences.hasAnyEnabled) {
            return RetentionCleanupReport(skippedAllDisabled = true)
        }

        val now = EpochMillis(clockMillis())
        val starredIds = starredMessageDao.getStarredMessageIds().toHashSet()
        val nonSpamOverrideIds = singleMessageOverrideDao?.getNonSpamMessageIds()?.toHashSet().orEmpty()
        val blockRuleSnapshot = blockRuleMatcher.loadCompiledSnapshot()
        val fallbackTrustedSenders =
            if (!blockRuleSnapshot.hasTrustedSenders && trustedSenderDao != null) {
                trustedSenderDao.getAll()
            } else {
                emptyList()
            }

        var afterMetaId = 0L
        var scannedCount = 0
        var skippedStarredCount = 0
        var skippedUnreadCount = 0
        val expiredMetaIds = ArrayList<Long>()

        while (true) {
            val page =
                boundedMessageQueryDao.getProviderBackedPageById(
                    afterMessageMetaId = afterMetaId,
                    limit = PAGE_SIZE,
                )
            if (page.isEmpty()) break

            val canonicalIdByMetaId = LinkedHashMap<Long, String>(page.size)
            for (entity in page) {
                val canonicalId = entity.toDomainModel().canonicalMessageId()
                if (canonicalId != null) {
                    canonicalIdByMetaId[entity.messageMetaId] = canonicalId
                }
            }
            val auditsByCanonicalId =
                if (canonicalIdByMetaId.isEmpty()) {
                    emptyMap()
                } else {
                    classificationAuditDao
                        .getByMessageIds(canonicalIdByMetaId.values.distinct())
                        .associateBy { it.messageId }
                }

            for (entity in page) {
                if (entity.storageState != MessageStorageState.PROVIDER_BACKED) continue
                scannedCount++
                if (entity.timestampMillis <= 0L) continue

                val canonicalId = canonicalIdByMetaId[entity.messageMetaId]
                if (canonicalId != null && canonicalId in starredIds) {
                    skippedStarredCount++
                    continue
                }

                val audit = canonicalId?.let { auditsByCanonicalId[it] }
                val isTrustedSender =
                    blockRuleMatcher.isTrustedSender(blockRuleSnapshot, entity.address) ||
                        (
                            fallbackTrustedSenders.isNotEmpty() &&
                                blockRuleMatcher.isTrustedSender(fallbackTrustedSenders, entity.address)
                        )
                val hasNonSpamOverride = canonicalId != null && canonicalId in nonSpamOverrideIds
                val isBlocked =
                    !isTrustedSender &&
                        !blockRuleSnapshot.isEmpty &&
                        blockRuleMatcher.isBlocked(
                            snapshot = blockRuleSnapshot,
                            senderAddress = entity.address,
                            messageBody = entity.previewSummary,
                        )
                val retentionWindowMillis =
                    resolveEffectiveRetentionWindowMillis(
                        entity = entity,
                        audit = audit,
                        isBlocked = isBlocked,
                        isTrustedSender = isTrustedSender,
                        hasNonSpamOverride = hasNonSpamOverride,
                        preferences = preferences,
                    ) ?: continue

                val eligible =
                    RetentionPolicy.isEligibleForCleanup(
                        messageTimestamp = EpochMillis(entity.timestampMillis),
                        now = now,
                        retentionWindowMillis = retentionWindowMillis,
                        isStarred = false,
                        isRead = entity.isRead,
                        keepUnread = preferences.keepUnread,
                    )
                if (eligible) {
                    expiredMetaIds += entity.messageMetaId
                } else if (preferences.keepUnread && !entity.isRead) {
                    skippedUnreadCount++
                }
            }

            afterMetaId = page.last().messageMetaId
            if (page.size < PAGE_SIZE) break
        }

        var movedToTrashCount = 0
        for (chunk in expiredMetaIds.chunked(TRASH_BATCH_SIZE)) {
            if (!isSmsRoleHeld()) break
            val moved = vaultTrashStateMachine.moveToTrash(chunk)
            movedToTrashCount += moved.size
        }

        return RetentionCleanupReport(
            scannedCount = scannedCount,
            movedToTrashCount = movedToTrashCount,
            skippedStarredCount = skippedStarredCount,
            skippedUnreadCount = skippedUnreadCount,
        )
    }

    @Suppress("LongParameterList")
    private fun resolveEffectiveRetentionWindowMillis(
        entity: MessageMetaEntity,
        audit: ClassificationAuditEntity?,
        isBlocked: Boolean,
        isTrustedSender: Boolean,
        hasNonSpamOverride: Boolean,
        preferences: RetentionPreferences,
    ): Long? {
        if (entity.storageState != MessageStorageState.PROVIDER_BACKED) return null

        val candidateWindows = ArrayList<Long>(4)
        val hasOtpLabel =
            audit
                ?.labelsCsv
                ?.split(',')
                ?.any { it.trim().equals(MessageLabel.OTP.name, ignoreCase = true) } == true
        if (hasOtpLabel) {
            preferences.otp.retentionMillis
                .takeIf { it > 0L }
                ?.let { candidateWindows += it }
        }
        if (isBlocked && !isTrustedSender) {
            preferences.blocked.retentionMillis
                .takeIf { it > 0L }
                ?.let { candidateWindows += it }
        }
        when (audit?.category) {
            SmsCategory.PROMOTIONS.name ->
                preferences.promotions.retentionMillis
                    .takeIf { it > 0L }
                    ?.let { candidateWindows += it }
            SmsCategory.SPAM.name ->
                if (!isTrustedSender && !hasNonSpamOverride) {
                    preferences.spam.retentionMillis
                        .takeIf { it > 0L }
                        ?.let { candidateWindows += it }
                }
        }
        return candidateWindows.minOrNull()
    }

    private companion object {
        const val PAGE_SIZE = 250
        const val TRASH_BATCH_SIZE = 50
    }
}

/**
 * Daily background `WorkManager` worker enforcing user-configured auto-delete retention windows
 * by moving expired `PROVIDER_BACKED` rows to the encrypted 30-day Recycle Bin (`TRASH_OWNED`).
 */
class RetentionCleanupWorker(
    appContext: Context,
    params: WorkerParameters,
    private val injectedCoordinator: RetentionCleanupCoordinator? = null,
) : CoroutineWorker(appContext, params) {
    constructor(
        appContext: Context,
        params: WorkerParameters,
    ) : this(appContext, params, null)

    override suspend fun doWork(): Result {
        val overrideCoordinator = testCoordinatorOverride
        if (overrideCoordinator != null) {
            overrideCoordinator.runCleanup()
            return Result.success()
        }

        val coordinator = injectedCoordinator ?: return Result.retry()
        return try {
            coordinator.runCleanup()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_retention_daily_cleanup"
        const val ONE_TIME_WORK_NAME = "privatesms_retention_manual_cleanup"

        @Volatile
        var testCoordinatorOverride: RetentionCleanupCoordinator? = null

        fun scheduleDailyCleanup(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<RetentionCleanupWorker>(24, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun enqueueOneTimeCleanup(context: Context) {
            val request = OneTimeWorkRequestBuilder<RetentionCleanupWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}

/**
 * Hilt-backed [WorkerFactory] constructing [RetentionCleanupWorker] lazily so SQLCipher
 * is only opened when WorkManager actually executes the retention job.
 */
@Singleton
@Suppress("LongParameterList")
class RetentionCleanupWorkerFactory
    @Inject
    constructor(
        private val accessGuard: Lazy<TelephonyAccessGuard>,
        private val retentionPreferencesStore: Lazy<RetentionPreferencesStore>,
        private val boundedMessageQueryDao: Lazy<BoundedMessageQueryDao>,
        private val classificationAuditDao: Lazy<ClassificationAuditDao>,
        private val starredMessageDao: Lazy<StarredMessageDao>,
        private val blockRuleMatcher: Lazy<BlockRuleMatcher>,
        private val vaultTrashStateMachine: Lazy<VaultTrashStateMachine>,
        private val singleMessageOverrideDao: Lazy<SingleMessageOverrideDao>,
        private val trustedSenderDao: Lazy<TrustedSenderDao>,
    ) : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? {
            if (workerClassName != RetentionCleanupWorker::class.java.name) {
                return null
            }
            val guard = accessGuard.get()
            val coordinator =
                RetentionCleanupCoordinator(
                    isSmsRoleHeld = { guard.canAcceptInboundCustody() },
                    retentionPreferencesStore = retentionPreferencesStore.get(),
                    boundedMessageQueryDao = boundedMessageQueryDao.get(),
                    classificationAuditDao = classificationAuditDao.get(),
                    starredMessageDao = starredMessageDao.get(),
                    blockRuleMatcher = blockRuleMatcher.get(),
                    vaultTrashStateMachine = vaultTrashStateMachine.get(),
                    singleMessageOverrideDao = singleMessageOverrideDao.get(),
                    trustedSenderDao = trustedSenderDao.get(),
                )
            return RetentionCleanupWorker(
                appContext = appContext,
                params = workerParameters,
                injectedCoordinator = coordinator,
            )
        }
    }

@Module
@InstallIn(SingletonComponent::class)
object RetentionCleanupModule {
    @Provides
    @Singleton
    fun provideRetentionCleanupTrigger(
        @ApplicationContext context: Context,
    ): RetentionCleanupTrigger =
        RetentionCleanupTrigger {
            RetentionCleanupWorker.enqueueOneTimeCleanup(context)
        }
}
