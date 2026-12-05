# Verified Dependencies

Per `SPEC.md` Section 3, every Gradle plugin and library dependency is audited for active maintenance, permissive open-source licensing, compatibility with `minSdk 26` / `compileSdk 35`, and absence of network/telemetry side effects before inclusion in `gradle/libs.versions.toml`.

| Dependency / Plugin | Coordinate | Version | License | Scope | Purpose |
|---|---|---|---|---|---|
| Android Gradle Plugin | `com.android.application` / `com.android.library` | `8.7.2` | Apache-2.0 | Build plugin | Builds `:app` (`offline` and `standard` flavors) and Android library modules (`minSdk 26`, `compileSdk 35`). |
| Kotlin & Compose Compiler | `org.jetbrains.kotlin.*` | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 language support (`@JvmInline value class`) and Jetpack Compose compiler plugin. |
| Google KSP | `com.google.devtools.ksp` | `2.0.21-1.0.27` | Apache-2.0 | Build plugin | Annotation processing for Room schema & DAO code generation. |
| Kotlinx Coroutines | `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | `implementation` / `testImplementation` | Structured concurrency and reactive `Flow` streams across repositories and ViewModels. |
| AndroidX Core & Lifecycle & Activity | `androidx.core:core-ktx`, `androidx.lifecycle:*`, `androidx.activity:activity-compose` | `1.15.0` / `2.8.7` / `1.9.3` | Apache-2.0 | `implementation` | Core Android KTX extensions, Compose lifecycle state collection, and `ComponentActivity` host. |
| Jetpack Compose Material 3 BOM | `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | `implementation` | Material 3 UI components, typography, adaptive layouts, and extended vector icons. |
| AndroidX Room + SQLite KTX | `androidx.room:*`, `androidx.sqlite:sqlite-ktx` | `2.6.1` / `2.4.0` | Apache-2.0 | `implementation` / `ksp` | Local typed persistence, explicit schema migrations (`MIGRATION_1_2`), and `Flow` queries. |
| SQLCipher for Android | `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style | `implementation` | Full-database AES-256 encryption at rest via `SupportOpenHelperFactory` (`SPEC.md` Section 5.1). |
| JUnit Jupiter (JUnit 5) | `org.junit.jupiter:junit-jupiter-*` | `5.11.3` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Pure JVM unit tests for timestamp normalization, retention cutoffs, address canonicalization, and restore fingerprints. |
| JUnit 4 + Vintage Engine | `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.3` | EPL-1.0 / EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Executes `@RunWith(RobolectricTestRunner::class)` and Compose UI tests alongside JUnit 5. |
| Robolectric & Roborazzi | `org.robolectric:robolectric`, `io.github.takahirom.roborazzi:*` | `4.14.1` / `1.32.2` | MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation (`ContentResolver`, `Telephony.Mms`, Room) and native graphics Compose UI screenshot verification. |
| AndroidX Test Core & Ext JUnit | `androidx.test:core-ktx`, `androidx.test.ext:junit-ktx` | `1.6.1` / `1.2.1` | Apache-2.0 | `testImplementation` | Provides `ApplicationProvider.getApplicationContext()` and JUnit runner rules in Robolectric tests. |
| org.json | `org.json:json` | `20240303` | JSON (MIT-compatible) | `testImplementation` | Parses synthetic JSON golden SMS benchmark suites in pure JVM unit tests. |
