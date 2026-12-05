# Development Roadmap

1. **Phase 1 & MMS Architecture Selection (Completed):** Selected platform `SmsManager` IPC + adapted Apache-2.0 AOSP Messaging PDU codec; established HTTP isolation lint gate, license gate, permissions matrix, compatibility guide, and threat model.
2. **Phase 2 – Foundation (Completed for MMS slice):** Multi-module Gradle (`standard` & `offline` flavors), privacy-safe logging, Keystore-wrapped SQLCipher Room database, scoped `FileProvider`, CI workflow.
3. **Phase 3 – SMS & MMS Core (MMS transport completed; full conversation UI next):** Outbound/inbound MMS IPC, dual-SIM routing, attachment compression, `Telephony.Mms` persistence, `WAP_PUSH_DELIVER` handling, multipart SMS & conversation UI.
4. **Phase 4 – Organisation & Intelligence:** Inbox tabs, deterministic TRAI `-P/-S/-T/-G` + content rule packs, OTP manager, scam/phishing banners, offline FTS search.
5. **Phase 5 – Productivity:** Smart reminders, Smart Assist links, Finance Passbook, Offers hub, idempotent message scheduler.
6. **Phase 6 – Security & Backup:** App Lock, Finance Lock, private conversations, E2E-encrypted SAF & Drive backups.
7. **Phase 7–8 – Performance, Polish & Release:** 100k-message benchmarks, Baseline Profiles, optional bundled LiteRT classifier, signed release AAB/APK.
