package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookLocalMetadataJsonCodecTest {
    @Test
    fun metadataKeyConstants_matchLegacyRoomAppMetadataKeys() {
        assertEquals(
            "passbook_local_manual_cash_expenses_json",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
        )
        assertEquals(
            "passbook_local_transaction_annotations_json",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS,
        )
        assertEquals(
            "passbook_local_hidden_account_ids_json",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_HIDDEN_ACCOUNTS,
        )
        assertEquals(
            "passbook_local_account_nicknames_json",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_ACCOUNT_NICKNAMES,
        )
        assertEquals(
            "passbook_local_refund_links_json",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_REFUND_LINKS,
        )
    }

    @Test
    fun decodeManualCashExpenses_parsesLegacyOrgJsonPayloadAndAppliesFallbacks() {
        val legacyJson =
            """
            [
              "skip-non-object",
              42,
              null,
              {
                "id": "cash_older",
                "merchantName": "  Tea Stall  ",
                "amountPaise": 5000,
                "category": "FOOD",
                "occurredAtEpochMillis": 1700000001000,
                "note": "  Chai  ",
                "tags": ["#Cash", "cash", "  #Tea ", "", 123],
                "state": "unknown_state",
                "extraUnknownField": true
              },
              {
                "id": "cash_newer",
                "merchantName": "Metro",
                "amountPaise": 12000,
                "category": "",
                "occurredAtEpochMillis": 1700000005000,
                "updatedAtEpochMillis": 1700000009000,
                "state": "internal_transfer"
              },
              {
                "id": "cash_invalid_zero_amount",
                "merchantName": "Zero",
                "amountPaise": 0,
                "occurredAtEpochMillis": 1700000006000
              }
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(legacyJson)

        assertEquals(2, decoded.size)
        // Sorted descending by occurredAtEpochMillis
        assertEquals("cash_newer", decoded[0].id)
        assertEquals("Metro", decoded[0].merchantName)
        assertNull(decoded[0].category)
        assertEquals(1700000009000L, decoded[0].updatedAtEpochMillis)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER.name, decoded[0].state)

        assertEquals("cash_older", decoded[1].id)
        assertEquals("Tea Stall", decoded[1].merchantName)
        assertEquals("FOOD", decoded[1].category)
        assertEquals("Chai", decoded[1].note)
        assertEquals(listOf("Cash", "Tea", "123"), decoded[1].tags)
        // Missing updatedAtEpochMillis falls back to occurredAtEpochMillis
        assertEquals(1700000001000L, decoded[1].updatedAtEpochMillis)
        // Unknown state falls back to POSTED_EXPENSE
        assertEquals(FinancialTransactionState.POSTED_EXPENSE.name, decoded[1].state)
    }

    @Test
    fun encodeManualCashExpenses_sortsDescendingNormalizesStateAndEmitsExact9FieldSchema() {
        val older =
            PassbookManualCashExpenseWireRecord(
                id = "cash_1",
                merchantName = "Auto",
                amountPaise = 8000L,
                category = null,
                occurredAtEpochMillis = 1000L,
                note = "Ride",
                tags = listOf("commute"),
                updatedAtEpochMillis = 1500L,
                state = "credit_card_upi_spend",
            )
        val newer =
            PassbookManualCashExpenseWireRecord(
                id = "cash_2",
                merchantName = "Lunch",
                amountPaise = 25000L,
                category = "FOOD",
                occurredAtEpochMillis = 5000L,
                note = "",
                tags = emptyList(),
                updatedAtEpochMillis = 5000L,
                state = "invalid_state",
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(listOf(older, newer))
        val parsed = Json.parseToJsonElement(encoded).jsonArray

        assertEquals(2, parsed.size)
        val firstObj = parsed[0].jsonObject
        val secondObj = parsed[1].jsonObject
        val expectedKeys =
            setOf(
                "id",
                "merchantName",
                "amountPaise",
                "category",
                "occurredAtEpochMillis",
                "note",
                "tags",
                "updatedAtEpochMillis",
                "state",
            )
        assertEquals(expectedKeys, firstObj.keys)
        assertEquals("cash_2", firstObj["id"]?.jsonPrimitive?.content)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE.name, firstObj["state"]?.jsonPrimitive?.content)
        assertEquals("cash_1", secondObj["id"]?.jsonPrimitive?.content)
        assertEquals("", secondObj["category"]?.jsonPrimitive?.content)
        assertEquals(FinancialTransactionState.CREDIT_CARD_UPI_SPEND.name, secondObj["state"]?.jsonPrimitive?.content)
    }

    @Test
    fun decodeAndEncodeAnnotations_preserves4FieldSchemaAndFallbackSemantics() {
        val legacyJson =
            """
            [
              "not-an-object",
              {"transactionId": "", "note": "blank id"},
              {"transactionId": "txn_empty", "note": "  ", "tags": []},
              {"transactionId": "txn_sms:10", "note": "  Dinner  ", "tags": ["#Food", "food", "Friends"]},
              {"transactionId": "txn_sms:10", "note": "Updated Dinner", "tags": ["friends"], "updatedAtEpochMillis": 9999}
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(legacyJson)
        assertEquals(1, decoded.size)
        assertEquals("txn_sms:10", decoded.single().transactionId)
        assertEquals("Updated Dinner", decoded.single().note)
        assertEquals(listOf("friends"), decoded.single().tags)
        assertEquals(9999L, decoded.single().updatedAtEpochMillis)

        // Missing updatedAtEpochMillis falls back to 0L
        val missingUpdatedAt =
            PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(
                """[{"transactionId":"txn_sms:20","note":"Coffee"}]""",
            )
        assertEquals(1, missingUpdatedAt.size)
        assertEquals(0L, missingUpdatedAt.single().updatedAtEpochMillis)

        val encoded =
            PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
                listOf(
                    decoded.single(),
                    PassbookTransactionAnnotationWireRecord(transactionId = "skip_blank", note = "  ", tags = emptyList()),
                ),
            )
        val parsed = Json.parseToJsonElement(encoded).jsonArray
        assertEquals(1, parsed.size)
        assertEquals(
            setOf("transactionId", "note", "tags", "updatedAtEpochMillis"),
            parsed[0].jsonObject.keys,
        )
    }

    @Test
    fun malformedAndBlankInputs_returnEmptyCollectionsWithoutThrowing() {
        assertTrue(PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeManualCashExpenses("   ").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeManualCashExpenses("{not-an-array}").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeManualCashExpenses("[broken").isEmpty())

        assertTrue(PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations("").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations("{}").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations("[broken").isEmpty())
    }

    @Test
    fun normalizeTagList_trimsStripsHashAndDeduplicatesCaseInsensitively() {
        val result =
            PassbookLocalMetadataJsonCodec.normalizeTagList(
                listOf(" #Travel ", "travel", "##", "  ", "#Work", "WORK", "Personal"),
            )
        assertEquals(listOf("Travel", "#", "Work", "Personal"), result)
    }

    @Test
    fun decodeAndEncodeHiddenAccountIds_sortsTrimsDeduplicatesAndHandlesMalformedInputs() {
        val decoded =
            PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds(
                """["  hdfc:1234  ", "", "   ", {"nested": true}, null, "axis:9999", "hdfc:1234"]""",
            )
        assertEquals(setOf("hdfc:1234", "axis:9999"), decoded)

        val encoded = PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(setOf("  zeta:2 ", "alpha:1", "", "alpha:1"))
        val parsed = Json.parseToJsonElement(encoded).jsonArray
        assertEquals(listOf("alpha:1", "zeta:2"), parsed.map { it.jsonPrimitive.content })

        assertTrue(PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds("  ").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds("{}").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds("[broken").isEmpty())
    }

    @Test
    fun decodeAndEncodeAccountNicknames_normalizesTruncatesSortsAndHandlesMalformedInputs() {
        val longNickname = "A".repeat(60)
        assertEquals("", PassbookLocalMetadataJsonCodec.normalizeAccountNickname("   "))
        assertEquals(48, PassbookLocalMetadataJsonCodec.normalizeAccountNickname("  $longNickname  ").length)

        val decoded =
            PassbookLocalMetadataJsonCodec.decodeAccountNicknames(
                """{"  hdfc:1234  ": "  Salary Account  ", "": "ignored", "axis:9999": "   ", "icici:4321": "$longNickname", "bad": {"nested": true}}""",
            )
        assertEquals(
            mapOf(
                "hdfc:1234" to "Salary Account",
                "icici:4321" to "A".repeat(48),
            ),
            decoded,
        )

        val encoded =
            PassbookLocalMetadataJsonCodec.encodeAccountNicknames(
                mapOf(
                    "zeta:2" to "  Rent  ",
                    "alpha:1" to "  $longNickname  ",
                    "blank_val" to "   ",
                    "   " to "Ignored",
                ),
            )
        val parsed = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(listOf("alpha:1", "zeta:2"), parsed.keys.toList())
        assertEquals("A".repeat(48), parsed["alpha:1"]?.jsonPrimitive?.content)
        assertEquals("Rent", parsed["zeta:2"]?.jsonPrimitive?.content)

        assertTrue(PassbookLocalMetadataJsonCodec.decodeAccountNicknames(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeAccountNicknames("").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeAccountNicknames("[]").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeAccountNicknames("{broken").isEmpty())
    }

    @Test
    fun decodeAndEncodeRefundLinks_matchesFinanceWireSchemaNormalizesSortsAndRejectsInvalidEntries() {
        val rawJson =
            """
            [
              "not-an-object",
              {"refundTransactionId": "", "debitTransactionId": "txn_sms:1", "appliedAmountPaise": 1000},
              {"refundTransactionId": "txn_sms:10", "debitTransactionId": "", "appliedAmountPaise": 1000},
              {"refundTransactionId": "txn_sms:10", "debitTransactionId": "txn_sms:10", "appliedAmountPaise": 1000},
              {"refundTransactionId": "txn_sms:10", "debitTransactionId": "txn_sms:1", "appliedAmountPaise": 0},
              {"refundTransactionId": "txn_sms:10", "debitTransactionId": "txn_sms:1", "appliedAmountPaise": -50},
              {"refundTransactionId": "  txn_sms:200  ", "debitTransactionId": "  txn_sms:100  ", "appliedAmountPaise": 25000, "updatedAtEpochMillis": 1000},
              {"refundTransactionId": "txn_sms:200", "debitTransactionId": "txn_sms:101", "appliedAmountPaise": 30000, "updatedAtEpochMillis": 2000},
              {"refundTransactionId": "txn_sms:300", "debitTransactionId": "manual_cash_7", "appliedAmountPaise": 15000, "updatedAtEpochMillis": 2000}
            ]
            """.trimIndent()

        val decoded = PassbookLocalMetadataJsonCodec.decodeRefundLinks(rawJson)
        assertEquals(2, decoded.size)
        // Sorted by updatedAtEpochMillis desc, then refundTransactionId asc
        assertEquals("txn_sms:200", decoded[0].refundTransactionId)
        assertEquals("txn_sms:101", decoded[0].debitTransactionId)
        assertEquals(30000L, decoded[0].appliedAmountPaise)
        assertEquals(2000L, decoded[0].updatedAtEpochMillis)

        assertEquals("txn_sms:300", decoded[1].refundTransactionId)
        assertEquals("manual_cash_7", decoded[1].debitTransactionId)
        assertEquals(15000L, decoded[1].appliedAmountPaise)
        assertEquals(2000L, decoded[1].updatedAtEpochMillis)

        val encoded =
            PassbookLocalMetadataJsonCodec.encodeRefundLinks(
                listOf(
                    decoded[1],
                    decoded[0],
                    PassbookRefundLinkWireRecord("txn_sms:400", "txn_sms:400", 500L, 9999L),
                ),
            )
        val parsed = Json.parseToJsonElement(encoded).jsonArray
        assertEquals(2, parsed.size)
        val expectedKeys =
            setOf("refundTransactionId", "debitTransactionId", "appliedAmountPaise", "updatedAtEpochMillis")
        assertEquals(expectedKeys, parsed[0].jsonObject.keys)
        assertEquals("txn_sms:200", parsed[0].jsonObject["refundTransactionId"]?.jsonPrimitive?.content)
        assertEquals("txn_sms:300", parsed[1].jsonObject["refundTransactionId"]?.jsonPrimitive?.content)

        assertTrue(PassbookLocalMetadataJsonCodec.decodeRefundLinks(null).isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeRefundLinks("  ").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeRefundLinks("{}").isEmpty())
        assertTrue(PassbookLocalMetadataJsonCodec.decodeRefundLinks("[broken").isEmpty())
    }

    @Test
    fun decodeAndEncodeAnnotations_roundTripsExcludedFromSpendAndPersonalShareWithLegacyCompatibility() {
        val records =
            listOf(
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_excluded_only",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 1000L,
                    excludedFromSpend = true,
                    personalSharePaise = null,
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_split_only",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 2000L,
                    excludedFromSpend = false,
                    personalSharePaise = 45000L,
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_full",
                    note = "Split dinner",
                    tags = listOf("friends"),
                    updatedAtEpochMillis = 3000L,
                    excludedFromSpend = false,
                    personalSharePaise = 25000L,
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(records)
        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(encoded)
        assertEquals(3, decoded.size)

        val byId = decoded.associateBy { it.transactionId }
        assertTrue(byId.getValue("txn_excluded_only").excludedFromSpend)
        assertNull(byId.getValue("txn_excluded_only").personalSharePaise)

        assertEquals(false, byId.getValue("txn_split_only").excludedFromSpend)
        assertEquals(45000L, byId.getValue("txn_split_only").personalSharePaise)

        assertEquals(false, byId.getValue("txn_full").excludedFromSpend)
        assertEquals(25000L, byId.getValue("txn_full").personalSharePaise)
        assertEquals("Split dinner", byId.getValue("txn_full").note)
        assertEquals(listOf("friends"), byId.getValue("txn_full").tags)

        // Non-positive personalSharePaise is ignored on decode
        val invalidShare =
            PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(
                """[{"transactionId":"txn_bad_share","personalSharePaise":0},{"transactionId":"txn_neg","personalSharePaise":-100}]""",
            )
        assertTrue(invalidShare.isEmpty())
    }

    @Test
    fun financialTransaction_countsTowardMonthlyIncome_includesSettledCreditsAndExcludesRefundsTransfersAndMandates() {
        fun sampleTxn(
            direction: TransactionDirection,
            state: FinancialTransactionState,
            merchantRaw: String = "ACME CORP SALARY",
            amountPaise: Long = 100_000_00L,
        ) = FinancialTransaction(
            id = "txn_test",
            sourceSmsId = "sms_1",
            accountId = "hdfc_4321",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            state = state,
            merchantRaw = merchantRaw,
            merchantNormalized = merchantRaw,
            merchantDisplayName = merchantRaw,
            amountPaise = amountPaise,
            occurredAtEpochMillis = 1_700_000_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = direction,
        )

        assertTrue(
            sampleTxn(TransactionDirection.CREDIT, FinancialTransactionState.POSTED_EXPENSE).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(TransactionDirection.DEBIT, FinancialTransactionState.POSTED_EXPENSE).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(TransactionDirection.CREDIT, FinancialTransactionState.INTERNAL_TRANSFER).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(TransactionDirection.CREDIT, FinancialTransactionState.UPCOMING_MANDATE).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(TransactionDirection.CREDIT, FinancialTransactionState.MANDATE_REGISTRATION).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(
                TransactionDirection.CREDIT,
                FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "AMAZON REFUND",
            ).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(
                TransactionDirection.CREDIT,
                FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "UPI REVERSAL TXN",
            ).countsTowardMonthlyIncome,
        )
        assertEquals(
            false,
            sampleTxn(
                TransactionDirection.CREDIT,
                FinancialTransactionState.POSTED_EXPENSE,
                amountPaise = 0L,
            ).countsTowardMonthlyIncome,
        )
    }

    @Test
    fun financialMonthStartDay_codecEncodesDecodesAndNormalizesWithin1To28() {
        assertEquals(
            "passbook_local_financial_month_start_day",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
        )
        assertEquals("1", PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(0))
        assertEquals("1", PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(-5))
        assertEquals("1", PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(1))
        assertEquals("25", PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(25))
        assertEquals("28", PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(28))
        assertEquals("28", PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(31))

        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(null))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(""))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("   "))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("not-a-number"))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("0"))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("-3"))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("29"))
        assertEquals(1, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("31"))
        assertEquals(15, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(" 15 "))
        assertEquals(25, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("25"))
        assertEquals(28, PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay("28"))
    }

    @Test
    @Suppress("LongMethod")
    fun decodeAndEncodeAnnotations_roundTripsCategorySplitsAndPreservesLegacyCompatibility() {
        val records =
            listOf(
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_split_only",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 4000L,
                    categorySplits =
                        listOf(
                            PassbookCategorySplitWireRecord(
                                categoryKey = "builtin:GROCERIES",
                                amountPaise = 70000L,
                                note = "  Weekly produce  ",
                            ),
                            PassbookCategorySplitWireRecord(
                                categoryKey = "custom:household",
                                amountPaise = 30000L,
                                note = "",
                            ),
                            PassbookCategorySplitWireRecord(
                                categoryKey = "builtin:FOOD",
                                amountPaise = 0L,
                                note = "ignored zero",
                            ),
                            PassbookCategorySplitWireRecord(
                                categoryKey = "   ",
                                amountPaise = 5000L,
                                note = "ignored blank key",
                            ),
                        ),
                ),
                PassbookTransactionAnnotationWireRecord(
                    transactionId = "txn_excluded_clears_splits",
                    note = "",
                    tags = emptyList(),
                    updatedAtEpochMillis = 5000L,
                    excludedFromSpend = true,
                    categorySplits =
                        listOf(
                            PassbookCategorySplitWireRecord(
                                categoryKey = "builtin:FOOD",
                                amountPaise = 10000L,
                            ),
                        ),
                ),
            )

        val encoded = PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(records)
        val parsed = Json.parseToJsonElement(encoded).jsonArray
        assertEquals(2, parsed.size)

        val decoded = PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(encoded)
        val byId = decoded.associateBy { it.transactionId }
        assertEquals(2, byId.size)

        val splitOnly = byId.getValue("txn_split_only")
        assertEquals(2, splitOnly.categorySplits.size)
        assertEquals("builtin:GROCERIES", splitOnly.categorySplits[0].categoryKey)
        assertEquals(70000L, splitOnly.categorySplits[0].amountPaise)
        assertEquals("Weekly produce", splitOnly.categorySplits[0].note)
        assertEquals("custom:household", splitOnly.categorySplits[1].categoryKey)
        assertEquals(30000L, splitOnly.categorySplits[1].amountPaise)
        assertEquals("", splitOnly.categorySplits[1].note)

        val excluded = byId.getValue("txn_excluded_clears_splits")
        assertTrue(excluded.excludedFromSpend)
        assertTrue(excluded.categorySplits.isEmpty())

        // Legacy JSON without categorySplits decodes cleanly with empty list
        val legacyDecoded =
            PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(
                """[{"transactionId":"txn_legacy","note":"Old","tags":["food"],"updatedAtEpochMillis":123}]""",
            )
        assertEquals(1, legacyDecoded.size)
        assertTrue(legacyDecoded.single().categorySplits.isEmpty())

        // Annotation with only invalid splits is dropped on decode
        val invalidSplits =
            PassbookLocalMetadataJsonCodec.decodeTransactionAnnotations(
                """[{"transactionId":"txn_bad_splits","categorySplits":[{"categoryKey":"builtin:FOOD","amountPaise":0},{"categoryKey":"","amountPaise":100}]}]""",
            )
        assertTrue(invalidSplits.isEmpty())
    }

    @Test
    @Suppress("LongMethod")
    fun cashWalletOpeningBalance_codecRoundTripsValidRecordsAndRejectsInvalidPayloads() {
        assertEquals(
            "passbook_local_cash_wallet_opening_balance_json",
            PassbookLocalMetadataJsonCodec.METADATA_KEY_CASH_WALLET_OPENING_BALANCE,
        )

        val record =
            PassbookCashWalletOpeningBalanceWireRecord(
                openingBalancePaise = 500_000L,
                effectiveDateEpochMillis = 1_762_000_000_000L,
                updatedAtEpochMillis = 1_762_050_000_000L,
            )
        val encoded = PassbookLocalMetadataJsonCodec.encodeCashWalletOpeningBalance(record)
        val parsed = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(
            setOf("openingBalancePaise", "effectiveDateEpochMillis", "updatedAtEpochMillis"),
            parsed.keys,
        )
        assertEquals(record, PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(encoded))

        // Zero opening balance is valid.
        val zeroRecord =
            PassbookCashWalletOpeningBalanceWireRecord(
                openingBalancePaise = 0L,
                effectiveDateEpochMillis = 1_762_000_000_000L,
                updatedAtEpochMillis = 1_762_000_000_000L,
            )
        assertEquals(
            zeroRecord,
            PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(
                PassbookLocalMetadataJsonCodec.encodeCashWalletOpeningBalance(zeroRecord),
            ),
        )

        // Missing updatedAtEpochMillis falls back to effectiveDateEpochMillis.
        val fallbackDecoded =
            PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(
                """{"openingBalancePaise":250000,"effectiveDateEpochMillis":1762000000000}""",
            )
        assertEquals(
            PassbookCashWalletOpeningBalanceWireRecord(
                openingBalancePaise = 250_000L,
                effectiveDateEpochMillis = 1_762_000_000_000L,
                updatedAtEpochMillis = 1_762_000_000_000L,
            ),
            fallbackDecoded,
        )

        // Malformed, negative, and missing required fields return null.
        assertNull(PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(null))
        assertNull(PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(""))
        assertNull(PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance("   "))
        assertNull(PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance("[]"))
        assertNull(PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance("{broken"))
        assertNull(
            PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(
                """{"openingBalancePaise":-100,"effectiveDateEpochMillis":1762000000000}""",
            ),
        )
        assertNull(
            PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(
                """{"openingBalancePaise":1000,"effectiveDateEpochMillis":0}""",
            ),
        )
        assertNull(
            PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(
                """{"openingBalancePaise":1000}""",
            ),
        )
    }
}
