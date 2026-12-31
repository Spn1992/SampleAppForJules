package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.SettingsAndRulesImportPreview
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferCounts
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal data class StandaloneSettingsAndRulesBundle(
    val schemaVersion: Int = SettingsAndRulesTransferCodec.CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMillis: Long? = null,
    val settings: Map<String, String> = emptyMap(),
    val customFolders: List<CustomFolderBackupRecord> = emptyList(),
    val senderRules: List<ScopedSenderRuleBackupRecord> = emptyList(),
    val keywordSortingRules: List<KeywordSortingRuleBackupRecord> = emptyList(),
    val blockRules: List<BlockRuleBackupRecord> = emptyList(),
    val trustedSenders: List<TrustedSenderBackupRecord> = emptyList(),
) {
    fun toCounts(): SettingsAndRulesTransferCounts =
        SettingsAndRulesTransferCounts(
            settingsCount = settings.size,
            customFoldersCount = customFolders.size,
            senderRulesCount = senderRules.size,
            keywordRulesCount = keywordSortingRules.size,
            blockRulesCount = blockRules.size,
            trustedSendersCount = trustedSenders.size,
        )
}

internal sealed interface StandaloneSettingsParseOutcome {
    data class Success(
        val bundle: StandaloneSettingsAndRulesBundle,
        val preview: SettingsAndRulesImportPreview,
    ) : StandaloneSettingsParseOutcome

    data class Failure(
        val reason: SettingsAndRulesTransferError,
    ) : StandaloneSettingsParseOutcome
}

/**
 * Schema-versioned, bounded, fail-closed JSON codec for standalone settings and rules export/import.
 *
 * Strictly filters preferences through [BackupSettingsAllowlist] while explicitly excluding
 * [BackupSettingsAllowlist.VAULT_METADATA_KEYS], [BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS],
 * secrets, PIN hashes, SQLCipher keys, OAuth tokens, and unknown keys on both export and import.
 */
internal object SettingsAndRulesTransferCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val MAX_IMPORT_BYTES: Int = 2 * 1024 * 1024
    const val MAX_ITEMS_PER_SECTION: Int = 5_000
    const val MAX_SETTINGS_ENTRIES: Int = 500
    const val MAX_SETTING_VALUE_LENGTH: Int = 16_384

    private const val STREAM_BUFFER_SIZE: Int = 8 * 1024
    private const val UTF8_BOM: Char = '\uFEFF'

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_EXPORTED_AT = "exportedAtEpochMillis"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_CUSTOM_FOLDERS = "customFolders"
    private const val KEY_SENDER_RULES = "senderRules"
    private const val KEY_KEYWORD_SORTING_RULES = "keywordSortingRules"
    private const val KEY_BLOCK_RULES = "blockRules"
    private const val KEY_TRUSTED_SENDERS = "trustedSenders"

    private val STANDALONE_EXCLUDED_SETTING_KEYS: Set<String> =
        setOf(
            BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY,
            "search_saved_presets_v1",
        )

    private val prettyJson =
        Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

    private val parseJson =
        Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

    fun isStandaloneAllowedSettingKey(key: String): Boolean {
        val canonical = BackupSettingsAllowlist.canonicalizeKey(key)
        if (canonical in BackupSettingsAllowlist.VAULT_METADATA_KEYS) return false
        if (canonical in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS) return false
        if (canonical in STANDALONE_EXCLUDED_SETTING_KEYS) return false
        return BackupSettingsAllowlist.isAllowedKey(canonical)
    }

    fun filterStandaloneSettings(raw: Map<String, String>): Pair<Map<String, String>, Int> {
        val filtered = LinkedHashMap<String, String>()
        var skipped = 0
        for ((rawKey, rawValue) in raw) {
            if (filtered.size >= MAX_SETTINGS_ENTRIES) {
                skipped++
                continue
            }
            val canonicalKey = BackupSettingsAllowlist.canonicalizeKey(rawKey)
            if (!isStandaloneAllowedSettingKey(canonicalKey) || rawValue.length > MAX_SETTING_VALUE_LENGTH) {
                skipped++
                continue
            }
            val normalizedValue = BackupSettingsAllowlist.normalizeAllowedValue(canonicalKey, rawValue)
            if (normalizedValue == null) {
                skipped++
                continue
            }
            filtered[canonicalKey] = normalizedValue
        }
        return filtered to skipped
    }

    fun encodeToJson(
        bundle: StandaloneSettingsAndRulesBundle,
        exportedAtEpochMillis: Long = System.currentTimeMillis(),
    ): String {
        val (safeSettings, _) = filterStandaloneSettings(bundle.settings)
        val root =
            buildJsonObject {
                put(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
                put(KEY_EXPORTED_AT, exportedAtEpochMillis)
                put(
                    KEY_SETTINGS,
                    buildJsonObject {
                        safeSettings.toSortedMap().forEach { (k, v) -> put(k, v) }
                    },
                )
                put(
                    KEY_CUSTOM_FOLDERS,
                    buildJsonArray {
                        bundle.customFolders.take(MAX_ITEMS_PER_SECTION).forEach {
                            add(prettyJson.encodeToJsonElement(it))
                        }
                    },
                )
                put(
                    KEY_SENDER_RULES,
                    buildJsonArray {
                        bundle.senderRules.take(MAX_ITEMS_PER_SECTION).forEach {
                            add(prettyJson.encodeToJsonElement(it))
                        }
                    },
                )
                put(
                    KEY_KEYWORD_SORTING_RULES,
                    buildJsonArray {
                        bundle.keywordSortingRules.take(MAX_ITEMS_PER_SECTION).forEach {
                            add(prettyJson.encodeToJsonElement(it))
                        }
                    },
                )
                put(
                    KEY_BLOCK_RULES,
                    buildJsonArray {
                        bundle.blockRules.take(MAX_ITEMS_PER_SECTION).forEach {
                            add(prettyJson.encodeToJsonElement(it))
                        }
                    },
                )
                put(
                    KEY_TRUSTED_SENDERS,
                    buildJsonArray {
                        bundle.trustedSenders.take(MAX_ITEMS_PER_SECTION).forEach {
                            add(prettyJson.encodeToJsonElement(it))
                        }
                    },
                )
            }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    fun parseStream(
        inputStream: InputStream,
        maxBytes: Int = MAX_IMPORT_BYTES,
        maxItemsPerSection: Int = MAX_ITEMS_PER_SECTION,
    ): StandaloneSettingsParseOutcome {
        val rawBytes =
            readBoundedBytes(inputStream, maxBytes)
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.FILE_TOO_LARGE)
        val rawText = String(rawBytes, Charsets.UTF_8).removePrefix(UTF8_BOM.toString())
        return parseText(rawText = rawText, maxItemsPerSection = maxItemsPerSection)
    }

    @Suppress("ReturnCount")
    fun parseText(
        rawText: String,
        maxItemsPerSection: Int = MAX_ITEMS_PER_SECTION,
    ): StandaloneSettingsParseOutcome {
        val root =
            SettingsAndRulesTransferValidators.parseValidatedRoot(parseJson, rawText)
                ?: return SettingsAndRulesTransferValidators.classifyRootFailure(rawText)
        val schemaVersion =
            (root[KEY_SCHEMA_VERSION] as? JsonPrimitive)?.intOrNull
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.INVALID_JSON)
        if (schemaVersion < 1 || schemaVersion > CURRENT_SCHEMA_VERSION) {
            return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.UNSUPPORTED_SCHEMA_VERSION)
        }
        return parseBundleSections(
            root = root,
            schemaVersion = schemaVersion,
            exportedAt = (root[KEY_EXPORTED_AT] as? JsonPrimitive)?.longOrNull,
            maxItemsPerSection = maxItemsPerSection,
        )
    }

    @Suppress("ReturnCount")
    private fun parseBundleSections(
        root: JsonObject,
        schemaVersion: Int,
        exportedAt: Long?,
        maxItemsPerSection: Int,
    ): StandaloneSettingsParseOutcome {
        val v = SettingsAndRulesTransferValidators
        val (safeSettings, settingsSkipped) =
            parseSettingsObject(root[KEY_SETTINGS])
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.INVALID_JSON)
        val customFolders =
            parseBoundedList<CustomFolderBackupRecord>(root[KEY_CUSTOM_FOLDERS], maxItemsPerSection, v::isValidFolder)
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.TOO_MANY_ITEMS)
        val senderRules =
            parseBoundedList<ScopedSenderRuleBackupRecord>(root[KEY_SENDER_RULES], maxItemsPerSection, v::isValidSenderRule)
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.TOO_MANY_ITEMS)
        val keywordRules =
            parseBoundedList<KeywordSortingRuleBackupRecord>(root[KEY_KEYWORD_SORTING_RULES], maxItemsPerSection, v::isValidKeywordRule)
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.TOO_MANY_ITEMS)
        val blockRules =
            parseBoundedMappedList<BlockRuleBackupRecord>(
                root[KEY_BLOCK_RULES],
                maxItemsPerSection,
                v::validateAndNormalizeBlockRule,
            ) ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.TOO_MANY_ITEMS)
        val trustedSenders =
            parseBoundedList<TrustedSenderBackupRecord>(root[KEY_TRUSTED_SENDERS], maxItemsPerSection, v::isValidTrustedSender)
                ?: return StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.TOO_MANY_ITEMS)

        val skipped =
            settingsSkipped + customFolders.second + senderRules.second +
                keywordRules.second + blockRules.second + trustedSenders.second
        val bundle =
            StandaloneSettingsAndRulesBundle(
                schemaVersion = schemaVersion,
                exportedAtEpochMillis = exportedAt,
                settings = safeSettings,
                customFolders = customFolders.first,
                senderRules = senderRules.first,
                keywordSortingRules = keywordRules.first,
                blockRules = blockRules.first,
                trustedSenders = trustedSenders.first,
            )
        return StandaloneSettingsParseOutcome.Success(
            bundle = bundle,
            preview = SettingsAndRulesImportPreview(schemaVersion, exportedAt, bundle.toCounts(), skipped),
        )
    }

    private fun parseSettingsObject(element: JsonElement?): Pair<Map<String, String>, Int>? {
        if (element == null) return emptyMap<String, String>() to 0
        val obj = element as? JsonObject ?: return null
        val rawMap = LinkedHashMap<String, String>()
        var nonStringSkipped = 0
        for ((key, valueEl) in obj) {
            val primitive = valueEl as? JsonPrimitive
            val text = primitive?.contentOrNull
            if (text == null) {
                nonStringSkipped++
                continue
            }
            rawMap[key] = text
        }
        val (filtered, filteredSkipped) = filterStandaloneSettings(rawMap)
        return filtered to (nonStringSkipped + filteredSkipped)
    }

    private inline fun <reified T> parseBoundedList(
        element: JsonElement?,
        maxItems: Int,
        validator: (T) -> Boolean,
    ): Pair<List<T>, Int>? =
        parseBoundedMappedList(element = element, maxItems = maxItems) { decoded ->
            decoded.takeIf(validator)
        }

    private inline fun <reified T> parseBoundedMappedList(
        element: JsonElement?,
        maxItems: Int,
        transform: (T) -> T?,
    ): Pair<List<T>, Int>? {
        if (element == null) return emptyList<T>() to 0
        val array = element as? JsonArray ?: return emptyList<T>() to 1
        if (array.size > maxItems) return null
        val results = ArrayList<T>(array.size)
        var skipped = 0
        for (item in array) {
            val decoded =
                try {
                    parseJson.decodeFromJsonElement<T>(item)
                } catch (_: Exception) {
                    skipped++
                    continue
                }
            val normalized = transform(decoded)
            if (normalized != null) {
                results.add(normalized)
            } else {
                skipped++
            }
        }
        return results to skipped
    }

    private fun readBoundedBytes(
        inputStream: InputStream,
        maxBytes: Int,
    ): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var total = 0
        while (true) {
            val read = inputStream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }
}
