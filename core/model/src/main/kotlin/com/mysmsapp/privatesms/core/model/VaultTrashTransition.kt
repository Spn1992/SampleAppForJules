package com.mysmsapp.privatesms.core.model

/**
 * Explicit eight-transition state machine governing Private Vault (`VAULT_OWNED`),
 * 30-day Recycle Bin (`TRASH_OWNED`), standard Inbox (`PROVIDER_BACKED`), and permanent purge.
 */
enum class VaultTrashTransition(
    val sourceState: MessageStorageState,
    val targetState: MessageStorageState?,
    val requiresProviderSnapshotAndDelete: Boolean,
    val requiresProviderRematerialization: Boolean,
    val isPermanentPurge: Boolean,
) {
    /** 1. Move an active inbox SMS/MMS into Private Vault. */
    LOCK_INBOX_TO_VAULT(
        sourceState = MessageStorageState.PROVIDER_BACKED,
        targetState = MessageStorageState.VAULT_OWNED,
        requiresProviderSnapshotAndDelete = true,
        requiresProviderRematerialization = false,
        isPermanentPurge = false,
    ),

    /** 2. Unvault a private SMS/MMS back into standard Inbox (`TelephonyProvider`). */
    UNVAULT_TO_INBOX(
        sourceState = MessageStorageState.VAULT_OWNED,
        targetState = MessageStorageState.PROVIDER_BACKED,
        requiresProviderSnapshotAndDelete = false,
        requiresProviderRematerialization = true,
        isPermanentPurge = false,
    ),

    /** 3. Move an active inbox SMS/MMS into the 30-day Recycle Bin. */
    TRASH_FROM_INBOX(
        sourceState = MessageStorageState.PROVIDER_BACKED,
        targetState = MessageStorageState.TRASH_OWNED,
        requiresProviderSnapshotAndDelete = true,
        requiresProviderRematerialization = false,
        isPermanentPurge = false,
    ),

    /** 4. Restore a trashed SMS/MMS back into standard Inbox (`TelephonyProvider`). */
    RESTORE_TRASH_TO_INBOX(
        sourceState = MessageStorageState.TRASH_OWNED,
        targetState = MessageStorageState.PROVIDER_BACKED,
        requiresProviderSnapshotAndDelete = false,
        requiresProviderRematerialization = true,
        isPermanentPurge = false,
    ),

    /** 5. Delete a vaulted SMS/MMS into the 30-day Recycle Bin (remains encrypted, zero provider I/O). */
    TRASH_FROM_VAULT(
        sourceState = MessageStorageState.VAULT_OWNED,
        targetState = MessageStorageState.TRASH_OWNED,
        requiresProviderSnapshotAndDelete = false,
        requiresProviderRematerialization = false,
        isPermanentPurge = false,
    ),

    /** 6. Restore a trashed SMS/MMS back into Private Vault (remains encrypted, zero provider I/O). */
    RESTORE_TRASH_TO_VAULT(
        sourceState = MessageStorageState.TRASH_OWNED,
        targetState = MessageStorageState.VAULT_OWNED,
        requiresProviderSnapshotAndDelete = false,
        requiresProviderRematerialization = false,
        isPermanentPurge = false,
    ),

    /** 7. Permanently purge expired (30-day) or manually emptied Recycle Bin items & Tink ciphertext. */
    PURGE_TRASH_PERMANENTLY(
        sourceState = MessageStorageState.TRASH_OWNED,
        targetState = null,
        requiresProviderSnapshotAndDelete = false,
        requiresProviderRematerialization = false,
        isPermanentPurge = true,
    ),

    /** 8. Permanently purge Vault items & Tink ciphertext without touching `TelephonyProvider`. */
    PURGE_VAULT_PERMANENTLY(
        sourceState = MessageStorageState.VAULT_OWNED,
        targetState = null,
        requiresProviderSnapshotAndDelete = false,
        requiresProviderRematerialization = false,
        isPermanentPurge = true,
    );

    companion object {
        const val RECYCLE_BIN_RETENTION_DAYS: Long = 30L
        const val RECYCLE_BIN_RETENTION_MILLIS: Long = RECYCLE_BIN_RETENTION_DAYS * 24L * 60L * 60L * 1000L

        fun resolve(
            currentState: MessageStorageState,
            targetState: MessageStorageState?,
        ): VaultTrashTransition {
            return entries.firstOrNull {
                it.sourceState == currentState && it.targetState == targetState
            } ?: throw IllegalStateException(
                "Invalid vault/trash state transition from $currentState to ${targetState ?: "PURGED"}"
            )
        }
    }
}
