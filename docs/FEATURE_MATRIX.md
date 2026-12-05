# Feature Matrix & SMS Organizer Parity (`docs/FEATURE_MATRIX.md`)

| Capability | SMS Organizer (Legacy) | MySMSApp Target | Current Status in Repo |
|---|---|---|---|
| Default SMS/MMS role & manifest receivers | Yes | Yes (`RoleManager.ROLE_SMS` + receivers/service) | Implemented (`:app`, `:core:telephony`) |
| Private / Hidden Conversations | Not supported (cleartext left in system DB) | Zero-cleartext `VAULT_OWNED` in SQLCipher + Tink `StreamingAead` | **Tested** (`:core:database`, `:core:security`, `:core:telephony`, `:feature:settings`) |
| 30-Day Recycle Bin with MMS Media Preservation | Partial / cleartext | Zero-cleartext `TRASH_OWNED` + 30-day `TrashPurgeWorker` | **Tested** |
| Guided Default-SMS Offboarding Restore | None | Selective/full re-materialization into `TelephonyProvider` before role switch | **Tested** (`DefaultSmsOffboardingScreen`) |
| End-to-End Passphrase-Encrypted Backups (SAF + Drive) | Unencrypted Google Drive JSON | PBKDF2-HMAC-SHA256 (600k) + AES-256-GCM (`.psmsbak` v1) | **Tested** (`:feature:backup`) |
| Verifiable Zero-Internet `offline` Build Flavor | No | Dedicated `offline` flavor without `INTERNET` permission | **Tested** (`:app`) |
| Offline FTS4 Search (excluding hidden/trashed items) | Yes | Yes (`MessageSearchFtsEntity` scoped to `PROVIDER_BACKED`) | **Tested** (`:feature:search`) |
| On-device TRAI `-P/-S/-T/-G` Smart Classification | Legacy headers only | Versioned rule packs + TRAI suffix support | Planned (Phase 4) |
| Smart OTP, Reminders, Finance Passbook & Offers | Yes | 100% offline extractors & UI hubs | Planned (Phases 4–5) |
