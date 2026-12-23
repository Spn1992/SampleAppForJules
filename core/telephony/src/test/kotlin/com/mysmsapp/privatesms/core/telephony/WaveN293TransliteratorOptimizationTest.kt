package com.mysmsapp.privatesms.core.telephony

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class WaveN293TransliteratorOptimizationTest {
    private object ReferenceTransliterator {
        private const val GSM7_SPECIAL_CHARS = "£¥èéùìòÇØøÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ¤¡ÄÖÑÜ§¿äöñüà€^{}\\[~]|"

        private val directReplacements: Map<Char, String> =
            mapOf(
                '\u2018' to "'",
                '\u2019' to "'",
                '\u201A' to "'",
                '\u201B' to "'",
                '\u2032' to "'",
                '\u0060' to "'",
                '\u00B4' to "'",
                '\u201C' to "\"",
                '\u201D' to "\"",
                '\u201E' to "\"",
                '\u201F' to "\"",
                '\u2033' to "\"",
                '\u00AB' to "\"",
                '\u00BB' to "\"",
                '\u2010' to "-",
                '\u2011' to "-",
                '\u2012' to "-",
                '\u2013' to "-",
                '\u2014' to "-",
                '\u2015' to "-",
                '\u2212' to "-",
                '\u2026' to "...",
                '\u00A0' to " ",
                '\u2007' to " ",
                '\u202F' to " ",
                '\u2022' to "*",
                '\u00B7' to ".",
                '\u0152' to "OE",
                '\u0153' to "oe",
                '\u0141' to "L",
                '\u0142' to "l",
                '\u0110' to "D",
                '\u0111' to "d",
                '\u00D7' to "x",
                '\u00F7' to "/",
                '\u00A9' to "(c)",
                '\u00AE' to "(R)",
                '\u2122' to "TM",
            )

        private val combiningMarksRegex = Regex("\\p{InCombiningDiacriticalMarks}+")

        fun transliterate(text: String): String {
            if (text.isEmpty()) return text
            val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
            val builder = StringBuilder(normalized.length)
            for (ch in normalized) {
                if (isGsm7Char(ch)) {
                    builder.append(ch)
                    continue
                }
                val direct = directReplacements[ch]
                if (direct != null) {
                    builder.append(direct)
                    continue
                }
                val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
                val stripped = combiningMarksRegex.replace(decomposed, "")
                if (stripped.isNotEmpty() && stripped.all(::isGsm7Char)) {
                    builder.append(stripped)
                } else {
                    builder.append(ch)
                }
            }
            return builder.toString()
        }

        fun hasConvertibleCharacters(text: String): Boolean {
            if (text.isEmpty()) return false
            return transliterate(text) != text
        }

        private fun isGsm7Char(ch: Char): Boolean {
            val code = ch.code
            if (code in 0x20..0x7E && ch != '`') return true
            if (ch == '\n' || ch == '\r') return true
            return ch in GSM7_SPECIAL_CHARS
        }
    }

    @Test
    fun exhaustiveBmpEquivalence_matchesReferenceForAll65536Chars() {
        for (code in 0x0000..0xFFFF) {
            val input = code.toChar().toString()
            val expectedTransliterated = ReferenceTransliterator.transliterate(input)
            val actualTransliterated = SmsSimpleCharacterTransliterator.transliterate(input)
            assertEquals(
                "transliterate mismatch at U+%04X".format(code),
                expectedTransliterated,
                actualTransliterated,
            )

            val expectedConvertible = ReferenceTransliterator.hasConvertibleCharacters(input)
            val actualConvertible = SmsSimpleCharacterTransliterator.hasConvertibleCharacters(input)
            assertEquals(
                "hasConvertibleCharacters mismatch at U+%04X".format(code),
                expectedConvertible,
                actualConvertible,
            )
        }
    }

    @Test
    fun multiCharacterEquivalence_matchesReferenceForNfdDevanagariEmojiAndMixedInputs() {
        val samples =
            listOf(
                "",
                "Hello @£\$¥€\nLine 2\r\n",
                "e\u0301",
                "i\u0308",
                "Cafe\u0301 nai\u0308ve",
                "a\u0302\u0323",
                "a\u0323\u0302",
                "e\u0302\u0301",
                "O\u0308 n\u0303 u\u0308",
                "नमस्ते 🙏 😊 🎉 👨‍👩‍👧‍👦",
                "\u0915\u093C नमस्ते",
                "“Café” — naïve résumé… it’s €5",
                "नमस्ते 😊 “hi” — naïve",
                "10 × 2 ÷ 5 = 4 ≠ 5 ™ © ®",
                "Łódź Œuvre Đorđe Å Ω K",
                "e\u0301 trailing नमस्ते 🙏",
                "Pure GSM-7 prefix then — smart dash",
            )

        for (sample in samples) {
            assertEquals(
                "transliterate mismatch for sample: $sample",
                ReferenceTransliterator.transliterate(sample),
                SmsSimpleCharacterTransliterator.transliterate(sample),
            )
            assertEquals(
                "hasConvertibleCharacters mismatch for sample: $sample",
                ReferenceTransliterator.hasConvertibleCharacters(sample),
                SmsSimpleCharacterTransliterator.hasConvertibleCharacters(sample),
            )
        }
    }

    @Test
    fun fastPaths_returnOriginalStringReferenceWithZeroStringAllocation() {
        val pureGsm7 = "Hello world! @£\$¥€ 1234567890\n".repeat(10)
        assertSame(pureGsm7, SmsSimpleCharacterTransliterator.transliterate(pureGsm7))
        assertFalse(SmsSimpleCharacterTransliterator.hasConvertibleCharacters(pureGsm7))

        val nfcDevanagariAndEmoji = "नमस्ते दुनिया 🙏😊 ".repeat(20)
        assertTrue(Normalizer.isNormalized(nfcDevanagariAndEmoji, Normalizer.Form.NFC))
        assertSame(
            nfcDevanagariAndEmoji,
            SmsSimpleCharacterTransliterator.transliterate(nfcDevanagariAndEmoji),
        )
        assertFalse(SmsSimpleCharacterTransliterator.hasConvertibleCharacters(nfcDevanagariAndEmoji))
    }

    @Test
    fun microbenchmark_optimizedTransliteratorIsFasterThanReferenceBaseline() {
        val cases =
            listOf(
                "devanagari_emoji_300" to repeatToLength("नमस्ते 🙏😊 ", 300),
                "pure_gsm7_300" to repeatToLength("Hello GSM-7 draft €10! ", 300),
                "mixed_latin_300" to repeatToLength("“Café” — naïve résumé… it’s Łódź! ", 300),
            )

        // Warmup JIT
        repeat(500) {
            for ((_, input) in cases) {
                ReferenceTransliterator.transliterate(input)
                SmsSimpleCharacterTransliterator.transliterate(input)
                ReferenceTransliterator.hasConvertibleCharacters(input)
                SmsSimpleCharacterTransliterator.hasConvertibleCharacters(input)
            }
        }

        val iterations = 2_000
        for ((label, input) in cases) {
            runBenchmarkCase(label = label, input = input, iterations = iterations)
        }
    }

    private fun repeatToLength(
        unit: String,
        targetLength: Int,
    ): String =
        buildString(targetLength + unit.length) {
            while (length < targetLength) append(unit)
        }.take(targetLength)

    private fun runBenchmarkCase(
        label: String,
        input: String,
        iterations: Int,
    ) {
        val expectedOut = ReferenceTransliterator.transliterate(input)
        val expectedConv = ReferenceTransliterator.hasConvertibleCharacters(input)
        assertEquals(expectedOut, SmsSimpleCharacterTransliterator.transliterate(input))
        assertEquals(expectedConv, SmsSimpleCharacterTransliterator.hasConvertibleCharacters(input))

        val refTransNs =
            measureMedianNanos {
                var sink = 0
                repeat(iterations) {
                    sink += ReferenceTransliterator.transliterate(input).length
                }
                sink
            }
        val optTransNs =
            measureMedianNanos {
                var sink = 0
                repeat(iterations) {
                    sink += SmsSimpleCharacterTransliterator.transliterate(input).length
                }
                sink
            }
        val refHasNs =
            measureMedianNanos {
                var sink = 0
                repeat(iterations) {
                    if (ReferenceTransliterator.hasConvertibleCharacters(input)) sink++
                }
                sink
            }
        val optHasNs =
            measureMedianNanos {
                var sink = 0
                repeat(iterations) {
                    if (SmsSimpleCharacterTransliterator.hasConvertibleCharacters(input)) sink++
                }
                sink
            }

        val transSpeedup = refTransNs.toDouble() / optTransNs.coerceAtLeast(1L).toDouble()
        val hasSpeedup = refHasNs.toDouble() / optHasNs.coerceAtLeast(1L).toDouble()
        println(
            "BENCH $label: transliterate ref=${refTransNs / 1_000}us opt=${optTransNs / 1_000}us " +
                "(${"%.2f".format(transSpeedup)}x) | hasConvertible ref=${refHasNs / 1_000}us " +
                "opt=${optHasNs / 1_000}us (${"%.2f".format(hasSpeedup)}x)",
        )

        assertTrue(
            "Expected optimized transliterate to be faster for $label (ref=${refTransNs}ns, opt=${optTransNs}ns)",
            optTransNs < refTransNs,
        )
        assertTrue(
            "Expected optimized hasConvertibleCharacters to be faster for $label " +
                "(ref=${refHasNs}ns, opt=${optHasNs}ns)",
            optHasNs < refHasNs,
        )
    }

    private fun measureMedianNanos(block: () -> Int): Long {
        val samples = LongArray(5)
        var blackhole = 0
        for (i in samples.indices) {
            val start = System.nanoTime()
            blackhole += block()
            samples[i] = System.nanoTime() - start
        }
        assertTrue(blackhole >= 0)
        samples.sort()
        return samples[samples.size / 2]
    }
}
