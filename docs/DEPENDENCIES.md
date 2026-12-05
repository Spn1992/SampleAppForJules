# Dependencies, License Inventory & 16 KB Native Page-Size Compliance

All third-party libraries and adapted open-source packages are pinned in `gradle/libs.versions.toml` and verified per `SPEC.md` Section 3 for active maintenance, Android `minSdk 26` / `compileSdk 35` compatibility, absence of network/telemetry side effects or known critical vulnerabilities, permissive open-source licensing (**Apache-2.0**, **MIT**, **BSD-3-Clause**; **EPL-1.0 / EPL-2.0** strictly in non-packaged test scopes), and Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled. The automated `./gradlew verifyLicenseCompliance` and `./gradlew verifyNative16KbAlignment` tasks enforce these guarantees on every build.

---

## 1. Adapted Open-Source Source Code

| Component | Upstream Source | Module | License | Attribution & Notes |
|---|---|---|---|---|
| AOSP Messaging Binary PDU Codec (`com.android.messaging.mmslib.pdu`, `PduComposer`, `PduParser`, `PduPersister`, `PduCache`, `SqliteWrapper`, `ContentType`) | `https://android.googlesource.com/platform/packages/apps/Messaging/+/refs/heads/main/src/com/android/messaging/mmslib/pdu/` | `:core:telephony` | **Apache-2.0** | Attributed in root `NOTICE` (Copyright Esmertec AG & The Android Open Source Project). Adapted to remove deprecated `android.drm` APIs, omit all app-process HTTP/network classes, scrub PII from logs, and harden binary parsing. |

---

## 2. Production Runtime Dependencies

| Artifact | Pinned Version | License | Module Scope | Purpose & Security Assessment |
|---|---|---|---|---|
| `org.jetbrains.kotlin:kotlin-stdlib` | `2.0.21` | Apache-2.0 | All | Kotlin 2.0 language runtime including `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`). |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` / `-android` | `1.9.0` | Apache-2.0 | `:core:common`, `:core:database`, `:core:telephony`, `:feature:backup` | Structured concurrency & Flow for background telephony and backup/restore execution. |
| `com.google.crypto.tink:tink-android` | `1.24.0` | Apache-2.0 | `:core:security`, `:feature:backup` | Provides `StreamingAead` (`AES256_GCM_HKDF_1MB`), `TinkProtoKeysetFormat` encrypted keyset wrapping (`AES256_GCM`), `PredefinedMacParameters.HMAC_SHA256_256BITTAG` header commitment, and `Hkdf` (`HMACSHA256`). Pure Java/Kotlin (no unaligned JNI `.so`). |
| `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | MIT | `:core:security` | Android JNI wrapper around PHC reference `libargon2` (Argon2id v1.3) for Slot 1 passphrase KEK derivation. Ships `0x4000` (16 KB) aligned `PT_LOAD` segments across all ABIs. |
| `org.bouncycastle:bcprov-jdk18on` | `1.87` | MIT-style (Bouncy Castle License) | `:core:security` | Pure-JVM `Argon2BytesGenerator` (RFC 9106 Argon2id v1.3) fallback when Android JNI `libargon2jni.so` is unavailable (e.g. host JVM unit tests or restricted device loaders). |
| `net.zetetic:sqlcipher-android` | `4.21.0` | BSD-3-Clause (SQLCipher Community Edition) | `:core:database` (verified by `:verifyNative16KbAlignment`) | Full-database AES-256 encryption at rest for Room (`SPEC.md` Section 3 & 5.1). Ships `0x4000` (16 KB) aligned `libsqlcipher.so`. |
| `com.google.ai.edge.litert:litert` | `2.4.1` | Apache-2.0 | Pinned in catalog & verified by `:verifyNative16KbAlignment` (for `:intelligence:classifier`) | On-device offline LiteRT (formerly TensorFlow Lite) runtime (`SPEC.md` Section 3). Ships `0x4000` (16 KB) aligned `libLiteRt.so`. |
| `androidx.core:core-ktx` | `1.13.1` | Apache-2.0 | `:app`, `:core:security`, `:core:telephony` | Scoped `FileProvider` (`androidx.core.content.FileProvider`) & AndroidX compat. |
| `androidx.collection:collection` | `1.4.4` | Apache-2.0 | `:core:telephony` | `ArrayMap` / `SimpleArrayMap` for PDU header & part maps. |
| `androidx.annotation:annotation` | `1.8.2` | Apache-2.0 | `:core:model`, `:core:logging`, `:core:telephony` | Nullability & API-level static checks. |
| `androidx.work:work-runtime-ktx` | `2.9.1` | Apache-2.0 | `:app`, `:core:telephony` | Periodic `StalePduCleanupWorker` sweep of staged cache PDUs. |
| `androidx.room:room-runtime` / `room-ktx` / `room-compiler` | `2.6.1` | Apache-2.0 | `:core:database` | Local typed persistence for derived MMS metadata. |
| `androidx.sqlite:sqlite-ktx` / `sqlite-framework` | `2.4.0` | Apache-2.0 | `:core:database` | `SupportSQLiteOpenHelper` abstraction. |
| `androidx.activity:activity-compose` | `1.9.3` | Apache-2.0 | `:app` | Compose Activity host. |
| `androidx.lifecycle:lifecycle-runtime-ktx` | `2.8.7` | Apache-2.0 | `:app` | Lifecycle coroutine integration. |
| `androidx.compose:compose-bom` (`ui`, `material3`) | `2024.10.01` | Apache-2.0 | `:app` | Material 3 Compose UI. |

