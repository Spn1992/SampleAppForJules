package com.mysmsapp.privatesms.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN279RegexBlockRuleMatcherTest {
    @Test
    fun validate_acceptsSafeRegexPatterns() {
        val safePatterns =
            listOf(
                """https?://\S+""",
                """(loan|prize)\s+\d{3,6}""",
                """^\+1415\d{4}$""",
                """bit\.ly/[a-z0-9]+""",
            )
        for (pattern in safePatterns) {
            val result = SafeRegexRuleSupport.validate(pattern)
            assertTrue("Expected safe pattern to pass: $pattern", result is RegexRuleValidationResult.Valid)
        }
    }

    @Test
    fun validate_rejectsBlankTooLongControlCharsAndSyntaxErrors() {
        assertEquals(
            RegexRuleValidationError.EMPTY,
            (SafeRegexRuleSupport.validate("   ") as RegexRuleValidationResult.Invalid).error,
        )
        assertEquals(
            RegexRuleValidationError.TOO_LONG,
            (
                SafeRegexRuleSupport.validate(
                    "a".repeat(SafeRegexRuleSupport.MAX_REGEX_PATTERN_LENGTH + 1),
                ) as RegexRuleValidationResult.Invalid
            ).error,
        )
        assertEquals(
            RegexRuleValidationError.INVALID_SYNTAX,
            (SafeRegexRuleSupport.validate("promo\nlink") as RegexRuleValidationResult.Invalid).error,
        )
        assertEquals(
            RegexRuleValidationError.INVALID_SYNTAX,
            (SafeRegexRuleSupport.validate("[unclosed") as RegexRuleValidationResult.Invalid).error,
        )
    }

    @Test
    fun validate_rejectsNestedQuantifiersBackreferencesAndLookarounds() {
        val nested =
            listOf(
                "(a+)+",
                "(a*)*",
                "([a-z]+){2,}",
                "(foo|bar+)+",
            )
        for (pattern in nested) {
            val result = SafeRegexRuleSupport.validate(pattern)
            assertTrue("Expected nested quantifier rejection for $pattern", result is RegexRuleValidationResult.Invalid)
            assertEquals(RegexRuleValidationError.UNSAFE_NESTED_QUANTIFIER, (result as RegexRuleValidationResult.Invalid).error)
        }

        val backrefs = listOf("""(win)\1""", """(\d+)-\1""")
        for (pattern in backrefs) {
            val result = SafeRegexRuleSupport.validate(pattern)
            assertTrue("Expected backreference rejection for $pattern", result is RegexRuleValidationResult.Invalid)
            assertEquals(RegexRuleValidationError.UNSAFE_BACKREFERENCE, (result as RegexRuleValidationResult.Invalid).error)
        }

        val lookarounds = listOf("(?=promo)link", "(?!otp)code", "(?<=rs)100", "(?<!bank)alert")
        for (pattern in lookarounds) {
            val result = SafeRegexRuleSupport.validate(pattern)
            assertTrue("Expected lookaround rejection for $pattern", result is RegexRuleValidationResult.Invalid)
            assertEquals(RegexRuleValidationError.UNSAFE_LOOKAROUND, (result as RegexRuleValidationResult.Invalid).error)
        }
    }

    @Test
    fun matchesSafely_failsOpenWhenStepBudgetExceeded() {
        val valid = SafeRegexRuleSupport.validate("a+b") as RegexRuleValidationResult.Valid
        val longInput = "a".repeat(200) + "b"
        // Tiny budget forces step budget breach -> fail open (false) without throwing
        assertFalse(SafeRegexRuleSupport.matchesSafely(valid.compiled, longInput, maxSteps = 5))
        // Generous budget matches normally
        assertTrue(SafeRegexRuleSupport.matchesSafely(valid.compiled, longInput, maxSteps = 10_000))
    }

    @Test
    fun blockRuleMatcher_matchesRegexOnBodyAndSender() {
        val matcher = BlockRuleMatcher(FakeBlockRuleDao())
        val compiled =
            BlockRuleMatcher.compileRules(
                listOf(
                    regexRuleEntity("r-regex-1", """(crypto|airdrop)\s+https?://\S+"""),
                    regexRuleEntity("r-regex-2", """^\+1900\d{4}$"""),
                ),
            )

        assertEquals(
            "r-regex-1",
            matcher
                .findMatchingRule(
                    compiledRules = compiled,
                    senderAddress = "+919876543210",
                    messageBody = "Claim your CRYPTO https://scam.example/win now",
                    isSavedContact = false,
                )?.ruleId,
        )
        assertEquals(
            "r-regex-2",
            matcher
                .findMatchingRule(
                    compiledRules = compiled,
                    senderAddress = "+19001234",
                    messageBody = "Regular text",
                    isSavedContact = false,
                )?.ruleId,
        )
        assertNull(
            matcher.findMatchingRule(
                compiledRules = compiled,
                senderAddress = "+919876543210",
                messageBody = "Dinner at 8pm?",
                isSavedContact = false,
            ),
        )
    }

    @Test
    fun blockRuleMatcher_respectsTrustedAllowlistForRegexRules() {
        val matcher = BlockRuleMatcher(FakeBlockRuleDao())
        val compiled =
            BlockRuleMatcher.compileRules(
                listOf(
                    regexRuleEntity("r-regex-1", """(crypto|airdrop)\s+https?://\S+"""),
                    regexRuleEntity("r-regex-2", """^\+1900\d{4}$"""),
                ),
            )
        val trustedEntities =
            listOf(
                trustedSenderEntity("t-1", "+919876543210"),
                trustedSenderEntity("t-2", "+19001234"),
            )

        assertNull(
            matcher.findMatchingRule(
                compiledRules = compiled,
                trustedSenders = trustedEntities,
                senderAddress = "+919876543210",
                messageBody = "Claim your CRYPTO https://scam.example/win now",
                isSavedContact = false,
            ),
        )
        assertNull(
            matcher.findMatchingRule(
                compiledRules = compiled,
                trustedSenders = trustedEntities,
                senderAddress = "+19001234",
                messageBody = "Regular text",
                isSavedContact = false,
            ),
        )
    }

    private fun regexRuleEntity(
        ruleId: String,
        pattern: String,
    ): BlockRuleEntity =
        BlockRuleEntity(
            ruleId = ruleId,
            ruleType = CompiledBlockRuleKind.REGEX.name,
            pattern = pattern,
            normalizedPattern = pattern,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        )

    private fun trustedSenderEntity(
        trustedId: String,
        address: String,
    ): TrustedSenderEntity =
        TrustedSenderEntity(
            trustedId = trustedId,
            normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(address),
            displayAddress = address,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        )

    @Test
    fun blockRuleMatcher_treatsMalformedOrUnsafeLegacyRegexRulesAsInactive() {
        val matcher = BlockRuleMatcher(FakeBlockRuleDao())
        val malformedRule =
            BlockRuleEntity(
                ruleId = "r-bad-syntax",
                ruleType = CompiledBlockRuleKind.REGEX.name,
                pattern = "[unclosed",
                normalizedPattern = "[unclosed",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val unsafeRule =
            BlockRuleEntity(
                ruleId = "r-redos",
                ruleType = CompiledBlockRuleKind.REGEX.name,
                pattern = "(a+)+$",
                normalizedPattern = "(a+)+$",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val validRule =
            BlockRuleEntity(
                ruleId = "r-ok",
                ruleType = CompiledBlockRuleKind.REGEX.name,
                pattern = """lottery\s+winner""",
                normalizedPattern = """lottery\s+winner""",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )

        val compiled = BlockRuleMatcher.compileRules(listOf(malformedRule, unsafeRule, validRule))
        assertNull(matcher.findMatchingRule(compiled, "+919999999999", "aaaaaaaaaaaaaa!", isSavedContact = false))
        assertNotNull(
            matcher.findMatchingRule(compiled, "+919999999999", "You are a lottery winner", isSavedContact = false),
        )
    }

    private class FakeBlockRuleDao : BlockRuleDao {
        override suspend fun upsertRule(rule: BlockRuleEntity) = Unit

        override suspend fun upsertRules(rules: List<BlockRuleEntity>) = Unit

        override suspend fun deleteRuleById(ruleId: String) = Unit

        override suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity> = emptyList()

        override suspend fun updateRulesEnabledChunk(
            ruleIds: List<String>,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int = 0

        override suspend fun deleteByTypeAndPattern(
            ruleType: String,
            normalizedPattern: String,
        ) = Unit

        override fun observeAllRules() = kotlinx.coroutines.flow.flowOf(emptyList<BlockRuleEntity>())

        override suspend fun getAllRules(): List<BlockRuleEntity> = emptyList()

        override suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity> = emptyList()

        override suspend fun getRuleById(ruleId: String): BlockRuleEntity? = getAllRules().firstOrNull { it.ruleId == ruleId }

        override suspend fun updateRuleEnabled(
            ruleId: String,
            isEnabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun updateRulePattern(
            ruleId: String,
            ruleType: String,
            pattern: String,
            normalizedPattern: String,
            updatedAtEpochMillis: Long,
        ): Int = 0
    }
}
