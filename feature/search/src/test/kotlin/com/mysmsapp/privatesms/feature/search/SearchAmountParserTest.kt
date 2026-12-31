package com.mysmsapp.privatesms.feature.search

import org.junit.Assert.assertEquals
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
}
