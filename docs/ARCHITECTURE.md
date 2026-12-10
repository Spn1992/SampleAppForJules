# Architecture Specification (`docs/ARCHITECTURE.md`)

## 1. Architectural Overview
`MySMSApp` (`com.mysmsapp.privatesms`) follows **Clean Architecture** combined with **MVVM / Unidirectional Data Flow (UDF)** across **27 planned Gradle modules** (plus custom lint gate `:lint-checks`) managed by composite `build-logic` convention plugins and a single version catalog (`gradle/libs.versions.toml`).

### Guiding Priorities (in strict order)
`Data Safety → Privacy → Security → Correctness → Reliability → Maintainability → Features → Speed of Development`

### Dual-Truth Boundary & Write-Ahead Crash Recovery
1. **Active Inbox Messages (`PROVIDER_BACKED`)**: Use Android's `TelephonyProvider` (`content://sms`, `content://mms`) as their canonical store so standard default-SMS behavior works seamlessly.
2. **Hidden Messages (`VAULT_OWNED` and `TRASH_OWNED`)**: Use `PrivateSmsDatabase` (SQLCipher `4.21.0`) + Tink `StreamingAead` (`AES256_GCM_HKDF_1MB`) as their **exclusive** canonical store, removing all cleartext rows and media files from `TelephonyProvider`.
3. **Write-Ahead Crash Recovery (`VaultTrashStateMachine`)**: Enforces write-ahead persistence, `FileDescriptor.sync()`, SHA-256 read-back verification, and `SuppressionTombstoneEntity` commits before executing any destructive `TelephonyProvider` delete.

---

## 2. Module Graph (27 Modules + `:lint-checks`)

```mermaid
graph TD
    APP[":app (standard / offline)"]
    LINT[":lint-checks (ForbiddenHttpClientDetector)"]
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
        C_TEL[":core:telephony (SmsManager IPC + AOSP PDU)"]
        C_NOT[":core:notifications"]
        C_DES[":core:designsystem (Compose M3)"]
        C_LOG[":core:logging (Redacted)"]
    end

    APP -.-> LINT
    APP --> Feature
    APP --> Intelligence
    APP --> DOMAIN
    APP --> Core
    Feature --> DOMAIN
    Feature --> C_DES
    Feature --> C_COM
    Feature --> C_MOD
    F_BKP --> C_SEC
    F_BKP --> C_TEL
    F_ONB --> C_TEL
    F_SET --> C_TEL
    Intelligence --> DOMAIN
    Intelligence --> C_COM
    Intelligence --> C_MOD
    DOMAIN --> C_MOD
    C_TEL --> C_DB
    C_TEL --> C_SEC
    C_TEL --> C_LOG
    C_TEL --> C_COM
    C_TEL --> C_MOD
    C_DB --> C_SEC
    C_DB --> C_LOG
    C_DB --> C_COM
    C_SEC --> C_LOG
```

### Layer Responsibilities
| Layer | Modules | Responsibilities & Constraints |
|---|---|---|
| **Application (`:app`)** | `:app` | Hilt root graph (`@HiltAndroidApp`), `MainActivity` host, hardened `AndroidManifest.xml`, Default SMS components (`SMS_DELIVER`, `WAP_PUSH_DELIVER`, `RESPOND_VIA_MESSAGE`, `SENDTO`), R8 rules, flavor assembly (`standard` vs `offline`). |
| **Lint Gate (`:lint-checks`)** | `:lint-checks` | Custom Android Lint detector (`ForbiddenHttpClientDetector`) blocking HTTP clients and legacy MMS network sockets outside `:feature:backup`. |
| **Domain (`:domain`)** | `:domain` | Pure Kotlin JVM module (`privatesms.jvm.library`). Repository interfaces and business use cases with zero Android framework imports. |
| **Intelligence (`:intelligence:*`)** | `rules`, `classifier`, `extractors`, `scam` | Deterministic JSON rule packs, TRAI `-P/-S/-T/-G` header parser, OTP/finance/reminder/offer extractors, phishing heuristics, and optional Phase 7 offline LiteRT classifier. Strictly offline. |
| **Feature (`:feature:*`)** | 13 vertical slices | Compose screens, `ViewModel` state holders (`StateFlow<UiState>`), user intent handlers, and typed Navigation Compose destinations. Only `:feature:backup` (`standard` flavor) may import an HTTP client. |
| **Core (`:core:*`)** | 8 foundational libraries | Shared immutable models (`:core:model`), dispatchers (`:core:common`), SQLCipher Room DB (`:core:database`), Keystore/Tink crypto (`:core:security`), Telephony provider sync, OS `SmsManager` MMS IPC & `VaultTrashStateMachine` (`:core:telephony`), Notification privacy filter (`:core:notifications`), Material 3 theme (`:core:designsystem`), and redacting logger (`:core:logging`). |

---

## 3. Vault & Recycle Bin Ownership State Machine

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

