package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class WaveN48MultiCurrencySmsExtractorTest {
    private val scorer = JointSmsScorer()
    private val engine = PassbookLedgerEngine(scorer = scorer)
    private val refTime = Instant.parse("2026-03-15T10:00:00Z").toEpochMilli()

    @Test
    fun `extracts ISO-4217 foreign currency card spends across major currencies`() {
        val cases =
            listOf(
                Triple("USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-03-26. Avl Limit: INR 1,45,000.00", "USD", 2000L),
                Triple("EUR 15.50 spent on ICICI Credit Card XX5678 at SPOTIFY EUROPE on 15-03-26.", "EUR", 1550L),
                Triple("GBP 42.00 debited from Axis Bank Card XX9012 at LONDON TRANSPORT on 15-03-26.", "GBP", 4200L),
                Triple("AED 125.00 spent on SBI Card XX3456 at DUBAI DUTY FREE on 15-03-26.", "AED", 12500L),
                Triple("SGD 18.40 spent on Kotak Card XX7890 at CHANGI AIRPORT on 15-03-26.", "SGD", 1840L),
                Triple("CAD 30.00 spent on HDFC Bank Card XX1234 at AIR CANADA on 15-03-26.", "CAD", 3000L),
                Triple("AUD 25.00 spent on ICICI Credit Card XX5678 at SYDNEY CAFE on 15-03-26.", "AUD", 2500L),
                Triple("JPY 1500 spent on HDFC Bank Card XX1234 at TOKYO RAIL on 15-03-26.", "JPY", 1500L),
                Triple("CHF 19.95 spent on Axis Bank Card XX9012 at SWISS RAIL on 15-03-26.", "CHF", 1995L),
                Triple("THB 450.00 spent on SBI Card XX3456 at BANGKOK METRO on 15-03-26.", "THB", 45000L),
                Triple("MYR 88.50 spent on Kotak Card XX7890 at KUALA LUMPUR HOTEL on 15-03-26.", "MYR", 8850L),
            )

        cases.forEachIndexed { idx, (body, expectedCurrency, expectedMinorUnits) ->
            val sms = IncomingSms("sms-iso-$idx", "AD-HDFCBK-T", body, refTime)
            val txn =
                engine
                    .processClassifiedBatch(listOf(sms to scorer.classify(sms, includeTemplateHash = false)))
                    .allTransactions
                    .singleOrNull()
            assertNotNull("Expected transaction for $expectedCurrency: $body", txn)
            assertEquals("Currency mismatch for $body", expectedCurrency, txn!!.currencyCode)
            assertEquals("Amount mismatch for $body", expectedMinorUnits, txn.amountPaise)
            assertFalse("Foreign currency transaction must not report isInr=true", txn.isInr)
            assertEquals(TransactionDirection.DEBIT, txn.direction)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, txn.state)
        }
    }

    @Test
    fun `extracts currency symbol prefixed foreign spends`() {
        val cases =
            listOf(
                Triple("Spent $20.00 on HDFC Bank Card XX1234 at GITHUB on 15-03-26.", "USD", 2000L),
                Triple("US$19.99 debited from ICICI Card XX5678 at CURSOR AI on 15-03-26.", "USD", 1999L),
                Triple("€15.50 spent on Axis Bank Card XX9012 at BOOKING COM on 15-03-26.", "EUR", 1550L),
                Triple("£42.00 spent on SBI Card XX3456 at BRITISH AIRWAYS on 15-03-26.", "GBP", 4200L),
                Triple("S$18.40 spent on Kotak Card XX7890 at GRAB SINGAPORE on 15-03-26.", "SGD", 1840L),
            )

        val extractor = IndianFinancialSmsExtractor()
        cases.forEachIndexed { idx, (body, expectedCurrency, expectedMinorUnits) ->
            val record = PassbookSmsRecord("sms-sym-$idx", "AD-HDFCBK-T", body, refTime)
            val txn = extractor.extract(record)
            assertNotNull("Expected transaction for symbol $expectedCurrency: $body", txn)
            assertEquals(expectedCurrency, txn!!.currencyCode)
            assertEquals(expectedMinorUnits, txn.amountPaise)
        }
    }

    @Test
    fun `rejects false positives containing stray symbols, OTPs, or English words containing currency substrings`() {
        val falsePositives =
            listOf(
                "Your OTP is 482910 for USD 20.00 transaction on HDFC Bank Card XX1234. Do not share.",
                "Get up to $50 cashback offer! Apply now for HDFC Bank Credit Card.",
                "Your annual audit 2026 report for account XX1234 is ready to download.",
                "Celebrating a decade 10 years of banking with ICICI Bank Card XX5678.",
                "New feature 500MB/s gbps fiber plan activated on your account.",
                "Stray $ sign without amount spent on HDFC Bank Card XX1234.",
            )

        falsePositives.forEachIndexed { idx, body ->
            val sms = IncomingSms("sms-fp-$idx", "AD-HDFCBK-T", body, refTime)
            val txn =
                engine
                    .processClassifiedBatch(listOf(sms to scorer.classify(sms, includeTemplateHash = false)))
                    .allTransactions
                    .singleOrNull()
            assertNull("Expected false positive rejected: $body", txn)
        }
    }

    @Test
    fun `PassbookLedgerEngine segregates foreign currency debits from INR netSpendPaise`() {
        val inputs =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-inr-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs 500.00 spent on HDFC Bank Card XX1234 at SWIGGY on 15-03-26.",
                    timestampEpochMillis = refTime,
                ),
                PassbookSmsRecord(
                    smsId = "sms-usd-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-03-26.",
                    timestampEpochMillis = refTime + 1_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-usd-2",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Spent $10.50 on HDFC Bank Card XX1234 at GITHUB on 15-03-26.",
                    timestampEpochMillis = refTime + 2_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-eur-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "EUR 15.50 spent on HDFC Bank Card XX1234 at SPOTIFY on 15-03-26.",
                    timestampEpochMillis = refTime + 3_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-jpy-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "JPY 1500 spent on HDFC Bank Card XX1234 at TOKYO RAIL on 15-03-26.",
                    timestampEpochMillis = refTime + 4_000L,
                ),
            )

        val summary = engine.processCorpus(inputs, referenceTimeEpochMillis = refTime + 10_000L)
        assertEquals(50_000L, summary.netSpendPaise)
        assertEquals(1, summary.settledExpenseCount)
        assertEquals(5, summary.settledActivity.size)
        assertEquals(
            linkedMapOf("EUR" to 1_550L, "JPY" to 1_500L, "USD" to 3_050L),
            summary.foreignCurrencySpendByCode,
        )
        assertTrue(summary.settledActivity.any { it.currencyCode == FinancialTransaction.DEFAULT_CURRENCY_CODE })
        assertEquals(2, summary.settledActivity.count { it.currencyCode == "USD" })
    }
}
