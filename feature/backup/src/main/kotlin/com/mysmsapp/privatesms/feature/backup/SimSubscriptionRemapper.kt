package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * Serializable snapshot of an active SIM subscription captured during backup export so restore
 * flows can remap device-local subscription IDs onto the target device's active SIMs.
 */
@Serializable
data class SimSubscriptionBackupRecord(
    val subscriptionId: Int,
    val simSlotIndex: Int,
    val carrierName: String = "",
    val displayName: String = "",
    val iccId: String? = null,
    val countryIso: String? = null,
    val isEmbedded: Boolean = false,
    val isDefaultSms: Boolean = false,
) {
    val slotNumber: Int
        get() = (simSlotIndex + 1).coerceAtLeast(1)

    val chipLabel: String
        get() {
            val carrier = carrierName.ifBlank { displayName }.trim()
            return if (carrier.isNotEmpty() && !carrier.equals("SIM $slotNumber", ignoreCase = true)) {
                "SIM $slotNumber · $carrier"
            } else {
                "SIM $slotNumber"
            }
        }
}

/**
 * Snapshot of active SIM subscriptions and `READ_PHONE_STATE` permission availability on the
 * current device so restore previews and summaries can surface clear feedback instead of
 * failing silently when phone-state permission is missing.
 */
data class BackupSimSubscriptionsSnapshot(
    val activeSims: List<SimSubscriptionBackupRecord>,
    val hasPhoneStatePermission: Boolean = true,
)

/**
 * Single source-to-target SIM subscription mapping entry computed for restore preview or outcome.
 */
data class SimSubscriptionMappingEntry(
    val sourceSim: SimSubscriptionBackupRecord,
    val targetSim: SimSubscriptionBackupRecord?,
) {
    val isMatched: Boolean
        get() = targetSim != null

    val isRemapped: Boolean
        get() = targetSim != null && targetSim.subscriptionId != sourceSim.subscriptionId
}

/**
 * High-level status of dual-SIM subscription remapping during backup restore.
 */
enum class RestoreSimRemappingState {
    NOT_APPLICABLE,
    SKIPPED_MISSING_PERMISSION,
    FALLBACK_NO_ACTIVE_SIMS,
    MATCHED_NO_REMAP_NEEDED,
    REMAPPED,
    FALLBACK_UNMATCHED,
}

/**
 * Structured SIM remapping evaluation used in both restore preview and post-restore summary UI.
 */
data class RestoreSimRemappingReport(
    val state: RestoreSimRemappingState = RestoreSimRemappingState.NOT_APPLICABLE,
    val backupSimCount: Int = 0,
    val activeSimCount: Int = 0,
    val matchedSimCount: Int = 0,
    val remappedSimCount: Int = 0,
    val unmatchedSimCount: Int = 0,
    val hasPhoneStatePermission: Boolean = true,
    val mappings: List<SimSubscriptionMappingEntry> = emptyList(),
) {
    val isRelevant: Boolean
        get() = state != RestoreSimRemappingState.NOT_APPLICABLE && backupSimCount > 0

    val isFallbackOrSkipped: Boolean
        get() =
            state == RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION ||
                state == RestoreSimRemappingState.FALLBACK_NO_ACTIVE_SIMS ||
                state == RestoreSimRemappingState.FALLBACK_UNMATCHED
}

/**
 * Provides active SIM subscription metadata for backup export and restore remapping.
 */
fun interface BackupSimMetadataProvider {
    fun loadActiveSimSubscriptions(): List<SimSubscriptionBackupRecord>

    fun loadActiveSimSubscriptionsSnapshot(): BackupSimSubscriptionsSnapshot =
        BackupSimSubscriptionsSnapshot(
            activeSims = loadActiveSimSubscriptions(),
            hasPhoneStatePermission = true,
        )
}

/**
 * Android [SubscriptionManager]-backed implementation of [BackupSimMetadataProvider].
 *
 * Returns an empty list gracefully when `READ_PHONE_STATE` is not granted or when the device has
 * no active SIMs, and exposes permission status via [loadActiveSimSubscriptionsSnapshot].
 * Never logs ICCIDs or phone numbers.
 */