---

## 4. Build-Logic Convention Plugins (`build-logic/convention`)

| Plugin ID | Applied To | Configured Standards |
|---|---|---|
| `privatesms.android.application` | `:app` | `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`, lowercase `applicationId` regex enforcement, `@string/app_name` generation from `gradle.properties`, `standard`/`offline` flavors, security Lint errors, R8 release shrinking. |
| `privatesms.android.library` | Android `:core:*` & `:intelligence:*` | `compileSdk = 35`, `minSdk = 26`, `standard`/`offline` flavors, Java/Kotlin 17, JUnit 5 (`useJUnitPlatform()`), consumer ProGuard rules. |
| `privatesms.android.compose` | `:app`, `:core:designsystem`, `:core:security`, `:feature:*` | Kotlin Compose Compiler plugin + Compose BOM (`2025.05.01`) + Material 3. |
| `privatesms.android.hilt` | DI-enabled Android modules | KSP + Dagger Hilt (`2.56.2`). |
| `privatesms.android.room` | `:core:database` | KSP Room compiler (`room.schemaLocation` committed under `core/database/schemas`) + `net.zetetic:sqlcipher-android` + `androidx.sqlite:sqlite-ktx`. |
| `privatesms.android.feature` | All 13 `:feature:*` modules | Combines `android.library` + `compose` + `hilt` + standard navigation/lifecycle/domain dependencies. |
| `privatesms.jvm.library` | `:core:model`, `:domain` | Pure Kotlin JVM 17 + Coroutines + `javax.inject` + JUnit 5. |

---

## 5. MMS End-to-End Data Flow (`:core:telephony` + `:core:database`)

### Outbound MMS (`PlatformMmsClient.sendMultimediaMessage`)
1. `SubscriptionSmsManagerFactory` binds `SmsManager` to the user-selected SIM (`createForSubscriptionId` on API 31+ or `getSmsManagerForSubscriptionId` on API 26–30).
2. `MmsCarrierConfigReader` queries `SmsManager.getCarrierConfigValues()` (`KEY_MMS_MAX_MESSAGE_SIZE_INT`, image dimensions, recipient limit).
3. `MmsPduPayloadBuilder` compresses raster images to fit the carrier byte/dimension budget, attaches audio/vCard/UTF-8 text + SMIL (`SmilBuilder`), and encodes binary `M-Send.req` bytes via adapted AOSP `PduComposer`.
4. `MmsPersistenceCoordinator` writes the `SendReq` to `Telephony.Mms.Outbox` (source of truth) and syncs metadata to encrypted `PrivateSmsDatabase`.
5. `MmsStagingFileManager` writes `send_<id>.pdu` into private `cacheDir/mms_pdu_staging/` and grants a narrow single-file read URI via `MmsFileProvider`.
6. `SmsManager.sendMultimediaMessage` sends the PDU over the OS radio's cellular MMS APN.
7. `MmsTransferResultReceiver` verifies the explicit `PendingIntent` auth token, wipes/deletes the staged cache file via `SecureFileDeleter`, maps `MMS_ERROR_*` via `MmsErrorMapper`, and moves the message to `Telephony.Mms.Sent` (or records retryable/permanent error state).

### Inbound MMS (`WapPushDeliverReceiver` -> `WapPushProcessor`)
1. `WapPushDeliverReceiver` (`BROADCAST_WAP_PUSH`) validates intent action, MIME type (`application/vnd.wap.mms-message`), and payload size bounds.
2. `SubscriptionSmsManagerFactory.extractSubscriptionIdFromIntent` resolves the exact receiving SIM (`subId`) on dual-SIM phones.
3. Hardened AOSP `PduParser` decodes `M-Notification.ind` (or `M-Delivery.ind` / `M-Read-Orig.ind`) without crashing on malformed/truncated bytes and without logging PII.
4. `MmsPersistenceCoordinator` persists `NotificationInd` to `Telephony.Mms.Inbox` and syncs encrypted metadata.
5. `PlatformMmsClient.downloadMultimediaMessage` creates a target file in `cacheDir/mms_pdu_staging/`, grants single-file write/read URI permission via `MmsFileProvider`, and delegates download to `SmsManager.downloadMultimediaMessage` on the receiving SIM.
6. Upon `PendingIntent` completion, `PlatformMmsClient.handleTransferCallback` reads `RetrieveConf`, immediately wipes the staged file, persists full parts/addresses to `Telephony.Mms.Inbox`, removes the superseded `NotificationInd`, and updates `PrivateSmsDatabase`.
7. `StalePduCleanupWorker` runs every 6 hours via `WorkManager` to sweep any orphaned `.pdu` files older than 30 minutes.

---

## 6. Feature Dependency Map (Phases 1–8)

