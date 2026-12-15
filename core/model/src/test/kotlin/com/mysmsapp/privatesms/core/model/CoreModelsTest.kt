package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoreModelsTest {
    @Test
    fun `offline flavor disables backup network capability`() {
        assertTrue(DistributionFlavor.STANDARD.supportsBackupNetwork)
        assertFalse(DistributionFlavor.OFFLINE.supportsBackupNetwork)
    }

    @Test
    fun `TRAI suffix mapping resolves transactional promotional service and government codes`() {
        assertEquals(MessageCategory.PROMOTIONS, TraiHeaderSuffix.fromSuffix('P').defaultCategory)
        assertEquals(MessageCategory.TRANSACTIONS, TraiHeaderSuffix.fromSuffix('T').defaultCategory)
        assertEquals(MessageCategory.TRANSACTIONS, TraiHeaderSuffix.fromSuffix('S').defaultCategory)
        assertEquals(MessageCategory.TRANSACTIONS, TraiHeaderSuffix.fromSuffix('G').defaultCategory)
        assertEquals(MessageCategory.GENERAL, TraiHeaderSuffix.fromSuffix('X').defaultCategory)
    }

    @Test
    fun `legacy v1 SmsMessageRecord and FinanceTransactionRecord JSON deserialize with backward-compatible defaults`() {
        val json = Json { ignoreUnknownKeys = true }
        val legacySmsJson =
            """
            {
              "address": "+919876543210",
              "timestampEpochMs": 1764900001000,
              "body": "Legacy v1 SMS",
              "isIncoming": false,
              "simSlot": 2,
              "isStarred": true,
              "category": "Transactions",
              "labels": ["Banking"],
              "providerMessageId": 42
            }
            """.trimIndent()
        val sms = json.decodeFromString<SmsMessageRecord>(legacySmsJson)
        assertNull(sms.smsType)
        assertTrue(sms.isRead)
        assertTrue(sms.isSeen)
        assertFalse(sms.isIncoming)
        assertEquals(42L, sms.providerMessageId)

        val legacyFinanceJson =
            """
            {
              "id": "tx-v1",
              "institution": "AX-HDFCBK-S",
              "isCredit": false,
              "amountMinorUnits": 150000,
              "currency": "INR",
              "maskedAccountLast4": "4821",
              "timestampEpochMs": 1764900001000,
              "sourceMessageFingerprint": "fp-1"
            }
            """.trimIndent()
        val finance = json.decodeFromString<FinanceTransactionRecord>(legacyFinanceJson)
        assertNull(finance.merchantOrPayee)
        assertNull(finance.availableBalancePaise)
        assertNull(finance.referenceId)
        assertEquals(150_000L, finance.amountMinorUnits)
    }
}
