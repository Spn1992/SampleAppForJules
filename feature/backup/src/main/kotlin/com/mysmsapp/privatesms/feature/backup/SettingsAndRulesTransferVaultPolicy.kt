package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.database.CanonicalBlockRuleKind
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal sealed interface TransferVaultVisibility {
    data object Unrestricted : TransferVaultVisibility

    data object FailClosed : TransferVaultVisibility

    data class Filtered(
        val snapshot: VaultMembershipSnapshot,
    ) : TransferVaultVisibility
}

internal object SettingsAndRulesTransferVaultPolicy {
    private val NON_CONTACT_BLOCK_RULE_TYPES: Set<String> =
        setOf(
            CanonicalBlockRuleKind.KEYWORD.storageType,
            CanonicalBlockRuleKind.NON_NUMERIC.storageType,
        )

    fun isNonContactBlockRuleType(rawRuleType: String): Boolean =
        CanonicalBlockRuleKind.fromStorageType(rawRuleType)?.storageType in NON_CONTACT_BLOCK_RULE_TYPES

    fun isSenderRuleVaulted(
        normalizedSender: String,
        displaySender: String,
        snapshot: VaultMembershipSnapshot,
    ): Boolean =
        snapshot.isVaulted(threadId = null, address = normalizedSender) ||
            snapshot.isVaulted(threadId = null, address = displaySender)

    fun isBlockRuleVaulted(
        pattern: String,
        normalizedPattern: String,
        snapshot: VaultMembershipSnapshot,
    ): Boolean =
        snapshot.isVaulted(threadId = null, address = pattern) ||
            snapshot.isVaulted(threadId = null, address = normalizedPattern)

    fun isTrustedSenderVaulted(
        normalizedAddress: String,
        displayAddress: String,
        snapshot: VaultMembershipSnapshot,
    ): Boolean =
        snapshot.isVaulted(threadId = null, address = normalizedAddress) ||
            snapshot.isVaulted(threadId = null, address = displayAddress)

    fun isPromoOptOutVaulted(
        key: String,
        value: String,
        snapshot: VaultMembershipSnapshot,
    ): Boolean {
        val suffix = key.removePrefix(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX)
        if (snapshot.isVaulted(threadId = null, address = suffix)) return true
        val rawSender = extractPromoOptOutRawSender(value)
        return rawSender != null && snapshot.isVaulted(threadId = null, address = rawSender)
    }

    fun filterAwayModeExclusionsForExport(
        rawValue: String,
        snapshot: VaultMembershipSnapshot,
    ): String? {
        val publicEntries =
            parseExclusionLines(rawValue).filterNot { entry ->
                snapshot.isVaulted(threadId = null, address = entry)
            }
        return publicEntries.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n")
    }

    fun mergeAwayModeExclusionsForImport(
        existingValue: String?,
        incomingValue: String,
        snapshot: VaultMembershipSnapshot,
    ): String? {
        val existingVaulted =
            parseExclusionLines(existingValue.orEmpty()).filter { entry ->
                snapshot.isVaulted(threadId = null, address = entry)
            }
        val incomingPublic =
            parseExclusionLines(incomingValue).filterNot { entry ->
                snapshot.isVaulted(threadId = null, address = entry)
            }
        if (existingVaulted.isEmpty() && incomingPublic.isEmpty()) return null
        val merged = LinkedHashMap<String, String>(existingVaulted.size + incomingPublic.size)
        for (entry in existingVaulted) {
            merged.putIfAbsent(exclusionDedupKey(entry), entry)
        }
        for (entry in incomingPublic) {
            merged.putIfAbsent(exclusionDedupKey(entry), entry)
        }
        return merged.values.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n")
    }

    private fun parseExclusionLines(raw: String): List<String> =
        raw
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

    private fun exclusionDedupKey(entry: String): String = SenderAddressNormalizer.DEFAULT.normalize(entry).ifEmpty { entry }

    @Suppress("TooGenericExceptionCaught")
    private fun extractPromoOptOutRawSender(rawJson: String): String? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        val obj =
            try {
                Json.parseToJsonElement(trimmed) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
        return (obj["rawSender"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }
}
