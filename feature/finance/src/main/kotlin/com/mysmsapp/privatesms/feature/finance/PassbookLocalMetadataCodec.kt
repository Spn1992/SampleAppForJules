package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class PersistedPassbookLocalMetadata(
    val expenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val hiddenAccountIds: Set<String>,
    val accountNicknames: Map<String, String> = emptyMap(),
)

@Suppress("TooManyFunctions")
internal object PassbookLocalMetadataCodec {
    suspend fun migrateLegacyIfPresent(
        appContext: Context,
        legacyPrefsName: String,
        appMetadataDao: AppMetadataDao,
        nowMillis: Long,
    ) {
        val legacyPrefs = appContext.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
        val legacyExpenses =
            decodeManualExpenses(
                legacyPrefs.getString(RoomPassbookLocalMetadataStore.LEGACY_KEY_MANUAL_EXPENSES, null),
            )
        val legacyAnnotations =
            decodeAnnotations(
                legacyPrefs.getString(RoomPassbookLocalMetadataStore.LEGACY_KEY_ANNOTATIONS, null),
            )
        val legacyHidden =
            decodeHiddenAccountIds(
                legacyPrefs.getString(RoomPassbookLocalMetadataStore.LEGACY_KEY_HIDDEN_ACCOUNTS, null),
            )

        val hasLegacyValidData =
            legacyExpenses.isNotEmpty() || legacyAnnotations.isNotEmpty() || legacyHidden.isNotEmpty()
        if (hasLegacyValidData) {
            val existing = readSnapshot(appMetadataDao)
            val existingExpenseIds = existing.expenses.mapTo(HashSet()) { it.id }
            val mergedExpenses =
                (existing.expenses + legacyExpenses.filterNot { it.id in existingExpenseIds })
                    .sortedByDescending { it.occurredAtEpochMillis }
            val mergedAnnotations = LinkedHashMap<String, TransactionAnnotation>(legacyAnnotations)
            mergedAnnotations.putAll(existing.annotations)
            val seededAnnotations = seedAnnotations(mergedExpenses, mergedAnnotations)
            val mergedHidden = existing.hiddenAccountIds + legacyHidden

            writeSnapshot(
                appMetadataDao = appMetadataDao,
                expenses = mergedExpenses,
                annotations = seededAnnotations,
                hiddenAccounts = mergedHidden,
                accountNicknames = existing.accountNicknames,
                nowMillis = nowMillis,
            )
        }
        RoomPassbookLocalMetadataStore.deleteLegacySharedPreferencesFile(appContext, legacyPrefsName)
    }

