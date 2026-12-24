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
)

/**
 * Dedicated versioned JSON codec for custom Passbook expense categories and exact
 * `merchantNormalized` category rules persisted in encrypted SQLCipher `app_metadata`.
 */
internal object PassbookCustomCategoryCodec {
    internal const val SCHEMA_VERSION: Int = 1
    internal const val METADATA_KEY_CUSTOM_CATEGORIES: String = "passbook_custom_categories_json"
    internal const val METADATA_KEY_MERCHANT_CATEGORY_RULES: String = "passbook_merchant_category_rules_json"

    suspend fun readSnapshot(appMetadataDao: AppMetadataDao): PersistedPassbookCustomCategoryMetadata {
        val categories =
            decodeCustomCategories(
                appMetadataDao.getByKey(METADATA_KEY_CUSTOM_CATEGORIES)?.metadataValue,
            )
        val validCustomIds = categories.mapTo(HashSet(categories.size)) { it.id }
        val rules =
            decodeMerchantRules(
                rawJson = appMetadataDao.getByKey(METADATA_KEY_MERCHANT_CATEGORY_RULES)?.metadataValue,
                validCustomCategoryIds = validCustomIds,
            )
        return PersistedPassbookCustomCategoryMetadata(
            customCategories = categories,
            merchantRules = rules,
        )
    }

    fun decodeSnapshot(entities: List<AppMetadataEntity>): PersistedPassbookCustomCategoryMetadata {
        val valuesByKey = entities.associate { it.metadataKey to it.metadataValue }
        val categories =
            decodeCustomCategories(
                valuesByKey[METADATA_KEY_CUSTOM_CATEGORIES],
            )
        val validCustomIds = categories.mapTo(HashSet(categories.size)) { it.id }
        val rules =
            decodeMerchantRules(
                rawJson = valuesByKey[METADATA_KEY_MERCHANT_CATEGORY_RULES],
                validCustomCategoryIds = validCustomIds,
            )
        return PersistedPassbookCustomCategoryMetadata(
            customCategories = categories,
            merchantRules = rules,
        )
    }

    suspend fun writeSnapshot(
        appMetadataDao: AppMetadataDao,
        customCategories: List<PassbookCustomCategory>,
        merchantRules: Map<String, PassbookCategoryKey>,
        nowMillis: Long,
    ) {
        val existingCategories = appMetadataDao.getByKey(METADATA_KEY_CUSTOM_CATEGORIES)
        val existingRules = appMetadataDao.getByKey(METADATA_KEY_MERCHANT_CATEGORY_RULES)
        appMetadataDao.upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = METADATA_KEY_CUSTOM_CATEGORIES,
                    metadataValue = encodeCustomCategories(customCategories),
                    createdAtEpochMillis = existingCategories?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                AppMetadataEntity(
                    metadataKey = METADATA_KEY_MERCHANT_CATEGORY_RULES,
                    metadataValue = encodeMerchantRules(merchantRules),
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

    fun encodeMerchantRules(rules: Map<String, PassbookCategoryKey>): String {
        val rulesObj = JSONObject()
        rules.entries
            .asSequence()
            .mapNotNull { (merchant, key) ->
                val normalizedMerchant = normalizeMerchantRuleKey(merchant)
                val normalizedKey = PassbookCategoryKey.fromPersistedOrNull(key.rawKey)
                if (normalizedMerchant.isEmpty() || normalizedKey == null) {
                    null
                } else {
                    normalizedMerchant to normalizedKey.rawKey
                }
            }.sortedBy { it.first }
            .take(MAX_MERCHANT_CATEGORY_RULES)
            .forEach { (merchant, rawKey) ->
                rulesObj.put(merchant, rawKey)
            }
        return JSONObject()
            .put("version", SCHEMA_VERSION)
            .put("rules", rulesObj)
            .toString()
    }

    fun decodeMerchantRules(
        rawJson: String?,
        validCustomCategoryIds: Set<String>? = null,
    ): Map<String, PassbookCategoryKey> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val root = JSONObject(raw)
            val rulesObj = root.optJSONObject("rules") ?: return emptyMap()
            val result = LinkedHashMap<String, PassbookCategoryKey>()
            val keys = rulesObj.keys()
            while (keys.hasNext() && result.size < MAX_MERCHANT_CATEGORY_RULES) {
                val rawMerchant = keys.next()
                val normalizedMerchant = normalizeMerchantRuleKey(rawMerchant)
                val parsedKey = PassbookCategoryKey.fromPersistedOrNull(rulesObj.optString(rawMerchant))
                if (normalizedMerchant.isEmpty() || parsedKey == null) continue
                val customId = parsedKey.customIdOrNull
                if (customId != null && validCustomCategoryIds != null && customId !in validCustomCategoryIds) {
                    continue
                }
                result[normalizedMerchant] = parsedKey
            }
            result
        } catch (_: JSONException) {
            emptyMap()
        }
    }
}
