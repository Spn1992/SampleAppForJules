# Architecture Specification (`docs/ARCHITECTURE.md`)

## 1. Architectural Overview
`MySMSApp` (`com.mysmsapp.privatesms`) follows **Clean Architecture** combined with **MVVM / Unidirectional Data Flow (UDF)** across **27 Gradle modules** managed by composite `build-logic` convention plugins and a single version catalog (`gradle/libs.versions.toml`).

### Guiding Priorities (in strict order)
`Data Safety → Privacy → Security → Correctness → Reliability → Maintainability → Features → Speed of Development`

---

## 2. Module Graph (27 Modules)

```mermaid
graph TD
    APP[":app"]
    DOMAIN[":domain"]

    subgraph Feature["Feature Layer (13 modules)"]
        F_ONB[":feature:onboarding"]
        F_INB[":feature:inbox"]
        F_CON[":feature:conversation"]
        F_COM[":feature:compose"]
        F_REM[":feature:reminders"]
        F_FIN[":feature:finance"]
        F_OFF[":feature:offers"]
        F_SEA[":feature:search"]
        F_SCH[":feature:scheduler"]
        F_BLK[":feature:blocking"]
        F_BKP[":feature:backup (sole network module in standard)"]
        F_SET[":feature:settings"]
        F_LCK[":feature:applock"]
    end

    subgraph Intelligence["On-Device Intelligence Layer (4 modules)"]
        I_RUL[":intelligence:rules"]
        I_CLS[":intelligence:classifier"]
        I_EXT[":intelligence:extractors"]
        I_SCM[":intelligence:scam"]
    end

    subgraph Core["Core Platform & Storage Layer (8 modules)"]
        C_MOD[":core:model (JVM)"]
        C_COM[":core:common"]
        C_DB[":core:database (Room + SQLCipher)"]
        C_SEC[":core:security (Keystore + Tink)"]
        C_TEL[":core:telephony"]
        C_NOT[":core:notifications"]
        C_DES[":core:designsystem (Compose M3)"]
        C_LOG[":core:logging (Redacted)"]
    end

    APP --> Feature
    APP --> Intelligence
    APP --> DOMAIN
    APP --> Core
    Feature --> DOMAIN
    Feature --> C_DES
    Feature --> C_COM
    Feature --> C_MOD
    F_BKP --> C_SEC
    Intelligence --> DOMAIN
    Intelligence --> C_COM
    Intelligence --> C_MOD
    DOMAIN --> C_MOD
    C_DB --> C_SEC
    C_DB --> C_LOG
    C_DB --> C_COM
    C_SEC --> C_LOG
```

### Layer Responsibilities
| Layer | Modules | Responsibilities & Constraints |
|---|---|---|
| **Application (`:app`)** | `:app` | Hilt root graph (`@HiltAndroidApp`), `MainActivity` host, hardened `AndroidManifest.xml`, R8 rules, flavor assembly (`standard` vs `offline`). |
| **Domain (`:domain`)** | `:domain` | Pure Kotlin JVM module (`privatesms.jvm.library`). Repository interfaces and business use cases with zero Android framework imports. |
| **Intelligence (`:intelligence:*`)** | `rules`, `classifier`, `extractors`, `scam` | Deterministic JSON rule packs, TRAI `-P/-S/-T/-G` header parser, OTP/finance/reminder/offer extractors, phishing heuristics, and optional Phase 7 offline LiteRT classifier. Strictly offline. |
| **Feature (`:feature:*`)** | 13 vertical slices | Compose screens, `ViewModel` state holders (`StateFlow<UiState>`), user intent handlers, and typed Navigation Compose destinations. Only `:feature:backup` (`standard` flavor) may import an HTTP client. |
| **Core (`:core:*`)** | 8 foundational libraries | Shared immutable models (`:core:model`), dispatchers (`:core:common`), SQLCipher Room DB (`:core:database`), Keystore/Tink crypto (`:core:security`), Telephony provider sync (`:core:telephony`), Notification channels (`:core:notifications`), Material 3 theme (`:core:designsystem`), and redacting logger (`:core:logging`). |

---

## 3. Build-Logic Convention Plugins (`build-logic/convention`)

| Plugin ID | Applied To | Configured Standards |
|---|---|---|
| `privatesms.android.application` | `:app` | `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`, lowercase `applicationId` regex enforcement, `@string/app_name` generation from `gradle.properties`, `standard`/`offline` flavors, security Lint errors, R8 release shrinking. |
| `privatesms.android.library` | Android `:core:*` & `:intelligence:*` | `compileSdk = 35`, `minSdk = 26`, `standard`/`offline` flavors, Java/Kotlin 17, JUnit 5 (`useJUnitPlatform()`), consumer ProGuard rules. |
| `privatesms.android.compose` | `:app`, `:core:designsystem`, `:feature:*` | Kotlin Compose Compiler plugin + Compose BOM (`2025.05.01`) + Material 3. |
| `privatesms.android.hilt` | DI-enabled Android modules | KSP + Dagger Hilt (`2.56.2`). |
| `privatesms.android.room` | `:core:database` | KSP Room compiler (`room.schemaLocation` committed under `core/database/schemas`) + `net.zetetic:sqlcipher-android` + `androidx.sqlite:sqlite-ktx`. |
| `privatesms.android.feature` | All 13 `:feature:*` modules | Combines `android.library` + `compose` + `hilt` + standard navigation/lifecycle/domain dependencies. |
| `privatesms.jvm.library` | `:core:model`, `:domain` | Pure Kotlin JVM 17 + Coroutines + `javax.inject` + JUnit 5. |

