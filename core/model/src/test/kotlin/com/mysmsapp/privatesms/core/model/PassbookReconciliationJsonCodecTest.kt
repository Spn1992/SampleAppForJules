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
}
