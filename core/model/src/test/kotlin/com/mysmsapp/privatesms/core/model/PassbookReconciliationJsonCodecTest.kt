package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookReconciliationJsonCodecTest {
    @Test
    fun decodeAnnotations_legacyPayloadWithoutReconciliationFieldsDefaultsToUncleared() {
        val legacyJson =
            """[{"transactionId":"txn_legacy_1","note":"Legacy note","tags":["food"],"updatedAtEpochMillis":42}]"""

        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(legacyJson)

        assertEquals(1, decoded.size)
        val record = decoded.single()
        assertEquals("txn_legacy_1", record.transactionId)
        assertEquals(TransactionReconciliationStatus.UNCLEARED.name, record.reconciliationStatus)
        assertNull(record.reconciledAtEpochMillis)
    }

    @Test
    fun encodeAndDecodeAnnotations_roundTripsClearedAndReconciledStatusWithTimestamp() {
        val records =
            listOf(
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_cleared",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 1000L,
                    reconciliationStatus = TransactionReconciliationStatus.CLEARED.name,
                    reconciledAtEpochMillis = null,
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_reconciled",
                    note = "Checked against statement",
                    tags = listOf("verified"),
                    updatedAtEpochMillis = 2000L,
                    reconciliationStatus = TransactionReconciliationStatus.RECONCILED.name,
                    reconciledAtEpochMillis = 1_764_547_200_000L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(records)
        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(encoded).associateBy { it.transactionId }

        assertEquals(2, decoded.size)
        assertEquals(TransactionReconciliationStatus.CLEARED.name, decoded["txn_cleared"]?.reconciliationStatus)
        assertNull(decoded["txn_cleared"]?.reconciledAtEpochMillis)
        assertEquals(TransactionReconciliationStatus.RECONCILED.name, decoded["txn_reconciled"]?.reconciliationStatus)
        assertEquals(1_764_547_200_000L, decoded["txn_reconciled"]?.reconciledAtEpochMillis)
    }

    @Test
    fun encodeAndDecodeAccountReconciliationCheckpoints_roundTripsAndNormalizesEntries() {
        val records =
            listOf(
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "  hdfc_1234  ",
                    lastReconciledAtEpochMillis = 1_764_500_000_000L,
                    lastReconciledBalancePaise = 4_520_050L,
                ),
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "   ",
                    lastReconciledAtEpochMillis = 1_764_500_000_000L,
                    lastReconciledBalancePaise = 100L,
                ),
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "icici_invalid_ts",
                    lastReconciledAtEpochMillis = 0L,
                    lastReconciledBalancePaise = -250_000L,
                ),
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "icici_5678",
                    lastReconciledAtEpochMillis = 1_764_510_000_000L,
                    lastReconciledBalancePaise = -250_000L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(records)
        val decoded =
            PassbookLocalMetadataJsonCodec
                .decodeAccountReconciliationCheckpoints(encoded)
                .associateBy { it.accountId }

        assertEquals(2, decoded.size)
        assertEquals(1_764_500_000_000L, decoded["hdfc_1234"]?.lastReconciledAtEpochMillis)
        assertEquals(4_520_050L, decoded["hdfc_1234"]?.lastReconciledBalancePaise)
        assertEquals(1_764_510_000_000L, decoded["icici_5678"]?.lastReconciledAtEpochMillis)
        assertEquals(-250_000L, decoded["icici_5678"]?.lastReconciledBalancePaise)
    }

    @Test
    fun decodeAccountReconciliationCheckpoints_malformedJsonReturnsEmptyList() {
        val decoded = PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints("{not-valid-json")
        assertTrue(decoded.isEmpty())
    }

    @Test
    fun decodeAccountReconciliationCheckpoints_legacyPayloadWithoutCurrencyDefaultsToInr() {
        val legacyJson =
            """[{"accountId":"hdfc_1234","lastReconciledAtEpochMillis":1764500000000,"lastReconciledBalancePaise":4520050}]"""

        val decoded = PassbookLocalMetadataJsonCodec.decodeAccountReconciliationCheckpoints(legacyJson)

        assertEquals(1, decoded.size)
        val record = decoded.single()
        assertEquals("hdfc_1234", record.accountId)
        assertEquals(FinancialTransaction.DEFAULT_CURRENCY_CODE, record.currencyCode)
    }

    @Test
    fun encodeAndDecodeAccountReconciliationCheckpoints_roundTripsForeignCurrencyCodesAndNormalizes() {
        val records =
            listOf(
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "usd_1234",
                    lastReconciledAtEpochMillis = 1_764_500_000_000L,
                    lastReconciledBalancePaise = 125_50L,
                    currencyCode = " usd ",
                ),
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "jpy_5678",
                    lastReconciledAtEpochMillis = 1_764_510_000_000L,
                    lastReconciledBalancePaise = 10_000L,
                    currencyCode = "jpy",
                ),
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = "inr_9999",
                    lastReconciledAtEpochMillis = 1_764_520_000_000L,
                    lastReconciledBalancePaise = 50_000_00L,
                    currencyCode = "INR",
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(records)
        val decoded =
            PassbookLocalMetadataJsonCodec
                .decodeAccountReconciliationCheckpoints(encoded)
                .associateBy { it.accountId }

        assertEquals(3, decoded.size)
        assertEquals("USD", decoded["usd_1234"]?.currencyCode)
        assertEquals(125_50L, decoded["usd_1234"]?.lastReconciledBalancePaise)
        assertEquals("JPY", decoded["jpy_5678"]?.currencyCode)
        assertEquals(10_000L, decoded["jpy_5678"]?.lastReconciledBalancePaise)
        assertEquals("INR", decoded["inr_9999"]?.currencyCode)
    }

    @Test
    fun decodeAndEncodeManualCashExpenses_roundTripsForeignCurrencyAndDefaultsLegacyToInr() {
        val legacyJson =
            """[{"id":"cash_legacy","merchantName":"Tea","amountPaise":5000,"occurredAtEpochMillis":1700000001000}]"""
        val legacyDecoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(legacyJson)
        assertEquals(1, legacyDecoded.size)
        assertEquals(FinancialTransaction.DEFAULT_CURRENCY_CODE, legacyDecoded.single().currencyCode)

        val records =
            listOf(
                PassbookManualCashExpenseWireRecord(
                    id = "adj_usd",
                    merchantName = "Reconciliation Adjustment",
                    amountPaise = 25_50L,
                    category = null,
                    occurredAtEpochMillis = 2000L,
                    note = "USD adj",
                    tags = emptyList(),
                    updatedAtEpochMillis = 2000L,
                    accountId = "usd_1234",
                    currencyCode = " usd ",
                ),
                PassbookManualCashExpenseWireRecord(
                    id = "adj_jpy",
                    merchantName = "Reconciliation Adjustment",
                    amountPaise = 10_000L,
                    category = null,
                    occurredAtEpochMillis = 3000L,
                    note = "JPY adj",
                    tags = emptyList(),
                    updatedAtEpochMillis = 3000L,
                    accountId = "jpy_5678",
                    currencyCode = "jpy",
                ),
                PassbookManualCashExpenseWireRecord(
                    id = "adj_inr",
                    merchantName = "Local Cash",
                    amountPaise = 500_00L,
                    category = null,
                    occurredAtEpochMillis = 1000L,
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 1000L,
                    currencyCode = "INR",
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(records)
        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(encoded).associateBy { it.id }

        assertEquals(3, decoded.size)
        assertEquals("USD", decoded["adj_usd"]?.currencyCode)
        assertEquals(25_50L, decoded["adj_usd"]?.amountPaise)
        assertEquals("JPY", decoded["adj_jpy"]?.currencyCode)
        assertEquals(10_000L, decoded["adj_jpy"]?.amountPaise)
        assertEquals("INR", decoded["adj_inr"]?.currencyCode)
    }
}
