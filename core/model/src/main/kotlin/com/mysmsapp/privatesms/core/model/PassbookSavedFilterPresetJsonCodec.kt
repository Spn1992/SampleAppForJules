package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale

const val MAX_SAVED_FILTER_PRESETS: Int = 25
const val MAX_SAVED_FILTER_PRESET_NAME_LENGTH: Int = 48

@Serializable
data class PassbookSavedFilterPresetWireRecord(
    val id: String,
    val name: String,
    val searchQuery: String = "",
    val directionFilter: String = "ALL",
    val reconciliationFilter: String = "ALL",
    val selectedAccountId: String? = null,
    val selectedCategoryKey: String? = null,
    val selectedCurrencyCode: String? = null,
    val selectedTag: String? = null,
    val selectedPaymentRail: String? = null,
    val minAmountPaise: Long? = null,
    val maxAmountPaise: Long? = null,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = createdAtEpochMillis,
)

private val savedPresetJson =
    Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

private val VALID_DIRECTION_FILTERS: Set<String> = setOf("ALL", "DEBIT", "CREDIT", "TRANSFER")
private val VALID_RECONCILIATION_FILTERS: Set<String> = setOf("ALL", "UNCLEARED", "RECONCILED")
private val VALID_PAYMENT_RAILS: Set<String> = PaymentRail.entries.mapTo(HashSet()) { it.name }
private val ISO_CURRENCY_REGEX = Regex("^[A-Z]{3}$")
private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

fun normalizeSavedFilterPresetName(rawName: String): String =
    rawName
        .trim()
        .replace(MULTI_WHITESPACE_REGEX, " ")
        .take(MAX_SAVED_FILTER_PRESET_NAME_LENGTH)
        .trim()

fun PassbookLocalMetadataJsonCodec.decodeSavedFilterPresets(rawJson: String?): List<PassbookSavedFilterPresetWireRecord> {
    val array = parseSavedPresetJsonArray(rawJson) ?: return emptyList()
    val parsed = ArrayList<PassbookSavedFilterPresetWireRecord>(array.size)
    for (element in array) {
        val obj = element as? JsonObject ?: continue
        parseSavedPresetObject(obj)?.let(parsed::add)
    }
    return normalizeSavedFilterPresetWireRecords(parsed)
}

fun PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(presets: List<PassbookSavedFilterPresetWireRecord>): String {
    val normalized = normalizeSavedFilterPresetWireRecords(presets)
    val array =
        buildJsonArray {
            normalized.forEach { preset ->
                add(encodeSavedPresetObject(preset))
            }
        }
    return array.toString()
}

private fun normalizeSavedFilterPresetWireRecords(
    records: List<PassbookSavedFilterPresetWireRecord>,
): List<PassbookSavedFilterPresetWireRecord> {
    val byId = LinkedHashMap<String, PassbookSavedFilterPresetWireRecord>()
    for (raw in records) {
        val sanitized = sanitizeSavedPresetRecord(raw) ?: continue
        byId[sanitized.id] = sanitized
    }
    val seenNames = HashSet<String>()
    val deduped = ArrayList<PassbookSavedFilterPresetWireRecord>(byId.size)
    val ordered =
        byId.values.sortedWith(
            compareBy<PassbookSavedFilterPresetWireRecord>({ it.createdAtEpochMillis }, { it.id }),
        )
    for (record in ordered) {
        val nameKey = record.name.lowercase(Locale.ROOT)
        if (seenNames.add(nameKey)) {
            deduped.add(record)
            if (deduped.size >= MAX_SAVED_FILTER_PRESETS) break
        }
    }
    return deduped
}

private fun sanitizeSavedPresetRecord(raw: PassbookSavedFilterPresetWireRecord): PassbookSavedFilterPresetWireRecord? {
    val id = raw.id.trim()
    val name = normalizeSavedFilterPresetName(raw.name)
    if (id.isEmpty() || name.isEmpty()) return null
    val searchQuery = raw.searchQuery.trim()
    val direction = SavedFilterPresetSanitizer.normalizeAllowedToken(raw.directionFilter, VALID_DIRECTION_FILTERS)
    val reconciliation =
        SavedFilterPresetSanitizer.normalizeAllowedToken(raw.reconciliationFilter, VALID_RECONCILIATION_FILTERS)
    val accountId = raw.selectedAccountId?.trim()?.takeIf { it.isNotEmpty() }
    val categoryKey = raw.selectedCategoryKey?.trim()?.takeIf { it.isNotEmpty() }
    val currencyCode = SavedFilterPresetSanitizer.normalizeCurrencyCode(raw.selectedCurrencyCode)
    val tag =
        raw.selectedTag
            ?.trim()
            ?.removePrefix("#")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val paymentRail = SavedFilterPresetSanitizer.normalizePaymentRail(raw.selectedPaymentRail)
    val (minAmount, maxAmount) = SavedFilterPresetSanitizer.normalizeAmountBounds(raw.minAmountPaise, raw.maxAmountPaise)
    val createdAt = raw.createdAtEpochMillis.coerceAtLeast(0L)
    val updatedAt = raw.updatedAtEpochMillis.coerceAtLeast(createdAt)
    val sanitized =
        PassbookSavedFilterPresetWireRecord(
            id = id,
            name = name,
            searchQuery = searchQuery,
            directionFilter = direction,
            reconciliationFilter = reconciliation,
            selectedAccountId = accountId,
            selectedCategoryKey = categoryKey,
            selectedCurrencyCode = currencyCode,
            selectedTag = tag,
            selectedPaymentRail = paymentRail,
            minAmountPaise = minAmount,
            maxAmountPaise = maxAmount,
            createdAtEpochMillis = createdAt,
            updatedAtEpochMillis = updatedAt,
        )
    return sanitized.takeIf(SavedFilterPresetSanitizer::hasAnyFacet)
}

