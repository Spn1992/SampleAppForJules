package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Immutable snapshot of device-level telephony, SMS role, and exact-alarm capabilities loaded off
 * the main thread.
 */
data class SystemCapabilitySnapshot(
    val hasReadPhoneStatePermission: Boolean = false,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val isSmsRoleHeld: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val hasLoaded: Boolean = false,
)

/**
 * Shared asynchronous coordinator for device capability queries (`ActiveSimProvider`,
 * `SmsRoleController`, and `ExactAlarmCapability`).
 *
 * All Binder IPCs execute on the injected background dispatcher with single-flight deduplication
 * so concurrent startup and resume bursts share one background pass without blocking the main
 * thread or holding locks across IPC calls.
 */
interface SystemCapabilitySnapshotCoordinator {
    val snapshot: StateFlow<SystemCapabilitySnapshot>

    suspend fun refresh(): SystemCapabilitySnapshot

    suspend fun refreshExactAlarmCapability(): Boolean

    fun updateExactAlarmCapability(canScheduleExactAlarms: Boolean)

    fun registerExactAlarmCapabilityListener(listener: (Boolean) -> Unit)
}

@Singleton
class DefaultSystemCapabilitySnapshotCoordinator(
    private val activeSimProvider: ActiveSimProvider,
    private val smsRoleController: SmsRoleController?,
    private val exactAlarmCapability: ExactAlarmCapability?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SystemCapabilitySnapshotCoordinator {
    @Inject
    constructor(
        activeSimProvider: ActiveSimProvider,
        smsRoleController: SmsRoleController,
        exactAlarmCapability: ExactAlarmCapability,
    ) : this(
        activeSimProvider = activeSimProvider,
        smsRoleController = smsRoleController,
        exactAlarmCapability = exactAlarmCapability,
        ioDispatcher = Dispatchers.IO,
    )

    private val coordinatorScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val refreshLock = Any()
    private var inFlightSnapshotRefresh: Deferred<SystemCapabilitySnapshot>? = null
    private var inFlightExactAlarmRefresh: Deferred<Boolean>? = null
    private val exactAlarmListeners = CopyOnWriteArrayList<WeakReference<(Boolean) -> Unit>>()

    private val _snapshot = MutableStateFlow(SystemCapabilitySnapshot())
    override val snapshot: StateFlow<SystemCapabilitySnapshot> = _snapshot.asStateFlow()

    override suspend fun refresh(): SystemCapabilitySnapshot {
        val deferred = getOrCreateSnapshotRefresh()
        return deferred.await()
    }

    override suspend fun refreshExactAlarmCapability(): Boolean {
        val deferred = getOrCreateExactAlarmRefresh()
        return deferred.await()
    }

    override fun updateExactAlarmCapability(canScheduleExactAlarms: Boolean) {
        _snapshot.update { current ->
            if (current.canScheduleExactAlarms == canScheduleExactAlarms) {
                current
            } else {
                current.copy(canScheduleExactAlarms = canScheduleExactAlarms)
            }
        }
    }

    override fun registerExactAlarmCapabilityListener(listener: (Boolean) -> Unit) {
        exactAlarmListeners.removeIf { it.get() == null || it.get() === listener }
        exactAlarmListeners.add(WeakReference(listener))
    }

    private fun getOrCreateSnapshotRefresh(): Deferred<SystemCapabilitySnapshot> {
        synchronized(refreshLock) {
            val existing = inFlightSnapshotRefresh
            if (existing != null && !existing.isCompleted && !existing.isCancelled) {
                return existing
            }
            val created =
                coordinatorScope.async(
                    context = ioDispatcher,
                    start = CoroutineStart.LAZY,
                ) {
                    val queried = queryFullSnapshot()
                    _snapshot.value = queried
                    notifyExactAlarmListeners(queried.canScheduleExactAlarms)
                    queried
                }
            inFlightSnapshotRefresh = created
            created.invokeOnCompletion {
                synchronized(refreshLock) {
                    if (inFlightSnapshotRefresh === created) {
                        inFlightSnapshotRefresh = null
                    }
                }
            }
            return created
        }
    }

    private fun getOrCreateExactAlarmRefresh(): Deferred<Boolean> {
        synchronized(refreshLock) {
            val existing = inFlightExactAlarmRefresh
            if (existing != null && !existing.isCompleted && !existing.isCancelled) {
                return existing
            }
            val created =
                coordinatorScope.async(
                    context = ioDispatcher,
                    start = CoroutineStart.LAZY,
                ) {
                    val canExact = exactAlarmCapability?.canScheduleExactAlarms() ?: true
                    _snapshot.update { current ->
                        current.copy(canScheduleExactAlarms = canExact)
                    }
                    notifyExactAlarmListeners(canExact)
                    canExact
                }
            inFlightExactAlarmRefresh = created
            created.invokeOnCompletion {
                synchronized(refreshLock) {
                    if (inFlightExactAlarmRefresh === created) {
                        inFlightExactAlarmRefresh = null
                    }
                }
            }
            return created
        }
    }

    private fun queryFullSnapshot(): SystemCapabilitySnapshot {
        val hasReadPhoneStatePermission = activeSimProvider.hasReadPhoneStatePermission()
        val availableSims =
            if (hasReadPhoneStatePermission) {
                activeSimProvider.getActiveSims()
            } else {
                emptyList()
            }
        val isSmsRoleHeld = smsRoleController?.isSmsRoleHeld() ?: false
        val canScheduleExactAlarms = exactAlarmCapability?.canScheduleExactAlarms() ?: true
        return SystemCapabilitySnapshot(
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
            availableSims = availableSims,
            isSmsRoleHeld = isSmsRoleHeld,
            canScheduleExactAlarms = canScheduleExactAlarms,
            hasLoaded = true,
        )
    }

    private fun notifyExactAlarmListeners(canScheduleExactAlarms: Boolean) {
        var hasClearedRef = false
        for (ref in exactAlarmListeners) {
            val listener = ref.get()
            if (listener == null) {
                hasClearedRef = true
            } else {
                listener(canScheduleExactAlarms)
            }
        }
        if (hasClearedRef) {
            exactAlarmListeners.removeIf { it.get() == null }
        }
    }
}