class AndroidBackupSimMetadataProvider(
    private val context: Context,
) : BackupSimMetadataProvider {
    override fun loadActiveSimSubscriptions(): List<SimSubscriptionBackupRecord> = loadActiveSimSubscriptionsSnapshot().activeSims

    @SuppressLint("MissingPermission")
    override fun loadActiveSimSubscriptionsSnapshot(): BackupSimSubscriptionsSnapshot {
        val hasPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            return BackupSimSubscriptionsSnapshot(
                activeSims = emptyList(),
                hasPhoneStatePermission = false,
            )
        }

        val subscriptionManager =
            context.getSystemService(SubscriptionManager::class.java)
                ?: return BackupSimSubscriptionsSnapshot(
                    activeSims = emptyList(),
                    hasPhoneStatePermission = true,
                )
        val defaultSubId =
            runCatching { SubscriptionManager.getDefaultSmsSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)

        val activeSims =
            runCatching {
                subscriptionManager.activeSubscriptionInfoList
                    .orEmpty()
                    .sortedBy { it.simSlotIndex }
                    .map { info -> info.toBackupRecord(defaultSubId) }
            }.getOrDefault(emptyList())
        return BackupSimSubscriptionsSnapshot(
            activeSims = activeSims,
            hasPhoneStatePermission = true,
        )
    }

    private fun android.telephony.SubscriptionInfo.toBackupRecord(defaultSubId: Int): SimSubscriptionBackupRecord {
        val normalizedIccId =
            runCatching { iccId }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val normalizedCountry =
            runCatching { countryIso }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.uppercase(Locale.ROOT)
        val embedded =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { isEmbedded }.getOrDefault(false)
            } else {
                false
            }
        return SimSubscriptionBackupRecord(
            subscriptionId = subscriptionId,
            simSlotIndex = simSlotIndex,
            carrierName = carrierName?.toString().orEmpty().trim(),
            displayName = displayName?.toString().orEmpty().trim(),
            iccId = normalizedIccId,
            countryIso = normalizedCountry,
            isEmbedded = embedded,
            isDefaultSms = subscriptionId == defaultSubId,
        )
    }
}

/**
 * Deterministic mapper from source-device SIM subscription IDs recorded in a backup archive to
 * active SIM subscriptions on the target device.
 *
 * Matching precedence per source subscription:
 * 1. Exact ICCID match (case-insensitive, trimmed) when both source and target ICCIDs are present.
 * 2. Normalized carrier (or display) name AND physical `simSlotIndex` match.
 * 3. Unique normalized carrier (or display) name match on the target device (handles slot swaps).
 * 4. Physical `simSlotIndex` match.
 * 5. Clean fallback: preserve the original subscription ID when no target SIM matches or when
 *    restoring a legacy archive that lacks SIM metadata.
 */
