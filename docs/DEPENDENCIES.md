# Dependencies & License Inventory

All external libraries and adapted open-source packages are verified per `SPEC.md` Section 3 for active maintenance, Android `minSdk 26` / `compileSdk 35` compatibility, absence of network/telemetry side effects or known critical vulnerabilities, and permissive licensing (**Apache-2.0**, **BSD-3-Clause**, **MIT**; **EPL-1.0 / EPL-2.0** strictly in non-packaged test scopes). The automated `./gradlew verifyLicenseCompliance` task fails the build on any **GPL-3.0**, **AGPL-3.0**, **LGPL**, or unverified dependency.

## 1. Adapted Open-Source Source Code

| Component | Upstream Source | Module | License | Attribution & Notes |
|---|---|---|---|---|
| AOSP Messaging Binary PDU Codec (`com.android.messaging.mmslib.pdu`, `PduComposer`, `PduParser`, `PduPersister`, `PduCache`, `SqliteWrapper`, `ContentType`) | `https://android.googlesource.com/platform/packages/apps/Messaging/+/refs/heads/main/src/com/android/messaging/mmslib/pdu/` | `:core:telephony` | **Apache-2.0** | Attributed in root `NOTICE` (Copyright Esmertec AG & The Android Open Source Project). Adapted to remove deprecated `android.drm` APIs, omit all app-process HTTP/network classes, scrub PII from logs, and harden binary parsing. |

## 2. Production Runtime Dependencies

| Coordinate | Version | License | Modules | Purpose |
|---|---|---|---|---|
| `org.jetbrains.kotlin:kotlin-stdlib` | `2.0.21` | Apache-2.0 | All | Kotlin 2.0 language runtime including `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`) |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` / `-android` | `1.9.0` | Apache-2.0 | `:core:common`, `:core:database`, `:core:telephony`, `:feature:backup` | Structured concurrency & Flow |
| `androidx.core:core-ktx` | `1.13.1` | Apache-2.0 | `:app`, `:core:security`, `:core:telephony` | Scoped `FileProvider` (`androidx.core.content.FileProvider`) & AndroidX compat |
| `androidx.collection:collection` | `1.4.4` | Apache-2.0 | `:core:telephony` | `ArrayMap` / `SimpleArrayMap` for PDU header & part maps |
| `androidx.annotation:annotation` | `1.8.2` | Apache-2.0 | `:core:model`, `:core:logging`, `:core:telephony` | Nullability & API-level static checks |
| `androidx.work:work-runtime-ktx` | `2.9.1` | Apache-2.0 | `:app`, `:core:telephony` | Periodic `StalePduCleanupWorker` sweep of staged cache PDUs |
| `androidx.room:room-runtime` / `room-ktx` / `room-compiler` | `2.6.1` | Apache-2.0 | `:core:database` | Local typed persistence for derived MMS metadata |
| `androidx.sqlite:sqlite-ktx` / `sqlite-framework` | `2.4.0` | Apache-2.0 | `:core:database` | `SupportSQLiteOpenHelper` abstraction |
| `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-3-Clause | `:core:database` | 16 KB page-aligned AES-256 SQLite database encryption at rest |
| `androidx.activity:activity-compose` | `1.9.3` | Apache-2.0 | `:app` | Compose Activity host |
| `androidx.lifecycle:lifecycle-runtime-ktx` | `2.8.7` | Apache-2.0 | `:app` | Lifecycle coroutine integration |
| `androidx.compose:compose-bom` (`ui`, `material3`) | `2024.10.01` | Apache-2.0 | `:app` | Material 3 Compose UI |

## 3. Build, Lint & Test-Only Dependencies

| Coordinate | Version | License | Scope | Purpose |
|---|---|---|---|---|
| `com.android.tools.build:gradle` | `8.5.2` | Apache-2.0 | Build plugin | Android Gradle Plugin (`standard` & `offline` flavors, `minSdk 26`, `compileSdk 35`) |
| `com.google.devtools.ksp` | `2.0.21-1.0.28` | Apache-2.0 | Build plugin | Room annotation processing |
| `com.android.tools.lint:lint-api` / `lint-checks` / `lint-tests` | `31.5.2` | Apache-2.0 | `:lint-checks` | Custom `ForbiddenHttpClientDetector` lint gate |
| `org.junit.jupiter:junit-jupiter-*` | `5.11.3` | EPL-2.0 | Test only | JUnit 5 JVM unit tests for timestamp normalization, retention cutoffs, address canonicalization, and restore fingerprints |
| `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.3` | EPL-1.0 / EPL-2.0 | Test only | Executes `@RunWith(RobolectricTestRunner::class)` and JUnit 4 tests alongside JUnit 5 on JUnit Platform |
| `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | Test only | Android SDK 26–34 simulation for telephony, `FileProvider`, `ContentProvider`, and streaming `Part` file descriptors |
| `androidx.test:core-ktx` / `junit-ktx` | `1.6.1` / `1.2.1` | Apache-2.0 | Test only | `ApplicationProvider.getApplicationContext()` & test instrumentation helpers |
| `androidx.work:work-testing` | `2.9.1` | Apache-2.0 | Test only | Deterministic `StalePduCleanupWorker` verification |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.9.0` | Apache-2.0 | Test only | Coroutine test dispatchers |
| `io.mockk:mockk` | `1.13.13` | Apache-2.0 | Test only | Kotlin mocking in unit tests |

## 4. Rejected Third-Party MMS Libraries (Phase 1 Decision Record)

| Candidate | Reason for Rejection |
|---|---|
| `com.klinkerapps:android-smsmms` (`klinker41/android-smsmms`) | Archived at `targetSdkVersion 25`; embeds app-process OkHttp sockets (`MmsHttpClient.java`), `TransactionService`, and removed `ConnectivityManager` APIs that violate the HTTP isolation gate and break the `offline` flavor. |
| `moezbhatti/qksms` | Licensed under **GNU GPL v3.0**, which is prohibited by Spec Section 15 legal guardrails. |
| `FossifyOrg/mmslib` & Fossify Messages | `FossifyOrg/mmslib` lacks a root license file (unlicensed risk) and compiles `org.apache.http.legacy` alongside `com.squareup.okhttp:okhttp:2.5.0`; Fossify Messages is **GPL-3.0**. |
