package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PassbookAnnotationExcludeOverrideJsonCodecTest {
    @Test
    fun encodeAndDecodeAnnotations_roundTripsSoloAndCombinedExcludeFromSpendOverride() {
        val records =
            listOf(
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_solo_false",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 1234L,
                    excludeFromSpendOverride = false,
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_solo_true",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 5678L,
                    excludeFromSpendOverride = true,
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_combined",
                    note = "Keep in spend",
                    tags = listOf("reimbursable"),
                    updatedAtEpochMillis = 9012L,
                    excludedFromSpend = false,
                    excludeFromSpendOverride = false,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(records)
        val parsedById =
            Json
                .parseToJsonElement(encoded)
                .jsonArray
                .associateBy { it.jsonObject["transactionId"]?.jsonPrimitive?.content }
        assertEquals(3, parsedById.size)
        assertEquals(
            "false",
            parsedById["txn_solo_false"]
                ?.jsonObject
                ?.get("excludeFromSpendOverride")
                ?.jsonPrimitive
                ?.content,
        )
        assertEquals(
            "true",
            parsedById["txn_solo_true"]
                ?.jsonObject
                ?.get("excludeFromSpendOverride")
                ?.jsonPrimitive
                ?.content,
        )

        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(encoded).associateBy { it.transactionId }
        assertEquals(3, decoded.size)
        assertEquals(false, decoded["txn_solo_false"]?.excludeFromSpendOverride)
        assertEquals(true, decoded["txn_solo_true"]?.excludeFromSpendOverride)
        assertEquals(false, decoded["txn_combined"]?.excludeFromSpendOverride)
        assertEquals("Keep in spend", decoded["txn_combined"]?.note)
        assertEquals(listOf("reimbursable"), decoded["txn_combined"]?.tags)
    }

    @Test
    fun decodeAnnotations_legacyPayloadWithoutExcludeFromSpendOverrideDecodesNull() {
        val legacyDecoded =
            PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(
                """[{"transactionId":"txn_legacy","note":"Legacy","tags":[],"updatedAtEpochMillis":42}]""",
            )
        assertEquals(1, legacyDecoded.size)
        assertNull(legacyDecoded.single().excludeFromSpendOverride)
    }
}
