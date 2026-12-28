package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN982ManualTransferCodecTest {
    @Test
    fun legacyJsonWithoutAccountOrTransferFields_decodesToCashWalletDefaults() {
        val legacyJson =
            """
            [
              {
                "id": "cash_legacy_1",
                "merchantName": "Local Kirana",
                "amountPaise": 12500,
                "category": "GROCERIES",
                "occurredAtEpochMillis": 1765000000000,
                "note": "Milk",
                "tags": ["daily"],
                "updatedAtEpochMillis": 1765000000000,
                "state": "POSTED_EXPENSE"
              }
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(legacyJson)
        assertEquals(1, decoded.size)
        val record = decoded.single()
        assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID, record.accountId)
        assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_INSTITUTION, record.institution)
        assertEquals(AccountKind.WALLET.name, record.accountKind)
        assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_LAST4, record.last4)
        assertNull(record.counterpartyAccountId)
        assertEquals(TransactionDirection.DEBIT.name, record.direction)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE.name, record.state)
    }

    @Test
    @Suppress("LongMethod")
    fun encodeAndDecode_roundTripsNonCashAccountAndTransferFields() {
        val transfer =
            PassbookManualCashExpenseWireRecord(
                id = "cash_transfer_1",
                merchantName = "ATM Withdrawal",
                amountPaise = 200_000L,
                category = "FOOD_AND_DINING",
                occurredAtEpochMillis = 1_765_200_000_000L,
                note = "Cash withdrawal",
                tags = listOf("atm"),
                updatedAtEpochMillis = 1_765_200_000_000L,
                state = FinancialTransactionState.POSTED_EXPENSE.name,
                direction = TransactionDirection.NEUTRAL.name,
                accountId = "bank_hdfc_4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT.name,
                last4 = "4321",
                counterpartyAccountId = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
            )
        val bankExpense =
            PassbookManualCashExpenseWireRecord(
                id = "cash_bank_exp_1",
                merchantName = "Missed UPI Coffee",
                amountPaise = 18_000L,
                category = "FOOD_AND_DINING",
                occurredAtEpochMillis = 1_765_100_000_000L,
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = 1_765_100_000_000L,
                state = FinancialTransactionState.POSTED_EXPENSE.name,
                direction = TransactionDirection.DEBIT.name,
                accountId = "bank_sbi_9876",
                institution = "SBI",
                accountKind = AccountKind.BANK_ACCOUNT.name,
                last4 = "9876",
                counterpartyAccountId = null,
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(listOf(bankExpense, transfer))
        val parsedArray = Json.parseToJsonElement(encoded).jsonArray
        val firstObj = parsedArray[0].jsonObject
        assertEquals("bank_hdfc_4321", firstObj["accountId"]?.jsonPrimitive?.content)
        assertEquals("HDFC Bank", firstObj["institution"]?.jsonPrimitive?.content)
        assertEquals(AccountKind.BANK_ACCOUNT.name, firstObj["accountKind"]?.jsonPrimitive?.content)
        assertEquals("4321", firstObj["last4"]?.jsonPrimitive?.content)
        assertEquals(
            PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
            firstObj["counterpartyAccountId"]?.jsonPrimitive?.content,
        )
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER.name, firstObj["state"]?.jsonPrimitive?.content)
        assertEquals(TransactionDirection.NEUTRAL.name, firstObj["direction"]?.jsonPrimitive?.content)
        assertEquals("", firstObj["category"]?.jsonPrimitive?.content)

        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(encoded)
        assertEquals(2, decoded.size)

        val decodedTransfer = decoded[0]
        assertEquals("cash_transfer_1", decodedTransfer.id)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER.name, decodedTransfer.state)
        assertEquals(TransactionDirection.NEUTRAL.name, decodedTransfer.direction)
        assertNull(decodedTransfer.category)
        assertEquals("bank_hdfc_4321", decodedTransfer.accountId)
        assertEquals("HDFC Bank", decodedTransfer.institution)
        assertEquals(AccountKind.BANK_ACCOUNT.name, decodedTransfer.accountKind)
        assertEquals("4321", decodedTransfer.last4)
        assertEquals(
            PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
            decodedTransfer.counterpartyAccountId,
        )

        val decodedBankExpense = decoded[1]
        assertEquals("bank_sbi_9876", decodedBankExpense.accountId)
        assertEquals("SBI", decodedBankExpense.institution)
        assertEquals(AccountKind.BANK_ACCOUNT.name, decodedBankExpense.accountKind)
        assertEquals("9876", decodedBankExpense.last4)
        assertNull(decodedBankExpense.counterpartyAccountId)
    }

    @Test
    fun codec_enforcesMaskedLast4AndDropsSameAccountCounterparty() {
        val rawJson =
            """
            [
              {
                "id": "cash_masked_1",
                "merchantName": "Self Transfer Attempt",
                "amountPaise": 50000,
                "occurredAtEpochMillis": 1765000000000,
                "direction": "NEUTRAL",
                "accountId": "bank_hdfc_4321",
                "institution": "HDFC Bank",
                "accountKind": "BANK_ACCOUNT",
                "last4": "4111111111114321",
                "counterpartyAccountId": "bank_hdfc_4321"
              },
              {
                "id": "cash_bad_last4",
                "merchantName": "Bad Digits",
                "amountPaise": 10000,
                "occurredAtEpochMillis": 1764000000000,
                "last4": "abc"
              }
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(rawJson)
        assertEquals(2, decoded.size)
        assertEquals("4321", decoded[0].last4)
        assertNull(decoded[0].counterpartyAccountId)
        assertEquals(PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_LAST4, decoded[1].last4)
    }

    @Test
    fun stateAndDirectionHelpers_identifyTransferSemantics() {
        assertTrue(FinancialTransactionState.INTERNAL_TRANSFER.isInternalTransfer)
        assertFalse(FinancialTransactionState.POSTED_EXPENSE.isInternalTransfer)
        assertFalse(FinancialTransactionState.INTERNAL_TRANSFER.countsTowardNetSpend)
        assertTrue(TransactionDirection.NEUTRAL.isTransferDirection)
        assertFalse(TransactionDirection.DEBIT.isTransferDirection)
        assertFalse(TransactionDirection.CREDIT.isTransferDirection)
    }
}
