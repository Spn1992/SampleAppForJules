# Architecture (`docs/ARCHITECTURE.md`)

## 1. Architectural Principles

1. **Dual-Truth Boundary with Zero Cleartext Leakage**:
   - Active inbox messages (`PROVIDER_BACKED`) use Android's `TelephonyProvider` (`content://sms`, `content://mms`) as their canonical store so standard default-SMS behavior works seamlessly.
   - Hidden messages (`VAULT_OWNED` and `TRASH_OWNED`) use `PrivateSmsDatabase` (SQLCipher 4) + Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) as their **exclusive** canonical store, removing all cleartext rows and media files from `TelephonyProvider`.
2. **Write-Ahead Crash Recovery**:
   - State transitions (`VaultTrashStateMachine`) enforce write-ahead persistence, `FileDescriptor.sync()`, SHA-256 read-back verification, and `SuppressionTombstoneEntity` commits before executing any destructive `TelephonyProvider` delete.
3. **Clean Multi-Module Boundaries**:
   - `:core:model` (pure Kotlin JVM domain models & state machine contract)
   - `:core:security` (Keystore policy, SQLCipher key wrapper, Tink `StreamingAead`, session lock, `FLAG_SECURE`)
   - `:core:database` (Room + SQLCipher entities, `@Transaction` DAOs, explicit migrations)
   - `:core:telephony` (Provider gateway, 8-transition state machine coordinator, tombstone-aware sync reconciler, 30-day `WorkManager` purge worker, default-SMS role controller)
   - `:core:notifications` (Privacy filter suppressing notifications for `VAULT_OWNED` and `TRASH_OWNED`)
   - `:core:designsystem` (Material 3 theme & Stitch color tokens)
   - `:feature:inbox`, `:feature:search`, `:feature:backup`, `:feature:settings`
   - `:app` (Default SMS platform manifest receivers/services, `standard` vs `offline` flavors, navigation host)

## 2. State Machine Transitions

```mermaid
stateDiagram-v2
    [*] --> PROVIDER_BACKED : Incoming SMS_DELIVER / WAP_PUSH_DELIVER or Provider Sync
    PROVIDER_BACKED --> VAULT_OWNED : LOCK_TO_VAULT (Snapshot + Tink fsync + Tombstone -> Delete Provider)
    VAULT_OWNED --> PROVIDER_BACKED : UNVAULT_TO_INBOX (Insert Provider + Media -> Clear Archive & Tombstone)
    PROVIDER_BACKED --> TRASH_OWNED : TRASH_FROM_INBOX (Snapshot + Tink fsync + Tombstone -> Delete Provider)
    TRASH_OWNED --> PROVIDER_BACKED : RESTORE_TRASH_TO_INBOX (Insert Provider + Media -> Clear Archive & Tombstone)
    VAULT_OWNED --> TRASH_OWNED : TRASH_FROM_VAULT (SQLCipher-only state update, origin=VAULT_OWNED)
    TRASH_OWNED --> VAULT_OWNED : RESTORE_TRASH_TO_VAULT (SQLCipher-only state update, zero Provider writes)
    TRASH_OWNED --> [*] : PURGE_TRASH (30-day WorkManager or Empty Bin -> Delete SQLCipher & .tink)
    VAULT_OWNED --> [*] : PURGE_VAULT (Explicit permanent delete -> Delete SQLCipher & .tink)
```
