package com.mysmsapp.privatesms.intelligence.rules

/**
 * Bootstrap architectural boundary for :intelligence:rules.
 * Concrete classification rules and extractors are scheduled for Phase 4/5 per SPEC.md Section 10.
 */
enum class RuleVersion {
    BOOTSTRAP_READY,
}

interface RulePackContract {
    val moduleStatus: RuleVersion
        get() = RuleVersion.BOOTSTRAP_READY
}