1. **Foundation (`:core:model`, `:core:common`, `:core:logging`, `:core:security`, `:core:database`, `:core:designsystem`, `:domain`)** → prerequisite for all runtime features.
2. **Default SMS & MMS Core (`:core:telephony`, `:core:notifications`, `:feature:onboarding`, `:feature:inbox`, `:feature:conversation`, `:feature:compose`)** → requires Foundation; establishes `RoleManager.ROLE_SMS`, `SMS_DELIVER`, `WAP_PUSH_DELIVER`, `RESPOND_VIA_MESSAGE`, dual-SIM sending, OS `SmsManager` MMS IPC, Vault/Trash ownership state machine, and tombstone-aware Telephony `ContentObserver` reconciliation.
3. **Organisation & Intelligence (`:intelligence:rules`, `:intelligence:classifier`, `:intelligence:scam`, `:intelligence:extractors`, `:feature:blocking`, `:feature:search`)** → requires Default SMS Core + SQLCipher FTS tables.
4. **Productivity (`:feature:reminders`, `:feature:finance`, `:feature:offers`, `:feature:scheduler`)** → requires `:intelligence:extractors` + WorkManager / `AlarmManager` (with inexact fallback).
5. **Security Gates & E2E Backup (`:feature:applock`, `:feature:backup`, `:feature:settings`)** → requires `:core:security` (Tink + Argon2id/PBKDF2) + `:core:database` export/merge pipelines.

---

## 7. Architecture Decision Records (ADRs)

### ADR-001: Archive Legacy `.NET 8` Calculator & Bootstrap Android Root
- **Context**: Commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` contained a 12-file `.NET 8` calculator (`CalculatorApp.slnx`, `Calculator.Api`, `Calculator.Tests`) and a Visual Studio `.gitignore` blocking `:core:logging` and `src/debug`.
- **Decision**: Following repository owner sign-off per `SPEC.md` Section 12, preserve `0f87f2869deb1eb6961e539f46e6e9107a020acd` onto `legacy/dotnet-calculator` (`legacy/dotnet-calculator-v1`), remove `.NET` files from the Android trunk, and replace `.gitignore`.

### ADR-002: Never Bind SQLCipher or Tink Master Keys to Biometrics or User Authentication
- **Context**: Android Keystore keys configured with `setUserAuthenticationRequired(true)` can throw `KeyPermanentlyInvalidatedException` when a user adds/removes a fingerprint or resets lock-screen credentials, causing unrecoverable database and Vault loss.
- **Decision**: `KeystoreDatabaseKeyManager` and `AndroidKeystoreMasterKeyWrapper` wrap the 32-byte SQLCipher master key and Tink keyset with AES-256-GCM Keystore keys where `setUserAuthenticationRequired(false)` is enforced as a compile/runtime invariant (`DatabaseMasterKeyPolicy` / `KeystoreMasterKeyPolicy`). Biometric/PIN locks (`VaultAuthSessionManager`, `:feature:applock`, Finance lock) are implemented as independent UI/session authentication gates.

### ADR-003: Dual Product Flavors (`standard` vs `offline`) & Build-Time Network Isolation
- **Context**: Privacy-sensitive users want cryptographic and OS-enforced proof that their SMS app cannot transmit messages over the internet, while others want optional E2E-encrypted Google Drive backups.
- **Decision**: Define `standard` and `offline` product flavors across Android modules. Only `:feature:backup/src/standard` declares `INTERNET`/`ACCESS_NETWORK_STATE` and `standardImplementation(libs.okhttp)`. `:app/src/offline` and `:feature:backup/src/offline` strip network permissions via `tools:node="remove"`, verified by `:lint-checks`, `./gradlew checkArchitectureGates verifyNetworkIsolation verifyOfflineManifestNoInternet :app:verifyMergedManifestPermissions`.

### ADR-004: Platform `SmsManager` IPC + Apache-2.0 AOSP & Clean-Room Kotlin MMS PDU Codecs (`:core:telephony`)
- **Context**: Android's public `SmsManager.sendMultimediaMessage` / `downloadMultimediaMessage` executes carrier MMSC transfers inside the OS telephony service process (requiring zero app-process HTTP sockets or `INTERNET` permission), while popular open-source SMS apps (QKSMS, Fossify Messages) carry **GPL-3.0** licenses (`SPEC.md` Section 15) and `klinker41/android-smsmms` embeds legacy app-process HTTP sockets.
- **Decision**: Pair `SmsManager` IPC and scoped single-file `FileProvider` cache staging with both the adapted Apache-2.0 AOSP Messaging binary PDU package (`com.android.messaging.mmslib.pdu`, with full `NOTICE` attribution and zero HTTP/network classes) and the first-party clean-room Kotlin `WAP-209` / `WAP-230` codec (`MmsPduCodec`, `BoundedWspReader`, `SmilDocumentBuilder`, `MmsPduStagingStore`, `DefaultMmsTransportCoordinator`) in `:core:telephony`, with zero GPL-3.0 code and zero HTTP client dependencies.
