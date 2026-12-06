# Development Roadmap (`docs/DEVELOPMENT_ROADMAP.md`)

## 1. Official Android & Google Play Research Findings (Phase 1)
1. **Default SMS Role (`RoleManager.ROLE_SMS`)**:
   - On Android 10+ (API 29+), apps must request `RoleManager.ROLE_SMS` via `createRequestRoleIntent(RoleManager.ROLE_SMS)` **before** prompting for `READ_SMS`/`SEND_SMS` runtime permissions (`Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` is used only on API 26–28).
   - Android requires all four components declared in the manifest to appear in the system Default SMS picker: `SMS_DELIVER` receiver (`BROADCAST_SMS`), `WAP_PUSH_DELIVER` receiver (`BROADCAST_WAP_PUSH` + `application/vnd.wap.mms-message`), `ACTION_SEND`/`ACTION_SENDTO` Compose activity (`sms:`/`smsto:`/`mms:`/`mmsto:`), and `ACTION_RESPOND_VIA_MESSAGE` service (`SEND_RESPOND_VIA_MESSAGE`).
2. **Exact Alarms (`SCHEDULE_EXACT_ALARM`, API 31–35)**:
   - On Android 14+ (API 34+), `SCHEDULE_EXACT_ALARM` is **denied by default** on fresh non-calendar/non-alarm installs until the user grants "Alarms & reminders" in Special App Access. All reminder and scheduled-SMS components MUST verify `AlarmManager.canScheduleExactAlarms()` and fall back cleanly to inexact alarms + WorkManager with a visible UI warning.
3. **Clipboard Privacy (`API 33+`)**:
   - Android 13+ provides `ClipDescription.EXTRA_IS_SENSITIVE` to mask OTP previews in the system clipboard overlay and clears clipboard contents automatically after a system timeout (~60 min).
4. **16 KB Page Size Compatibility (`Android 15 / API 35`)**:
   - Native NDK libraries must align ELF segments to 16 KB boundaries. We selected `net.zetetic:sqlcipher-android` `4.17.0` (which ships 16 KB-aligned `.so` binaries verified by `verifyNative16KbAlignment`) rather than the deprecated `android-database-sqlcipher`.
5. **Google Play SMS Permission Policy**:
   - If published to Google Play, the app must hold `ROLE_SMS` as core default handler functionality and **immediately stop reading/processing SMS** if the user switches default SMS apps.

---

## 2. Eight-Phase Delivery Plan (`SPEC.md` Section 10)

