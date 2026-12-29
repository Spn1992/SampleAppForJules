# Dependency, Licence & 16 KB Native Page-Size Inventory (`docs/DEPENDENCIES.md`)

Per `SPEC.md` Section 3 and Section 15:
1. Every dependency in [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) must be actively maintained, permissively licensed (Apache-2.0, MIT, BSD, JSON, EPL-1.0 / EPL-2.0), compatible with `minSdk = 26` / `compileSdk = 37` (`37.1`), verified for Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled, and free of unresolved critical CVEs.
2. **Strictly Forbidden**: Analytics SDKs, ad libraries, crash-reporting trackers, cloud AI/LLM clients, and GPL-3.0 / AGPL-3.0 libraries.

---

## 1. Runtime & Build Dependency Audit (`gradle/libs.versions.toml`)

| Artifact Coordinate | Version | Scope | Licence | Maintenance & Compatibility | Security / CVE & Isolation Notes |
|---|---|---|---|---|---|
| `com.android.tools.build:gradle` (AGP) | `9.5.3` | Build plugin | Apache-2.0 | Official Google Android Gradle Plugin (built-in Kotlin); supports `compileSdk 37` (`37.1`) & JDK 21 | Build-time only; `dependenciesInfo` & `vcsInfo` disabled on release APKs for sideload privacy. |
| `io.gitlab.arturbosch.detekt` | `1.23.8` | Build plugin | Apache-2.0 | Kotlin static code analysis plugin (`config/detekt/detekt.yml`) | Build-time only; enforced in `./gradlew check` and GitHub Actions. |
| `com.diffplug.spotless` + `com.pinterest.ktlint` | `8.12.0` / `1.5.0` | Build plugin & formatter engine | Apache-2.0 / MIT | Kotlin & Gradle Kotlin DSL formatter aligned with `.editorconfig` (`ktlint_official`) | Build-time only; enforced via `./gradlew spotlessCheck` in `./gradlew check` and GitHub Actions under `--dependency-verification=strict`. |
| `app.cash.licensee` | `1.14.1` | Build plugin (`:app`) | Apache-2.0 | Cash App dependency licence validator & JSON inventory generator | Build-time only; rejects GPL-3.0 / AGPL-3.0 and generates `artifacts.json` + CycloneDX 1.5 SBOMs for `osv-scanner`. |
| `org.gradle.test-retry` (`org.gradle:test-retry-gradle-plugin`) | `1.6.6` | Build/test plugin (`build-logic` convention plugins across all 25 active modules) | Apache-2.0 | Official Gradle test-retry plugin; configuration-cache compatible on Gradle 9.9.4 | Test-time only; defaults to `0` retries locally and `2` retries on `CI=true` with `maxFailures = 10` and `failOnPassedAfterRetry = false` (override via `-Pprivatesms.unitTest.maxRetries=<N>`). |
| `org.jetbrains.kotlin:*` + Compose Compiler | `2.5.0` | Build & Runtime | Apache-2.0 | Official JetBrains Kotlin K2 stable toolchain | Memory-safe JVM/Android stdlib including `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`). |
| `com.google.devtools.ksp:symbol-processing-gradle-plugin` | `2.3.16` | Build plugin | Apache-2.0 | Official Google/JetBrains Kotlin Symbol Processing (KSP2) | Build-time codegen for Hilt & Room. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` / `-android` | `1.11.0` | Runtime | Apache-2.0 | Official JetBrains structured concurrency | Zero network permissions. |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.13.0` | Runtime (`:core:model`, `:core:security`, `:intelligence:rules`, `:feature:backup`) | Apache-2.0 | Official JetBrains Kotlin Serialization | Type-safe JSON serialization for `.psmsbak` headers/payloads and offline DLT & content-intent rule packs (`in_sms_rules_v1.json`). |
| `androidx.core:core-ktx` | `1.20.0` | Runtime | Apache-2.0 | Official AndroidX Core (`compileSdk 37` compatible) | Provides `RoleManager` / `ClipDescription` compat helpers. |
| `androidx.activity:activity-compose` | `1.10.1` | Runtime (`:app`, `:feature:onboarding`, `:feature:settings`, `:feature:backup`) | Apache-2.0 | Official AndroidX Activity Compose integration | Edge-to-edge & `rememberLauncherForActivityResult` (`OpenDocumentTree`, `OpenDocument`) contracts. |
| `androidx.documentfile:documentfile` | `1.1.0` | Runtime (`:feature:backup`) | Apache-2.0 | Official AndroidX DocumentFile | Persistent SAF (`DocumentFile`) tree traversal and `.psmsbak` archive rotation. |
| `androidx.work:work-runtime-ktx` | `2.12.0` | Runtime (`:core:telephony`, `:feature:backup`) | Apache-2.0 | Official AndroidX WorkManager | Offline-safe orphaned MMS staged-PDU pruning (`MmsStagedFilePruneWorker`), inexact alarm fallback jobs (`ScheduleFallbackWorker`), and unattended scheduled SAF backups (`NetworkType.NOT_REQUIRED`; `ACCESS_NETWORK_STATE` and `INTERNET` stripped in `offline` flavor and `SystemForegroundService` stripped in `:app`). |
| `androidx.lifecycle:lifecycle-runtime-*` / `-viewmodel-*` | `2.9.0` | Runtime | Apache-2.0 | Official AndroidX Lifecycle & UDF state collection | Lifecycle-aware `LifecycleResumeEffect` & `collectAsStateWithLifecycle`. |
| `androidx.navigation:navigation-compose` | `2.10.2` | Runtime | Apache-2.0 | Official AndroidX Compose Navigation | Local Onboarding / Inbox / Settings / Vault screen routing only. |
| `androidx.datastore:datastore-preferences` | `1.1.1` | Runtime (`:core:telephony`) | Apache-2.0 | Official AndroidX Preferences DataStore | Local onboarding completion state persistence (`OnboardingStateStore`). |
| `androidx.compose:compose-bom` (`ui`, `material3`, `material-icons-extended`, `tooling`) | `2026.12.00` | Runtime | Apache-2.0 | Official Jetpack Compose BOM targeting API 37.1 | Accessible Material 3 declarative UI, Stitch `PrivateSmsTheme`, & `RestrictedSettingsUnlockGuide`. |
| `com.google.dagger:hilt-android` / `hilt-compiler` | `2.61` | Runtime & KSP | Apache-2.0 | Official Google Dagger Hilt DI (AGP 9.x) | Compile-time verified dependency graph. |
| `androidx.hilt:hilt-lifecycle-viewmodel-compose` | `1.4.0` | Runtime | Apache-2.0 | Official AndroidX Hilt Compose ViewModel bridge | Scopes ViewModels cleanly per route. |
| `androidx.room:room-runtime` / `room-ktx` / `room-compiler` | `2.8.5` | Runtime & KSP (`:core:database`) | Apache-2.0 | Official AndroidX Room ORM with KSP Kotlin codegen | Parameterised SQLite queries; `@Transaction` safety; exports schema JSON for tested migrations. |
| `androidx.sqlite:sqlite` / `sqlite-framework` | `2.7.0` | Runtime (`:core:database`) | Apache-2.0 | Official AndroidX `SupportSQLiteOpenHelper` interface | Bridges Room to SQLCipher (`SupportOpenHelperFactory`) and migration tests. |
| `net.zetetic:sqlcipher-android` | `4.22.0` | Runtime (`:core:database`) & `:verifyNative16KbAlignment` | BSD-style (SQLCipher Community Edition) | Actively maintained by Zetetic; replaces deprecated `android-database-sqlcipher`; ships `0x4000` (16 KB) aligned `libsqlcipher.so` and supports `compileSdk 37` | Full-database AES-256 encryption for Room (`SPEC.md` Section 3 & 5.1). |
| `com.google.crypto.tink:tink-android` | `1.24.0` | Runtime (`:core:security`, `:feature:backup`) | Apache-2.0 | Official Google cryptographic library (pure Java/Kotlin, no unaligned JNI `.so`) | Provides `StreamingAead` (`AES256_GCM_HKDF_1MB`), `Aead` (`AES256_GCM`) for the zero-PII Direct Boot trigger index in device-protected storage, `TinkProtoKeysetFormat` encrypted keyset wrapping, `HMAC_SHA256_256BITTAG` header commitment, and `Hkdf` (`HMACSHA256`). |
| `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | Runtime (`:core:security`) & `:verifyNative16KbAlignment` | MIT | Android JNI wrapper around PHC reference `libargon2` (Argon2id v1.3); ships `0x4000` (16 KB) aligned `PT_LOAD` segments across all ABIs | Slot 1 memory-hard passphrase KEK derivation (`m = 64 MiB, t = 3, p = 2`). |
| `org.bouncycastle:bcprov-jdk18on` | `1.87` | Runtime (`:core:security`) | MIT-style (Bouncy Castle License) | Pure-JVM cryptographic provider | Pure-JVM `Argon2BytesGenerator` (RFC 9106 Argon2id v1.3) fallback when Android JNI `libargon2jni.so` is unavailable. |
| `androidx.biometric:biometric` | `1.4.0` | Runtime (`:core:security`) | Apache-2.0 | Official AndroidX BiometricPrompt integration | Biometric prompt authentication for Private Vault session gate (never bound to DB/Tink encryption keys). |
| `com.google.ai.edge.litert:litert` | `2.5.0` | Pinned in catalog & `:verifyNative16KbAlignment` (deferred Phase 7 offline LiteRT scope) | Apache-2.0 | Official Google on-device offline LiteRT (formerly TensorFlow Lite) runtime | Replaces older unaligned `tensorflow-lite` artifacts with `0x4000` (16 KB) aligned `libLiteRt.so`. |
| `com.squareup.okhttp3:okhttp` | `4.12.0` | **`standardImplementation` in `:feature:backup` ONLY** | Apache-2.0 | Actively maintained Square TLS HTTP client | **Strictly isolated**: `verifyNetworkIsolation` fails build if referenced outside `:feature:backup` or in `offline` flavor; configured with `ConnectionSpec.MODERN_TLS` only. |
| `com.google.android.gms:play-services-auth` | `21.3.0` | **`standardImplementation` in `:feature:backup` ONLY** | Android Software Development Kit License | Official Google Identity `AuthorizationClient` OAuth 2.0 client | **Strictly isolated**: `standard` flavor only for optional Google Drive (`drive.file` / `drive.appdata`) OAuth consent; excluded from `offline` flavor. |
| `javax.inject:javax.inject` | `1` | Runtime (`:domain`, `:core:model`) | Apache-2.0 | Standard JSR-330 `@Inject` annotations | Zero transitive dependencies for pure-JVM modules. |

---

## 2. Test-Only Dependencies

| Artifact Coordinate | Version | Scope | Licence | Purpose |
|---|---|---|---|---|
| `org.junit.jupiter:junit-jupiter-*` & `junit-platform-launcher` | `6.1.3` / `6.1.3` | `testImplementation` / `testRuntimeOnly` | EPL-2.0 | JUnit 6 unit, security, & parameterised testing across all 25 active modules (`test` scope only, never packaged in APK). |
| `junit:junit` & `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `6.1.3` | `testImplementation` / `testRuntimeOnly` | EPL-1.0 / EPL-2.0 | Executes JUnit 4 & `@RunWith(RobolectricTestRunner::class)` tests alongside JUnit 6 on JUnit Platform. |
| `org.robolectric:robolectric` | `4.18.1` | `testImplementation` | MIT / Apache-2.0 | Multi-API (28, 33, 34, 35) Android framework, `Telephony.Mms` provider, SAF, & native-graphics Compose UI testing. |
| `io.github.takahirom.roborazzi:roborazzi*` | `1.82.0` | `testImplementation` (`:feature:inbox`, `:feature:finance`, `:feature:settings`) | Apache-2.0 | Deterministic headless native-graphics visual screenshot verification for Compose UI. |
| `org.json:json` | `20261213` | `testImplementation` (`:intelligence:extractors`) | JSON (MIT-compatible) | Parses synthetic JSON golden Indian SMS benchmark suites in unit tests. |
| `androidx.compose.ui:ui-test-junit4` / `ui-test-manifest` | `2026.12.00` (BOM) | `testImplementation` / `androidTestImplementation` | Apache-2.0 | Compose UI semantics, touch-target (`>= 48.dp`), and screenshot verification tests. |
| `androidx.test:core-ktx` / `ext:junit-ktx` / `runner` | `1.6.1` / `1.2.1` / `1.6.2` | `testImplementation` / `androidTestImplementation` | Apache-2.0 | AndroidX test application context and instrumentation runner. |
| `androidx.test.uiautomator:uiautomator` | `2.4.1` | `androidTestImplementation` | Apache-2.0 | End-to-end emulator instrumentation testing for Android 13–15 restricted settings (`RestrictedSettingsInstrumentationTest`). |
| `androidx.work:work-testing` | `2.12.0` | `testImplementation` (`:core:telephony`, `:feature:backup`) | Apache-2.0 | Deterministic `WorkManager` testing across schedule fallback jobs and 14+ simulated offline backup days. |
| `com.squareup.okhttp3:mockwebserver` | `4.12.0` | `testImplementation` (`:feature:backup`) | Apache-2.0 | Local loopback HTTP server testing `drive.file` upload & OAuth error handling. |
| `io.mockk:mockk` | `1.14.13` | `testImplementation` | Apache-2.0 | Kotlin-idiomatic mocking in unit tests. |
| `app.cash.turbine:turbine` | `1.2.1` | `testImplementation` | Apache-2.0 | Deterministic `Flow` testing. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.11.0` | `testImplementation` | Apache-2.0 | Virtual-time `runTest` dispatcher testing. |
| `androidx.room:room-testing` | `2.8.5` | `testImplementation` | Apache-2.0 | Room `MigrationTestHelper` verification. |

---

## 3. Android 15+ 16 KB (`0x4000`) ELF Page-Size Verification

Android 15+ devices configured with 16 KB memory pages require all native shared libraries (`.so`) to be linked with `PT_LOAD` program header alignment `>= 0x4000` (`16,384` bytes) and congruent virtual-address/file-offset modulo alignment (`(p_vaddr - p_offset) % p_align == 0`). Google Play enforces 16 KB compliance across 64-bit ABIs (`arm64-v8a` and `x86_64`).

### Automated Gradle Enforcement
Root `build.gradle.kts` registers the **`verifyNative16KbAlignment`** task and hooks it into `check` (`./gradlew verifyNative16KbAlignment` / `./gradlew check`). On every build, Gradle:
1. Resolves transitive native AARs (`sqlcipher-android`, `argon2kt`, `litert`, `litert-api`) without `isTransitive = false` and verifies `PT_LOAD` `0x4000` ELF alignment across `jni/<abi>/*.so`.
2. Inspects assembled `app-standard-release.apk` and `app-offline-release.apk` across **100% of packaged `lib/<abi>/*.so` libraries (20 shared libraries per APK across `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64` — including transitive `libandroidx.graphics.path.so` and `libdatastore_shared_counter.so`)**.
3. Enforces both uncompressed ZIP storage (`STORED`, method `0`) at `0x4000` (`16,384`-byte) aligned ZIP file data offsets and binary ELF32/ELF64 `PT_LOAD` program header `p_align >= 0x4000` with power-of-two congruent `(p_vaddr - p_offset) % p_align == 0`.

### Verified Native Shared Library Matrix

| AAR Artifact | ABI | Shared Library | Verified `PT_LOAD` `p_align` | Status |
|---|---|---|---|---|
| `argon2kt-1.6.0.aar` | `arm64-v8a` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `argon2kt-1.6.0.aar` | `x86_64` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `argon2kt-1.6.0.aar` | `armeabi-v7a`, `x86` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.22.0.aar` | `arm64-v8a` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.22.0.aar` | `x86_64` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.22.0.aar` | `armeabi-v7a`, `x86` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.5.0.aar` | `arm64-v8a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.5.0.aar` | `x86_64` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.5.0.aar` | `armeabi-v7a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |

---

## 4. Planned Phase 3–7 Additions (Pre-Vetted Candidates)
When Phases 3–7 introduce additional capabilities, only the following Apache-2.0/BSD libraries are pre-approved (and must be added to Section 1 when wired):
- `androidx.datastore:datastore` (`Proto DataStore`, Apache-2.0) — typed preferences.
- `androidx.paging:paging-runtime` & `paging-compose` (Apache-2.0) — 100k-message lazy lists.
- `io.coil-kt.coil3:coil-compose` **without** `coil-network-*` (Apache-2.0) — local contact/MMS image rendering only (zero network fetcher!).
