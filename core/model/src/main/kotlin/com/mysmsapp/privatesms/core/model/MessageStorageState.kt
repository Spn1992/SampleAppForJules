package com.mysmsapp.privatesms.core.model

/**
 * Explicit message storage ownership state on `MessageMeta` (SPEC.md Section 4.1, 4.15, 6).
 *
 * - [PROVIDER_BACKED]: Standard visible inbox/categorized message whose source of truth is
 *   Android's `TelephonyProvider` (`content://sms` / `content://mms`).
 * - [VAULT_OWNED]: Locked inside Private Conversations (Private Vault). Full SMS/MMS envelope
 *   is snapshotted in SQLCipher and MMS `_data` attachments are encrypted via Tink `StreamingAead`
 *   in app-private storage; zero cleartext rows remain in `TelephonyProvider`.
 * - [TRASH_OWNED]: Deleted into the 30-day Recycle Bin. Full SMS/MMS envelope is snapshotted in
 *   SQLCipher and MMS `_data` attachments are encrypted via Tink `StreamingAead`; zero cleartext
 *   rows remain in `TelephonyProvider`. Eligible for automatic purge after 30 days.
 */
enum class MessageStorageState {
    PROVIDER_BACKED,
    VAULT_OWNED,
    TRASH_OWNED,
    ;

    val isAppOwnedEncryptedOnly: Boolean
        get() = this == VAULT_OWNED || this == TRASH_OWNED

    val isExcludedFromInboxSearchAndNotifications: Boolean
        get() = this == VAULT_OWNED || this == TRASH_OWNED
}

enum class MessageProtocol {
    SMS,
    MMS,
}
