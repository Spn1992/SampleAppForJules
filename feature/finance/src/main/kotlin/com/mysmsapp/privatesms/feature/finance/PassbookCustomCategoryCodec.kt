package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

internal data class PersistedPassbookCustomCategoryMetadata(
    val customCategories: List<PassbookCustomCategory>,
    val merchantRules: Map<String, PassbookCategoryKey>,
    val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val merchantRuleLabels: Map<String, String> = emptyMap(),
    val needsExactRuleMigration: Boolean = false,
)

/**
 * Dedicated versioned JSON codec for custom Passbook expense categories, exact
 * `merchantNormalized` category rules, and `CONTAINS` pattern rules persisted in encrypted
 * SQLCipher `app_metadata`.
 */
@Suppress("TooManyFunctions")
internal object PassbookCustomCategoryCodec {
    internal const val SCHEMA_VERSION: Int = 1
    internal const val METADATA_KEY_CUSTOM_CATEGORIES: String = "passbook_custom_categories_json"
    internal const val METADATA_KEY_MERCHANT_CATEGORY_RULES: String = "passbook_merchant_category_rules_json"
    internal val ALL_METADATA_KEYS: List<String> =
        listOf(
            METADATA_KEY_CUSTOM_CATEGORIES,
            METADATA_KEY_MERCHANT_CATEGORY_RULES,
        )

    suspend fun readSnapshot(appMetadataDao: AppMetadataDao): PersistedPassbookCustomCategoryMetadata =
        decodeSnapshot(appMetadataDao.getByKeys(ALL_METADATA_KEYS))

    fun decodeSnapshot(entities: List<AppMetadataEntity>): PersistedPassbookCustomCategoryMetadata =
        decodeFromValues(entities.associate { it.metadataKey to it.metadataValue })

    fun decodeFromValues(valuesByKey: Map<String, String>): PersistedPassbookCustomCategoryMetadata {
        val categories =
            decodeCustomCategories(
                valuesByKey[METADATA_KEY_CUSTOM_CATEGORIES],
            )
        val validCustomIds = categories.mapTo(HashSet(categories.size)) { it.id }
        val rulesJson = valuesByKey[METADATA_KEY_MERCHANT_CATEGORY_RULES]
        val decodedExact =
            decodeExactMerchantRulesWithMetadata(
                rawJson = rulesJson,
                validCustomCategoryIds = validCustomIds,
            )
        val remainingCapacity = (MAX_MERCHANT_CATEGORY_RULES - decodedExact.rules.size).coerceAtLeast(0)
        val patternRules =
            decodeMerchantPatternRules(
                rawJson = rulesJson,
                validCustomCategoryIds = validCustomIds,
                maxCount = remainingCapacity,
            )
        return PersistedPassbookCustomCategoryMetadata(
            customCategories = categories,
            merchantRules = decodedExact.rules,
            merchantPatternRules = patternRules,
            merchantRuleLabels = decodedExact.labels,
            needsExactRuleMigration = decodedExact.needsMigration,
        )
    }

    suspend fun writeSnapshot(
        appMetadataDao: AppMetadataDao,
        customCategories: List<PassbookCustomCategory>,
        merchantRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        writeSnapshot(
            appMetadataDao = appMetadataDao,
            snapshot =
                PersistedPassbookCustomCategoryMetadata(
                    customCategories = customCategories,
                    merchantRules = merchantRules,
                    merchantPatternRules = merchantPatternRules,
                ),
            nowMillis = nowMillis,
        )
    }

