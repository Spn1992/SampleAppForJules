package com.mysmsapp.privatesms.intelligence.extractors

/**
 * Bootstrap architectural boundary for :intelligence:extractors.
 * Concrete classification rules and extractors are scheduled for Phase 4/5 per SPEC.md Section 10.
 */
enum class ExtractorKind {
    BOOTSTRAP_READY,
    SETTLED_RRN_PASSBOOK_READY,
}

interface SmartCardExtractorBoundary {
    val moduleStatus: ExtractorKind
        get() = ExtractorKind.BOOTSTRAP_READY
}
