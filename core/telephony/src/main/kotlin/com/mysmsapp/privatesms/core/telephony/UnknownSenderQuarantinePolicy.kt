package com.mysmsapp.privatesms.core.telephony

/**
 * Inputs for evaluating whether a sender/message is eligible for unknown-sender quarantine.
 */
data class UnknownSenderQuarantineInput(
    val senderAddress: String?,
    val quarantineUnknownSendersEnabled: Boolean,
    val hasReadContactsPermission: Boolean,
    val hasOutboundParticipation: Boolean = false,
    val hasRestoredOverride: Boolean = false,
    val isVaultSuppressed: Boolean = false,
    val isTrustedSender: Boolean = false,
    val isSavedContact: Boolean = false,
)

/**
 * Single source of truth for unknown-sender quarantine eligibility across live SMS/MMS custody,
 * background inbox sorting, Quarantine UI filtering, and one-time upgrade remediation.
 *
 * A sender/message is eligible for unknown-sender quarantine ONLY when ALL of the following hold:
 * 1. Unknown-sender quarantine preference toggle is enabled.
 * 2. `READ_CONTACTS` permission is granted.
 * 3. Sender address is a phone lookup candidate via [AndroidContactsResolver.isPhoneLookupCandidate]
 *    (excluding TRAI alphanumeric headers such as `VM-HDFCBK-T` and short codes such as `1909`).
 * 4. No prior outbound participation exists for the thread or sender.
 * 5. No restored non-spam single-message override exists.
 * 6. The message/thread/sender is not vaulted or suppressed.
 * 7. The sender is not in the trusted-sender allowlist.
 * 8. The sender is not a saved contact.
 */
object UnknownSenderQuarantinePolicy {
    fun isPhoneLookupCandidate(senderAddress: String?): Boolean {
        val trimmed = senderAddress?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return AndroidContactsResolver.isPhoneLookupCandidate(trimmed)
    }

    @Suppress("ReturnCount")
    fun shouldQuarantine(input: UnknownSenderQuarantineInput): Boolean {
        if (!input.quarantineUnknownSendersEnabled) return false
        if (!input.hasReadContactsPermission) return false
        if (!isPhoneLookupCandidate(input.senderAddress)) return false
        if (input.hasOutboundParticipation) return false
        if (input.hasRestoredOverride) return false
        if (input.isVaultSuppressed) return false
        if (input.isTrustedSender) return false
        if (input.isSavedContact) return false
        return true
    }

    /**
     * Short-circuiting suspend evaluation for live SMS/MMS custody paths.
     *
     * Checks cheaper in-memory guards (toggle, Direct Boot unlock, `READ_CONTACTS`, and
     * [isPhoneLookupCandidate]) before invoking any encrypted DB or ContactsProvider lookups.
     */
    @Suppress("LongParameterList", "ReturnCount")
    suspend fun evaluateSuspend(
        senderAddress: String?,
        isQuarantineEnabled: suspend () -> Boolean,
        isUserUnlocked: () -> Boolean,
        hasReadContactsPermission: () -> Boolean,
        isVaultSuppressed: suspend () -> Boolean,
        hasRestoredOverride: suspend () -> Boolean,
        isTrustedSender: suspend () -> Boolean,
        hasOutboundParticipation: suspend () -> Boolean,
        isSavedContact: suspend () -> Boolean,
    ): Boolean {
        if (!isQuarantineEnabled()) return false
        if (!isUserUnlocked()) return false
        if (!hasReadContactsPermission()) return false
        if (!isPhoneLookupCandidate(senderAddress)) return false
        if (isVaultSuppressed()) return false
        if (hasRestoredOverride()) return false
        if (isTrustedSender()) return false
        if (hasOutboundParticipation()) return false
        if (isSavedContact()) return false
        return true
    }
}
