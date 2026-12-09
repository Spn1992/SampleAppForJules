package com.mysmsapp.privatesms.intelligence.classifier

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MessageClassifierBoundaryTest {
    @Test
    fun `versioned joint classifier plugin classifies Indian SMS deterministically under 20ms`() {
        val plugin = JointRuleMessageClassifierPlugin(JointSmsScorer())
        assertEquals(JointRuleMessageClassifierPlugin.PLUGIN_ID, plugin.pluginId)
        assertEquals(IntelligencePluginKind.CLASSIFIER, plugin.kind)
        assertTrue(plugin.rulePackVersion.isNotBlank())

        val sms = IncomingSms(
            messageId = "cls-1",
            sender = "AX-HDFCBK-S",
            body = "Debited INR 1,450.00 via UPI to Swiggy on 09-Dec-2026. Avl Bal INR 48,910.00",
            timestampEpochMs = 1_765_000_000_000L,
        )
        // Warm up regex/JVM JIT before measuring steady-state latency
        plugin.classify(sms)
        val startNs = System.nanoTime()
        val decision = plugin.classify(sms)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertEquals(SmsCategory.TRANSACTIONS, decision.category)
        assertEquals(plugin.rulePackVersion, decision.rulePackVersion)
        assertTrue(elapsedMs < 20.0, "Classification took ${elapsedMs}ms, exceeding 20ms budget")
    }
}
