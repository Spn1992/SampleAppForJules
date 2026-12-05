# Verified Dependencies Registry

Per `SPEC.md` Section 3, every Gradle plugin and library dependency is audited for active maintenance, permissive open-source licensing, compatibility with `minSdk 26` / `compileSdk 35`, and offline-only operation (zero ads, analytics, or network telemetry SDKs) before inclusion in `gradle/libs.versions.toml`.

| Dependency / Plugin | Coordinate | Version | License | Scope | Purpose |
|---|---|---|---|---|---|
| Android Gradle Plugin | `com.android.application` / `com.android.library` | `8.7.3` | Apache-2.0 | Build plugin | Builds `:app` and multi-module Android libraries (`minSdk 26`, `compileSdk 35`, `targetSdk 35`). |
| Kotlin Compiler, Compose & Serialization | `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 language support (`@JvmInline value class`), Compose compiler plugin, and serialization plugin. |
| Kotlin Symbol Processing (KSP) | `com.google.devtools.ksp` | `2.0.21-1.0.28` | Apache-2.0 | Build plugin | Compile-time Room DAO and entity code generation. |
| Kotlinx Coroutines | `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | `implementation` / `testImplementation` | Structured concurrency, `Flow` / `StateFlow`, and deterministic coroutine tests. |
| Kotlinx Serialization JSON | `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.7.3` | Apache-2.0 | `implementation` | Offline parsing of versioned DLT & intent JSON rule packs. |
| AndroidX Core / Activity / Lifecycle | `androidx.core:core-ktx`, `androidx.activity:activity-compose`, `androidx.lifecycle:*` | `1.15.0` / `1.9.3` / `2.8.7` | Apache-2.0 | `implementation` | Core Android KTX extensions, Compose `ComponentActivity`, and lifecycle-aware state collection. |
| Jetpack Compose BOM | `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | `implementation` / `testImplementation` | Material 3 UI, adaptive layouts, icons, and Compose UI tests. |
| AndroidX Room | `androidx.room:room-*` | `2.6.1` | Apache-2.0 | `implementation` / `ksp` / `testImplementation` | Typed local SQLite persistence with explicit non-destructive migrations. |
| SQLCipher for Android | `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style | `implementation` | Encrypted-at-rest SQLite database engine (`SupportOpenHelperFactory`). |
| AndroidX SQLite KTX | `androidx.sqlite:sqlite-ktx` | `2.4.0` | Apache-2.0 | `implementation` | `SupportSQLiteOpenHelper` integration for Room + SQLCipher. |
| JUnit Jupiter (JUnit 5) | `org.junit.jupiter:junit-jupiter-*` | `5.11.3` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Pure JVM unit tests for timestamp normalization, retention cutoffs, address canonicalization, and restore fingerprints. |
| JUnit 4 + Vintage Engine | `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.3` | EPL-1.0 / EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Deterministic unit, golden-file, and `@RunWith(RobolectricTestRunner::class)` tests alongside JUnit 5. |
| AndroidX Test Core & Ext JUnit | `androidx.test:core-ktx`, `androidx.test.ext:junit-ktx` | `1.6.1` / `1.2.1` | Apache-2.0 | `testImplementation` | Provides `ApplicationProvider.getApplicationContext()` and AndroidX JUnit test runners. |
| Robolectric | `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation for `ContentResolver`, `Telephony.Mms`, Room, and native-graphics Compose UI testing. |
| Roborazzi | `io.github.takahirom.roborazzi:*` | `1.32.2` | Apache-2.0 | `testImplementation` | Headless visual screenshot verification for Compose UI. |
