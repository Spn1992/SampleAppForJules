package com.mysmsapp.privatesms.feature.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SearchAmountParserTest {
    @Test
    fun extractCurrencyAmountEntries_parsesEuropeanDecimalCommaDotAndSpaceGroupedAmounts() {
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.FRANCE)
        for (locale in locales) {
            assertEquals(
                listOf(CurrencyAmountMatch(12.5, "EUR")),
                extractCurrencyAmountEntries("Paid €12,50 at Bakery", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(12.5, "EUR")),
                extractCurrencyAmountEntries("Paid 12,50 € at Bakery", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(12.5, "EUR")),
                extractCurrencyAmountEntries("Paid 12,50 EUR at Bakery", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(1250.5, "EUR")),
                extractCurrencyAmountEntries("Transfer €1.250,50 completed", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(1250.5, "EUR")),
                extractCurrencyAmountEntries("Transfer 1.250,50 EUR completed", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(1250.5, "EUR")),
                extractCurrencyAmountEntries("Transfer 1 250,50 € completed", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(1250.5, "EUR")),
                extractCurrencyAmountEntries("Transfer 1\u00A0250,50 € completed", locale),
            )
            assertEquals(
                listOf(CurrencyAmountMatch(1250.5, "EUR")),
                extractCurrencyAmountEntries("Transfer 1\u202F250,50 € completed", locale),
            )
        }
    }

    @Test
    fun extractCurrencyAmountEntries_preservesMixedLocaleInternationalAndIndianAmounts() {
        assertEquals(
            listOf(
                CurrencyAmountMatch(25.0, "USD"),
                CurrencyAmountMatch(50.5, "GBP"),
                CurrencyAmountMatch(125000.5, "INR"),
                CurrencyAmountMatch(1250.5, "EUR"),
                CurrencyAmountMatch(1250.5, "EUR"),
            ),
            extractCurrencyAmountEntries(
                "Charges: $25.00, £50.5, Rs. 1,25,000.50, €1.250,50, and 1 250,50 €",
                Locale.US,
            ),
        )
        assertEquals(
            listOf(CurrencyAmountMatch(1200.75, "EUR")),
            extractCurrencyAmountEntries("Invoice €1,200.75 paid", Locale.GERMANY),
        )
        assertEquals(
            listOf(CurrencyAmountMatch(12.5, "EUR")),
            extractCurrencyAmountEntries("Card 1234 €12,50 approved", Locale.GERMANY),
        )
    }

    @Test
    fun extractCurrencyAmountEntries_resolvesThreeDigitGroupingAndIgnoresMalformedOrNonCurrencyNumbers() {
        assertEquals(
            listOf(CurrencyAmountMatch(1250.0, "EUR")),
            extractCurrencyAmountEntries("Rent €1.250 due", Locale.US),
        )
        assertEquals(
            listOf(CurrencyAmountMatch(1250.0, "EUR")),
            extractCurrencyAmountEntries("Rent €1.250 due", Locale.GERMANY),
        )
        assertEquals(
            listOf(CurrencyAmountMatch(1200.0, "USD")),
            extractCurrencyAmountEntries("Rent $1,200 due", Locale.GERMANY),
        )
        assertEquals(
            listOf(CurrencyAmountMatch(1200.0, "INR")),
            extractCurrencyAmountEntries("Rs 1,200 debited", Locale.GERMANY),
        )
        assertTrue(extractCurrencyAmountEntries("Your OTP is 482910. Do not share.", Locale.GERMANY).isEmpty())
        assertTrue(extractCurrencyAmountEntries("Meeting on 12.05.2026 at 14:30", Locale.GERMANY).isEmpty())
        assertTrue(extractCurrencyAmountEntries("Invalid €12,5,0 and €12.05.2026", Locale.GERMANY).isEmpty())
    }

    @Test
    fun parseBoundInput_enforcesStrictLocaleValidationAcrossLocales() {
        assertEquals(AmountBoundInputResult.Valid(null), SearchAmountParser.parseBoundInput("   ", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Valid(12.5), SearchAmountParser.parseBoundInput("12,50", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Valid(1200.5), SearchAmountParser.parseBoundInput("1.200,50", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Invalid, SearchAmountParser.parseBoundInput("12.50", Locale.GERMANY))
        assertEquals(AmountBoundInputResult.Valid(1200.5), SearchAmountParser.parseBoundInput("1 200,50", Locale.FRANCE))
        assertEquals(AmountBoundInputResult.Valid(1200.5), SearchAmountParser.parseBoundInput("1\u202F200,50", Locale.FRANCE))
        assertEquals(AmountBoundInputResult.Valid(125000.5), SearchAmountParser.parseBoundInput("1,25,000.50", Locale.US))
        assertEquals(AmountBoundInputResult.Invalid, SearchAmountParser.parseBoundInput("12,50", Locale.US))
    }

    @Test
    fun hasMatchingCurrencyAmount_matchesExtractCurrencyAmountEntriesAcrossLocalesBoundsAndCurrencies() {
        val sampleBodies =
            listOf(
                "",
                "   ",
                "Your OTP is 482910. Do not share.",
                "Meeting on 12.05.2026 at 14:30",
                "Invalid €12,5,0 and €12.05.2026",
                "Paid €12,50 at Bakery",
                "Transfer €1.250,50 completed",
                "Transfer 1\u202F250,50 € completed",
                "Charges: $25.00, £50.5, Rs. 1,25,000.50, €1.250,50, and 1 250,50 €",
                "Rs 1,200 debited. Avl Bal: INR 45,000.00",
                "Zero fee Rs. 0.00 charged",
            )
        val filterCombinations =
            listOf(
                Triple(null, null, null),
                Triple(0.0, 0.0, null),
                Triple(12.5, 12.5, "EUR"),
                Triple(10.0, 50.0, null),
                Triple(10.0, 50.0, "USD"),
                Triple(10.0, 50.0, "GBP"),
                Triple(1000.0, 2000.0, "EUR"),
                Triple(40000.0, 50000.0, "INR"),
                Triple(100000.0, null, "INR"),
                Triple(null, 30.0, "USD"),
                Triple(500000.0, null, null),
            )
        val locales = listOf(Locale.US, Locale.GERMANY, Locale.FRANCE)
        for (locale in locales) {
            for (body in sampleBodies) {
                val extracted = extractCurrencyAmountEntries(body, locale)
                for ((minAmount, maxAmount, currency) in filterCombinations) {
                    val expected =
                        extracted.any { entry ->
                            (currency == null || entry.currencyCode == currency) &&
                                (minAmount == null || entry.value >= minAmount) &&
                                (maxAmount == null || entry.value <= maxAmount)
                        }
                    val actual =
                        SearchAmountParser.hasMatchingCurrencyAmount(
                            text = body,
                            minAmount = minAmount,
                            maxAmount = maxAmount,
                            requiredCurrencyCode = currency,
                            locale = locale,
                        )
                    assertEquals(
                        "Mismatch for locale=$locale body='$body' bounds=[$minAmount,$maxAmount] currency=$currency",
                        expected,
                        actual,
                    )
                }
            }
        }
    }

    @Test
    fun hasMatchingCurrencyAmount_handlesMultiAmountEarlyAndLateMatchesAndNonMatchingBodies() {
        val multiAmountBody = "Paid $15.00, refund €250,50, balance Rs. 1,25,000.50"
        assertTrue(SearchAmountParser.hasMatchingCurrencyAmount(multiAmountBody, locale = Locale.US))
        assertTrue(
            SearchAmountParser.hasMatchingCurrencyAmount(
                text = multiAmountBody,
                minAmount = 10.0,
                maxAmount = 20.0,
                requiredCurrencyCode = "USD",
                locale = Locale.US,
            ),
        )
        assertTrue(
            SearchAmountParser.hasMatchingCurrencyAmount(
                text = multiAmountBody,
                minAmount = 200.0,
                maxAmount = 300.0,
                requiredCurrencyCode = "EUR",
                locale = Locale.GERMANY,
            ),
        )
        assertTrue(
            SearchAmountParser.hasMatchingCurrencyAmount(
                text = multiAmountBody,
                minAmount = 100000.0,
                requiredCurrencyCode = "INR",
                locale = Locale.US,
            ),
        )
        assertFalse(
            SearchAmountParser.hasMatchingCurrencyAmount(
                text = multiAmountBody,
                minAmount = 200.0,
                maxAmount = 300.0,
                requiredCurrencyCode = "USD",
                locale = Locale.US,
            ),
        )
        assertFalse(
            SearchAmountParser.hasMatchingCurrencyAmount(
                text = "Order #12345 delivered today",
                locale = Locale.US,
            ),
        )
    }

    @Test
    fun resolveAmountFilter_normalizesReversedBoundsAndReturnsNullWhenInactive() {
        assertNull(resolveAmountFilter(SearchFilterCriteria()))
        assertNull(resolveAmountFilter(SearchFilterCriteria(minAmount = -5.0, maxAmount = Double.NaN, currencyCode = "XYZ")))

        assertEquals(
            ResolvedAmountFilter(minAmount = null, maxAmount = null, requiredCurrencyCode = null),
            resolveAmountFilter(SearchFilterCriteria(amountOnly = true)),
        )
        assertEquals(
            ResolvedAmountFilter(minAmount = 500.0, maxAmount = 5000.0, requiredCurrencyCode = "EUR"),
            resolveAmountFilter(SearchFilterCriteria(minAmount = 5000.0, maxAmount = 500.0, currencyCode = " eur ")),
        )
        assertEquals(
            ResolvedAmountFilter(minAmount = 0.0, maxAmount = null, requiredCurrencyCode = null),
            resolveAmountFilter(SearchFilterCriteria(minAmount = -0.0)),
        )
    }
}
