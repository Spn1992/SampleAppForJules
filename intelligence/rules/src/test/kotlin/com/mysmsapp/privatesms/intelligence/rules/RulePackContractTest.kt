package com.mysmsapp.privatesms.intelligence.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RulePackContractTest {
    @Test
    fun `offline rule pack asset reader loads bundled Indian SMS rule pack`() {
        val raw = OfflineRulePackAssetReader.readText(RulePackLoader.DEFAULT_RESOURCE_PATH)
        assertTrue(raw.contains("\"version\""))
        val descriptor = RulePackDescriptor(
            packId = "classifier.joint_trai",
            version = RulePackLoader.loadDefault().config.version,
            assetPath = RulePackLoader.DEFAULT_RESOURCE_PATH,
        )
        val contract = object : RulePackContract {
            override val descriptor: RulePackDescriptor = descriptor
        }
        assertEquals("1.0.0", contract.descriptor.version)
    }
}