class SimSubscriptionRemapper(
    private val sourceSims: List<SimSubscriptionBackupRecord>,
    private val targetSims: List<SimSubscriptionBackupRecord>,
) {
    private val sourceBySubId: Map<Int, SimSubscriptionBackupRecord> =
        sourceSims.associateBy { it.subscriptionId }

    private val resolvedBySourceSubId: Map<Int, SimSubscriptionBackupRecord> =
        if (sourceBySubId.isEmpty() || targetSims.isEmpty()) {
            emptyMap()
        } else {
            buildSimMapping(sourceBySubId, targetSims)
        }

    fun isActive(): Boolean = resolvedBySourceSubId.isNotEmpty()

    fun mappingEntries(): List<SimSubscriptionMappingEntry> =
        sourceSims.map { source ->
            SimSubscriptionMappingEntry(
                sourceSim = source,
                targetSim = resolvedBySourceSubId[source.subscriptionId],
            )
        }

    fun resolveTargetSim(sourceSubId: Int): SimSubscriptionBackupRecord? = resolvedBySourceSubId[sourceSubId]

    fun remapSubscriptionId(sourceSubId: Int): Int = resolvedBySourceSubId[sourceSubId]?.subscriptionId ?: sourceSubId

    fun remapSmsRecord(record: SmsMessageRecord): SmsMessageRecord {
        val target = resolveTargetSim(record.simSlot) ?: return record
        return if (target.subscriptionId == record.simSlot) {
            record
        } else {
            record.copy(simSlot = target.subscriptionId)
        }
    }

    fun remapMmsRecord(record: MmsMessageRecord): MmsMessageRecord {
        val target = resolveTargetSim(record.simSlot) ?: return record
        return if (target.subscriptionId == record.simSlot) {
            record
        } else {
            record.copy(simSlot = target.subscriptionId)
        }
    }

    fun remapVaultTrashSmsRecord(record: VaultTrashSmsRecord): VaultTrashSmsRecord {
        val sourceSubId =
            record.subscriptionId?.takeIf { it >= 0 }
                ?: record.subId.takeIf { it >= 0 }
                ?: return record
        val target = resolveTargetSim(sourceSubId) ?: return record
        return record.copy(
            subscriptionId = if (record.subscriptionId != null) target.subscriptionId else null,
            subId = if (record.subId >= 0) target.subscriptionId else record.subId,
            simSlot = if (record.simSlot != null) target.slotNumber else null,
        )
    }

    fun remapVaultTrashMmsRecord(record: VaultTrashMmsRecord): VaultTrashMmsRecord {
        val sourceSubId =
            record.subscriptionId?.takeIf { it >= 0 }
                ?: record.pdu.subId.takeIf { it >= 0 }
                ?: return record
        val target = resolveTargetSim(sourceSubId) ?: return record
        return record.copy(
            subscriptionId = if (record.subscriptionId != null) target.subscriptionId else null,
            simSlot = if (record.simSlot != null) target.slotNumber else null,
            pdu =
                if (record.pdu.subId >= 0) {
                    record.pdu.copy(subId = target.subscriptionId)
                } else {
                    record.pdu
                },
        )
    }

    fun remapPendingScheduledSmsRecord(record: PendingScheduledSmsBackupRecord): PendingScheduledSmsBackupRecord {
        val sourceSubId = record.subId ?: return record
        val target = resolveTargetSim(sourceSubId) ?: return record
        val remappedLabel =
            if (!record.simLabel.isNullOrBlank()) {
                target.chipLabel
            } else {
                record.simLabel
            }
        return record.copy(
            subId = target.subscriptionId,
            simLabel = remappedLabel,
        )
    }

    fun remapSettings(settings: Map<String, String>): Map<String, String> {
        if (settings.isEmpty() || !isActive()) return settings
        val result = LinkedHashMap<String, String>(settings.size)
        val remappedSignatureKeys = HashSet<String>()
        val prefix = BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX

        for ((key, value) in settings) {
            if (!key.startsWith(prefix)) {
                result[key] = value
                continue
            }
            val sourceSubId = key.substring(prefix.length).toIntOrNull()
            if (sourceSubId == null) {
                result[key] = value
                continue
            }
            val target = resolveTargetSim(sourceSubId)
            val targetKey =
                if (target != null) {
                    "$prefix${target.subscriptionId}"
                } else {
                    key
                }
            if (target != null) {
                if (remappedSignatureKeys.add(targetKey)) {
                    result[targetKey] = value
                }
            } else if (targetKey !in remappedSignatureKeys) {
                result[targetKey] = value
            }
        }
        return result
    }

    companion object {
        val IDENTITY: SimSubscriptionRemapper = SimSubscriptionRemapper(emptyList(), emptyList())

        private fun buildSimMapping(
            sourceBySubId: Map<Int, SimSubscriptionBackupRecord>,
            targetSims: List<SimSubscriptionBackupRecord>,
        ): Map<Int, SimSubscriptionBackupRecord> {
            val result = HashMap<Int, SimSubscriptionBackupRecord>(sourceBySubId.size)
            for ((sourceSubId, sourceSim) in sourceBySubId) {
                val match = matchTargetSim(sourceSim, targetSims)
                if (match != null) {
                    result[sourceSubId] = match
                }
            }
            return result
        }

        private fun matchTargetSim(
            source: SimSubscriptionBackupRecord,
            targetSims: List<SimSubscriptionBackupRecord>,
        ): SimSubscriptionBackupRecord? {
            val sourceIccId = normalizeIccId(source.iccId)
            if (sourceIccId != null) {
                val iccMatch = targetSims.firstOrNull { normalizeIccId(it.iccId) == sourceIccId }
                if (iccMatch != null) return iccMatch
            }

            val sourceCarrier = normalizeCarrierKey(source.carrierName, source.displayName)
            if (sourceCarrier != null) {
                val carrierAndSlotMatch =
                    targetSims.firstOrNull { target ->
                        target.simSlotIndex == source.simSlotIndex &&
                            normalizeCarrierKey(target.carrierName, target.displayName) == sourceCarrier
                    }
                if (carrierAndSlotMatch != null) return carrierAndSlotMatch

                val carrierMatches =
                    targetSims.filter { target ->
                        normalizeCarrierKey(target.carrierName, target.displayName) == sourceCarrier
                    }
                if (carrierMatches.size == 1) {
                    return carrierMatches.first()
                }
            }

            if (source.simSlotIndex >= 0) {
                val slotMatch = targetSims.firstOrNull { it.simSlotIndex == source.simSlotIndex }
                if (slotMatch != null) return slotMatch
            }

            return null
        }

        private fun normalizeIccId(raw: String?): String? =
            raw
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.uppercase(Locale.ROOT)

        private fun normalizeCarrierKey(
            carrierName: String,
            displayName: String,
        ): String? {
            val candidate = carrierName.trim().ifEmpty { displayName.trim() }
            if (candidate.isEmpty()) return null
            val normalized = candidate.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
            if (normalized.matches(Regex("sim\\s*\\d+"))) return null
            return normalized
        }
    }
}