---

## 3. Build, Lint & Test-Only Dependencies

| Coordinate | Version | License | Scope | Purpose |
|---|---|---|---|---|
| `com.android.tools.build:gradle` | `8.5.2` | Apache-2.0 | Build plugin | Android Gradle Plugin (`standard` & `offline` flavors, `minSdk 26`, `compileSdk 35`). |
| `com.google.devtools.ksp` | `2.0.21-1.0.28` | Apache-2.0 | Build plugin | Room annotation processing. |
| `com.android.tools.lint:lint-api` / `lint-checks` / `lint-tests` | `31.5.2` | Apache-2.0 | `:lint-checks` | Custom `ForbiddenHttpClientDetector` lint gate. |
| `org.junit:junit-bom` / `org.junit.jupiter:junit-jupiter` | `5.11.4` | EPL-2.0 | Test only | JUnit 5 unit and security test runner executing under `-Xmx256m`. |
| `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.4` | EPL-1.0 / EPL-2.0 | Test only | Executes `@RunWith(RobolectricTestRunner::class)` and JUnit 4 tests alongside JUnit 5 on JUnit Platform. |
| `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | Test only | Android SDK 26–34 simulation for telephony, `FileProvider`, `ContentProvider`, and streaming `Part` file descriptors. |
| `androidx.test:core-ktx` / `junit-ktx` | `1.6.1` / `1.2.1` | Apache-2.0 | Test only | `ApplicationProvider.getApplicationContext()` & test instrumentation helpers. |
| `androidx.work:work-testing` | `2.9.1` | Apache-2.0 | Test only | Deterministic `StalePduCleanupWorker` verification. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.9.0` | Apache-2.0 | Test only | Coroutine test dispatchers. |
| `io.mockk:mockk` | `1.13.13` | Apache-2.0 | Test only | Kotlin mocking in unit tests. |

---

## 4. Android 15+ 16 KB (`0x4000`) ELF Page-Size Verification

Android 15+ devices configured with 16 KB memory pages require all native shared libraries (`.so`) to be linked with `PT_LOAD` program header alignment `>= 0x4000` (`16,384` bytes) and congruent virtual-address/file-offset modulo alignment (`(p_vaddr - p_offset) % p_align == 0`).

Root `build.gradle.kts` registers **`verifyNative16KbAlignment`** and hooks it into `check` and `checkArchitectureGates`:
1. Resolves `net.zetetic:sqlcipher-android:4.21.0`, `com.lambdapioneer.argon2kt:argon2kt:1.6.0`, and `com.google.ai.edge.litert:litert:2.4.1`.
2. Verifies both `arm64-v8a` and `x86_64` ABIs are present in every native AAR.
3. Parses the binary ELF32/ELF64 headers of every `jni/**/*.so` entry and fails the build if any `PT_LOAD` segment has `p_align < 0x4000`, non-power-of-two alignment, or incongruent `p_vaddr`/`p_offset`.

| AAR Artifact | ABI | Shared Library | Verified `PT_LOAD` `p_align` | Status |
|---|---|---|---|---|
| `argon2kt-1.6.0.aar` | `arm64-v8a`, `x86_64`, `armeabi-v7a`, `x86` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.21.0.aar` | `arm64-v8a`, `x86_64`, `armeabi-v7a`, `x86` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `arm64-v8a`, `x86_64`, `armeabi-v7a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |

---

## 5. Rejected Third-Party MMS Libraries (Phase 1 Decision Record)

| Candidate | Reason for Rejection |
|---|---|
| `com.klinkerapps:android-smsmms` (`klinker41/android-smsmms`) | Archived at `targetSdkVersion 25`; embeds app-process OkHttp sockets (`MmsHttpClient.java`), `TransactionService`, and removed `ConnectivityManager` APIs that violate the HTTP isolation gate and break the `offline` flavor. |
| `moezbhatti/qksms` | Licensed under **GNU GPL v3.0**, which is prohibited by Spec Section 15 legal guardrails. |
| `FossifyOrg/mmslib` & Fossify Messages | `FossifyOrg/mmslib` lacks a root license file (unlicensed risk) and compiles `org.apache.http.legacy` alongside `com.squareup.okhttp:okhttp:2.5.0`; Fossify Messages is **GPL-3.0**. |
