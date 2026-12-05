# Verified Dependencies & Licenses (`docs/DEPENDENCIES.md`)

Per `SPEC.md` Section 3, all third-party Gradle plugins and library dependencies are pinned in `gradle/libs.versions.toml` and audited for active maintenance, permissive licensing (Apache-2.0, BSD-3-Clause, MIT, EPL test-only), compatibility with `minSdk 26` / `compileSdk 35`, and absence of ad SDKs, analytics trackers, or network telemetry.

| Dependency / Plugin | Coordinate | Version | License | Scope | Purpose |
|---|---|---|---|---|---|
| Android Gradle Plugin | `com.android.application`, `com.android.library` | `8.5.2` | Apache-2.0 | Build plugin | Builds `:app`, `:core:*`, and `:feature:*` Android modules (`minSdk 26`, `compileSdk 35`). |
| Kotlin & Compose Compiler | `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 language support (`@JvmInline value class` `EpochMillis`, `RestoreFingerprint`) and Compose compiler plugin. |
| Kotlin Symbol Processing | `com.google.devtools.ksp` | `2.0.21-1.0.28` | Apache-2.0 | Build plugin | KSP code generation for Room (`PrivateSmsDatabase`). |
| Kotlin Coroutines | `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | Runtime / Test | Structured concurrency and reactive `Flow` streams. |
| AndroidX Core KTX | `androidx.core:core-ktx` | `1.13.1` | Apache-2.0 | Runtime | Core Android platform KTX utilities. |
| Activity Compose | `androidx.activity:activity-compose` | `1.9.3` | Apache-2.0 | Runtime | Jetpack Compose Activity integration. |
| Lifecycle & ViewModel | `androidx.lifecycle:lifecycle-*` | `2.8.7` | Apache-2.0 | Runtime | Lifecycle-aware state collection and ViewModel integration. |
| Navigation Compose | `androidx.navigation:navigation-compose` | `2.8.4` | Apache-2.0 | Runtime | Jetpack Compose screen navigation. |
| Compose BOM | `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | Runtime / Test | Jetpack Compose UI, Material 3, icons, and UI testing. |
| Room Persistence | `androidx.room:room-*` | `2.6.1` | Apache-2.0 | Runtime / KSP / Test | Local persistence, `@Transaction` safety, FTS4 search, and explicit migrations. |
| AndroidX SQLite | `androidx.sqlite:sqlite-*` | `2.4.0` | Apache-2.0 | Runtime | `SupportSQLiteOpenHelper` interfaces used by Room & SQLCipher. |
| SQLCipher for Android | `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-3-Clause | Runtime | Full-database AES-256 encryption for `PrivateSmsDatabase`. |
| Google Tink Android | `com.google.crypto.tink:tink-android` | `1.15.0` | Apache-2.0 | Runtime | `StreamingAead` (`AES256_GCM_HKDF_1MB`) encryption for MMS attachments. |
| AndroidX Biometric | `androidx.biometric:biometric` | `1.1.0` | Apache-2.0 | Runtime | Biometric prompt authentication for Private Vault session gate. |
| WorkManager | `androidx.work:work-*` | `2.9.1` | Apache-2.0 | Runtime / Test | Persistent 30-day Recycle Bin purge scheduling (`TrashPurgeWorker`). |
| JUnit Jupiter (JUnit 5) | `org.junit.jupiter:junit-jupiter-*` | `5.11.3` | EPL-2.0 | Test-only | Pure JVM unit tests for `EpochMillis`, `RetentionPolicy`, `SenderAddressNormalizer`, and `RestoreFingerprinter`. |
| JUnit 4 + Vintage Engine | `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.3` | EPL-1.0 / EPL-2.0 | Test-only | Executes `@RunWith(RobolectricTestRunner::class)` and Compose UI tests alongside JUnit 5 on JUnit Platform. |
| AndroidX Test | `androidx.test:*` | `1.6.1` / `1.2.1` | Apache-2.0 | Test-only | `ApplicationProvider.getApplicationContext()` and JUnit extensions. |
| Robolectric | `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | Test-only | Local Android framework & native graphics simulation. |
| Roborazzi | `io.github.takahirom.roborazzi:*` | `1.39.0` | Apache-2.0 | Test-only | Compose visual regression & PNG screenshot verification. |
