package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class WaveN1141PassbookLedgerEngineErasureTest {
    @Test
    fun clearAllForErasure_clearsCompiledCustomRulesAndExtractionCache() {
        val clearCacheCalls = AtomicInteger(0)
        val engine =
            object : PassbookLedgerEngine() {
                override fun clearExtractionCache() {
                    clearCacheCalls.incrementAndGet()
                    super.clearExtractionCache()
                }
            }
        val rule = sampleCustomRule()
        engine.setCustomSmsRules(listOf(rule))
        assertTrue(engine.hasActiveCustomSmsRules())
        assertTrue(engine.matchesAnyCustomSmsRuleSender("AX-COOPBK-S"))

        val sms =
            PassbookSmsRecord(
                smsId = "sms:101",
                senderAddress = "AX-COOPBK-S",
                body = "Co-op A/c XX4321 settled 2,500.00 at Metro Mart.",
                timestampEpochMillis = 1_770_000_000_000L,
            )
        val beforeErasure =
            engine.processCorpus(
                messages = listOf(sms),
                referenceTimeEpochMillis = sms.timestampEpochMillis,
            )
        assertEquals(1, beforeErasure.allTransactions.size)

        val cacheClearsBefore = clearCacheCalls.get()
        engine.clearAllForErasure()

        assertFalse(engine.hasActiveCustomSmsRules())
        assertFalse(engine.matchesAnyCustomSmsRuleSender("AX-COOPBK-S"))
        assertEquals(cacheClearsBefore + 1, clearCacheCalls.get())

        val afterErasure =
            engine.processCorpus(
                messages = listOf(sms),
                referenceTimeEpochMillis = sms.timestampEpochMillis,
            )
        assertTrue(afterErasure.allTransactions.isEmpty())
    }

    @Test
    fun clearAllForErasure_alwaysClearsExtractionCacheEvenWhenCustomRulesAlreadyEmpty() {
        val engine = PassbookLedgerEngine()
        assertFalse(engine.hasActiveCustomSmsRules())

        val builtInSms =
            PassbookSmsRecord(
                smsId = "sms:202",
                senderAddress = "VM-HDFCBK-S",
                body = "Rs. 500.00 debited from A/c XX1234 via UPI Ref 123456789012 to Swiggy.",
                timestampEpochMillis = 1_770_000_100_000L,
            )
        engine.processCorpus(
            messages = listOf(builtInSms),
            referenceTimeEpochMillis = builtInSms.timestampEpochMillis,
        )
        assertTrue(extractionCacheSize(engine) > 0)

        // setCustomSmsRules(emptyList()) is a no-op when already empty, but clearAllForErasure() MUST clear cache.
        engine.clearAllForErasure()

        assertFalse(engine.hasActiveCustomSmsRules())
        assertEquals(0, extractionCacheSize(engine))
    }

    @Test
    fun clearAllForErasure_isThreadSafeUnderConcurrentRuleUpdatesAndProcessing() {
        val engine = PassbookLedgerEngine()
        val rule = sampleCustomRule()
        val sms =
            PassbookSmsRecord(
                smsId = "sms:303",
                senderAddress = "AX-COOPBK-S",
                body = "Your Co-op A/c XX4321 had INR 900.00 withdrawn at Bakery.",
                timestampEpochMillis = 1_770_000_200_000L,
            )
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks =
                listOf(
                    Callable {
                        repeat(50) { engine.setCustomSmsRules(listOf(rule)) }
                    },
                    Callable {
                        repeat(50) { engine.clearAllForErasure() }
                    },
                    Callable {
                        repeat(50) {
                            engine.processCorpus(
                                messages = listOf(sms),
                                referenceTimeEpochMillis = sms.timestampEpochMillis,
                            )
                        }
                    },
                    Callable {
                        repeat(50) {
                            engine.matchesAnyCustomSmsRuleSender("AX-COOPBK-S")
                            engine.hasActiveCustomSmsRules()
                        }
                    },
                )
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        engine.clearAllForErasure()
        assertFalse(engine.hasActiveCustomSmsRules())
        assertEquals(0, extractionCacheSize(engine))
    }

    private fun extractionCacheSize(engine: PassbookLedgerEngine): Int {
        val field = PassbookLedgerEngine::class.java.getDeclaredField("extractionCache")
        field.isAccessible = true
        val cache = field.get(engine) as Map<*, *>
        return cache.size
    }

    private fun sampleCustomRule(): CustomSmsParserRule =
        CustomSmsParserRule(
            ruleId = "rule-coop-1",
            senderPattern = "COOPBK",
            senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
            debitKeywords = listOf("settled"),
            creditKeywords = listOf("deposited"),
            accountKind = AccountKind.BANK_ACCOUNT,
            enabled = true,
            createdAtEpochMillis = 1_770_000_000_000L,
            updatedAtEpochMillis = 1_770_000_000_000L,
        )
}
