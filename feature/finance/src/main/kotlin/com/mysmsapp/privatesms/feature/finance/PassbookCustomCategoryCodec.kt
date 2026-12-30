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
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    val customGroups: List<PassbookCategoryGroup> = emptyList(),
)

internal data class DecodedCustomCategoriesAndGroups(
    val categories: List<PassbookCustomCategory> = emptyList(),
    val groups: List<PassbookCategoryGroup> = emptyList(),
)

/**
 * Dedicated versioned JSON codec for custom Passbook expense categories, custom parent category
 * groups, exact `merchantNormalized` rules (category, rename, tags, spend exclusion), and
 * `CONTAINS` pattern rules persisted in encrypted SQLCipher `app_metadata`.
 */
@Suppress("TooManyFunctions", "LargeClass")
internal object PassbookCustomCategoryCodec {
    internal const val SCHEMA_VERSION: Int = 2
    private const val LEGACY_MERCHANT_RULES_SCHEMA_VERSION: Int = 1
    internal const val MERCHANT_RULES_SCHEMA_VERSION: Int = 2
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
        val decodedCategoriesAndGroups =
            decodeCustomCategoriesWithGroups(
                valuesByKey[METADATA_KEY_CUSTOM_CATEGORIES],
            )
        val categories = decodedCategoriesAndGroups.categories
        val validCustomIds = categories.mapTo(HashSet(categories.size)) { it.id }
        val rulesJson = valuesByKey[METADATA_KEY_MERCHANT_CATEGORY_RULES]
        val decodedExact =
            decodeExactMerchantRulesWithMetadata(
                rawJson = rulesJson,
                validCustomCategoryIds = validCustomIds,
            )
        val remainingCapacity = (MAX_MERCHANT_CATEGORY_RULES - decodedExact.totalExactRuleCount).coerceAtLeast(0)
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
            exactMerchantRuleActions = decodedExact.exactActions,
            customGroups = decodedCategoriesAndGroups.groups,
        )
    }

    @Suppress("LongParameterList")
    suspend fun writeSnapshot(
        appMetadataDao: AppMetadataDao,
        customCategories: List<PassbookCustomCategory>,
        merchantRules: Map<String, PassbookCategoryKey>,
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
        customGroups: List<PassbookCategoryGroup> = emptyList(),
    ) {
        writeSnapshot(
            appMetadataDao = appMetadataDao,
            snapshot =
                PersistedPassbookCustomCategoryMetadata(
                    customCategories = customCategories,
                    merchantRules = merchantRules,
                    merchantPatternRules = merchantPatternRules,
                    customGroups = customGroups,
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
                    metadataValue =
                        encodeCustomCategories(
                            categories = snapshot.customCategories,
                            groups = snapshot.customGroups,
                        ),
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
                            exactRuleActions = snapshot.exactMerchantRuleActions,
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

    fun encodeCustomCategories(
        categories: List<PassbookCustomCategory>,
        groups: List<PassbookCategoryGroup> = emptyList(),
    ): String {
        val groupItems = JSONArray()
        val encodedGroupIds = LinkedHashSet<String>(PassbookDefaultCategoryGroups.BUILT_IN_IDS)
        groups
            .asSequence()
            .filter { !it.isBuiltIn && !PassbookDefaultCategoryGroups.isBuiltInId(it.id) }
            .take(MAX_CUSTOM_CATEGORY_GROUPS)
            .forEachIndexed { index, group ->
                val id = normalizeCategoryGroupId(group.id).orEmpty()
                val label = normalizeCategoryGroupLabel(group.label)
                if (id.isEmpty() || label.isEmpty() || !encodedGroupIds.add(id)) return@forEachIndexed
                groupItems.put(
                    JSONObject()
                        .put("id", id)
                        .put("label", label)
                        .put("iconKey", group.effectiveIconKey)
                        .put("colorToken", group.effectiveColorToken)
                        .put("sortOrder", group.sortOrder.coerceAtLeast(0))
                        .put("createdAtEpochMillis", group.createdAtEpochMillis)
                        .put("updatedAtEpochMillis", group.updatedAtEpochMillis),
                )
            }
        val items = JSONArray()
        categories.take(MAX_CUSTOM_CATEGORIES).forEachIndexed { index, category ->
            val id = category.id.trim()
            val label = normalizeCustomCategoryLabel(category.label)
            if (id.isEmpty() || label.isEmpty()) return@forEachIndexed
            val resolvedGroupId =
                category.effectiveGroupId.takeIf { it in encodedGroupIds }
                    ?: PassbookDefaultCategoryGroups.OTHER_ID
            items.put(
                JSONObject()
                    .put("id", id)
                    .put("label", label)
                    .put("groupId", resolvedGroupId)
                    .put("iconKey", category.effectiveIconKey)
                    .put("colorToken", category.effectiveColorToken)
                    .put("sortOrder", if (category.sortOrder >= 0) category.sortOrder else index)
                    .put("createdAtEpochMillis", category.createdAtEpochMillis)
                    .put("updatedAtEpochMillis", category.updatedAtEpochMillis),
            )
        }
        return JSONObject()
            .put("version", SCHEMA_VERSION)
            .put("groups", groupItems)
            .put("categories", items)
            .toString()
    }

    fun decodeCustomCategories(rawJson: String?): List<PassbookCustomCategory> = decodeCustomCategoriesWithGroups(rawJson).categories

    @Suppress("CyclomaticComplexMethod")
    fun decodeCustomCategoriesWithGroups(rawJson: String?): DecodedCustomCategoriesAndGroups {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return DecodedCustomCategoriesAndGroups()
        return try {
            val root = JSONObject(raw)
            val groups = decodeCustomGroupsArray(root.optJSONArray("groups"))
            val validGroupIds = HashSet<String>(PassbookDefaultCategoryGroups.BUILT_IN_IDS)
            groups.forEach { validGroupIds.add(it.id) }
            val categories = decodeCustomCategoriesArray(root.optJSONArray("categories"), validGroupIds)
            DecodedCustomCategoriesAndGroups(
                categories = categories,
                groups = groups,
            )
        } catch (_: JSONException) {
            DecodedCustomCategoriesAndGroups()
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun decodeCustomGroupsArray(array: JSONArray?): List<PassbookCategoryGroup> {
        if (array == null || array.length() == 0) return emptyList()
        val seenIds = HashSet<String>(PassbookDefaultCategoryGroups.BUILT_IN_IDS)
        val seenLabels =
            PassbookDefaultCategoryGroups.ALL.mapTo(HashSet()) { it.label.lowercase(Locale.ROOT) }
        return buildList {
            for (i in 0 until array.length()) {
                if (size >= MAX_CUSTOM_CATEGORY_GROUPS) break
                val obj = array.optJSONObject(i) ?: continue
                val id = normalizeCategoryGroupId(obj.optString("id")).orEmpty()
                val label = normalizeCategoryGroupLabel(obj.optString("label"))
                if (id.isEmpty() || label.isEmpty()) continue
                val labelLower = label.lowercase(Locale.ROOT)
                if (!seenIds.add(id) || !seenLabels.add(labelLower)) continue
                val iconKey = normalizeCategoryVisualToken(obj.optString("iconKey")) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY
                val colorToken =
                    normalizeCategoryVisualToken(obj.optString("colorToken")) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN
                val sortOrder =
                    if (obj.has("sortOrder")) obj.optInt("sortOrder", size) else size
                val createdAt = obj.optLong("createdAtEpochMillis", 0L)
                val updatedAt = obj.optLong("updatedAtEpochMillis", createdAt)
                add(
                    PassbookCategoryGroup(
                        id = id,
                        label = label,
                        iconKey = iconKey,
                        colorToken = colorToken,
                        sortOrder = sortOrder.coerceAtLeast(0),
                        isBuiltIn = false,
                        createdAtEpochMillis = createdAt,
                        updatedAtEpochMillis = updatedAt,
                    ),
                )
            }
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun decodeCustomCategoriesArray(
        array: JSONArray?,
        validGroupIds: Set<String>,
    ): List<PassbookCustomCategory> {
        if (array == null || array.length() == 0) return emptyList()
        val seenIds = HashSet<String>()
        val seenLabels = HashSet<String>()
        return buildList {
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
                val parsedGroupId = normalizeCategoryGroupId(obj.optString("groupId"))
                val resolvedGroupId =
                    if (parsedGroupId != null && parsedGroupId in validGroupIds) {
                        parsedGroupId
                    } else {
                        PassbookDefaultCategoryGroups.OTHER_ID
                    }
                val iconKey =
                    normalizeCategoryVisualToken(obj.optString("iconKey")) ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY
                val colorToken =
                    normalizeCategoryVisualToken(obj.optString("colorToken")) ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN
                val sortOrder =
                    if (obj.has("sortOrder")) obj.optInt("sortOrder", size) else size
                add(
                    PassbookCustomCategory(
                        id = id,
                        label = label,
                        createdAtEpochMillis = createdAt,
                        updatedAtEpochMillis = updatedAt,
                        groupId = resolvedGroupId,
                        iconKey = iconKey,
                        colorToken = colorToken,
                        sortOrder = sortOrder.coerceAtLeast(0),
                    ),
                )
            }
        }
    }

    fun encodeMerchantRules(
        rules: Map<String, PassbookCategoryKey>,
        patternRules: List<PassbookMerchantPatternRule> = emptyList(),
        ruleLabels: Map<String, String> = emptyMap(),
        exactRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    ): String {
        val mergedExactActions = mergeExactActionsForEncode(rules, exactRuleActions)
        val rulesObj = JSONObject()
        val exactActionsObj = JSONObject()
        val encodedExactKeys = LinkedHashSet<String>()
        mergedExactActions.entries
            .asSequence()
            .sortedBy { it.key }
            .take(MAX_MERCHANT_CATEGORY_RULES)
            .forEach { (merchant, actions) ->
                encodedExactKeys.add(merchant)
                actions.effectiveCategoryKey?.let { catKey ->
                    rulesObj.put(merchant, catKey.rawKey)
                }
                if (!actions.isCategoryOnly) {
                    exactActionsObj.put(merchant, encodeRuleActionsObject(actions))
                }
            }
        val remainingCapacity = (MAX_MERCHANT_CATEGORY_RULES - encodedExactKeys.size).coerceAtLeast(0)
        val patternArray =
            if (remainingCapacity > 0 && patternRules.isNotEmpty()) {
                encodePatternRulesArray(patternRules, remainingCapacity)
            } else {
                JSONArray()
            }
        val hasMultiActionPayload =
            exactActionsObj.length() > 0 ||
                patternRules.any { !it.actions.isCategoryOnly && it.hasAnyAction }
        val root =
            JSONObject()
                .put(
                    "version",
                    if (hasMultiActionPayload) MERCHANT_RULES_SCHEMA_VERSION else LEGACY_MERCHANT_RULES_SCHEMA_VERSION,
                ).put("rules", rulesObj)
        if (exactActionsObj.length() > 0) {
            root.put("exactRuleActions", exactActionsObj)
        }
        val labelsObj = encodeRuleLabelsObject(ruleLabels, encodedExactKeys)
        if (labelsObj.length() > 0) {
            root.put("ruleLabels", labelsObj)
        }
        if (patternArray.length() > 0) {
            root.put("patternRules", patternArray)
        }
        return root.toString()
    }

    private fun mergeExactActionsForEncode(
        rules: Map<String, PassbookCategoryKey>,
        exactRuleActions: Map<String, PassbookMerchantRuleActions>,
    ): LinkedHashMap<String, PassbookMerchantRuleActions> {
        val merged = LinkedHashMap<String, PassbookMerchantRuleActions>()
        for ((merchant, key) in rules) {
            val canonicalMerchant = normalizeExactMerchantRuleKey(merchant)
            val normalizedKey = PassbookCategoryKey.fromPersistedOrNull(key.rawKey)
            if (canonicalMerchant.isNotEmpty() && normalizedKey != null) {
                merged[canonicalMerchant] = PassbookMerchantRuleActions(categoryKey = normalizedKey)
            }
        }
        for ((merchant, rawActions) in exactRuleActions) {
            val canonicalMerchant = normalizeExactMerchantRuleKey(merchant)
            if (canonicalMerchant.isEmpty()) continue
            val existing = merged[canonicalMerchant]
            val parsedCategory =
                rawActions.effectiveCategoryKey?.let { PassbookCategoryKey.fromPersistedOrNull(it.rawKey) }
                    ?: existing?.effectiveCategoryKey
            val normalized =
                PassbookMerchantRuleActions(
                    categoryKey = parsedCategory,
                    renameMerchantTo = rawActions.normalizedRenameMerchantTo,
                    tagsToAdd = rawActions.normalizedTagsToAdd,
                    excludeFromSpend = rawActions.excludeFromSpend,
                )
            if (normalized.hasAnyAction) {
                merged[canonicalMerchant] = normalized
            }
        }
        return merged
    }

    private fun encodeRuleActionsObject(actions: PassbookMerchantRuleActions): JSONObject {
        val obj = JSONObject()
        actions.effectiveCategoryKey?.let { obj.put("categoryKey", it.rawKey) }
        actions.normalizedRenameMerchantTo?.let { obj.put("renameMerchantTo", it) }
        val tags = actions.normalizedTagsToAdd
        if (tags.isNotEmpty()) {
            val tagsArray = JSONArray()
            tags.forEach(tagsArray::put)
            obj.put("tagsToAdd", tagsArray)
        }
        if (actions.excludeFromSpend) {
            obj.put("excludeFromSpend", true)
        }
        return obj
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

    @Suppress("CyclomaticComplexMethod")
    private fun encodePatternRulesArray(
        patternRules: List<PassbookMerchantPatternRule>,
        maxCount: Int,
    ): JSONArray {
        val deduped = LinkedHashMap<String, PassbookMerchantPatternRule>()
        for (rule in patternRules) {
            if (rule.matchMode != PassbookMerchantRuleMatchMode.CONTAINS) continue
            val normalizedPattern = normalizeMerchantRuleKey(rule.pattern)
            if (normalizedPattern.isEmpty()) continue
            val normalizedKey =
                rule.effectiveCategoryKey?.let { PassbookCategoryKey.fromPersistedOrNull(it.rawKey) }
                    ?: PassbookCategoryKey.KEEP_CURRENT
            val normalizedRename = normalizeMerchantRenameTarget(rule.renameMerchantTo)
            val normalizedTags = normalizeMerchantRuleTags(rule.tagsToAdd)
            val normalizedRule =
                PassbookMerchantPatternRule(
                    pattern = normalizedPattern,
                    categoryKey = normalizedKey,
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    renameMerchantTo = normalizedRename,
                    tagsToAdd = normalizedTags,
                    excludeFromSpend = rule.excludeFromSpend,
                )
            if (!normalizedRule.hasAnyAction) continue
            deduped[normalizedPattern] = normalizedRule
        }
        val array = JSONArray()
        deduped.values
            .sortedBy { it.pattern }
            .take(maxCount)
            .forEach { rule ->
                val obj =
                    JSONObject()
                        .put("pattern", rule.pattern)
                        .put("matchMode", rule.matchMode.name)
                rule.effectiveCategoryKey?.let { obj.put("categoryKey", it.rawKey) }
                rule.renameMerchantTo?.let { obj.put("renameMerchantTo", it) }
                if (rule.tagsToAdd.isNotEmpty()) {
                    val tagsArray = JSONArray()
                    rule.tagsToAdd.forEach(tagsArray::put)
                    obj.put("tagsToAdd", tagsArray)
                }
                if (rule.excludeFromSpend) {
                    obj.put("excludeFromSpend", true)
                }
                array.put(obj)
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

    private data class DecodedExactMerchantRules(
        val rules: Map<String, PassbookCategoryKey> = emptyMap(),
        val labels: Map<String, String> = emptyMap(),
        val needsMigration: Boolean = false,
        val exactActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    ) {
        val totalExactRuleCount: Int
            get() = (rules.keys + exactActions.keys).size
    }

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
        val rulesObj = root.optJSONObject("rules")
        val exactActionsObj = root.optJSONObject("exactRuleActions")
        if (rulesObj == null && exactActionsObj == null) return DecodedExactMerchantRules()
        return decodeExactRulesFromObject(root, rulesObj, exactActionsObj, validCustomCategoryIds)
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    private fun decodeExactRulesFromObject(
        root: JSONObject,
        rulesObj: JSONObject?,
        exactActionsObj: JSONObject?,
        validCustomCategoryIds: Set<String>?,
    ): DecodedExactMerchantRules {
        val result = LinkedHashMap<String, PassbookCategoryKey>()
        val exactActions = LinkedHashMap<String, PassbookMerchantRuleActions>()
        val migratedLabels = LinkedHashMap<String, String>()
        var needsMigration = false
        if (rulesObj != null) {
            val orderedKeys = orderedRuleKeysForDecode(rulesObj)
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
        }
        if (exactActionsObj != null) {
            val orderedActionKeys = orderedRuleKeysForDecode(exactActionsObj)
            for (rawMerchant in orderedActionKeys) {
                val canonicalKey = normalizeExactMerchantRuleKey(rawMerchant)
                if (canonicalKey.isEmpty()) continue
                val existingTotal = (result.keys + exactActions.keys).size
                if (canonicalKey !in result && canonicalKey !in exactActions && existingTotal >= MAX_MERCHANT_CATEGORY_RULES) {
                    break
                }
                val actionObj = exactActionsObj.optJSONObject(rawMerchant) ?: continue
                val parsed = parseRuleActionsObject(actionObj, validCustomCategoryIds) ?: continue
                val mergedCategory = parsed.effectiveCategoryKey ?: result[canonicalKey]
                val mergedActions = parsed.copy(categoryKey = mergedCategory).normalized()
                if (!mergedActions.hasAnyAction) continue
                exactActions[canonicalKey] = mergedActions
                if (mergedCategory != null) {
                    result[canonicalKey] = mergedCategory
                }
                if (rawMerchant != canonicalKey) {
                    needsMigration = true
                    normalizeMerchantRuleDisplayLabel(rawMerchant)
                        .takeIf { it.isNotEmpty() }
                        ?.let { migratedLabels[canonicalKey] = it }
                }
            }
        }
        val allValidExactKeys = result.keys + exactActions.keys
        val labels = parseStoredRuleLabels(root.optJSONObject("ruleLabels"), allValidExactKeys, migratedLabels)
        return DecodedExactMerchantRules(
            rules = result,
            labels = labels,
            needsMigration = needsMigration,
            exactActions = exactActions,
        )
    }

    private fun parseRuleActionsObject(
        obj: JSONObject,
        validCustomCategoryIds: Set<String>?,
    ): PassbookMerchantRuleActions? {
        val rawCategory = obj.optString("categoryKey", "")
        val parsedCategory =
            PassbookCategoryKey.fromPersistedOrNull(rawCategory)?.takeIf { key ->
                val customId = key.customIdOrNull
                customId == null || validCustomCategoryIds == null || customId in validCustomCategoryIds
            }
        val renameMerchantTo = normalizeMerchantRenameTarget(obj.optString("renameMerchantTo", ""))
        val tagsToAdd = parseTagsArray(obj.optJSONArray("tagsToAdd"))
        val excludeFromSpend = obj.optBoolean("excludeFromSpend", false)
        val actions =
            PassbookMerchantRuleActions(
                categoryKey = parsedCategory,
                renameMerchantTo = renameMerchantTo,
                tagsToAdd = tagsToAdd,
                excludeFromSpend = excludeFromSpend,
            )
        return actions.takeIf { it.hasAnyAction }
    }

    private fun parseTagsArray(array: JSONArray?): List<String> {
        if (array == null || array.length() == 0) return emptyList()
        val raw = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optString(i, "")
            if (item.isNotBlank()) {
                raw.add(item)
            }
        }
        return normalizeMerchantRuleTags(raw)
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
        if (normalizedPattern.isEmpty()) return null
        val rawMode = obj.optString("matchMode", PassbookMerchantRuleMatchMode.CONTAINS.name).trim()
        if (!rawMode.equals(PassbookMerchantRuleMatchMode.CONTAINS.name, ignoreCase = true)) {
            return null
        }
        val rawCategoryKey = obj.optString("categoryKey", "")
        val parsedKey =
            PassbookCategoryKey.fromPersistedOrNull(rawCategoryKey)?.takeIf { key ->
                val customId = key.customIdOrNull
                customId == null || validCustomCategoryIds == null || customId in validCustomCategoryIds
            }
        val renameMerchantTo = normalizeMerchantRenameTarget(obj.optString("renameMerchantTo", ""))
        val tagsToAdd = parseTagsArray(obj.optJSONArray("tagsToAdd"))
        val excludeFromSpend = obj.optBoolean("excludeFromSpend", false)
        val rule =
            PassbookMerchantPatternRule(
                pattern = normalizedPattern,
                categoryKey = parsedKey ?: PassbookCategoryKey.KEEP_CURRENT,
                matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                renameMerchantTo = renameMerchantTo,
                tagsToAdd = tagsToAdd,
                excludeFromSpend = excludeFromSpend,
            )
        return rule.takeIf { it.hasAnyAction }
    }
}

internal suspend fun PassbookCustomCategoryCodec.writeCustomCategories(
    appMetadataDao: AppMetadataDao,
    customCategories: List<PassbookCustomCategory>,
    nowMillis: Long,
    customGroups: List<PassbookCategoryGroup> = emptyList(),
) {
    val existingCategories = appMetadataDao.getByKey(PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES)
    appMetadataDao.upsertAll(
        listOf(
            AppMetadataEntity(
                metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_CUSTOM_CATEGORIES,
                metadataValue =
                    encodeCustomCategories(
                        categories = customCategories,
                        groups = customGroups,
                    ),
                createdAtEpochMillis = existingCategories?.createdAtEpochMillis ?: nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        ),
    )
}

@Suppress("LongParameterList")
internal suspend fun PassbookCustomCategoryCodec.writeMerchantRules(
    appMetadataDao: AppMetadataDao,
    merchantRules: Map<String, PassbookCategoryKey>,
    merchantPatternRules: List<PassbookMerchantPatternRule>,
    merchantRuleLabels: Map<String, String>,
    exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions>,
    nowMillis: Long,
) {
    val existingRules = appMetadataDao.getByKey(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES)
    appMetadataDao.upsertAll(
        listOf(
            AppMetadataEntity(
                metadataKey = PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES,
                metadataValue =
                    encodeMerchantRules(
                        rules = merchantRules,
                        patternRules = merchantPatternRules,
                        ruleLabels = merchantRuleLabels,
                        exactRuleActions = exactMerchantRuleActions,
                    ),
                createdAtEpochMillis = existingRules?.createdAtEpochMillis ?: nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        ),
    )
}
