# Backup and Restore Specification

- **Boundary:** `:feature:backup` is the sole module permitted to declare `INTERNET` and `ACCESS_NETWORK_STATE` (restricted to the `standard` flavor).
- **Offline Flavor:** Supports local encrypted archive backup and restore via Android's Storage Access Framework (SAF) with zero network permissions.
- **Encryption Design (Phase 6 implementation):** Client-side key derivation (Argon2id / PBKDF2-HMAC-SHA256 >= 600,000 iterations with random 128-bit salt) wrapping a 256-bit AES-GCM content encryption key prior to writing any backup archive locally or to Google Drive `appDataFolder`.
