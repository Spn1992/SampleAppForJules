package com.mysmsapp.privatesms.intelligence.scam

/**
 * Architectural boundary for `:intelligence:scam` deterministic offline phishing & scam detection.
 */
enum class ScamSignalSeverity {
    BOOTSTRAP_READY,
    NONE,
    LOW,
    MEDIUM,
    HIGH,
}

enum class ScamSignalType(
    val displayLabel: String,
) {
    PERSONAL_NUMBER_IMPERSONATION("Personal number impersonating an institution"),
    HEADER_CONTENT_MISMATCH("Sender header does not match claimed institution"),
    RISKY_URL_SHORTENER("Shortened URL hides destination"),
    RISKY_URL_IP_LITERAL("Direct IP address URL"),
    RISKY_URL_PUNYCODE("Lookalike punycode domain"),
    RISKY_URL_USERINFO_SPOOF("URL uses @ userinfo to spoof domain"),
    RISKY_URL_INSECURE_HTTP("Unencrypted HTTP link"),
    RISKY_URL_APK_DOWNLOAD("Direct Android APK download link"),
    URGENCY_COERCION_THREAT("Urgent threat or account/service suspension lure"),
}

data class ScamSignalHit(
    val type: ScamSignalType,
    val weight: Int,
    val reason: String,
)

data class ScamEvaluationInput(
    val sender: String,
    val body: String,
)

data class ScamEvaluationResult(
    val severity: ScamSignalSeverity,
    val score: Int,
    val signals: List<ScamSignalHit>,
    val summaryReason: String?,
) {
    val isSuspicious: Boolean
        get() = severity == ScamSignalSeverity.MEDIUM || severity == ScamSignalSeverity.HIGH

    val isHighRisk: Boolean
        get() = severity == ScamSignalSeverity.HIGH
}

interface ScamSignalBoundary {
    val moduleStatus: ScamSignalSeverity
        get() = ScamSignalSeverity.BOOTSTRAP_READY

    fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult =
        ScamEvaluationResult(
            severity = ScamSignalSeverity.NONE,
            score = 0,
            signals = emptyList(),
            summaryReason = null,
        )
}
