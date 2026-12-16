package com.mysmsapp.privatesms.intelligence.classifier

import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride

/**
 * Architectural boundary for `:intelligence:classifier` on-device message classification.
 */
enum class ClassificationStage {
    BOOTSTRAP_READY,
    DETERMINISTIC_RULES_V1,
}

interface MessageClassifierBoundary {
    val moduleStatus: ClassificationStage
        get() = ClassificationStage.BOOTSTRAP_READY

    fun classify(
        sms: IncomingSms,
        scopedRules: List<ScopedMoveRule> = emptyList(),
        singleMessageOverrides: Map<String, SingleMessageOverride> = emptyMap(),
    ): ClassificationDecision? = null
}
