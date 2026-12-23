package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.telephony.custody.OfflineUrlDetector
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

/**
 * Inputs for evaluating whether a sender/message is eligible for unknown-sender quarantine.
 */
data class UnknownSenderQuarantineInput(
    val senderAddress: String?,
    val quarantineUnknownSendersEnabled: Boolean = true,
    val quarantineMode: UnknownSenderQuarantineMode =
        if (quarantineUnknownSendersEnabled) UnknownSenderQuarantineMode.ALL else UnknownSenderQuarantineMode.OFF,
    val messageBody: String? = null,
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
 * 1. Unknown-sender quarantine mode is enabled (`ALL` or `LINKS_ONLY`).
 * 2. When mode is `LINKS_ONLY`, the message body/snippet contains an offline-detected URL.
 * 3. `READ_CONTACTS` permission is granted.
 * 4. Sender address is a phone lookup candidate via [AndroidContactsResolver.isPhoneLookupCandidate]
 *    (excluding TRAI alphanumeric headers such as `VM-HDFCBK-T` and short codes such as `1909`).
 * 5. No prior outbound participation exists for the thread or sender.
 * 6. No restored non-spam single-message override exists.
 * 7. The message/thread/sender is not vaulted or suppressed.
 * 8. The sender is not in the trusted-sender allowlist.
 * 9. The sender is not a saved contact.
 */
object UnknownSenderQuarantinePolicy {
    fun isPhoneLookupCandidate(senderAddress: String?): Boolean {
        val trimmed = senderAddress?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return AndroidContactsResolver.isPhoneLookupCandidate(trimmed)
    }

    @Suppress("ReturnCount")
    fun shouldQuarantine(input: UnknownSenderQuarantineInput): Boolean {
        if (!input.quarantineUnknownSendersEnabled || !input.quarantineMode.isEnabled) return false
        if (!input.hasReadContactsPermission) return false
        if (
            input.quarantineMode == UnknownSenderQuarantineMode.LINKS_ONLY &&
            !OfflineUrlDetector.containsUrl(input.messageBody)
        ) {
            return false
        }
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
     * Checks cheaper in-memory guards (mode/toggle, `LINKS_ONLY` URL check, Direct Boot unlock,
     * `READ_CONTACTS`, and [isPhoneLookupCandidate]) before invoking any encrypted DB or
     * ContactsProvider lookups.
     */
    @Suppress("LongParameterList", "ReturnCount")
    suspend fun evaluateSuspend(
        senderAddress: String?,
        messageBody: String? = null,
        quarantineMode: suspend () -> UnknownSenderQuarantineMode = { UnknownSenderQuarantineMode.ALL },
        isQuarantineEnabled: (suspend () -> Boolean)? = null,
        isUserUnlocked: () -> Boolean,
        hasReadContactsPermission: () -> Boolean,
        isVaultSuppressed: suspend () -> Boolean,
        hasRestoredOverride: suspend () -> Boolean,
        isTrustedSender: suspend () -> Boolean,
        hasOutboundParticipation: suspend () -> Boolean,
        isSavedContact: suspend () -> Boolean,
    ): Boolean {
        val effectiveMode =
            if (isQuarantineEnabled != null) {
                if (isQuarantineEnabled()) UnknownSenderQuarantineMode.ALL else UnknownSenderQuarantineMode.OFF
            } else {
                quarantineMode()
            }
        if (!effectiveMode.isEnabled) return false
        if (effectiveMode == UnknownSenderQuarantineMode.LINKS_ONLY && !OfflineUrlDetector.containsUrl(messageBody)) {
            return false
        }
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
