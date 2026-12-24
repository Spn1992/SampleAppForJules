package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookRefundLinkWireRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookLocalMetadataCodecParityTest {
    @Test
    fun hiddenAccountIds_trimsDropsBlanksDeduplicatesAndMatchesSharedCodec() {
        val rawIds = setOf("  HDFC-1234  ", "HDFC-1234", "", "   ", "  AXIS-9999 ")

        val encoded = PassbookLocalMetadataCodec.encodeHiddenAccountIds(rawIds)
        val expectedEncoded = PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(rawIds)

        assertEquals(expectedEncoded, encoded)
        assertEquals("""["AXIS-9999","HDFC-1234"]""", encoded)
        assertEquals(
            setOf("AXIS-9999", "HDFC-1234"),
            PassbookLocalMetadataCodec.decodeHiddenAccountIds(
                """["  AXIS-9999  ", "HDFC-1234", "  ", "", "HDFC-1234", {"nested":true}, null]""",
            ),
        )
        assertTrue(PassbookLocalMetadataCodec.decodeHiddenAccountIds(null).isEmpty())
        assertTrue(PassbookLocalMetadataCodec.decodeHiddenAccountIds("{broken").isEmpty())
    }

    @Test
    fun accountNicknames_preservesWhitespacePaddedKeysAndMatchesSharedCodec() {
        val rawJson =
            """{"  HDFC-1234  ": "  Salary Account  ", "AXIS-9999": "   ", "": "Ignored", "bad": 42}"""

        val decoded = PassbookLocalMetadataCodec.decodeAccountNicknames(rawJson)
        val expectedDecoded = PassbookLocalMetadataJsonCodec.decodeAccountNicknames(rawJson)

        assertEquals(expectedDecoded, decoded)
        assertEquals(mapOf("HDFC-1234" to "Salary Account"), decoded)

        val inputNicknames =
            mapOf(
                "  ZETA-2  " to "  Rent  ",
                "ALPHA-1" to "  ${"A".repeat(60)}  ",
                "   " to "Ignored",
                "BLANK-VAL" to "   ",
            )
        val encoded = PassbookLocalMetadataCodec.encodeAccountNicknames(inputNicknames)
        assertEquals(PassbookLocalMetadataJsonCodec.encodeAccountNicknames(inputNicknames), encoded)
        assertEquals(
            mapOf("ALPHA-1" to "A".repeat(48), "ZETA-2" to "Rent"),
            PassbookLocalMetadataCodec.decodeAccountNicknames(encoded),
        )
        assertTrue(PassbookLocalMetadataCodec.decodeAccountNicknames("[broken").isEmpty())
    }

    @Test
    fun refundLinks_matchesSharedCodecEncodingDecodingAndNormalization() {
        val links =
            listOf(
                RefundLink(
                    refundTransactionId = "  txn_refund_2  ",
                    debitTransactionId = "  txn_debit_2  ",
                    appliedAmountPaise = 15_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
                RefundLink(
                    refundTransactionId = "txn_refund_1",
                    debitTransactionId = "txn_debit_1",
                    appliedAmountPaise = 25_000L,
                    updatedAtEpochMillis = 3_000L,
                ),
                RefundLink(
                    refundTransactionId = "txn_self",
                    debitTransactionId = "txn_self",
                    appliedAmountPaise = 5_000L,
                    updatedAtEpochMillis = 4_000L,
                ),
                RefundLink(
                    refundTransactionId = "txn_zero",
                    debitTransactionId = "txn_debit_3",
                    appliedAmountPaise = 0L,
                    updatedAtEpochMillis = 5_000L,
                ),
            )
        val wireRecords =
            links.map { link ->
                PassbookRefundLinkWireRecord(
                    refundTransactionId = link.refundTransactionId,
                    debitTransactionId = link.debitTransactionId,
                    appliedAmountPaise = link.appliedAmountPaise,
                    updatedAtEpochMillis = link.updatedAtEpochMillis,
                )
            }

        val encoded = PassbookLocalMetadataCodec.encodeRefundLinks(links)
        assertEquals(PassbookLocalMetadataJsonCodec.encodeRefundLinks(wireRecords), encoded)

        val decoded = PassbookLocalMetadataCodec.decodeRefundLinks(encoded)
        assertEquals(
            listOf(
                RefundLink("txn_refund_1", "txn_debit_1", 25_000L, 3_000L),
                RefundLink("txn_refund_2", "txn_debit_2", 15_000L, 2_000L),
            ),
            decoded,
        )
        assertTrue(PassbookLocalMetadataCodec.decodeRefundLinks("{not-an-array}").isEmpty())
    }

    @Test
    fun readSnapshotAndDecodeSnapshot_shareDecodingWhilePreservingSeedAnnotationsBehavior() {
        val expense =
            ManualCashExpense(
                id = "cash_1",
                merchantName = "Local Cafe",
                amountPaise = 12_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = 1_762_000_000_000L,
                note = "Morning coffee",
                tags = listOf("coffee"),
                updatedAtEpochMillis = 1_762_000_000_000L,
            )
        val refundLink = RefundLink("txn_refund_1", "txn_debit_1", 10_000L, 1_762_000_010_000L)
        val openingBalance = CashWalletOpeningBalance(50_000L, 1_762_000_000_000L, 1_762_000_005_000L)
        val entities =
            listOf(
                metadataEntity(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES,
                    PassbookLocalMetadataCodec.encodeManualExpenses(listOf(expense)),
                ),
                metadataEntity(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
                    """["  HDFC-1234  ", "HDFC-1234"]""",
                ),
                metadataEntity(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES,
                    """{"  HDFC-1234  ": "  Salary  "}""",
                ),
                metadataEntity(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS,
                    PassbookLocalMetadataCodec.encodeRefundLinks(listOf(refundLink)),
                ),
                metadataEntity(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                    "15",
                ),
                metadataEntity(
                    RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE,
                    PassbookLocalMetadataCodec.encodeCashWalletOpeningBalance(openingBalance),
                ),
            )

        val readSnapshot = runBlocking { PassbookLocalMetadataCodec.readSnapshot(InMemoryAppMetadataDao(entities)) }
        val decodedSnapshot = PassbookLocalMetadataCodec.decodeSnapshot(entities)

        assertEquals(listOf(expense), readSnapshot.expenses)
        assertEquals(readSnapshot.expenses, decodedSnapshot.expenses)
        assertEquals(setOf("HDFC-1234"), readSnapshot.hiddenAccountIds)
        assertEquals(readSnapshot.hiddenAccountIds, decodedSnapshot.hiddenAccountIds)
        assertEquals(mapOf("HDFC-1234" to "Salary"), readSnapshot.accountNicknames)
        assertEquals(readSnapshot.accountNicknames, decodedSnapshot.accountNicknames)
        assertEquals(listOf(refundLink), readSnapshot.refundLinks)
        assertEquals(readSnapshot.refundLinks, decodedSnapshot.refundLinks)
        assertEquals(15, readSnapshot.financialMonthStartDay)
        assertEquals(readSnapshot.financialMonthStartDay, decodedSnapshot.financialMonthStartDay)
        assertEquals(openingBalance, readSnapshot.cashWalletOpeningBalance)
        assertEquals(readSnapshot.cashWalletOpeningBalance, decodedSnapshot.cashWalletOpeningBalance)
        assertFalse(readSnapshot.annotations.containsKey(expense.id))
        assertTrue(decodedSnapshot.annotations.containsKey(expense.id))
        assertEquals("Morning coffee", decodedSnapshot.annotations.getValue(expense.id).note)
    }

    private fun metadataEntity(
        key: String,
        value: String,
    ): AppMetadataEntity =
        AppMetadataEntity(
            metadataKey = key,
            metadataValue = value,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 2_000L,
        )

    private class InMemoryAppMetadataDao(
        initialEntities: List<AppMetadataEntity>,
    ) : AppMetadataDao {
        private val entries = initialEntities.associateByTo(LinkedHashMap()) { it.metadataKey }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(entries[key])

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries[entity.metadataKey] = entity
        }

        override suspend fun deleteByKey(key: String) {
            entries.remove(key)
        }
    }
}
