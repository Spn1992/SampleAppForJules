package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Singleton

/**
 * Local-only persistence for recurring commitment lifecycle state (`ACTIVE`, `PAUSED`,
 * `CANCELLED`), optional EMI remaining installment counts, and user recurring overrides stored
 * inside SQLCipher (`passbook_recurring_commitments`).
 */
@Suppress("TooManyFunctions")
interface PassbookRecurringCommitmentStore {
    val overrides: StateFlow<Map<String, PassbookRecurringCommitmentOverride>>

    val renewalAlertNotificationsEnabled: StateFlow<Boolean>
        get() = MutableStateFlow(true)

    val renewalAlertDefaultLeadDays: StateFlow<Int>
        get() = MutableStateFlow(PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS)

    fun setRenewalAlertNotificationsEnabled(enabled: Boolean) {
        // Default no-op for legacy test doubles.
    }

    fun setRenewalAlertDefaultLeadDays(leadDays: Int) {
        // Default no-op for legacy test doubles.
    }

    fun setLifecycleState(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    )

    fun setRemainingInstallments(
        merchantKey: String,
        remainingInstallments: Int?,
    )

    fun setCadenceOverride(
        merchantKey: String,
        cadenceOverride: PassbookRecurringCadence?,
    )

    fun setReminderSettings(
        merchantKey: String,
        reminderEnabled: Boolean,
        reminderLeadDays: Int?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val existing = overrides.value[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
        upsertOverride(
            existing.copy(
                reminderEnabled = reminderEnabled,
                reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
            ),
        )
    }

    fun upsertOverride(override: PassbookRecurringCommitmentOverride)

    fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val existing = overrides.value[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
        upsertOverride(
            existing.copy(
                lifecycleState = lifecycleState,
                remainingInstallments = remainingInstallments?.coerceAtLeast(0),
            ),
        )
    }

    fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val existing = overrides.value[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
        upsertOverride(
            existing.copy(
                lifecycleState = lifecycleState,
                remainingInstallments = remainingInstallments?.coerceAtLeast(0),
                cadenceOverride = cadenceOverride,
            ),
        )
    }

    @Suppress("LongParameterList")
    fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
        cadenceOverride: PassbookRecurringCadence?,
        reminderEnabled: Boolean,
        reminderLeadDays: Int?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val existing = overrides.value[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
        upsertOverride(
            existing.copy(
                lifecycleState = lifecycleState,
                remainingInstallments = remainingInstallments?.coerceAtLeast(0),
                cadenceOverride = cadenceOverride,
                reminderEnabled = reminderEnabled,
                reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
            ),
        )
    }

    fun clearOverride(merchantKey: String)
}

class InMemoryPassbookRecurringCommitmentStore(
    initialOverrides: Map<String, PassbookRecurringCommitmentOverride> = emptyMap(),
    initialRenewalAlertNotificationsEnabled: Boolean = true,
    initialRenewalAlertDefaultLeadDays: Int = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
) : PassbookRecurringCommitmentStore {
    private val _overrides = MutableStateFlow(initialOverrides)
    override val overrides: StateFlow<Map<String, PassbookRecurringCommitmentOverride>> = _overrides.asStateFlow()
    private val _renewalAlertNotificationsEnabled = MutableStateFlow(initialRenewalAlertNotificationsEnabled)
    override val renewalAlertNotificationsEnabled: StateFlow<Boolean> =
        _renewalAlertNotificationsEnabled.asStateFlow()
    private val _renewalAlertDefaultLeadDays =
        MutableStateFlow(
            PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(initialRenewalAlertDefaultLeadDays)
                ?: PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
        )
    override val renewalAlertDefaultLeadDays: StateFlow<Int> = _renewalAlertDefaultLeadDays.asStateFlow()

    override fun setRenewalAlertNotificationsEnabled(enabled: Boolean) {
        _renewalAlertNotificationsEnabled.value = enabled
    }

    override fun setRenewalAlertDefaultLeadDays(leadDays: Int) {
        val sanitized = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(leadDays) ?: return
        _renewalAlertDefaultLeadDays.value = sanitized
    }

    override fun setLifecycleState(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        _overrides.update { current ->
            val existing = current[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
            current + (normalized to existing.copy(lifecycleState = lifecycleState))
        }
    }

    override fun setRemainingInstallments(
        merchantKey: String,
        remainingInstallments: Int?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val sanitized = remainingInstallments?.coerceAtLeast(0)
        _overrides.update { current ->
            val existing = current[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
            current + (normalized to existing.copy(remainingInstallments = sanitized))
        }
    }

    override fun setCadenceOverride(
        merchantKey: String,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        _overrides.update { current ->
            val existing = current[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
            current + (normalized to existing.copy(cadenceOverride = cadenceOverride))
        }
    }

    override fun upsertOverride(override: PassbookRecurringCommitmentOverride) {
        val normalized = override.merchantKey.trim()
        if (normalized.isEmpty()) return
        val sanitized =
            override.copy(
                merchantKey = normalized,
                remainingInstallments = override.remainingInstallments?.coerceAtLeast(0),
            )
        _overrides.update { current -> current + (normalized to sanitized) }
    }

    override fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val sanitized = remainingInstallments?.coerceAtLeast(0)
        _overrides.update { current ->
            val existing = current[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
            current + (
                normalized to
                    existing.copy(
                        lifecycleState = lifecycleState,
                        remainingInstallments = sanitized,
                    )
            )
        }
    }

    override fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        val sanitized = remainingInstallments?.coerceAtLeast(0)
        _overrides.update { current ->
            val existing = current[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
            current + (
                normalized to
                    existing.copy(
                        lifecycleState = lifecycleState,
                        remainingInstallments = sanitized,
                        cadenceOverride = cadenceOverride,
                    )
            )
        }
    }

    override fun clearOverride(merchantKey: String) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        _overrides.update { current -> current - normalized }
    }

    fun clearAllInMemory() {
        _overrides.value = emptyMap()
        _renewalAlertNotificationsEnabled.value = true
        _renewalAlertDefaultLeadDays.value = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS
    }
}

@Suppress("TooManyFunctions")
class RoomPassbookRecurringCommitmentStore(
    private val dao: PassbookRecurringCommitmentDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val appMetadataDao: AppMetadataDao? = null,
) : PassbookRecurringCommitmentStore {
    private val _overrides = MutableStateFlow<Map<String, PassbookRecurringCommitmentOverride>>(emptyMap())
    override val overrides: StateFlow<Map<String, PassbookRecurringCommitmentOverride>> = _overrides.asStateFlow()
    private val _renewalAlertNotificationsEnabled = MutableStateFlow(true)
    override val renewalAlertNotificationsEnabled: StateFlow<Boolean> =
        _renewalAlertNotificationsEnabled.asStateFlow()
    private val _renewalAlertDefaultLeadDays =
        MutableStateFlow(PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS)
    override val renewalAlertDefaultLeadDays: StateFlow<Int> = _renewalAlertDefaultLeadDays.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _overrides.value = emptyMap()
                _renewalAlertNotificationsEnabled.value = true
                _renewalAlertDefaultLeadDays.value = PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAll(),
            fetchSnapshot = { dao.getAllSnapshot() },
            map = { entities -> entities.toDomainMap() },
            applyLocked = { mapped -> _overrides.value = mapped },
        )
        if (appMetadataDao != null) {
            coordinator.observeStream(
                flow = appMetadataDao.observeByKey(PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED),
                fetchSnapshot = { appMetadataDao.getByKey(PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED) },
                map = { entity -> PassbookRecurringRenewalAlertKeys.isNotificationsEnabled(entity?.metadataValue) },
                applyLocked = { enabled -> _renewalAlertNotificationsEnabled.value = enabled },
            )
            coordinator.observeStream(
                flow = appMetadataDao.observeByKey(PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS),
                fetchSnapshot = { appMetadataDao.getByKey(PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS) },
                map = { entity -> PassbookRecurringRenewalAlertKeys.parseDefaultLeadDays(entity?.metadataValue) },
                applyLocked = { leadDays -> _renewalAlertDefaultLeadDays.value = leadDays },
            )
        }
    }

    override fun setRenewalAlertNotificationsEnabled(enabled: Boolean) {
        coordinator.withLock {
            _renewalAlertNotificationsEnabled.value = enabled
            val metadataDao = appMetadataDao ?: return@withLock
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                metadataDao.upsertValue(
                    key = PassbookRecurringRenewalAlertKeys.NOTIFICATIONS_ENABLED,
                    value = enabled.toString(),
                    nowMillis = now,
                )
            }
        }
    }