    suspend fun readSnapshot(appMetadataDao: AppMetadataDao): PersistedPassbookLocalMetadata =
        PersistedPassbookLocalMetadata(
            expenses =
                decodeManualExpenses(
                    appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES)?.metadataValue,
                ),
            annotations =
                decodeAnnotations(
                    appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)?.metadataValue,
                ),
            hiddenAccountIds =
                decodeHiddenAccountIds(
                    appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS)?.metadataValue,
                ),
            accountNicknames =
                decodeAccountNicknames(
                    appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES)?.metadataValue,
                ),
        )

    @Suppress("LongParameterList")
    suspend fun writeSnapshot(
        appMetadataDao: AppMetadataDao,
        expenses: List<ManualCashExpense>,
        annotations: Map<String, TransactionAnnotation>,
        hiddenAccounts: Set<String>,
        accountNicknames: Map<String, String> = emptyMap(),
        nowMillis: Long,
    ) {
        val existingExpenses = appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES)
        val existingAnnotations = appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)
        val existingHidden = appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS)
        val existingNicknames = appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES)
        appMetadataDao.upsertAll(
            listOf(
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = encodeManualExpenses(expenses),
                    createdAtEpochMillis = existingExpenses?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
                    metadataValue = encodeAnnotations(annotations),
                    createdAtEpochMillis = existingAnnotations?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
                    metadataValue = encodeHiddenAccountIds(hiddenAccounts),
                    createdAtEpochMillis = existingHidden?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
                AppMetadataEntity(
                    metadataKey = RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES,
                    metadataValue = encodeAccountNicknames(accountNicknames),
                    createdAtEpochMillis = existingNicknames?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            ),
        )
    }

    fun encodeManualExpenses(expenses: List<ManualCashExpense>): String {
        val array = JSONArray()
        expenses.forEach { item ->
            val obj =
                JSONObject()
                    .put("id", item.id)
                    .put("merchantName", item.merchantName)
                    .put("amountPaise", item.amountPaise)
                    .put("category", item.category?.name.orEmpty())
                    .put("occurredAtEpochMillis", item.occurredAtEpochMillis)
                    .put("note", item.note)
                    .put("tags", JSONArray(item.tags))
                    .put("updatedAtEpochMillis", item.updatedAtEpochMillis)
                    .put("state", item.state.name)
            array.put(obj)
        }
        return array.toString()
    }

    fun decodeManualExpenses(rawJson: String?): List<ManualCashExpense> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val merchant = obj.optString("merchantName").trim()
                    val amount = obj.optLong("amountPaise", 0L)
                    val occurredAt = obj.optLong("occurredAtEpochMillis", 0L)
                    val hasRequiredText = id.isNotEmpty() && merchant.isNotEmpty()
                    if (!hasRequiredText || amount <= 0L || occurredAt <= 0L) continue
                    val category =
                        PassbookExpenseCategory.fromPersistedNameOrNull(obj.optString("category"))
                    val note = obj.optString("note").trim()
                    val tags = decodeStringArray(obj.optJSONArray("tags"))
                    val updatedAt = obj.optLong("updatedAtEpochMillis", occurredAt)
                    val rawState = obj.optString("state").trim()
                    val state =
                        FinancialTransactionState.entries.firstOrNull {
                            rawState.isNotEmpty() && it.name.equals(rawState, ignoreCase = true)
                        } ?: FinancialTransactionState.POSTED_EXPENSE
                    add(
                        ManualCashExpense(
                            id = id,
                            merchantName = merchant,
                            amountPaise = amount,
                            category = category,
                            occurredAtEpochMillis = occurredAt,
                            note = note,
                            tags = tags,
                            updatedAtEpochMillis = updatedAt,
                            state = state,
                        ),
                    )
                }
            }.sortedByDescending { it.occurredAtEpochMillis }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun encodeHiddenAccountIds(accountIds: Set<String>): String {
        val array = JSONArray()
        accountIds.sorted().forEach { id ->
            if (id.isNotBlank()) array.put(id)
        }
        return array.toString()
    }

    fun decodeHiddenAccountIds(rawJson: String?): Set<String> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptySet()
        return try {
            val array = JSONArray(raw)
            val result = LinkedHashSet<String>(array.length())
            for (i in 0 until array.length()) {
                val id = array.optString(i).trim()
                if (id.isNotEmpty()) result.add(id)
            }
            result
        } catch (_: JSONException) {
            emptySet()
        }
    }

    fun encodeAnnotations(annotations: Map<String, TransactionAnnotation>): String {
        val array = JSONArray()
        annotations.values.forEach { item ->
            if (item.isEmpty) return@forEach
            val obj =
                JSONObject()
                    .put("transactionId", item.transactionId)
                    .put("note", item.note)
                    .put("tags", JSONArray(item.tags))
                    .put("updatedAtEpochMillis", item.updatedAtEpochMillis)
            array.put(obj)
        }
        return array.toString()
    }

    fun decodeAnnotations(rawJson: String?): Map<String, TransactionAnnotation> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val array = JSONArray(raw)
            val result = LinkedHashMap<String, TransactionAnnotation>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val txnId = obj.optString("transactionId").trim()
                if (txnId.isEmpty()) continue
                val note = obj.optString("note").trim()
                val tags = decodeStringArray(obj.optJSONArray("tags"))
                if (note.isEmpty() && tags.isEmpty()) continue
                result[txnId] =
                    TransactionAnnotation(
                        transactionId = txnId,
                        note = note,
                        tags = tags,
                        updatedAtEpochMillis = obj.optLong("updatedAtEpochMillis", 0L),
                    )
            }
            result
        } catch (_: JSONException) {
            emptyMap()
        }
    }

    fun encodeAccountNicknames(accountNicknames: Map<String, String>): String {
        val obj = JSONObject()
        accountNicknames.entries
            .sortedBy { it.key }
            .forEach { (accountId, nickname) ->
                val trimmedId = accountId.trim()
                val normalized = normalizeAccountNickname(nickname)
                if (trimmedId.isNotEmpty() && normalized.isNotEmpty()) {
                    obj.put(trimmedId, normalized)
                }
            }
        return obj.toString()
    }

    fun decodeAccountNicknames(rawJson: String?): Map<String, String> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val accountId = keys.next().trim()
                val nickname = normalizeAccountNickname(obj.optString(accountId))
                if (accountId.isNotEmpty() && nickname.isNotEmpty()) {
                    result[accountId] = nickname
                }
            }
            result
        } catch (_: JSONException) {
            emptyMap()
        }
    }

    private fun decodeStringArray(array: JSONArray?): List<String> {
        if (array == null || array.length() == 0) return emptyList()
        val items = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i).trim()
            if (value.isNotEmpty()) items.add(value)
        }
        return normalizeTagList(items)
    }
}
