package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.database.CanonicalBlockRuleKind
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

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

    fun isSenderRuleHidden(
        normalizedSender: String,
        displaySender: String,
        visibility: TransferVaultVisibility,
    ): Boolean =
        when (visibility) {
            TransferVaultVisibility.Unrestricted -> false
            TransferVaultVisibility.FailClosed -> true
            is TransferVaultVisibility.Filtered ->
                BackupVaultIsolationPolicy.isSenderRuleVaulted(
                    normalizedSender = normalizedSender,
                    displaySender = displaySender,
                    isVaultedAddress = visibility.snapshot.asVaultedAddressPredicate(),
                )
        }

    fun isBlockRuleHidden(
        ruleType: String,
        pattern: String,
        normalizedPattern: String,
        visibility: TransferVaultVisibility,
    ): Boolean =
        when (visibility) {
            TransferVaultVisibility.Unrestricted -> false
            TransferVaultVisibility.FailClosed -> !isNonContactBlockRuleType(ruleType)
            is TransferVaultVisibility.Filtered ->
                BackupVaultIsolationPolicy.isBlockRuleVaulted(
                    pattern = pattern,
                    normalizedPattern = normalizedPattern,
                    isVaultedAddress = visibility.snapshot.asVaultedAddressPredicate(),
                )
        }

    fun isTrustedSenderHidden(
        normalizedAddress: String,
        displayAddress: String,
        visibility: TransferVaultVisibility,
    ): Boolean =
        when (visibility) {
            TransferVaultVisibility.Unrestricted -> false
            TransferVaultVisibility.FailClosed -> true
            is TransferVaultVisibility.Filtered ->
                BackupVaultIsolationPolicy.isTrustedSenderVaulted(
                    normalizedAddress = normalizedAddress,
                    displayAddress = displayAddress,
                    isVaultedAddress = visibility.snapshot.asVaultedAddressPredicate(),
                )
        }

    fun resolveMetadataEntryForExport(
        key: String,
        value: String,
        visibility: TransferVaultVisibility,
    ): String? =
        resolveMetadataEntry(
            key = key,
            value = value,
            existingValue = null,
            visibility = visibility,
            resolveAwayModeExclusions = BackupVaultIsolationPolicy::filterAwayModeExclusionsForExport,
        )

    fun resolveMetadataEntryForImport(
        key: String,
        value: String,
        existingValue: String?,
        visibility: TransferVaultVisibility,
    ): String? =
        resolveMetadataEntry(
            key = key,
            value = value,
            existingValue = existingValue,
            visibility = visibility,
            resolveAwayModeExclusions = { incomingValue, isVaultedAddress ->
                BackupVaultIsolationPolicy.mergeAwayModeExclusionsForImport(
                    existingValue = existingValue,
                    incomingValue = incomingValue,
                    isVaultedAddress = isVaultedAddress,
                )
            },
        )

    private fun resolveMetadataEntry(
        key: String,
        value: String,
        existingValue: String?,
        visibility: TransferVaultVisibility,
        resolveAwayModeExclusions: (String, (String) -> Boolean) -> String?,
    ): String? =
        when (visibility) {
            TransferVaultVisibility.Unrestricted -> value
            TransferVaultVisibility.FailClosed ->
                BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                    key = key,
                    value = value,
                    existingValue = existingValue,
                    failClosed = true,
                    isVaultedAddress = { true },
                )
            is TransferVaultVisibility.Filtered -> {
                val isVaultedAddress = visibility.snapshot.asVaultedAddressPredicate()
                if (key == AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS) {
                    resolveAwayModeExclusions(value, isVaultedAddress)
                } else {
                    BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                        key = key,
                        value = value,
                        existingValue = existingValue,
                        failClosed = false,
                        isVaultedAddress = isVaultedAddress,
                    )
                }
            }
        }
}