/**
 * Evaluates how backed-up SIM subscriptions will map (or mapped) onto the target device's active
 * SIMs, distinguishing missing `READ_PHONE_STATE` permission from an absence of active/matching SIMs.
 */
fun evaluateSimRemapping(
    sourceSims: List<SimSubscriptionBackupRecord>,
    targetSnapshot: BackupSimSubscriptionsSnapshot,
): RestoreSimRemappingReport {
    if (sourceSims.isEmpty()) {
        return RestoreSimRemappingReport(
            state = RestoreSimRemappingState.NOT_APPLICABLE,
            backupSimCount = 0,
            activeSimCount = targetSnapshot.activeSims.size,
            hasPhoneStatePermission = targetSnapshot.hasPhoneStatePermission,
        )
    }
    if (!targetSnapshot.hasPhoneStatePermission) {
        return RestoreSimRemappingReport(
            state = RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION,
            backupSimCount = sourceSims.size,
            activeSimCount = 0,
            unmatchedSimCount = sourceSims.size,
            hasPhoneStatePermission = false,
            mappings = sourceSims.map { SimSubscriptionMappingEntry(sourceSim = it, targetSim = null) },
        )
    }
    if (targetSnapshot.activeSims.isEmpty()) {
        return RestoreSimRemappingReport(
            state = RestoreSimRemappingState.FALLBACK_NO_ACTIVE_SIMS,
            backupSimCount = sourceSims.size,
            activeSimCount = 0,
            unmatchedSimCount = sourceSims.size,
            hasPhoneStatePermission = true,
            mappings = sourceSims.map { SimSubscriptionMappingEntry(sourceSim = it, targetSim = null) },
        )
    }
    val remapper = SimSubscriptionRemapper(sourceSims = sourceSims, targetSims = targetSnapshot.activeSims)
    val entries = remapper.mappingEntries()
    val matched = entries.count { it.isMatched }
    val remapped = entries.count { it.isRemapped }
    val unmatched = entries.size - matched
    val state =
        when {
            remapped > 0 -> RestoreSimRemappingState.REMAPPED
            matched > 0 -> RestoreSimRemappingState.MATCHED_NO_REMAP_NEEDED
            else -> RestoreSimRemappingState.FALLBACK_UNMATCHED
        }
    return RestoreSimRemappingReport(
        state = state,
        backupSimCount = sourceSims.size,
        activeSimCount = targetSnapshot.activeSims.size,
        matchedSimCount = matched,
        remappedSimCount = remapped,
        unmatchedSimCount = unmatched,
        hasPhoneStatePermission = true,
        mappings = entries,
    )
}
