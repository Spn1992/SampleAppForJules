package com.mysmsapp.privatesms.intelligence.scam

/**
 * Bootstrap architectural boundary for :intelligence:scam.
 * Concrete classification rules and extractors are scheduled for Phase 4/5 per SPEC.md Section 10.
 */
enum class ScamSignalSeverity {
    BOOTSTRAP_READY,
    NONE,
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL,
}

interface ScamSignalBoundary {
    val moduleStatus: ScamSignalSeverity
        get() = ScamSignalSeverity.BOOTSTRAP_READY
}