internal object BackupVaultIsolationPolicy {
    private val CONTACT_SCOPED_SETTING_PREFIXES: List<String> =
        listOf(
            BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX,
            BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX,
            BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX,
            BackupSettingsAllowlist.CHAT_REPEAT_INTERVAL_KEY_PREFIX,
            BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX,
            BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX,
        )

    fun isSenderRuleVaulted(
        normalizedSender: String,
        displaySender: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean = isVaultedAddress(normalizedSender) || isVaultedAddress(displaySender)

    fun isBlockRuleVaulted(
        pattern: String,
        normalizedPattern: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean = isVaultedAddress(pattern) || isVaultedAddress(normalizedPattern)

    fun isTrustedSenderVaulted(
        normalizedAddress: String,
        displayAddress: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean = isVaultedAddress(normalizedAddress) || isVaultedAddress(displayAddress)

    fun isTrai1909ReportVaulted(
        senderAddress: String,
        normalizedSender: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean = isVaultedAddress(senderAddress) || isVaultedAddress(normalizedSender)

    fun isPromoOptOutVaulted(
        key: String,
        value: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean {
        val suffix = key.removePrefix(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX).trim()
        if (suffix.isEmpty() || isVaultedAddress(suffix)) return true
        return when (val parsed = parsePromoOptOutRawSender(value)) {
            PromoOptOutParseResult.Malformed -> true
            PromoOptOutParseResult.Empty -> false
            is PromoOptOutParseResult.Valid ->
                parsed.rawSender != null && isVaultedAddress(parsed.rawSender)
        }
    }

    fun isContactScopedPrefixedSettingKey(key: String): Boolean = CONTACT_SCOPED_SETTING_PREFIXES.any { key.startsWith(it) }

    fun isContactScopedPrefixedSettingVaulted(
        key: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean {
        val prefix = CONTACT_SCOPED_SETTING_PREFIXES.firstOrNull { key.startsWith(it) } ?: return false
        val suffix = key.removePrefix(prefix).trim()
        return suffix.isEmpty() || isAddressOrGroupVaulted(suffix, isVaultedAddress)
    }

    fun filterAwayModeExclusionsForExport(
        rawValue: String,
        isVaultedAddress: (String) -> Boolean,
    ): String? {
        val publicEntries =
            parseExclusionLines(rawValue).filterNot { entry ->
                isVaultedAddress(entry)
            }
        return publicEntries.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n")
    }

    fun mergeAwayModeExclusionsForImport(
        existingValue: String?,
        incomingValue: String,
        isVaultedAddress: (String) -> Boolean,
    ): String? {
        val existingVaulted =
            parseExclusionLines(existingValue.orEmpty()).filter { entry ->
                isVaultedAddress(entry)
            }
        val incomingPublic =
            parseExclusionLines(incomingValue).filterNot { entry ->
                isVaultedAddress(entry)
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

    @Suppress("ReturnCount")
    fun resolveMetadataEntryForVault(
        key: String,
        value: String,
        existingValue: String?,
        failClosed: Boolean,
        isVaultedAddress: (String) -> Boolean,
    ): String? {
        if (failClosed) {
            val isContactBearing =
                key.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) ||
                    isContactScopedPrefixedSettingKey(key) ||
                    key == AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS ||
                    key == BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY
            return if (isContactBearing) null else value
        }
        return when {
            key.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) ->
                value.takeUnless { isPromoOptOutVaulted(key = key, value = it, isVaultedAddress = isVaultedAddress) }
            isContactScopedPrefixedSettingKey(key) ->
                value.takeUnless { isContactScopedPrefixedSettingVaulted(key = key, isVaultedAddress = isVaultedAddress) }
            key == AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS ->
                mergeAwayModeExclusionsForImport(
                    existingValue = existingValue,
                    incomingValue = value,
                    isVaultedAddress = isVaultedAddress,
                )
            key == BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY ->
                mergeComposeSavedRecipientListsForImport(
                    existingValue = existingValue,
                    incomingValue = value,
                    isVaultedAddress = isVaultedAddress,
                )
            else -> value
        }
    }
}

private const val COMPOSE_LISTS_SCHEMA_VERSION = 1
private const val COMPOSE_LISTS_FIELD_VERSION = "v"
private const val COMPOSE_LISTS_FIELD_LISTS = "lists"
private const val COMPOSE_LISTS_FIELD_ID = "id"
private const val COMPOSE_LISTS_FIELD_MEMBERS = "members"
private const val COMPOSE_LISTS_FIELD_PHONE = "p"

internal fun VaultMembershipSnapshot.asVaultedAddressPredicate(): (String) -> Boolean =
    { address -> isAddressOrGroupVaulted(address) { single -> isVaulted(threadId = null, address = single) } }

private fun isAddressOrGroupVaulted(
    address: String,
    isVaultedAddress: (String) -> Boolean,
): Boolean {
    if (isVaultedAddress(address)) return true
    if (',' in address) {
        return address
            .split(',')
            .any { part ->
                val trimmed = part.trim()
                trimmed.isNotEmpty() && isVaultedAddress(trimmed)
            }
    }
    return false
}

private fun parseExclusionLines(raw: String): List<String> =
    raw
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()

private fun exclusionDedupKey(entry: String): String = SenderAddressNormalizer.DEFAULT.normalize(entry).ifEmpty { entry }

private sealed interface PromoOptOutParseResult {
    data object Empty : PromoOptOutParseResult

    data object Malformed : PromoOptOutParseResult

    data class Valid(
        val rawSender: String?,
    ) : PromoOptOutParseResult
}

@Suppress("TooGenericExceptionCaught")
private fun parsePromoOptOutRawSender(rawJson: String): PromoOptOutParseResult {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return PromoOptOutParseResult.Empty
    val obj =
        try {
            Json.parseToJsonElement(trimmed) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return PromoOptOutParseResult.Malformed
    val rawSender =
        (obj["rawSender"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    return PromoOptOutParseResult.Valid(rawSender = rawSender)
}

@Suppress("ReturnCount")
internal fun mergeComposeSavedRecipientListsForImport(
    existingValue: String?,
    incomingValue: String,
    isVaultedAddress: (String) -> Boolean,
): String? = ComposeSavedRecipientListsVaultPolicy.mergeForImport(existingValue, incomingValue, isVaultedAddress)

private object ComposeSavedRecipientListsVaultPolicy {
    @Suppress("ReturnCount")
    fun mergeForImport(
        existingValue: String?,
        incomingValue: String,
        isVaultedAddress: (String) -> Boolean,
    ): String? {
        val incomingLists = parseComposeSavedListsArrayOrNull(incomingValue) ?: return null
        val existingLists = existingValue?.let(::parseComposeSavedListsArrayOrNull).orEmpty()
        val (existingVaultedMembersByListId, existingVaultedListById) =
            collectExistingVaultedComposeLists(existingLists, isVaultedAddress)

        val mergedLists = ArrayList<JsonObject>()
        val seenIds = HashSet<String>()
        for (listObj in incomingLists) {
            val merged =
                mergeIncomingComposeList(
                    listObj = listObj,
                    seenIds = seenIds,
                    existingVaultedMembersByListId = existingVaultedMembersByListId,
                    isVaultedAddress = isVaultedAddress,
                )
            if (merged != null) mergedLists.add(merged)
        }

        existingVaultedListById
            .filterKeys { it !in seenIds }
            .values
            .forEach(mergedLists::add)

        if (mergedLists.isEmpty()) return null
        return buildJsonObject {
            put(COMPOSE_LISTS_FIELD_VERSION, COMPOSE_LISTS_SCHEMA_VERSION)
            put(COMPOSE_LISTS_FIELD_LISTS, buildJsonArray { mergedLists.forEach(::add) })
        }.toString()
    }

    private fun collectExistingVaultedComposeLists(
        existingLists: List<JsonObject>,
        isVaultedAddress: (String) -> Boolean,
    ): Pair<Map<String, List<JsonObject>>, Map<String, JsonObject>> {
        val membersById = LinkedHashMap<String, List<JsonObject>>()
        val listById = LinkedHashMap<String, JsonObject>()
        for (listObj in existingLists) {
            val listId = (listObj[COMPOSE_LISTS_FIELD_ID] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (listId.isEmpty()) continue
            val members = (listObj[COMPOSE_LISTS_FIELD_MEMBERS] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val vaultedMembers = members.filter { isComposeMemberVaulted(it, isVaultedAddress) }
            if (vaultedMembers.isNotEmpty()) {
                membersById[listId] = vaultedMembers
                listById[listId] = listObj
            }
        }
        return membersById to listById
    }

    @Suppress("ReturnCount")
    private fun mergeIncomingComposeList(
        listObj: JsonObject,
        seenIds: MutableSet<String>,
        existingVaultedMembersByListId: Map<String, List<JsonObject>>,
        isVaultedAddress: (String) -> Boolean,
    ): JsonObject? {
        val listId = (listObj[COMPOSE_LISTS_FIELD_ID] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (listId.isEmpty() || !seenIds.add(listId)) return null
        val incomingMembers = (listObj[COMPOSE_LISTS_FIELD_MEMBERS] as? JsonArray) ?: return null
        val publicMembers =
            incomingMembers
                .mapNotNull { it as? JsonObject }
                .filterNot { isComposeMemberVaulted(it, isVaultedAddress) }
        val combinedMembers = combineComposeMembers(existingVaultedMembersByListId[listId].orEmpty(), publicMembers)
        return if (combinedMembers.isEmpty()) null else rebuildComposeListWithMembers(listObj, combinedMembers)
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private fun parseComposeSavedListsArrayOrNull(rawJson: String): List<JsonObject>? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        val root =
            try {
                Json.parseToJsonElement(trimmed) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null
        val version = root[COMPOSE_LISTS_FIELD_VERSION]?.jsonPrimitive?.intOrNull ?: return null
        if (version != COMPOSE_LISTS_SCHEMA_VERSION) return null
        val listsArray = root[COMPOSE_LISTS_FIELD_LISTS] as? JsonArray ?: return null
        val result = ArrayList<JsonObject>(listsArray.size)
        for (element in listsArray) {
            val obj = element as? JsonObject ?: return null
            result.add(obj)
        }
        return result
    }

    private fun isComposeMemberVaulted(
        memberObj: JsonObject,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean {
        val phone = (memberObj[COMPOSE_LISTS_FIELD_PHONE] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return phone.isEmpty() || isVaultedAddress(phone)
    }

    private fun combineComposeMembers(
        preservedVaulted: List<JsonObject>,
        incomingPublic: List<JsonObject>,
    ): List<JsonObject> {
        val combined = LinkedHashMap<String, JsonObject>(preservedVaulted.size + incomingPublic.size)
        for (member in preservedVaulted) {
            val phone = (member[COMPOSE_LISTS_FIELD_PHONE] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (phone.isNotEmpty()) combined.putIfAbsent(exclusionDedupKey(phone), member)
        }
        for (member in incomingPublic) {
            val phone = (member[COMPOSE_LISTS_FIELD_PHONE] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (phone.isNotEmpty()) combined.putIfAbsent(exclusionDedupKey(phone), member)
        }
        return combined.values.toList()
    }

    private fun rebuildComposeListWithMembers(
        source: JsonObject,
        members: List<JsonObject>,
    ): JsonObject =
        buildJsonObject {
            for ((k, v) in source) {
                if (k == COMPOSE_LISTS_FIELD_MEMBERS) {
                    put(k, buildJsonArray { members.forEach(::add) })
                } else {
                    put(k, v)
                }
            }
        }
}
