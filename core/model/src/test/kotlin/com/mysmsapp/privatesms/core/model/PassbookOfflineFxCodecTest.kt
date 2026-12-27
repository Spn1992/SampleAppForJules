package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookOfflineFxCodecTest {
    @Test
    fun `encode and decode offline FX rates round-trips sorted normalized entries`() {
        val rates =
            listOf(
                PassbookOfflineFxRateWireRecord(
                    currencyCode = "usd",
                    rateMicroInrPerUnit = 83_500_000L,
                    updatedAtEpochMillis = 1_710_000_000_000L,
                ),
                PassbookOfflineFxRateWireRecord(
                    currencyCode = "JPY",
                    rateMicroInrPerUnit = 562_500L,
                    updatedAtEpochMillis = 1_710_000_001_000L,
                ),
                PassbookOfflineFxRateWireRecord(
                    currencyCode = "EUR",
                    rateMicroInrPerUnit = 90_125_000L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeOfflineFxRates(rates)
        val decoded = PassbookLocalMetadataJsonCodec.decodeOfflineFxRates(encoded)

        assertEquals(listOf("EUR", "JPY", "USD"), decoded.map { it.currencyCode })
        assertEquals(90_125_000L, decoded[0].rateMicroInrPerUnit)
        assertEquals(562_500L, decoded[1].rateMicroInrPerUnit)
        assertEquals(83_500_000L, decoded[2].rateMicroInrPerUnit)
        assertEquals(1_710_000_000_000L, decoded[2].updatedAtEpochMillis)
    }

    @Test
    fun `normalizeOfflineFxCurrencyCode rejects INR and malformed codes`() {
        assertEquals("USD", PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode(" usd "))
        assertNull(PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode("INR"))
        assertNull(PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode("inr"))
        assertNull(PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode("US"))
        assertNull(PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode("USD1"))
        assertNull(PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode(""))
        assertNull(PassbookLocalMetadataJsonCodec.normalizeOfflineFxCurrencyCode(null))
    }

    @Test
    fun `decodeOfflineFxRates ignores INR, zero, negative, and malformed entries`() {
        val raw =
            """
            [
              {"currencyCode":"INR","rateMicroInrPerUnit":1000000,"updatedAtEpochMillis":100},
              {"currencyCode":"USD","rateMicroInrPerUnit":0,"updatedAtEpochMillis":100},
              {"currencyCode":"EUR","rateMicroInrPerUnit":-500,"updatedAtEpochMillis":100},
              {"currencyCode":"GBP","rateMicroInrPerUnit":105000000,"updatedAtEpochMillis":500}
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeOfflineFxRates(raw)

        assertEquals(1, decoded.size)
        assertEquals("GBP", decoded.first().currencyCode)
        assertEquals(105_000_000L, decoded.first().rateMicroInrPerUnit)
        assertTrue(PassbookLocalMetadataJsonCodec.decodeOfflineFxRates("not json").isEmpty())
    }

    @Test
    fun `annotation codec round-trips billedInrOverridePaise and drops non-positive values`() {
        val records =
            listOf(
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn-usd-1",
                    note = "Card statement charge",
                    tags = listOf("travel"),
                    updatedAtEpochMillis = 1_710_000_000_000L,
                    billedInrOverridePaise = 169_845L,
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn-usd-2",
                    note = "Zero override ignored",
                    updatedAtEpochMillis = 1_710_000_000_001L,
                    billedInrOverridePaise = 0L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(records)
        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(encoded).associateBy { it.transactionId }

        assertEquals(169_845L, decoded.getValue("txn-usd-1").billedInrOverridePaise)
        assertNull(decoded.getValue("txn-usd-2").billedInrOverridePaise)
    }
}
