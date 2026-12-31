package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

fun PassbookLocalMetadataJsonCodec.normalizeReconciliationStatus(rawStatus: String?): TransactionReconciliationStatus =
    PassbookReconciliationJsonCodecSupport.normalizeStatus(rawStatus)

fun PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(
    rawJson: String?,
): List<PassbookAccountReconciliationCheckpointWireRecord> = PassbookReconciliationJsonCodecSupport.decodeCheckpoints(rawJson)

fun PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(
    checkpoints: Collection<PassbookAccountReconciliationCheckpointWireRecord>,
): String = PassbookReconciliationJsonCodecSupport.encodeCheckpoints(checkpoints)

internal object PassbookReconciliationJsonCodecSupport {
    private val json =
        kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

    fun normalizeStatus(rawStatus: String?): TransactionReconciliationStatus {
        val trimmed = rawStatus?.trim().orEmpty()
        if (trimmed.isEmpty()) return TransactionReconciliationStatus.UNCLEARED
        return TransactionReconciliationStatus.entries.firstOrNull {
            it.name.equals(trimmed, ignoreCase = true)
        } ?: TransactionReconciliationStatus.UNCLEARED
    }

    fun normalizeReconciledAt(
        status: TransactionReconciliationStatus,
        reconciledAtEpochMillis: Long?,
    ): Long? =
        if (status == TransactionReconciliationStatus.RECONCILED) {
            reconciledAtEpochMillis?.takeIf { it > 0L }
        } else {
            null
        }

    fun JsonObjectBuilder.putReconciliationFields(
        status: TransactionReconciliationStatus,
        reconciledAtEpochMillis: Long?,
    ) {
        if (status != TransactionReconciliationStatus.UNCLEARED) {
            put("reconciliationStatus", status.name)
        }
        val normalizedAt = normalizeReconciledAt(status, reconciledAtEpochMillis)
        if (normalizedAt != null) {
            put("reconciledAtEpochMillis", normalizedAt)
        }
    }

    fun normalizeCheckpoints(
        checkpoints: Collection<PassbookAccountReconciliationCheckpointWireRecord>,
    ): List<PassbookAccountReconciliationCheckpointWireRecord> {
        if (checkpoints.isEmpty()) return emptyList()
        val byAccountId = LinkedHashMap<String, PassbookAccountReconciliationCheckpointWireRecord>(checkpoints.size)
        for (checkpoint in checkpoints) {
            val accountId = checkpoint.accountId.trim()
            if (accountId.isEmpty() || checkpoint.lastReconciledAtEpochMillis <= 0L) continue
            val normalizedCurrencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(checkpoint.currencyCode)
            byAccountId[accountId] =
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = accountId,
                    lastReconciledAtEpochMillis = checkpoint.lastReconciledAtEpochMillis,
                    lastReconciledBalancePaise = checkpoint.lastReconciledBalancePaise,
                    currencyCode = normalizedCurrencyCode,
                )
        }
        return byAccountId.values.sortedBy { it.accountId }
    }

    fun decodeCheckpoints(rawJson: String?): List<PassbookAccountReconciliationCheckpointWireRecord> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val array = runCatching { json.parseToJsonElement(rawJson) as? JsonArray }.getOrNull() ?: return emptyList()
        return normalizeCheckpoints(array.mapNotNull { element -> parseCheckpointObject(element as? JsonObject) })
    }

    fun encodeCheckpoints(checkpoints: Collection<PassbookAccountReconciliationCheckpointWireRecord>): String {
        val array =
            buildJsonArray {
                normalizeCheckpoints(checkpoints).forEach { checkpoint ->
                    add(
                        buildJsonObject {
                            put("accountId", checkpoint.accountId)
                            put("lastReconciledAtEpochMillis", checkpoint.lastReconciledAtEpochMillis)
                            put("lastReconciledBalancePaise", checkpoint.lastReconciledBalancePaise)
                            if (checkpoint.currencyCode != FinancialTransaction.DEFAULT_CURRENCY_CODE) {
                                put("currencyCode", checkpoint.currencyCode)
                            }
                        },
                    )
                }
            }
        return array.toString()
    }

    private fun parseCheckpointObject(obj: JsonObject?): PassbookAccountReconciliationCheckpointWireRecord? {
        if (obj == null) return null
        val accountId =
            (obj["accountId"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                .orEmpty()
        if (accountId.isEmpty()) return null
        val reconciledAt = parsePositiveLongOrNull(obj["lastReconciledAtEpochMillis"] as? JsonPrimitive) ?: return null
        val balancePaise = parseSignedLongOrNull(obj["lastReconciledBalancePaise"] as? JsonPrimitive) ?: return null
        val rawCurrencyCode =
            (obj["currencyCode"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
        val currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(rawCurrencyCode)
        return PassbookAccountReconciliationCheckpointWireRecord(
            accountId = accountId,
            lastReconciledAtEpochMillis = reconciledAt,
            lastReconciledBalancePaise = balancePaise,
            currencyCode = currencyCode,
        )
    }

    private fun parsePositiveLongOrNull(primitive: JsonPrimitive?): Long? = parseSignedLongOrNull(primitive)?.takeIf { it > 0L }

    private fun parseSignedLongOrNull(primitive: JsonPrimitive?): Long? {
        if (primitive == null || primitive is JsonNull) return null
        return primitive.longOrNull ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
    }
}