    override fun setRenewalAlertDefaultLeadDays(leadDays: Int) {
        val sanitized = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(leadDays) ?: return
        coordinator.withLock {
            _renewalAlertDefaultLeadDays.value = sanitized
            val metadataDao = appMetadataDao ?: return@withLock
            val now = clockMillis()
            coordinator.enqueuePersistLocked {
                metadataDao.upsertValue(
                    key = PassbookRecurringRenewalAlertKeys.DEFAULT_LEAD_DAYS,
                    value = sanitized.toString(),
                    nowMillis = now,
                )
            }
        }
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun setLifecycleState(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    ) {
        mutateOverride(merchantKey) { existing ->
            existing.copy(lifecycleState = lifecycleState)
        }
    }

    override fun setRemainingInstallments(
        merchantKey: String,
        remainingInstallments: Int?,
    ) {
        mutateOverride(merchantKey) { existing ->
            existing.copy(remainingInstallments = remainingInstallments?.coerceAtLeast(0))
        }
    }

    override fun setCadenceOverride(
        merchantKey: String,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        mutateOverride(merchantKey) { existing ->
            existing.copy(cadenceOverride = cadenceOverride)
        }
    }

    override fun upsertOverride(override: PassbookRecurringCommitmentOverride) {
        mutateOverride(override.merchantKey) { _ -> override }
    }

    override fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
    ) {
        mutateOverride(merchantKey) { existing ->
            existing.copy(
                lifecycleState = lifecycleState,
                remainingInstallments = remainingInstallments?.coerceAtLeast(0),
            )
        }
    }