---

## 4. Feature Dependency Map (Phases 1–8)

1. **Foundation (`:core:model`, `:core:common`, `:core:logging`, `:core:security`, `:core:database`, `:core:designsystem`, `:domain`)** → prerequisite for all runtime features.
2. **Default SMS Core (`:core:telephony`, `:core:notifications`, `:feature:onboarding`, `:feature:inbox`, `:feature:conversation`, `:feature:compose`)** → requires Foundation; establishes `RoleManager.ROLE_SMS`, `SMS_DELIVER`, `WAP_PUSH_DELIVER`, `RESPOND_VIA_MESSAGE`, dual-SIM sending, and Telephony `ContentObserver` reconciliation.
3. **Organisation & Intelligence (`:intelligence:rules`, `:intelligence:classifier`, `:intelligence:scam`, `:intelligence:extractors`, `:feature:blocking`, `:feature:search`)** → requires Default SMS Core + SQLCipher FTS tables.
4. **Productivity (`:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:scheduler`)** → requires `:intelligence:extractors` + WorkManager / `AlarmManager` (with inexact fallback).
5. **Security Gates & E2E Backup (`:feature:applock`, `:feature:backup`, `:feature:settings`)** → requires `:core:security` (Tink + Argon2id/PBKDF2) + `:core:database` export/merge pipelines.

---

## 5. Architecture Decision Records (ADRs)

### ADR-001: Archive Legacy `.NET 8` Calculator & Bootstrap Android Root
- **Context**: Commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` contained a 12-file `.NET 8` calculator (`CalculatorApp.slnx`, `Calculator.Api`, `Calculator.Tests`) and a Visual Studio `.gitignore` blocking `:core:logging` and `src/debug`.
- **Decision**: Following repository owner sign-off per `SPEC.md` Section 12, preserve `0f87f2869deb1eb6961e539f46e6e9107a020acd` onto `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`), remove `.NET` files from the Android trunk, and replace `.gitignore`.

### ADR-002: Never Bind SQLCipher Master Key to Biometrics or User Authentication
- **Context**: Android Keystore keys configured with `setUserAuthenticationRequired(true)` can throw `KeyPermanentlyInvalidatedException` when a user adds/removes a fingerprint or resets lock-screen credentials, causing unrecoverable database loss.
- **Decision**: `KeystoreDatabaseKeyManager` wraps the 32-byte SQLCipher master key with an AES-256-GCM Keystore key where `setUserAuthenticationRequired(false)` is enforced as a compile/runtime invariant (`DatabaseMasterKeyPolicy`). Biometric/PIN locks (`:feature:applock`, Finance lock, Private Conversations) are implemented as independent UI/session authentication gates with device-credential recovery.

### ADR-003: Dual Product Flavors (`standard` vs `offline`) & Build-Time Network Isolation
- **Context**: Privacy-sensitive users want cryptographic and OS-enforced proof that their SMS app cannot transmit messages over the internet, while others want optional E2E-encrypted Google Drive backups.
- **Decision**: Define `standard` and `offline` product flavors across Android modules. Only `:feature:backup/src/standard` declares `INTERNET`/`ACCESS_NETWORK_STATE` and `standardImplementation(libs.okhttp)`. `:app/src/offline` and `:feature:backup/src/offline` strip network permissions via `tools:node="remove"`, verified by `./gradlew verifyNetworkIsolation verifyOfflineManifestNoInternet`.

### ADR-004: Clean-Room Kotlin MMS PDU Codec & `SmsManager` IPC (`:core:telephony`)
- **Context**: Android's public `SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage` executes carrier MMSC transfers inside the OS telephony service process (requiring zero app-process HTTP sockets or `INTERNET` permission), but expects apps to encode/decode OMA MMS `WAP-209` (`Send.req`, `Send.conf`, `Notification.ind`, `NotifyResp.ind`, `Retrieve.conf`, `Acknowledge.ind`, `Delivery.ind`) and `WAP-230` WSP binary multipart PDUs. Community forks carry **GPL-3.0** licenses (QKSMS) or bundle app-process HTTP clients (klinker41, Fossify mmslib), violating `SPEC.md` Sections 5.2 and 15.
- **Decision**: Implement a 100% first-party, clean-room Kotlin `WAP-209` / `WAP-230` codec (`MmsPduCodec`, `BoundedWspReader`, `SmilDocumentBuilder`), single-file `FileProvider` cache staging (`MmsPduStagingStore` + `MmsStagedFilePruneWorker`), `Telephony.Mms` persistence (`MmsProviderPersistenceAdapter`), and per-SIM `SmsManager` coordinator (`DefaultMmsTransportCoordinator`) directly from public OMA/WAP wire specifications in `:core:telephony`, with zero AOSP Java ports, zero GPL-3.0 code, and zero HTTP client dependencies.
