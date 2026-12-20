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
 * Provides active SIM subscription metadata for backup export and restore remapping.
 */
fun interface BackupSimMetadataProvider {
    fun loadActiveSimSubscriptions(): List<SimSubscriptionBackupRecord>
}

/**
 * Android [SubscriptionManager]-backed implementation of [BackupSimMetadataProvider].
 *
 * Returns an empty list gracefully when `READ_PHONE_STATE` is not granted or when the device has
 * no active SIMs. Never logs ICCIDs or phone numbers.
 */
class AndroidBackupSimMetadataProvider(
    private val context: Context,
) : BackupSimMetadataProvider {
    @SuppressLint("MissingPermission")
    override fun loadActiveSimSubscriptions(): List<SimSubscriptionBackupRecord> {
        val hasPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return emptyList()

        val subscriptionManager =
            context.getSystemService(SubscriptionManager::class.java)
                ?: return emptyList()
        val defaultSubId =
            runCatching { SubscriptionManager.getDefaultSmsSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)

        return runCatching {
            subscriptionManager.activeSubscriptionInfoList
                .orEmpty()
                .sortedBy { it.simSlotIndex }
                .map { info ->
                    val iccId =
                        runCatching { info.iccId }
                            .getOrNull()
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    SimSubscriptionBackupRecord(
                        subscriptionId = info.subscriptionId,
                        simSlotIndex = info.simSlotIndex,
                        carrierName =
                            info.carrierName
                                ?.toString()
                                .orEmpty()
                                .trim(),
                        displayName =
                            info.displayName
                                ?.toString()
                                .orEmpty()
                                .trim(),
                        iccId = iccId,
                        countryIso =
                            runCatching { info.countryIso }
                                .getOrNull()
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?.uppercase(Locale.ROOT),
                        isEmbedded =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                runCatching { info.isEmbedded }.getOrDefault(false)
                            } else {
                                false
                            },
                        isDefaultSms = info.subscriptionId == defaultSubId,
                    )
                }
        }.getOrDefault(emptyList())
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
    sourceSims: List<SimSubscriptionBackupRecord>,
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
