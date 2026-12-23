package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookManualCashDirectionCodecTest {
    @Test
    fun encodeAndDecodeManualCashExpenses_roundTripsCreditDirectionAndDefaultsDebit() {
        val records =
            listOf(
                PassbookManualCashExpenseWireRecord(
                    id = "cash_income_1",
                    merchantName = "Freelance Client",
                    amountPaise = 150_000L,
                    category = null,
                    occurredAtEpochMillis = 1_765_100_000_000L,
                    note = "Design work",
                    tags = listOf("freelance"),
                    updatedAtEpochMillis = 1_765_100_000_000L,
                    state = FinancialTransactionState.POSTED_EXPENSE.name,
                    direction = TransactionDirection.CREDIT.name,
                ),
                PassbookManualCashExpenseWireRecord(
                    id = "cash_expense_1",
                    merchantName = "Auto Rickshaw",
                    amountPaise = 8_000L,
                    category = "TRANSPORT",
                    occurredAtEpochMillis = 1_765_000_000_000L,
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 1_765_000_000_000L,
                    state = FinancialTransactionState.POSTED_EXPENSE.name,
                    direction = TransactionDirection.DEBIT.name,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(records)
        val parsed = Json.parseToJsonElement(encoded).jsonArray
        assertEquals(TransactionDirection.CREDIT.name, parsed[0].jsonObject["direction"]?.jsonPrimitive?.content)
        assertFalse(parsed[1].jsonObject.containsKey("direction"))

        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(encoded)
        assertEquals(2, decoded.size)
        assertEquals(TransactionDirection.CREDIT.name, decoded[0].direction)
        assertEquals(TransactionDirection.DEBIT.name, decoded[1].direction)
    }

    @Test
    fun decodeManualCashExpenses_missingOrUnknownDirectionDefaultsToDebit() {
        val legacyJson =
            """
            [
              {
                "id": "legacy_no_direction",
                "merchantName": "Tea Stall",
                "amountPaise": 5000,
                "occurredAtEpochMillis": 1765000001000
              },
              {
                "id": "invalid_direction",
                "merchantName": "Bakery",
                "amountPaise": 12000,
                "occurredAtEpochMillis": 1765000002000,
                "direction": "UNKNOWN_DIR"
              },
              {
                "id": "lowercase_credit",
                "merchantName": "Cash Gift",
                "amountPaise": 50000,
                "occurredAtEpochMillis": 1765000003000,
                "direction": "credit"
              }
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(legacyJson)
        assertEquals(3, decoded.size)
        assertEquals(TransactionDirection.CREDIT.name, decoded[0].direction)
        assertEquals(TransactionDirection.DEBIT.name, decoded[1].direction)
        assertEquals(TransactionDirection.DEBIT.name, decoded[2].direction)
    }

    @Test
    fun financialTransaction_amountOverrideHelpersReportOriginalAndOverriddenState() {
        val base =
            FinancialTransaction(
                id = "txn_1",
                sourceSmsId = "sms_1",
                accountId = "hdfc_4821",
                institution = "HDFC Bank",
                last4 = "4821",
                accountKind = AccountKind.BANK_ACCOUNT,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                amountPaise = 50_000L,
                merchantRaw = "Store",
                merchantDisplayName = "Store",
                merchantNormalized = "store",
                occurredAtEpochMillis = 1_765_000_000_000L,
            )

        assertFalse(base.hasAmountOverride)
        assertEquals(50_000L, base.effectiveParsedAmountPaise)

        val overridden = base.copy(amountPaise = 42_500L, parsedAmountPaise = 50_000L)
        assertTrue(overridden.hasAmountOverride)
        assertEquals(50_000L, overridden.effectiveParsedAmountPaise)

        val matchingParsed = base.copy(amountPaise = 50_000L, parsedAmountPaise = 50_000L)
        assertFalse(matchingParsed.hasAmountOverride)
    }
}
