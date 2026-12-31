package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookDuplicateMetadataJsonCodecTest {
    @Test
    fun decodeAndEncodeMergedDuplicateLinksAndDismissedPairs_normalizesSortsAndParsesCanonicalPairKeys() {
        assertEquals("a|b", PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey(" b ", " a "))
        assertEquals("", PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("a", "a"))
        assertEquals("", PassbookLocalMetadataJsonCodec.canonicalDuplicatePairKey("", "b"))
        assertEquals("a" to "b", PassbookLocalMetadataJsonCodec.parseDuplicatePairKey(" b | a "))
        assertNull(PassbookLocalMetadataJsonCodec.parseDuplicatePairKey("a|a"))
        assertNull(PassbookLocalMetadataJsonCodec.parseDuplicatePairKey("only-one"))
        assertNull(PassbookLocalMetadataJsonCodec.parseDuplicatePairKey("a|b|c"))
        assertNull(PassbookLocalMetadataJsonCodec.parseDuplicatePairKey(" "))

        val rawLinksJson =
            """
            [
              "invalid",
              {"keptId": "", "droppedId": "txn_sms:1", "mergedAt": 1000},
              {"keptId": "txn_sms:1", "droppedId": "", "mergedAt": 1000},
              {"keptId": "txn_sms:1", "droppedId": "txn_sms:1", "mergedAt": 1000},
              {"keptId": "  txn_sms:100  ", "droppedId": "  txn_sms:200  ", "mergedAt": 1000},
              {"keptId": "txn_sms:101", "droppedId": "txn_sms:200", "mergedAt": 2000},
              {"keptId": "txn_sms:300", "droppedId": "manual_cash_7", "mergedAt": 2000}
            ]
            """.trimIndent()
        val decodedLinks = PassbookLocalMetadataJsonCodec.decodeMergedDuplicateLinks(rawLinksJson)
        assertEquals(2, decodedLinks.size)
        // Sorted by mergedAtEpochMillis desc, then droppedTransactionId asc
        assertEquals("manual_cash_7", decodedLinks[0].droppedTransactionId)
        assertEquals("txn_sms:300", decodedLinks[0].keptTransactionId)
        assertEquals(2000L, decodedLinks[0].mergedAtEpochMillis)
        assertEquals("txn_sms:200", decodedLinks[1].droppedTransactionId)
        assertEquals("txn_sms:101", decodedLinks[1].keptTransactionId)

        val encodedLinks =
            PassbookLocalMetadataJsonCodec.encodeMergedDuplicateLinks(
                listOf(
                    decodedLinks[1],
                    decodedLinks[0],
                    PassbookMergedDuplicateLinkWireRecord("txn_sms:5", "txn_sms:5", 9999L),
                ),
            )
        val parsedLinks = Json.parseToJsonElement(encodedLinks).jsonArray
        assertEquals(2, parsedLinks.size)
        assertEquals(setOf("keptId", "droppedId", "mergedAt"), parsedLinks[0].jsonObject.keys)
        assertEquals("manual_cash_7", parsedLinks[0].jsonObject["droppedId"]?.jsonPrimitive?.content)

        val rawDismissedJson =
            """["txn_sms:2|txn_sms:9", " ", 42, "manual_cash_1|txn_sms:3", "txn_sms:2|txn_sms:9"]"""
        val decodedDismissed = PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(rawDismissedJson)
        assertEquals(setOf("txn_sms:2|txn_sms:9", "manual_cash_1|txn_sms:3"), decodedDismissed)
        val encodedDismissed = PassbookLocalMetadataJsonCodec.encodeDismissedDuplicatePairKeys(decodedDismissed)
        val parsedDismissed = Json.parseToJsonElement(encodedDismissed).jsonArray
        assertEquals(
            listOf("manual_cash_1|txn_sms:3", "txn_sms:2|txn_sms:9"),
            parsedDismissed.map { it.jsonPrimitive.content },
        )

        assertTrue(PassbookLocalMetadataJsonCodec.decodeMergedDuplicateLinks(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeMergedDuplicateLinks("[broken").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys("[broken").isEmpty())
    }
}
