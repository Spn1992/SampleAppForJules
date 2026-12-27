package com.mysmsapp.privatesms.core.telephony.autoreply

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import com.mysmsapp.privatesms.core.telephony.custody.runCatchingNonCancellation
import dagger.Lazy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.internal.GeneratedComponentManagerHolder
import kotlinx.coroutines.CancellationException
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules and cancels the offline-safe background expiration job for timed Away Mode sessions.
 */
interface AwayModeExpirationScheduler {
    fun scheduleExpiration(
        expiresAtEpochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
    )

    fun cancelExpiration()
}

object NoOpAwayModeExpirationScheduler : AwayModeExpirationScheduler {
    override fun scheduleExpiration(
        expiresAtEpochMillis: Long,
        nowEpochMillis: Long,
    ) = Unit

    override fun cancelExpiration() = Unit
}

/**
 * WorkManager-backed [AwayModeExpirationScheduler] using [NetworkType.NOT_REQUIRED] and
 * [ExistingWorkPolicy.REPLACE] so timed Away Mode expiry works identically across `standard` and
 * `offline` flavors with zero network or foreground-service permissions.
 */
@Singleton
class WorkManagerAwayModeExpirationScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AwayModeExpirationScheduler {
        override fun scheduleExpiration(
            expiresAtEpochMillis: Long,
            nowEpochMillis: Long,
        ) {
            val delayMillis = (expiresAtEpochMillis - nowEpochMillis).coerceAtLeast(0L)
            val constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .build()
            val request =
                OneTimeWorkRequestBuilder<AwayModeExpirationWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                    .setInputData(
                        workDataOf(
                            AwayModeExpirationWorker.KEY_EXPECTED_EXPIRES_AT_EPOCH_MS to expiresAtEpochMillis,
                        ),
                    ).addTag(AwayModeExpirationWorker.WORK_TAG)
                    .build()
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    AwayModeExpirationWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }

        override fun cancelExpiration() {
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork(AwayModeExpirationWorker.UNIQUE_WORK_NAME)
            }
        }
    }

/**
 * Reconciles persisted Away Mode state against current time, notification status, and pending
 * expiration work. Used by [AwayModeExpirationWorker], boot/lifecycle receivers, and app startup.
 *
 * Fails closed when credential-encrypted storage is locked during Direct Boot.
 */
@Singleton
class AwayModeLifecycleReconciler private constructor(
    private val preferencesStoreProvider: () -> AwayModePreferencesStore?,
    private val statusNotifier: AwayModeStatusNotifier,
    private val expirationScheduler: AwayModeExpirationScheduler,
    private val isUserUnlocked: () -> Boolean,
    private val clockMillis: () -> Long,
    private val zoneIdProvider: () -> ZoneId,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferencesStore: Lazy<AwayModePreferencesStore>,
        statusNotifier: AwayModeStatusNotifier,
        expirationScheduler: AwayModeExpirationScheduler,
    ) : this(
        preferencesStoreProvider = { preferencesStore.get() },
        statusNotifier = statusNotifier,
        expirationScheduler = expirationScheduler,
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
        clockMillis = { System.currentTimeMillis() },
        zoneIdProvider = { ZoneId.systemDefault() },
    )

    internal constructor(
        preferencesStore: AwayModePreferencesStore,
        statusNotifier: AwayModeStatusNotifier,
        expirationScheduler: AwayModeExpirationScheduler,
        isUserUnlocked: () -> Boolean = { true },
        clockMillis: () -> Long = { System.currentTimeMillis() },
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        preferencesStoreProvider = { preferencesStore },
        statusNotifier = statusNotifier,
        expirationScheduler = expirationScheduler,
        isUserUnlocked = isUserUnlocked,
        clockMillis = clockMillis,
        zoneIdProvider = zoneIdProvider,
    )

    suspend fun reconcile(nowEpochMillis: Long = clockMillis()): AwayModeSettings {
        if (!runCatchingNonCancellation { isUserUnlocked() }.getOrDefault(false)) {
            return AwayModeSettings()
        }
        val store =
            runCatchingNonCancellation { preferencesStoreProvider() }.getOrNull()
                ?: return AwayModeSettings()
        val settings = store.loadSettings()
        val zoneId = zoneIdProvider()

        return when {
            settings.isEnabled && settings.isExpiredAt(nowEpochMillis) -> {
                store.deactivateAwayMode(nowEpochMillis)
                expirationScheduler.cancelExpiration()
                val reconciled = settings.copy(isEnabled = false, expiresAtEpochMillis = null)
                syncNotification(reconciled, nowEpochMillis, zoneId)
                reconciled
            }

            !settings.isEnabled && settings.isExpiredAt(nowEpochMillis) -> {
                store.setExpiresAtEpochMillis(null, nowEpochMillis)
                expirationScheduler.cancelExpiration()
                val reconciled = settings.copy(expiresAtEpochMillis = null)
                syncNotification(reconciled, nowEpochMillis, zoneId)
                reconciled
            }

            settings.isEnabled -> {
                statusNotifier.showOrUpdate(settings, nowEpochMillis)
                val futureExpiry = settings.expiresAtEpochMillis
                if (futureExpiry != null) {
                    expirationScheduler.scheduleExpiration(futureExpiry, nowEpochMillis)
                } else {
                    expirationScheduler.cancelExpiration()
                }
                settings
            }

            else -> {
                expirationScheduler.cancelExpiration()
                syncNotification(settings, nowEpochMillis, zoneId)
                settings
            }
        }
    }

    private fun syncNotification(
        settings: AwayModeSettings,
        nowEpochMillis: Long,
        zoneId: ZoneId,
    ) {
        if (settings.resolveActiveActivation(nowEpochMillis, zoneId) != null) {
            statusNotifier.showOrUpdate(settings, nowEpochMillis)
        } else {
            statusNotifier.cancel()
        }
    }
}

/**
 * Offline-safe [CoroutineWorker] that verifies whether Away Mode has reached its persisted expiry
 * timestamp, disables Away Mode, clears the expired timestamp, and dismisses the status
 * notification. Races with a newer session or updated expiry are guarded by re-reading persisted
 * state inside [AwayModeLifecycleReconciler.reconcile].
 */
class AwayModeExpirationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WorkerEntryPoint {
        fun reconciler(): AwayModeLifecycleReconciler
    }

    override suspend fun doWork(): Result {
        val reconciler =
            testReconcilerOverride
                ?: resolveHiltReconciler()
                ?: return Result.success()
        val nowMillis = testClockEpochMsOverride?.invoke() ?: System.currentTimeMillis()
        return try {
            reconciler.reconcile(nowEpochMillis = nowMillis)
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun resolveHiltReconciler(): AwayModeLifecycleReconciler? {
        val app = applicationContext
        if (app !is GeneratedComponentManagerHolder) return null
        return EntryPointAccessors
            .fromApplication(app, WorkerEntryPoint::class.java)
            .reconciler()
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "privatesms_away_mode_expiration"
        const val WORK_TAG: String = "privatesms_away_mode_expiration"
        const val KEY_EXPECTED_EXPIRES_AT_EPOCH_MS: String = "expected_expires_at_epoch_ms"

        @Volatile
        internal var testReconcilerOverride: AwayModeLifecycleReconciler? = null

        @Volatile
        internal var testClockEpochMsOverride: (() -> Long)? = null
    }
}
