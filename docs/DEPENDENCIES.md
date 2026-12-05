# Dependency & Licence Inventory (`docs/DEPENDENCIES.md`)

Per `SPEC.md` Section 3 and Section 15:
1. Every dependency in [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) must be actively maintained, permissively licensed (Apache-2.0, MIT, BSD, EPL-1.0 / EPL-2.0), compatible with `minSdk = 26` / `compileSdk = 35`, and free of unresolved critical CVEs.
2. **Strictly Forbidden**: Analytics SDKs, ad libraries, crash-reporting trackers, cloud AI/LLM clients, and GPL-3.0 / AGPL-3.0 libraries.

---

## 1. Runtime & Build Dependency Audit (`gradle/libs.versions.toml`)

| Artifact Coordinate | Version | Scope | Licence | Maintenance & Compatibility | Security / CVE & Isolation Notes |
|---|---|---|---|---|---|
| `com.android.tools.build:gradle` (AGP) | `8.8.2` | Build plugin | Apache-2.0 | Official Google Android Gradle Plugin; supports `compileSdk 35` & JDK 21 | Build-time only. |
| `org.jetbrains.kotlin:*` + Compose Compiler | `2.1.20` | Build & Runtime | Apache-2.0 | Official JetBrains Kotlin K2 stable toolchain | Memory-safe JVM/Android stdlib including `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`). |
| `com.google.devtools.ksp:symbol-processing-gradle-plugin` | `2.1.20-1.0.32` | Build plugin | Apache-2.0 | Official Google/JetBrains Kotlin Symbol Processing | Build-time codegen for Hilt & Room. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` / `-android` | `1.10.2` | Runtime | Apache-2.0 | Official JetBrains structured concurrency | Zero network permissions. |
| `androidx.core:core-ktx` | `1.16.0` | Runtime | Apache-2.0 | Official AndroidX Core (`compileSdk 35` compatible) | Provides `RoleManager` / `ClipDescription` compat helpers. |
| `androidx.activity:activity-compose` | `1.10.1` | Runtime (`:app`) | Apache-2.0 | Official AndroidX Activity Compose integration | Edge-to-edge & system result contracts. |
| `androidx.lifecycle:lifecycle-runtime-*` / `-viewmodel-compose` | `2.9.0` | Runtime | Apache-2.0 | Official AndroidX Lifecycle & UDF state collection | Lifecycle-aware `collectAsStateWithLifecycle`. |
| `androidx.navigation:navigation-compose` | `2.9.0` | Runtime | Apache-2.0 | Official AndroidX Compose Navigation | Typed local screen routing only. |
| `androidx.compose:compose-bom` (`ui`, `material3`, `tooling`) | `2025.05.01` | Runtime | Apache-2.0 | Official Jetpack Compose BOM targeting API 35 | Pure on-device declarative UI. |
| `com.google.dagger:hilt-android` / `hilt-compiler` | `2.56.2` | Runtime & KSP | Apache-2.0 | Official Google Dagger Hilt DI | Compile-time verified dependency graph. |
| `androidx.hilt:hilt-navigation-compose` | `1.2.0` | Runtime | Apache-2.0 | Official AndroidX Hilt Compose ViewModel bridge | Scopes ViewModels cleanly per route. |
| `androidx.room:room-runtime` / `room-ktx` / `room-compiler` | `2.7.1` | Runtime & KSP (`:core:database`) | Apache-2.0 | Official AndroidX Room ORM with KSP Kotlin codegen | Parameterised SQLite queries; exports schema JSON for tested migrations. |
| `androidx.sqlite:sqlite-ktx` | `2.5.1` | Runtime (`:core:database`) | Apache-2.0 | Official AndroidX `SupportSQLiteOpenHelper` interface | Bridges Room to SQLCipher. |
| `net.zetetic:sqlcipher-android` | `4.9.0` | Runtime (`:core:database`) | BSD-style (SQLCipher Community Edition) | Actively maintained by Zetetic; replaces deprecated `android-database-sqlcipher`; 16 KB page-size ready | Provides FIPS-grade OpenSSL/SQLCipher AES-256 full-database encryption. |
| `com.google.crypto.tink:tink-android` | `1.17.0` | Runtime (`:core:security`) | Apache-2.0 | Official Google cryptographic library | Misuse-resistant AES-256-GCM / Streaming AEAD primitives; avoids custom crypto. |
| `com.squareup.okhttp3:okhttp` | `4.12.0` | **`standardImplementation` in `:feature:backup` ONLY** | Apache-2.0 | Actively maintained Square TLS HTTP client | **Strictly isolated**: `verifyNetworkIsolation` fails build if referenced outside `:feature:backup` or in `offline` flavor; configured with `ConnectionSpec.MODERN_TLS` only. |
| `javax.inject:javax.inject` | `1` | Runtime (`:domain`, `:core:model`) | Apache-2.0 | Standard JSR-330 `@Inject` annotations | Zero transitive dependencies for pure-JVM modules. |

---

## 2. Test-Only Dependencies

| Artifact Coordinate | Version | Scope | Licence | Purpose |
|---|---|---|---|---|
| `org.junit.jupiter:junit-jupiter-*` & `junit-platform-launcher` | `5.13.4` / `1.13.4` | `testImplementation` / `testRuntimeOnly` | EPL-2.0 | JUnit 5 unit & parameterised testing across all 27 modules (`test` scope only, never packaged in APK). |
| `junit:junit` & `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.13.4` | `testImplementation` / `testRuntimeOnly` | EPL-1.0 / EPL-2.0 | Executes `@RunWith(RobolectricTestRunner::class)` tests alongside JUnit 5 on JUnit Platform. |
| `org.robolectric:robolectric` | `4.14.1` | `testImplementation` | MIT / Apache-2.0 | Local Android framework simulation for `ContentResolver`, `Cursor`, `ContentValues`, `Telephony.Mms`, and streaming `Part` file descriptors (`:core:telephony`, `:feature:backup`). |
| `androidx.test:core-ktx` | `1.6.1` | `testImplementation` | Apache-2.0 | Provides `ApplicationProvider.getApplicationContext()` in Robolectric tests. |
| `io.mockk:mockk` | `1.14.2` | `testImplementation` | Apache-2.0 | Kotlin-idiomatic mocking in unit tests. |
| `app.cash.turbine:turbine` | `1.2.1` | `testImplementation` | Apache-2.0 | Deterministic `Flow` testing. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.10.2` | `testImplementation` | Apache-2.0 | Virtual-time `runTest` dispatcher testing. |
| `androidx.room:room-testing` | `2.7.1` | `testImplementation` | Apache-2.0 | Room `MigrationTestHelper` verification. |

---

## 3. Planned Phase 2–7 Additions (Pre-Vetted Candidates)
When Phases 2–7 introduce additional capabilities, only the following Apache-2.0/BSD libraries are pre-approved (and must be added to this table when wired):
- `androidx.datastore:datastore` (`Proto DataStore`, Apache-2.0) — Phase 2 preferences.
- `androidx.paging:paging-runtime` & `paging-compose` (Apache-2.0) — Phase 3/4 100k-message lazy lists.
- `androidx.work:work-runtime-ktx` (Apache-2.0) — Phase 3/5 background sync & cleanup jobs (note: in `offline` flavor, manifest merger continues stripping any transitive `ACCESS_NETWORK_STATE`/`INTERNET` permissions).
- `androidx.biometric:biometric` (Apache-2.0) — Phase 6 App Lock & Finance Lock UI authentication gate.
- `io.coil-kt.coil3:coil-compose` **without** `coil-network-*` (Apache-2.0) — Phase 3 local contact/MMS image rendering only (zero network fetcher!).
- `com.lambdapioneer.argon2kt:argon2kt` or BouncyCastle `org.bouncycastle:bcprov-jdk18on` (MIT) — Phase 6 Argon2id KDF for E2E backups.