| Phase | Scope | Key Deliverables | Exit Criteria | Status |
|---|---|---|---|---|
| **Phase 1 — Discovery & Architecture** | Spec finalization, `.NET` baseline archival, Android/Play API audit, module graph, DB schema, threat model, all 18 Section 13 docs | `SPEC.md` (zero placeholders), `SECURITY.md`, 15 `docs/*.md`, owner sign-off recorded | All 18 docs complete; risks & ADRs documented | **Completed** |
| **Phase 2 — Foundation & Storage State Machine** | 27 Gradle modules, `build-logic` conventions, Hilt DI, Compose Material 3 theme, SQLCipher + Keystore DB (`MIGRATION_1_2`), Tink `StreamingAead` attachment store, `PROVIDER_BACKED` / `VAULT_OWNED` / `TRASH_OWNED` state machine, suppression tombstones, 30-day `TrashPurgeWorker`, redacting logger, network isolation, CI | All 27 modules building `standard` & `offline`, `verifyNetworkIsolation`, `verifyNative16KbAlignment`, `verifyOfflineManifestNoInternet`, `.github/workflows/ci.yml`, Vault/Trash/FTS Room entities & repositories | `./gradlew assembleStandardDebug assembleOfflineDebug test` green; Vault/Trash state machine tested | **Completed & Tested** *(remaining domain entities in Phases 3–5)* |
| **Phase 3 — SMS Core** | Default SMS role flow, restricted-settings onboarding, receive/send SMS, multipart Unicode, dual SIM, truthful delivery reports, `ContentObserver` sync, first-run import, MMS PDU + MMSC | `:core:telephony` receivers/services/guards, `:feature:onboarding`, `:feature:inbox` (chronological), `:feature:conversation`, `:feature:compose`, `:core:notifications` | Usable as daily default SMS/MMS app on Android 14 + Airtel test device | **In Progress** *(restricted-settings onboarding, role guards, MMS timestamps & snapshot/restore tested)* |
| **Phase 4 — Organisation & Intelligence** | Primary tabs & chips, 5-layer deterministic classifier, TRAI `-P/-S/-T/-G` rules, labels, sender rules, Move-To, folders, spam/blocking, scam banner, FTS search, OTP manager, cleanup | `:intelligence:rules`, `:intelligence:classifier`, `:intelligence:scam`, OTP extractor, `:feature:blocking`, `:feature:search`, golden Indian SMS test suite | ≥ 95% precision on synthetic Indian SMS golden suite; zero lost messages from All Messages | **In Progress** *(Room `@Fts4` `PROVIDER_BACKED` search isolation tested; classifier & extractors next)* |
| **Phase 5 — Productivity** | Smart reminders (20+ types), Smart Assist buttons, bill sharing, Finance Passbook, twin-SMS deduplication, Offers hub, idempotent Message Scheduler | `:intelligence:extractors` (finance/reminders/offers), `:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:scheduler`, reboot recovery | Cards & last-reported balances match SMS fixtures; scheduled SMS never sent twice across reboot | Planned |
| **Phase 6 — Security & Backup** | App lock, separate Finance lock, Private Conversations vault, `Vault & Recycle Bin` hub & guided offboarding, Argon2id/PBKDF2 + Tink AES-256-GCM E2E backup (SAF + Drive `appDataFolder`), restore, XML import, redacted exports, data shred | `:feature:applock`, `:feature:backup`, `:feature:settings` (`VaultAndRecycleBinScreen`, `DefaultSmsOffboardingScreen`), key rotation & integrity tools | Encrypted backup created on Phone A restores cleanly without duplicates onto Phone B; security suite green | **In Progress** *(Private Vault, Recycle Bin, guided offboarding & E2E streaming backup/restore tested)* |
| **Phase 7 — Polish & Performance** | Adaptive foldable/tablet layouts, animations, TalkBack/48dp/RTL audit, 1k/10k/50k/100k message benchmarks, Macrobenchmark + Baseline Profiles, optional `< 2 MB` offline LiteRT model (`/ml`) | Baseline profiles, paging optimisations, `/ml` synthetic pipeline & model card | Cold start `< 1 s`; 100k-message re-sort without ANRs; `< 20 ms`/message classification | Planned |
| **Phase 8 — QA & Release** | Full unit/UI/instrumented/fuzz suite, OEM compatibility validation, signed release APK/AAB (`standard` & `offline`), Play Data Safety & SMS declarations | Release signing checklist, dependency/CVE audit, 2-week daily-driver burn-in | Ready for personal sideload and/or Play submission with zero dead buttons or critical issues | Planned |

---

## 3. Risks & Open Engineering Mitigations

| Risk | Severity | Mitigation |
|---|---|---|
| Carrier MMSC / APN quirks across Jio, Airtel, Vi, BSNL during MMS transfer | High | Use OS `SmsManager.sendMultimediaMessage`/`downloadMultimediaMessage` (which uses system carrier config) paired with clean-room Apache-2.0 PDU codec and clear offline/APN error states. |
| Aggressive OEM background task killers (Xiaomi HyperOS/MIUI, Realme/ColorOS, Vivo FuntouchOS) delaying reminders or scheduled SMS | High | Detect OEM power manager state, surface one-time battery-unrestricted setup guide (`docs/COMPATIBILITY.md`), and reconcile missed schedules into `NEEDS_ATTENTION` on launch/boot. |
| Twin transaction SMS (Bank debit alert + UPI app confirmation) inflating Passbook spend | Medium | Deduplicate within configurable time window (`±5 min`) matching exact paise amount + UPI RRN / masked account signature while linking both source SMS messages. |
| False-positive OTP extraction on 6-digit PIN codes, dates, or PNR numbers | Medium | Require contextual OTP keywords + negative lookarounds for `Rs`/`INR`, dates, and 10-digit mobile/PNR patterns, backed by golden negative fixtures in `docs/TEST_PLAN.md`. |
