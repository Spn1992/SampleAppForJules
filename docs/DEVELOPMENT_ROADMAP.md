# Development Roadmap (`docs/DEVELOPMENT_ROADMAP.md`)

| Phase | Milestone | Status |
|---|---|---|
| **Foundation & Storage State Machine** | Multi-module Gradle architecture, SQLCipher + Tink `StreamingAead` attachment store, explicit `PROVIDER_BACKED` / `VAULT_OWNED` / `TRASH_OWNED` state machine, suppression tombstones, 30-day `TrashPurgeWorker`, E2EE SAF/Drive backup, `Vault & Recycle Bin` Compose UI & guided offboarding, `standard` + `offline` flavors, CI | **Completed & Tested** |
| **SMS/MMS Composer & Full Conversation UI** | Multipart SMS sending, delivery report tracking, MMS PDU composer, dual-SIM selector | Planned |
| **On-Device Intelligence & Organisation** | TRAI `-P/-S/-T/-G` classifier, sender rules, OTP manager with sensitive clipboard, scam/phishing signal detector | Planned |
| **Productivity Hubs** | Smart Reminders, Finance Passbook, Offers hub, idempotent Message Scheduler | Planned |
| **Performance & Release Hardening** | 100k-message Macrobenchmark + Baseline Profiles, signed release R8 verification | Planned |
