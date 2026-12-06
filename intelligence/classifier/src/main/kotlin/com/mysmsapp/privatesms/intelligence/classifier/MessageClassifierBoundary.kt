package com.mysmsapp.privatesms.intelligence.classifier

/**
 * Bootstrap architectural boundary for :intelligence:classifier.
 * Concrete classification rules and extractors are scheduled for Phase 4/5 per SPEC.md Section 10.
 */
enum class ClassificationStage {
    BOOTSTRAP_READY,
}

interface MessageClassifierBoundary {
    val moduleStatus: ClassificationStage
        get() = ClassificationStage.BOOTSTRAP_READY
}