private object SavedFilterPresetSanitizer {
    fun normalizeAllowedToken(
        raw: String,
        allowed: Set<String>,
    ): String = raw.trim().uppercase(Locale.ROOT).takeIf { it in allowed } ?: "ALL"

    fun normalizeCurrencyCode(raw: String?): String? = raw?.trim()?.uppercase(Locale.ROOT)?.takeIf { ISO_CURRENCY_REGEX.matches(it) }

    fun normalizePaymentRail(raw: String?): String? = raw?.trim()?.uppercase(Locale.ROOT)?.takeIf { it in VALID_PAYMENT_RAILS }

    fun normalizeAmountBounds(
        rawMinPaise: Long?,
        rawMaxPaise: Long?,
    ): Pair<Long?, Long?> {
        val rawMin = rawMinPaise?.takeIf { it >= 0L }
        val rawMax = rawMaxPaise?.takeIf { it >= 0L }
        return if (rawMin != null && rawMax != null && rawMin > rawMax) {
            rawMax to rawMin
        } else {
            rawMin to rawMax
        }
    }

    fun hasAnyFacet(record: PassbookSavedFilterPresetWireRecord): Boolean =
        record.searchQuery.isNotEmpty() ||
            record.directionFilter != "ALL" ||
            record.reconciliationFilter != "ALL" ||
            record.selectedAccountId != null ||
            record.selectedCategoryKey != null ||
            record.selectedCurrencyCode != null ||
            record.selectedTag != null ||
            record.selectedPaymentRail != null ||
            record.minAmountPaise != null ||
            record.maxAmountPaise != null
}

private fun encodeSavedPresetObject(item: PassbookSavedFilterPresetWireRecord): JsonObject =
    buildJsonObject {
        put("id", item.id)
        put("name", item.name)
        if (item.searchQuery.isNotEmpty()) put("searchQuery", item.searchQuery)
        if (item.directionFilter != "ALL") put("directionFilter", item.directionFilter)
        if (item.reconciliationFilter != "ALL") put("reconciliationFilter", item.reconciliationFilter)
        item.selectedAccountId?.let { put("selectedAccountId", it) }
        item.selectedCategoryKey?.let { put("selectedCategoryKey", it) }
        item.selectedCurrencyCode?.let { put("selectedCurrencyCode", it) }
        item.selectedTag?.let { put("selectedTag", it) }
        item.selectedPaymentRail?.let { put("selectedPaymentRail", it) }
        item.minAmountPaise?.let { put("minAmountPaise", it) }
        item.maxAmountPaise?.let { put("maxAmountPaise", it) }
        if (item.createdAtEpochMillis > 0L) put("createdAtEpochMillis", item.createdAtEpochMillis)
        if (item.updatedAtEpochMillis > 0L) put("updatedAtEpochMillis", item.updatedAtEpochMillis)
    }

private fun parseSavedPresetObject(obj: JsonObject): PassbookSavedFilterPresetWireRecord? {
    val id = obj.optPresetString("id")
    val name = obj.optPresetString("name")
    if (id.isEmpty() || name.isEmpty()) return null
    val createdAt = obj.optPresetLong("createdAtEpochMillis") ?: 0L
    val updatedAt = obj.optPresetLong("updatedAtEpochMillis") ?: createdAt
    return PassbookSavedFilterPresetWireRecord(
        id = id,
        name = name,
        searchQuery = obj.optPresetString("searchQuery"),
        directionFilter = obj.optPresetString("directionFilter").ifEmpty { "ALL" },
        reconciliationFilter = obj.optPresetString("reconciliationFilter").ifEmpty { "ALL" },
        selectedAccountId = obj.optPresetString("selectedAccountId").takeIf { it.isNotEmpty() },
        selectedCategoryKey = obj.optPresetString("selectedCategoryKey").takeIf { it.isNotEmpty() },
        selectedCurrencyCode = obj.optPresetString("selectedCurrencyCode").takeIf { it.isNotEmpty() },
        selectedTag = obj.optPresetString("selectedTag").takeIf { it.isNotEmpty() },
        selectedPaymentRail = obj.optPresetString("selectedPaymentRail").takeIf { it.isNotEmpty() },
        minAmountPaise = obj.optPresetLong("minAmountPaise"),
        maxAmountPaise = obj.optPresetLong("maxAmountPaise"),
        createdAtEpochMillis = createdAt,
        updatedAtEpochMillis = updatedAt,
    )
}

private fun parseSavedPresetJsonArray(rawJson: String?): JsonArray? {
    val trimmed = rawJson?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return try {
        savedPresetJson.parseToJsonElement(trimmed) as? JsonArray
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun JsonObject.optPresetString(key: String): String {
    val element: JsonElement? = this[key]
    if (element == null || element is JsonNull) return ""
    return (element as? JsonPrimitive)?.content?.trim().orEmpty()
}

private fun JsonObject.optPresetLong(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.longOrNull
        ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
}