    suspend fun writeSnapshot(
        appMetadataDao: AppMetadataDao,
        snapshot: PersistedPassbookCustomCategoryMetadata,
        nowMillis: Long,
    ) {
        val existingCategories = appMetadataDao.getByKey(METADATA_KEY_CUSTOM_CATEGORIES)
        val existingRules = appMetadataDao.getByKey(METADATA_KEY_MERCHANT_CATEGORY_RULES)
        appMetadataDao.upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = METADATA_KEY_CUSTOM_CATEGORIES,
                    metadataValue = encodeCustomCategories(snapshot.customCategories),
                    createdAtEpochMillis = existingCategories?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                AppMetadataEntity(
                    metadataKey = METADATA_KEY_MERCHANT_CATEGORY_RULES,
                    metadataValue =
                        encodeMerchantRules(
                            rules = snapshot.merchantRules,
                            patternRules = snapshot.merchantPatternRules,
                            ruleLabels = snapshot.merchantRuleLabels,
                        ),
                    createdAtEpochMillis = existingRules?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            ),
        )
    }

    suspend fun clearSnapshot(appMetadataDao: AppMetadataDao) {
        appMetadataDao.deleteByKey(METADATA_KEY_CUSTOM_CATEGORIES)
        appMetadataDao.deleteByKey(METADATA_KEY_MERCHANT_CATEGORY_RULES)
    }

    fun encodeCustomCategories(categories: List<PassbookCustomCategory>): String {
        val items = JSONArray()
        categories.take(MAX_CUSTOM_CATEGORIES).forEach { category ->
            val id = category.id.trim()
            val label = normalizeCustomCategoryLabel(category.label)
            if (id.isEmpty() || label.isEmpty()) return@forEach
            items.put(
                JSONObject()
                    .put("id", id)
                    .put("label", label)
                    .put("createdAtEpochMillis", category.createdAtEpochMillis)
                    .put("updatedAtEpochMillis", category.updatedAtEpochMillis),
            )
        }
        return JSONObject()
            .put("version", SCHEMA_VERSION)
            .put("categories", items)
            .toString()
    }

    @Suppress("CyclomaticComplexMethod")
    fun decodeCustomCategories(rawJson: String?): List<PassbookCustomCategory> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val root = JSONObject(raw)
            val array = root.optJSONArray("categories") ?: return emptyList()
            val seenIds = HashSet<String>()
            val seenLabels = HashSet<String>()
            buildList {
                for (i in 0 until array.length()) {
                    if (size >= MAX_CUSTOM_CATEGORIES) break
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val label = normalizeCustomCategoryLabel(obj.optString("label"))
                    if (id.isEmpty() || label.isEmpty()) continue
                    val labelLower = label.lowercase(Locale.ROOT)
                    if (!seenIds.add(id) || !seenLabels.add(labelLower)) continue
                    val createdAt = obj.optLong("createdAtEpochMillis", 0L)
                    val updatedAt = obj.optLong("updatedAtEpochMillis", createdAt)
                    add(
                        PassbookCustomCategory(
                            id = id,
                            label = label,
                            createdAtEpochMillis = createdAt,
                            updatedAtEpochMillis = updatedAt,
                        ),
                    )
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun encodeMerchantRules(
        rules: Map<String, PassbookCategoryKey>,
        patternRules: List<PassbookMerchantPatternRule> = emptyList(),
        ruleLabels: Map<String, String> = emptyMap(),
    ): String {
        val rulesObj = JSONObject()
        val encodedExactKeys = LinkedHashSet<String>()
        rules.entries
            .asSequence()
            .mapNotNull { (merchant, key) ->
                val canonicalMerchant = normalizeExactMerchantRuleKey(merchant)
                val normalizedKey = PassbookCategoryKey.fromPersistedOrNull(key.rawKey)
                if (canonicalMerchant.isEmpty() || normalizedKey == null) {
                    null
                } else {
                    canonicalMerchant to normalizedKey.rawKey
                }
            }.sortedBy { it.first }
            .take(MAX_MERCHANT_CATEGORY_RULES)
            .forEach { (merchant, rawKey) ->
                rulesObj.put(merchant, rawKey)
                encodedExactKeys.add(merchant)
            }
        val root =
            JSONObject()
                .put("version", SCHEMA_VERSION)
                .put("rules", rulesObj)
        val labelsObj = encodeRuleLabelsObject(ruleLabels, encodedExactKeys)
        if (labelsObj.length() > 0) {
            root.put("ruleLabels", labelsObj)
        }
        val remainingCapacity = (MAX_MERCHANT_CATEGORY_RULES - encodedExactKeys.size).coerceAtLeast(0)
        if (remainingCapacity > 0 && patternRules.isNotEmpty()) {
            val patternArray = encodePatternRulesArray(patternRules, remainingCapacity)
            if (patternArray.length() > 0) {
                root.put("patternRules", patternArray)
            }
        }
        return root.toString()
    }

    private fun encodeRuleLabelsObject(
        ruleLabels: Map<String, String>,
        validExactKeys: Set<String>,
    ): JSONObject {
        val labelsObj = JSONObject()
        if (ruleLabels.isEmpty() || validExactKeys.isEmpty()) return labelsObj
        ruleLabels.entries
            .asSequence()
            .mapNotNull { (rawKey, rawLabel) ->
                val canonicalKey = normalizeExactMerchantRuleKey(rawKey)
                val cleanLabel = normalizeMerchantRuleDisplayLabel(rawLabel)
                if (canonicalKey.isEmpty() || canonicalKey !in validExactKeys || cleanLabel.isEmpty()) {
                    null
                } else {
                    canonicalKey to cleanLabel
                }
            }.sortedBy { it.first }
            .forEach { (canonicalKey, cleanLabel) ->
                labelsObj.put(canonicalKey, cleanLabel)
            }
        return labelsObj
    }

    private fun encodePatternRulesArray(
        patternRules: List<PassbookMerchantPatternRule>,
        maxCount: Int,
    ): JSONArray {
        val deduped = LinkedHashMap<String, PassbookMerchantPatternRule>()
        for (rule in patternRules) {
            if (rule.matchMode != PassbookMerchantRuleMatchMode.CONTAINS) continue
            val normalizedPattern = normalizeMerchantRuleKey(rule.pattern)
            val normalizedKey = PassbookCategoryKey.fromPersistedOrNull(rule.categoryKey.rawKey)
            if (normalizedPattern.isEmpty() || normalizedKey == null) continue
            deduped[normalizedPattern] =
                PassbookMerchantPatternRule(
                    pattern = normalizedPattern,
                    categoryKey = normalizedKey,
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                )
        }
        val array = JSONArray()
        deduped.values
            .sortedBy { it.pattern }
            .take(maxCount)
            .forEach { rule ->
                array.put(
                    JSONObject()
                        .put("pattern", rule.pattern)
                        .put("matchMode", rule.matchMode.name)
                        .put("categoryKey", rule.categoryKey.rawKey),
                )
            }
        return array
    }

    fun decodeMerchantRules(
        rawJson: String?,
        validCustomCategoryIds: Set<String>? = null,
    ): Map<String, PassbookCategoryKey> =
        decodeExactMerchantRulesWithMetadata(
            rawJson = rawJson,
            validCustomCategoryIds = validCustomCategoryIds,
        ).rules

    fun decodeMerchantRuleLabels(
        rawJson: String?,
        validCustomCategoryIds: Set<String>? = null,
    ): Map<String, String> =
        decodeExactMerchantRulesWithMetadata(
            rawJson = rawJson,
            validCustomCategoryIds = validCustomCategoryIds,
        ).labels

    private data class DecodedExactMerchantRules(
        val rules: Map<String, PassbookCategoryKey> = emptyMap(),
        val labels: Map<String, String> = emptyMap(),
        val needsMigration: Boolean = false,
    )

    private fun decodeExactMerchantRulesWithMetadata(
        rawJson: String?,
        validCustomCategoryIds: Set<String>? = null,
    ): DecodedExactMerchantRules {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return DecodedExactMerchantRules()
        val root =
            try {
                JSONObject(raw)
            } catch (_: JSONException) {
                return DecodedExactMerchantRules()
            }
        val rulesObj = root.optJSONObject("rules") ?: return DecodedExactMerchantRules()
        return decodeExactRulesFromObject(root, rulesObj, validCustomCategoryIds)
    }

    private fun decodeExactRulesFromObject(
        root: JSONObject,
        rulesObj: JSONObject,
        validCustomCategoryIds: Set<String>?,
    ): DecodedExactMerchantRules {
        val orderedKeys = orderedRuleKeysForDecode(rulesObj)
        val result = LinkedHashMap<String, PassbookCategoryKey>()
        val migratedLabels = LinkedHashMap<String, String>()
        var needsMigration = false
        for (rawMerchant in orderedKeys) {
            if (result.size >= MAX_MERCHANT_CATEGORY_RULES) break
            val entry =
                decodeSingleExactRuleEntry(
                    rawMerchant = rawMerchant,
                    rawCategoryKey = rulesObj.optString(rawMerchant),
                    validCustomCategoryIds = validCustomCategoryIds,
                ) ?: continue
            if (entry.wasMigrated) {
                needsMigration = true
                entry.migratedLabel?.let { migratedLabels[entry.canonicalKey] = it }
            }
            result[entry.canonicalKey] = entry.categoryKey
        }
        val labels = parseStoredRuleLabels(root.optJSONObject("ruleLabels"), result.keys, migratedLabels)
        return DecodedExactMerchantRules(
            rules = result,
            labels = labels,
            needsMigration = needsMigration,
        )
    }

    private data class DecodedExactRuleEntry(
        val canonicalKey: String,
        val categoryKey: PassbookCategoryKey,
        val wasMigrated: Boolean,
        val migratedLabel: String?,
    )

    private fun orderedRuleKeysForDecode(rulesObj: JSONObject): List<String> =
        buildList {
            val keys = rulesObj.keys()
            while (keys.hasNext()) {
                add(keys.next())
            }
        }.sortedWith(
            compareBy<String>(
                { it == normalizeExactMerchantRuleKey(it) },
                { it },
            ),
        )

    private fun decodeSingleExactRuleEntry(
        rawMerchant: String,
        rawCategoryKey: String,
        validCustomCategoryIds: Set<String>?,
    ): DecodedExactRuleEntry? {
        val canonicalMerchant = normalizeExactMerchantRuleKey(rawMerchant)
        val parsedKey = PassbookCategoryKey.fromPersistedOrNull(rawCategoryKey)
        if (canonicalMerchant.isEmpty() || parsedKey == null) return null
        val customId = parsedKey.customIdOrNull
        if (customId != null && validCustomCategoryIds != null && customId !in validCustomCategoryIds) {
            return null
        }
        val wasMigrated = rawMerchant != canonicalMerchant
        val migratedLabel =
            if (wasMigrated) {
                normalizeMerchantRuleDisplayLabel(rawMerchant).takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return DecodedExactRuleEntry(
            canonicalKey = canonicalMerchant,
            categoryKey = parsedKey,
            wasMigrated = wasMigrated,
            migratedLabel = migratedLabel,
        )
    }

    private fun parseStoredRuleLabels(
        labelsObj: JSONObject?,
        validExactKeys: Set<String>,
        fallbackLabels: Map<String, String>,
    ): Map<String, String> {
        if (validExactKeys.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        fallbackLabels.forEach { (key, label) ->
            if (key in validExactKeys && label.isNotEmpty()) {
                result[key] = label
            }
        }
        if (labelsObj != null) {
            val keys = labelsObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val canonicalKey = normalizeExactMerchantRuleKey(rawKey)
                val cleanLabel = normalizeMerchantRuleDisplayLabel(labelsObj.optString(rawKey))
                if (canonicalKey in validExactKeys && cleanLabel.isNotEmpty()) {
                    result[canonicalKey] = cleanLabel
                }
            }
        }
        return result
    }

    fun decodeMerchantPatternRules(
        rawJson: String?,
        validCustomCategoryIds: Set<String>? = null,
        maxCount: Int = MAX_MERCHANT_CATEGORY_RULES,
    ): List<PassbookMerchantPatternRule> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank() || maxCount <= 0) return emptyList()
        return try {
            val root = JSONObject(raw)
            val array = root.optJSONArray("patternRules") ?: return emptyList()
            val deduped = LinkedHashMap<String, PassbookMerchantPatternRule>()
            for (i in 0 until array.length()) {
                if (deduped.size >= maxCount) break
                val parsed = parsePatternRuleObject(array.optJSONObject(i), validCustomCategoryIds) ?: continue
                deduped[parsed.pattern] = parsed
            }
            deduped.values.toList()
        } catch (_: JSONException) {
            emptyList()
        }
    }

    private fun parsePatternRuleObject(
        obj: JSONObject?,
        validCustomCategoryIds: Set<String>?,
    ): PassbookMerchantPatternRule? {
        if (obj == null) return null
        val normalizedPattern = normalizeMerchantRuleKey(obj.optString("pattern"))
        val parsedKey = PassbookCategoryKey.fromPersistedOrNull(obj.optString("categoryKey"))
        if (normalizedPattern.isEmpty() || parsedKey == null) return null
        val customId = parsedKey.customIdOrNull
        if (customId != null && validCustomCategoryIds != null && customId !in validCustomCategoryIds) {
            return null
        }
        val rawMode = obj.optString("matchMode", PassbookMerchantRuleMatchMode.CONTAINS.name).trim()
        if (!rawMode.equals(PassbookMerchantRuleMatchMode.CONTAINS.name, ignoreCase = true)) {
            return null
        }
        return PassbookMerchantPatternRule(
            pattern = normalizedPattern,
            categoryKey = parsedKey,
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
        )
    }
}
