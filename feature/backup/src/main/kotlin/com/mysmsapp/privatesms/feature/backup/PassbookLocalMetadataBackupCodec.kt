package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/**
 * Codec bridging Room `app_metadata` JSON blobs written by `RoomPassbookLocalMetadataStore`
 * (`feature/finance`) with typed `PSMSBK01` NDJSON backup records, without coupling
 * `:feature:backup` to `:feature:finance`.
 */
internal object PassbookLocalMetadataBackupCodec {
    const val METADATA_KEY_MANUAL_EXPENSES: String = "passbook_local_manual_cash_expenses_json"
    const val METADATA_KEY_ANNOTATIONS: String = "passbook_local_transaction_annotations_json"

    fun decodeManualCashExpenses(rawJson: String?): List<PassbookManualCashExpenseBackupRecord> {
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
                    val category = obj.optString("category").trim().takeIf { it.isNotEmpty() }
                    val note = obj.optString("note").trim()
                    val tags = decodeStringArray(obj.optJSONArray("tags"))
                    val updatedAt = obj.optLong("updatedAtEpochMillis", occurredAt)
                    val state = normalizeTransactionState(obj.optString("state"))
                    add(
                        PassbookManualCashExpenseBackupRecord(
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

    fun encodeManualCashExpenses(expenses: List<PassbookManualCashExpenseBackupRecord>): String {
        val array = JSONArray()
        expenses.sortedByDescending { it.occurredAtEpochMillis }.forEach { item ->
            val obj =
                JSONObject()
                    .put("id", item.id)
                    .put("merchantName", item.merchantName)
                    .put("amountPaise", item.amountPaise)
                    .put("category", item.category.orEmpty())
                    .put("occurredAtEpochMillis", item.occurredAtEpochMillis)
                    .put("note", item.note)
                    .put("tags", JSONArray(item.tags))
                    .put("updatedAtEpochMillis", item.updatedAtEpochMillis)
                    .put("state", normalizeTransactionState(item.state))
            array.put(obj)
        }
        return array.toString()
    }

    fun decodeTransactionAnnotations(rawJson: String?): List<PassbookTransactionAnnotationBackupRecord> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = LinkedHashMap<String, PassbookTransactionAnnotationBackupRecord>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val txnId = obj.optString("transactionId").trim()
                if (txnId.isEmpty()) continue
                val note = obj.optString("note").trim()
                val tags = decodeStringArray(obj.optJSONArray("tags"))
                if (note.isEmpty() && tags.isEmpty()) continue
                result[txnId] =
                    PassbookTransactionAnnotationBackupRecord(
                        transactionId = txnId,
                        note = note,
                        tags = tags,
                        updatedAtEpochMillis = obj.optLong("updatedAtEpochMillis", 0L),
                    )
            }
            result.values.toList()
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun encodeTransactionAnnotations(annotations: Collection<PassbookTransactionAnnotationBackupRecord>): String {
        val array = JSONArray()
        annotations.forEach { item ->
            if (item.note.isBlank() && item.tags.isEmpty()) return@forEach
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

    fun normalizeTags(tags: List<String>): List<String> {
        if (tags.isEmpty()) return emptyList()
        val seen = HashSet<String>(tags.size)
        val result = ArrayList<String>(tags.size)
        for (raw in tags) {
            val cleaned = raw.trim().removePrefix("#").trim()
            if (cleaned.isNotEmpty() && seen.add(cleaned.lowercase(Locale.ROOT))) {
                result.add(cleaned)
            }
        }
        return result
    }

    fun normalizeTransactionState(rawState: String?): String {
        val trimmed = rawState?.trim().orEmpty()
        val resolved =
            FinancialTransactionState.entries.firstOrNull {
                trimmed.isNotEmpty() && it.name.equals(trimmed, ignoreCase = true)
            } ?: FinancialTransactionState.POSTED_EXPENSE
        return resolved.name
    }

    private fun decodeStringArray(array: JSONArray?): List<String> {
        if (array == null || array.length() == 0) return emptyList()
        val items = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i).trim()
            if (value.isNotEmpty()) items.add(value)
        }
        return normalizeTags(items)
    }
}
