package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockRuleMatcherExtendedAndSnapshotTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `BlockRuleMatcher compiles and matches WILDCARD, NON_NUMERIC, and INTERNATIONAL_PREFIX rules`() {
        val wildcardRule =
            BlockRuleEntity(
                ruleId = "r-wild",
                ruleType = "WILDCARD",
                pattern = "98765????0",
                normalizedPattern = "98765????0",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        val nonNumericRule =
            BlockRuleEntity(
                ruleId = "r-nonnum",
                ruleType = "NON_NUMERIC",
                pattern = BlockRuleMatcher.NON_NUMERIC_PATTERN,
                normalizedPattern = BlockRuleMatcher.NON_NUMERIC_PATTERN,
                createdAtEpochMillis = 2L,
                updatedAtEpochMillis = 2L,
            )
        val ukIntlRule =
            BlockRuleEntity(
                ruleId = "r-intl-uk",
                ruleType = "INTERNATIONAL_PREFIX",
                pattern = "+44",
                normalizedPattern = "+44",
                createdAtEpochMillis = 3L,
                updatedAtEpochMillis = 3L,
            )

        val compiled = BlockRuleMatcher.compileRules(listOf(wildcardRule, nonNumericRule, ukIntlRule))
        assertEquals(3, compiled.size)

        assertEquals("r-wild", BlockRuleMatcher.findMatchingRule(compiled, "+91 98765-43210")?.ruleId)
        assertEquals("r-wild", BlockRuleMatcher.findMatchingRule(compiled, "9876500000")?.ruleId)
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "+919876543219"))

        assertEquals("r-nonnum", BlockRuleMatcher.findMatchingRule(compiled, "VM-LOANAD-P")?.ruleId)
        assertEquals("r-nonnum", BlockRuleMatcher.findMatchingRule(compiled, "PROMO")?.ruleId)
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "+919111122222"))

        assertEquals("r-intl-uk", BlockRuleMatcher.findMatchingRule(compiled, "+44 7700 900123")?.ruleId)
        assertEquals("r-intl-uk", BlockRuleMatcher.findMatchingRule(compiled, "00447700900123")?.ruleId)
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "447700900123"))
        assertNull(BlockRuleMatcher.findMatchingRule(compiled, "+914412345678"))
    }

    @Test
    fun `BlockRuleMatcher handles non-local international prefix rules and ReDoS-safe wildcard globs`() {
        val nonLocalRule =
            BlockRuleEntity(
                ruleId = "r-intl-nonlocal",
                ruleType = "INTERNATIONAL_PREFIX",
                pattern = "*",
                normalizedPattern = "NON_LOCAL:+91",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        val compiledNonLocal = BlockRuleMatcher.compileRules(listOf(nonLocalRule))
        assertEquals("r-intl-nonlocal", BlockRuleMatcher.findMatchingRule(compiledNonLocal, "+1 800 555 0199")?.ruleId)
        assertEquals("r-intl-nonlocal", BlockRuleMatcher.findMatchingRule(compiledNonLocal, "00447700900123")?.ruleId)
        assertNull(BlockRuleMatcher.findMatchingRule(compiledNonLocal, "+91 98765 43210"))
        assertNull(BlockRuleMatcher.findMatchingRule(compiledNonLocal, "9876543210"))

        val redosRule =
            BlockRuleEntity(
                ruleId = "r-redos",
                ruleType = "WILDCARD",
                pattern = "*A".repeat(14) + "B",
                normalizedPattern = "*A".repeat(14) + "B",
                createdAtEpochMillis = 2L,
                updatedAtEpochMillis = 2L,
            )
        val compiledRedos = BlockRuleMatcher.compileRules(listOf(redosRule))
        assertFalse(compiledRedos.isEmpty)
        val startNanos = System.nanoTime()
        assertNull(BlockRuleMatcher.findMatchingRule(compiledRedos, "A".repeat(28) + "X"))
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L
        assertTrue("Expected linear-time glob matching, took $elapsedMillis ms", elapsedMillis < 250L)
        assertEquals("r-redos", BlockRuleMatcher.findMatchingRule(compiledRedos, "A".repeat(28) + "B")?.ruleId)
    }

    @Test
    @Suppress("LongMethod")
    fun `loadCompiledSnapshot enforces all seven rule types while exempting TrustedSenderDao allowlist`() =
        runTest {
            val blockRuleDao = db.blockRuleDao()
            val trustedSenderDao = db.trustedSenderDao()
            val matcher = BlockRuleMatcher(blockRuleDao = blockRuleDao, trustedSenderDao = trustedSenderDao)
            val now = 1_765_000_000_000L

            blockRuleDao.upsertRules(
                listOf(
                    BlockRuleEntity("r-prefix", BlockRuleType.PREFIX.name, "+919820", "+919820", now, now),
                    BlockRuleEntity("r-keyword", BlockRuleType.KEYWORD.name, "instant loan", "instant loan", now, now),
                    BlockRuleEntity("r-wild", "WILDCARD", "+1800*", "+1800*", now, now),
                    BlockRuleEntity(
                        "r-nonnum",
                        "NON_NUMERIC",
                        BlockRuleMatcher.NON_NUMERIC_PATTERN,
                        BlockRuleMatcher.NON_NUMERIC_PATTERN,
                        now,
                        now,
                    ),
                    BlockRuleEntity("r-intl", "INTERNATIONAL_PREFIX", "+44", "+44", now, now),
                ),
            )
            trustedSenderDao.upsert(
                TrustedSenderEntity(
                    trustedId = "ts-bank",
                    displayAddress = "AD-HDFCBK-S",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("AD-HDFCBK-S"),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            trustedSenderDao.upsert(
                TrustedSenderEntity(
                    trustedId = "ts-uk",
                    displayAddress = "+44 7700 900123",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+44 7700 900123"),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            trustedSenderDao.upsert(
                TrustedSenderEntity(
                    trustedId = "ts-local",
                    displayAddress = "+91 98201 44120",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+91 98201 44120"),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val snapshot = matcher.loadCompiledSnapshot()
            assertFalse(snapshot.isEmpty)
            assertEquals(5, snapshot.ruleCount)
            assertTrue(snapshot.hasTrustedSenders)

            // Untrusted senders matching extended and broad rules are blocked
            assertTrue(matcher.isBlocked(snapshot, "+1 800 555 0199", "Promo", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "VM-SPAMCO-P", "Promo", isSavedContact = false))
            assertTrue(matcher.isBlocked(snapshot, "+44 7700 900999", "Overseas alert", isSavedContact = false))
            assertNotNull(matcher.findMatchingRule(snapshot, "+919820999999", "Normal message", isSavedContact = false))

            // Trusted senders bypass PREFIX, KEYWORD, WILDCARD, NON_NUMERIC, and INTERNATIONAL_PREFIX
            assertFalse(matcher.isBlocked(snapshot, "AD-HDFCBK-S", "Get instant loan now", isSavedContact = false))
            assertFalse(matcher.isBlocked(snapshot, "+447700900123", "Get instant loan now", isSavedContact = false))
            assertFalse(matcher.isBlocked(snapshot, "9820144120", "Get instant loan now", isSavedContact = false))
            assertNull(matcher.findMatchingRule(snapshot, "+91 98201 44120", "Get instant loan now", isSavedContact = false))
        }

    @Test
    fun `loadCompiledSnapshot loads trusted senders even when block_rules table is empty`() =
        runTest {
            val matcher = BlockRuleMatcher(blockRuleDao = db.blockRuleDao(), trustedSenderDao = db.trustedSenderDao())
            val now = 1_765_000_000_000L
            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "ts-rescued",
                    displayAddress = "+91 98201 44120",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+91 98201 44120"),
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val snapshot = matcher.loadCompiledSnapshot()
            assertEquals(0, snapshot.ruleCount)
            assertTrue(snapshot.hasTrustedSenders)
            assertTrue(matcher.isTrustedSender(snapshot, "+919820144120"))
            assertTrue(matcher.isTrustedSender(snapshot, "9820144120"))
            assertFalse(matcher.isTrustedSender(snapshot, "+919800000000"))
        }
}
