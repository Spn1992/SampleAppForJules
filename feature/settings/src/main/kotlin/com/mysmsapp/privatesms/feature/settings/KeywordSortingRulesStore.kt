package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local encrypted persistence adapter for cross-sender keyword sorting rules backed by
 * [AppMetadataDao]. Keeps `feature/settings` 100% compatible with existing `core/database`
 * schemas without modifying database tables.
 */
@Singleton
class KeywordSortingRulesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeRules(): Flow<List<SavedKeywordRuleSummary>> =
            appMetadataDao.observeByKey(KEY_KEYWORD_SORTING_RULES).map { entity ->
                decodeRules(entity?.metadataValue)
            }

        suspend fun getRules(): List<SavedKeywordRuleSummary> =
            decodeRules(appMetadataDao.getByKey(KEY_KEYWORD_SORTING_RULES)?.metadataValue)

        suspend fun upsertRule(
            rule: SavedKeywordRuleSummary,
            nowMillis: Long = System.currentTimeMillis(),
        ): List<SavedKeywordRuleSummary> {
            val current = getRules().toMutableList()
            val existingIndex = current.indexOfFirst { it.ruleId == rule.ruleId }
            if (existingIndex >= 0) {
                current[existingIndex] = rule
            } else {
                current.add(0, rule)
            }
            saveRules(current, nowMillis)
            return current
        }

        suspend fun deleteRule(
            ruleId: String,
            nowMillis: Long = System.currentTimeMillis(),
        ): List<SavedKeywordRuleSummary> {
            val updated = getRules().filterNot { it.ruleId == ruleId }
            saveRules(updated, nowMillis)
            return updated
        }

        private suspend fun saveRules(
            rules: List<SavedKeywordRuleSummary>,
            nowMillis: Long,
        ) {
            val existing = appMetadataDao.getByKey(KEY_KEYWORD_SORTING_RULES)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_KEYWORD_SORTING_RULES,
                    metadataValue = encodeRules(rules),
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        companion object {
            const val KEY_KEYWORD_SORTING_RULES = "smart_sorting_keyword_rules_v1"
            const val MIN_KEYWORD_LENGTH = 2

            fun isValidKeyword(rawKeyword: String): Boolean = rawKeyword.trim().length >= MIN_KEYWORD_LENGTH

            internal fun encodeRules(rules: List<SavedKeywordRuleSummary>): String {
                val array = JSONArray()
                rules.forEach { rule ->
                    val obj =
                        JSONObject().apply {
                            put("ruleId", rule.ruleId)
                            put("keyword", rule.keyword)
                            put("matchStrategy", rule.matchStrategy.name)
                            put("destinationCategory", rule.destinationCategory.name)
                            put("customFolderName", rule.customFolderName ?: JSONObject.NULL)
                            put("isEnabled", rule.isEnabled)
                        }
                    array.put(obj)
                }
                return array.toString()
            }

            internal fun decodeRules(rawJson: String?): List<SavedKeywordRuleSummary> {
                if (rawJson.isNullOrBlank()) return emptyList()
                return runCatching {
                    val array = JSONArray(rawJson)
                    buildList {
                        for (index in 0 until array.length()) {
                            val obj = array.optJSONObject(index) ?: continue
                            val ruleId = obj.optString("ruleId", "").trim()
                            val keyword = obj.optString("keyword", "").trim()
                            if (ruleId.isEmpty() || !isValidKeyword(keyword)) continue
                            val strategy =
                                runCatching {
                                    KeywordRuleMatchStrategy.valueOf(obj.optString("matchStrategy", ""))
                                }.getOrDefault(KeywordRuleMatchStrategy.CONTAINS)
                            val category =
                                runCatching {
                                    SmsCategory.valueOf(obj.optString("destinationCategory", ""))
                                }.getOrDefault(SmsCategory.PERSONAL)
                            val customFolder =
                                obj
                                    .optString("customFolderName", "")
                                    .takeIf { !obj.isNull("customFolderName") && it.isNotBlank() }
                            val isEnabled = obj.optBoolean("isEnabled", true)
                            add(
                                SavedKeywordRuleSummary(
                                    ruleId = ruleId,
                                    keyword = keyword,
                                    matchStrategy = strategy,
                                    destinationCategory = category,
                                    customFolderName = customFolder,
                                    isEnabled = isEnabled,
                                ),
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            }
        }
    }