    override fun updateCommitmentOverride(
        merchantKey: String,
        lifecycleState: PassbookCommitmentLifecycleState,
        remainingInstallments: Int?,
        cadenceOverride: PassbookRecurringCadence?,
    ) {
        mutateOverride(merchantKey) { existing ->
            existing.copy(
                lifecycleState = lifecycleState,
                remainingInstallments = remainingInstallments?.coerceAtLeast(0),
                cadenceOverride = cadenceOverride,
            )
        }
    }

    override fun clearOverride(merchantKey: String) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        coordinator.withLock {
            _overrides.value = _overrides.value - normalized
            coordinator.enqueuePersistLocked {
                dao.deleteByMerchantKey(normalized)
            }
        }
    }

    private fun mutateOverride(
        merchantKey: String,
        transform: (PassbookRecurringCommitmentOverride) -> PassbookRecurringCommitmentOverride,
    ) {
        val normalized = merchantKey.trim()
        if (normalized.isEmpty()) return
        coordinator.withLock {
            val now = clockMillis()
            val current = _overrides.value
            val existing = current[normalized] ?: PassbookRecurringCommitmentOverride(merchantKey = normalized)
            val updated = transform(existing)
            val sanitized =
                updated.copy(
                    merchantKey = normalized,
                    remainingInstallments = updated.remainingInstallments?.coerceAtLeast(0),
                    reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(updated.reminderLeadDays),
                    updatedAtEpochMillis = now,
                )
            _overrides.value = current + (normalized to sanitized)
            val entity = sanitized.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsert(entity)
            }
        }
    }
}

private fun List<PassbookRecurringCommitmentEntity>.toDomainMap(): Map<String, PassbookRecurringCommitmentOverride> =
    associate { entity -> entity.merchantKey to entity.toDomain() }

fun PassbookRecurringCommitmentEntity.toDomain(): PassbookRecurringCommitmentOverride =
    PassbookRecurringCommitmentOverride(
        merchantKey = merchantKey,
        lifecycleState =
            PassbookCommitmentLifecycleState.fromPersistedNameOrNull(lifecycleState)
                ?: PassbookCommitmentLifecycleState.ACTIVE,
        remainingInstallments = remainingInstallments?.coerceAtLeast(0),
        cadenceOverride = PassbookRecurringCadence.fromPersistedNameOrNull(cadenceOverride),
        commitmentKindOverride = PassbookCommitmentKind.fromPersistedNameOrNull(commitmentKindOverride),
        updatedAtEpochMillis = updatedAtEpochMillis,
        reminderEnabled = reminderEnabled,
        reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
    )

private fun PassbookRecurringCommitmentOverride.toEntity(): PassbookRecurringCommitmentEntity =
    PassbookRecurringCommitmentEntity(
        merchantKey = merchantKey,
        lifecycleState = lifecycleState.name,
        remainingInstallments = remainingInstallments?.coerceAtLeast(0),
        cadenceOverride = cadenceOverride?.name,
        commitmentKindOverride = commitmentKindOverride?.name,
        updatedAtEpochMillis = updatedAtEpochMillis,
        reminderEnabled = reminderEnabled,
        reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
    )

internal object PassbookRecurringCommitmentStoreRegistry :
    PassbookStoreRegistry<PassbookRecurringCommitmentStore>(
        createFallback = { InMemoryPassbookRecurringCommitmentStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookRecurringCommitmentStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookRecurringCommitmentModule {
    @Provides
    @Singleton
    fun providePassbookRecurringCommitmentStore(
        @ApplicationContext context: Context,
        dao: PassbookRecurringCommitmentDao,
        appMetadataDao: AppMetadataDao,
    ): PassbookRecurringCommitmentStore =
        RoomPassbookRecurringCommitmentStore(
            dao = dao,
            appMetadataDao = appMetadataDao,
        ).also { store ->
            PassbookRecurringCommitmentStoreRegistry.register(context, store)
        }
}
