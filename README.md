# MySMSApp (`com.mysmsapp.privatesms`)

Privacy-first, offline-first Smart SMS/MMS Android application designed as a long-term replacement for Microsoft SMS Organizer.

> **Current Phase**: Phase 1 (Discovery & Architecture) complete + Phase 2 Root Multi-Module Gradle Bootstrap verified across all 27 modules (`standard` and `offline` flavors). Phase 3+ telephony handlers, classification rules, and feature UI screens are intentionally not yet implemented (see [`docs/DEVELOPMENT_STATUS.md`](docs/DEVELOPMENT_STATUS.md)).

## Legacy `.NET 8` Baseline Archive
Following repository owner sign-off recorded per [`SPEC.md`](SPEC.md) Section 12, the original `.NET 8` Minimal API calculator (`CalculatorApp.slnx`, `Calculator.Api`, `Calculator.Tests` — all 12 files with passing `dotnet test` history at commit `0f87f2869deb1eb6961e539f46e6e9107a020acd`) is preserved on branch `legacy/dotnet-calculator` (tag `legacy/dotnet-calculator-v1`). See [`scripts/archive-legacy-dotnet.sh`](scripts/archive-legacy-dotnet.sh) to publish or verify the remote archive ref.

## Single-Source Branding & Identity Coordinates
All branding and SDK coordinates are centralized in [`gradle.properties`](gradle.properties) and [`gradle/libs.versions.toml`](gradle/libs.versions.toml) and propagated via `build-logic/` convention plugins:
- `appName=MySMSApp` (injected as `@string/app_name` and `BuildConfig.APP_NAME`)
- `applicationId=com.mysmsapp.privatesms` (lowercase permanent Android application ID — **never change after initial release**)
- `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`

To customize app branding prior to first release, edit **`gradle.properties`**.

## Product Flavors & Network Isolation
| Flavor | Application ID (Release) | Network Permissions | Backup Transports |
|---|---|---|---|
| `standard` | `com.mysmsapp.privatesms` | `INTERNET` + `ACCESS_NETWORK_STATE` (contributed **exclusively** by `:feature:backup`) | Local SAF + optional E2E-encrypted Google Drive `appDataFolder` |
| `offline` | `com.mysmsapp.privatesms.offline` | **Zero** (`INTERNET` & `ACCESS_NETWORK_STATE` stripped via manifest merger and verified statically) | Local SAF file backup only |

## Module Layout (27 Gradle Modules)
- **Application**: `:app`
- **Domain**: `:domain`
- **Core (8)**: `:core:model`, `:core:common`, `:core:database` (Room + SQLCipher), `:core:telephony`, `:core:security` (Keystore AES-256-GCM wrapping, non-biometric master key), `:core:notifications`, `:core:designsystem`, `:core:logging`
- **Intelligence (4)**: `:intelligence:rules`, `:intelligence:classifier`, `:intelligence:extractors`, `:intelligence:scam`
- **Feature (13)**: `:feature:onboarding`, `:feature:inbox`, `:feature:conversation`, `:feature:compose`, `:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:search`, `:feature:scheduler`, `:feature:blocking`, `:feature:backup`, `:feature:settings`, `:feature:applock`

## Build & Verification Commands
```bash
# Assemble both flavors and run unit + architecture verification tests across all 27 modules
./gradlew assembleStandardDebug assembleOfflineDebug test

# Run static HTTP-client isolation, offline zero-INTERNET manifest verification, and Android Lint
./gradlew verifyNetworkIsolation verifyOfflineManifestNoInternet lintStandardDebug
```

## Documentation Index (Section 13)
- [`SPEC.md`](SPEC.md) — Finalized Product & Engineering Specification
- [`SECURITY.md`](SECURITY.md) — Security Architecture & 14-Threat Model
- [`CHANGELOG.md`](CHANGELOG.md) — Release & Bootstrap History
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Multi-Module Clean Architecture, ADRs & Feature Dependency Map
- [`docs/DATABASE_SCHEMA.md`](docs/DATABASE_SCHEMA.md) — SQLCipher Room Schema & Mermaid ER Diagram
- [`docs/PRIVACY.md`](docs/PRIVACY.md) — Technical Privacy Guarantees & System SMS Provider Disclosure
- [`docs/PRIVACY_POLICY.md`](docs/PRIVACY_POLICY.md) — User-Facing & Play-Compliant Privacy Policy
- [`docs/PERMISSIONS.md`](docs/PERMISSIONS.md) — Android Permission Matrix & Degradation Behaviour
- [`docs/FEATURE_MATRIX.md`](docs/FEATURE_MATRIX.md) — Feature Status & SMS Organizer Parity Table
- [`docs/DEVELOPMENT_ROADMAP.md`](docs/DEVELOPMENT_ROADMAP.md) — Phase 1–8 Delivery Plan, Risks & Official Android Findings
- [`docs/DEVELOPMENT_STATUS.md`](docs/DEVELOPMENT_STATUS.md) — Per-Feature Implementation & Verification Tracker
- [`docs/TEST_PLAN.md`](docs/TEST_PLAN.md) — Automated, Golden-File, Security & Manual Device Test Checklists
- [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) — Android API 26–35, OEM Battery & Indian Carrier Matrix
- [`docs/BACKUP_AND_RESTORE.md`](docs/BACKUP_AND_RESTORE.md) — E2E Encrypted Backup Format & New-Phone Recovery Guide
- [`docs/DEPENDENCIES.md`](docs/DEPENDENCIES.md) — Audited Dependency & Licence Inventory
- [`docs/UI_SPEC.md`](docs/UI_SPEC.md) — Material 3 Screen Inventory & Mermaid Navigation Graph
- [`docs/RELEASE_GUIDE.md`](docs/RELEASE_GUIDE.md) — Signing, R8 Hardening, Checksums & Play/Sideload Release Guide
- [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md) — Build, Role, OEM Power & SQLCipher Diagnostics Guide
