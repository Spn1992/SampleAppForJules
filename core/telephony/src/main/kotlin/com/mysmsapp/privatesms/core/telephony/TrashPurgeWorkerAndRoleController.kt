package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.provider.Telephony
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import dagger.Lazy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Background `WorkManager` worker that purges expired `TRASH_OWNED` rows and Tink ciphertext
 * attachment files after 30 days without touching `TelephonyProvider` (Requirement 7).
 */
class TrashPurgeWorker(
    appContext: Context,
    params: WorkerParameters,
    private val injectedStateMachine: VaultTrashStateMachine? = null,
) : CoroutineWorker(appContext, params) {
    constructor(
        appContext: Context,
        params: WorkerParameters,
    ) : this(appContext, params, null)

    override suspend fun doWork(): Result {
        val overrideCoordinator = testCoordinatorOverride
        if (overrideCoordinator != null) {
            overrideCoordinator.purgeExpiredTrash()
            return Result.success()
        }

        val coordinator = injectedStateMachine ?: return Result.retry()
        return try {
            coordinator.purgeExpiredTrash()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "privatesms_recycle_bin_30d_purge"

        /**
         * Allows WorkManager `TestListenableWorkerBuilder` tests to supply an instrumented
         * [VaultTrashStateMachine] with controlled clock and database.
         */
        @Volatile
        var testCoordinatorOverride: VaultTrashStateMachine? = null

        fun scheduleDailyPurge(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<TrashPurgeWorker>(24, TimeUnit.HOURS)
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
    }
}

/**
 * Hilt-backed [WorkerFactory] creating [TrashPurgeWorker] with the Hilt singleton
 * [PrivateSmsDatabase] and a [VaultTrashStateMachine] guarded by [NoOpReadOnlyProviderGuardGateway]
 * so 30-day purges open `privatesms_encrypted.db` with the unified SQLCipher key and never touch
 * `TelephonyProvider`.
 */
@Singleton
class TrashPurgeWorkerFactory
    @Inject
    constructor(
        private val database: Lazy<PrivateSmsDatabase>,
        private val attachmentCrypto: Lazy<TinkStreamingAttachmentCrypto>,
        private val deletionCleanupCoordinator: Lazy<MessageDeletionCleanupCoordinator>,
    ) : WorkerFactory() {
        private var clockMillis: () -> Long = { System.currentTimeMillis() }
        private var testScheduleCoordinatorOverride: DirectBootScheduleCoordinator? = null
        private var testDeletionCleanupCoordinatorOverride: MessageDeletionCleanupCoordinator? = null
        private var useInjectedDeletionCleanupCoordinator: Boolean = true

        internal constructor(
            database: Lazy<PrivateSmsDatabase>,
            attachmentCrypto: Lazy<TinkStreamingAttachmentCrypto>,
        ) : this(
            database = database,
            attachmentCrypto = attachmentCrypto,
            deletionCleanupCoordinator =
                Lazy {
                    error("MessageDeletionCleanupCoordinator was not supplied to test TrashPurgeWorkerFactory")
                },
        ) {
            this.useInjectedDeletionCleanupCoordinator = false
        }

        internal constructor(
            database: PrivateSmsDatabase,
            attachmentCrypto: TinkStreamingAttachmentCrypto,
            clockMillis: () -> Long = { System.currentTimeMillis() },
            scheduleCoordinator: DirectBootScheduleCoordinator? = null,
            deletionCleanupCoordinator: MessageDeletionCleanupCoordinator? = null,
        ) : this(
            database = Lazy { database },
            attachmentCrypto = Lazy { attachmentCrypto },
            deletionCleanupCoordinator =
                Lazy {
                    checkNotNull(deletionCleanupCoordinator) {
                        "MessageDeletionCleanupCoordinator was not supplied to test TrashPurgeWorkerFactory"
                    }
                },
        ) {
            this.clockMillis = clockMillis
            this.testScheduleCoordinatorOverride = scheduleCoordinator
            this.testDeletionCleanupCoordinatorOverride = deletionCleanupCoordinator
            this.useInjectedDeletionCleanupCoordinator = deletionCleanupCoordinator != null
        }

        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? {
            if (workerClassName != TrashPurgeWorker::class.java.name) {
                return null
            }
            val db = database.get()
            val cleanupCoordinator =
                when {
                    testDeletionCleanupCoordinatorOverride != null -> testDeletionCleanupCoordinatorOverride!!
                    useInjectedDeletionCleanupCoordinator -> deletionCleanupCoordinator.get()
                    else -> buildFallbackCleanupCoordinator(appContext = appContext, db = db)
                }
            val stateMachine =
                VaultTrashStateMachine(
                    dao = db.vaultTrashDao(),
                    providerGateway = NoOpReadOnlyProviderGuardGateway(),
                    attachmentCrypto = attachmentCrypto.get(),
                    clockMillis = clockMillis,
                    deletionCleanupCoordinator = cleanupCoordinator,
                )
            return TrashPurgeWorker(
                appContext = appContext,
                params = workerParameters,
                injectedStateMachine = stateMachine,
            )
        }

        private fun buildFallbackCleanupCoordinator(
            appContext: Context,
            db: PrivateSmsDatabase,
        ): MessageDeletionCleanupCoordinator {
            val scheduleOverride = testScheduleCoordinatorOverride
            return MessageDeletionCleanupCoordinator(
                pinnedMessageDao = db.pinnedMessageDao(),
                starredMessageDao = db.starredMessageDao(),
                passbookPurger = { passbookSmsIds ->
                    db.passbookDao().deleteMessagesAndDerivedByIds(passbookSmsIds)
                },
                offerPurger = { sourceSmsIds ->
                    db.extractedOfferDao().deleteBySourceSmsIdsChunked(sourceSmsIds)
                },
                reminderPurger = { smsRowIds ->
                    if (scheduleOverride != null) {
                        scheduleOverride.purgeRemindersForSourceMessageIds(smsRowIds)
                    } else {
                        val reminderDao = db.reminderScheduleDao()
                        val scheduleIds = mutableListOf<String>()
                        for (chunk in smsRowIds.chunked(FALLBACK_REMINDER_CHUNK_SIZE)) {
                            val affected = reminderDao.getRemindersWithSchedulesBySourceMessageIds(chunk)
                            scheduleIds += affected.flatMap { it.schedules }.map { it.scheduleId }
                            reminderDao.deleteRemindersBySourceMessageIds(chunk)
                        }
                        if (scheduleIds.isNotEmpty()) {
                            com.mysmsapp.privatesms.core.notifications
                                .ScheduleNotificationHelper(appContext)
                                .cancelReminderNotifications(scheduleIds)
                        }
                    }
                },
            )
        }

        private companion object {
            const val FALLBACK_REMINDER_CHUNK_SIZE = 500
        }
    }

/**
 * Guard gateway used exclusively by [TrashPurgeWorker] guaranteeing at the type/runtime level
 * that 30-day Recycle Bin purges NEVER read, insert, or delete rows in `TelephonyProvider`.
 */
internal class NoOpReadOnlyProviderGuardGateway : TelephonyProviderGateway {
    private fun forbidden(): Nothing = throw UnsupportedOperationException("TrashPurgeWorker must never touch TelephonyProvider.")

    override fun readSmsEnvelope(providerSmsId: Long) = forbidden()

    override fun readMmsRecord(providerPduId: Long) = forbidden()

    override fun openMmsPartInputStream(partId: Long) = forbidden()

    override fun listAllSmsEnvelopes() = forbidden()

    override fun listAllMmsRecords() = forbidden()

    override fun deleteSms(providerSmsId: Long) = forbidden()

    override fun deleteMms(providerPduId: Long) = forbidden()

    override fun insertSms(envelope: com.mysmsapp.privatesms.core.model.SmsEnvelope) = forbidden()

    override fun insertMms(
        envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
        writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, java.io.OutputStream) -> Unit,
    ) = forbidden()

    override fun canonicalUri(
        protocol: com.mysmsapp.privatesms.core.model.MessageProtocol,
        providerId: Long,
    ) = forbidden()
}

data class DefaultSmsRoleSnapshot(
    val isDefaultSmsApp: Boolean,
    val currentDefaultPackage: String?,
    val ourPackageName: String,
)

/**
 * Checks Android's `RoleManager.ROLE_SMS` / `Telephony.Sms.getDefaultSmsPackage` status and
 * builds system role-change intents for both onboarding and guided default-SMS offboarding.
 */
class DefaultSmsRoleController(
    private val context: Context,
) : SmsRoleStatusContract {
    private val _roleState = MutableStateFlow(queryRoleState())
    val roleState: StateFlow<DefaultSmsRoleSnapshot> = _roleState.asStateFlow()

    override fun currentRoleState(): DefaultSmsRoleState =
        if (refreshRoleState().isDefaultSmsApp) {
            DefaultSmsRoleState.HELD
        } else {
            DefaultSmsRoleState.NOT_REQUESTED
        }

    fun refreshRoleState(): DefaultSmsRoleSnapshot = queryRoleState().also { _roleState.value = it }

    private fun queryRoleState(): DefaultSmsRoleSnapshot {
        val pkg = context.packageName
        val defaultPkg = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        val holdsRole =
            SmsRolePlatformHelper.isSmsRoleHeld(
                context = context,
                policy = SmsRolePlatformHelper.RoleHeldPolicy.FALLBACK_TO_DEFAULT_PACKAGE_WHEN_UNAVAILABLE,
                defaultSmsPackageProvider = { defaultPkg },
            )
        return DefaultSmsRoleSnapshot(
            isDefaultSmsApp = holdsRole,
            currentDefaultPackage = defaultPkg,
            ourPackageName = pkg,
        )
    }

    /**
     * Builds the system intent allowing the user to switch their default SMS app after
     * completing the guided hidden-message restoration step.
     */
    fun createSwitchDefaultSmsAppSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
