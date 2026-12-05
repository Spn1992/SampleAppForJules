# Verified Dependencies Inventory

Per `SPEC.md` Section 3, every Gradle plugin and library dependency across the Android multi-module project (`:app`, `:core:model`, `:core:telephony`, `:core:security`, `:core:designsystem`, `:feature:backup`) is audited for active maintenance, permissive open-source licensing, compatibility with `minSdk 26` / `compileSdk 35`, and strict module/flavor scoping before inclusion in `gradle/libs.versions.toml`.

| Dependency / Plugin | Coordinate | Version | License | Module Scope | Purpose & Security Notes |
|---|---|---|---|---|---|
| Android Gradle Plugin | `com.android.application` / `com.android.library` | `8.5.2` | Apache-2.0 | Build plugin | Builds `:app`, `:core:telephony`, `:core:designsystem`, and `:feature:backup` (`minSdk 26`, `compileSdk 35`, `standard` & `offline` flavors). |
| Kotlin Plugin & Stdlib | `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | All Android/Kotlin modules | Kotlin 2.0 runtime, `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`), coroutines, and Compose compiler plugin. |
| Kotlinx Serialization JSON | `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.7.3` | Apache-2.0 | `:core:model`, `:core:security`, `:feature:backup` | Type-safe JSON serialization for `.psmsbak` headers and encrypted payloads. |
| Google Tink Android | `com.google.crypto.tink:tink-android` | `1.15.0` | Apache-2.0 | `:core:security` | Authenticated `AES-256-GCM` AEAD encryption (`AesGcmJce`) with Associated Data. |
| Bouncy Castle Provider | `org.bouncycastle:bcprov-jdk18on` | `1.78.1` | MIT-style (Bouncy Castle License) | `:core:security` | Memory-hard `Argon2id` (`Argon2BytesGenerator`) key derivation. |
| AndroidX DocumentFile | `androidx.documentfile:documentfile` | `1.0.1` | Apache-2.0 | `:feature:backup` | Storage Access Framework (`DocumentFile`) tree traversal and `.psmsbak` rotation. |
| AndroidX WorkManager | `androidx.work:work-runtime-ktx` | `2.9.1` | Apache-2.0 | `:feature:backup` | Unattended scheduled SAF backups (`PeriodicWorkRequest`, offline-capable). |
| Jetpack Compose BOM | `androidx.compose:compose-bom` | `2024.09.03` | Apache-2.0 | `:core:designsystem`, `:feature:backup`, `:app` | Material 3 UI components for Backup & Restore settings. |
| OkHttp | `com.squareup.okhttp3:okhttp` | `4.12.0` | Apache-2.0 | `:feature:backup` (`standardImplementation` ONLY) | HTTPS REST client for optional Google Drive `drive.file` / `drive.appdata` sync; excluded from `offline` flavor and all non-backup modules. |
| JUnit Jupiter (JUnit 5) | `org.junit.jupiter:junit-jupiter-*` | `5.11.3` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Pure JVM unit tests for timestamp normalization, retention cutoffs, address canonicalization, and restore fingerprints. |
| JUnit 4 + Vintage Engine | `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.3` | EPL-1.0 / EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Executes `@RunWith(RobolectricTestRunner::class)` and Compose UI tests alongside JUnit 5 on JUnit Platform. |
| Robolectric | `org.robolectric:robolectric` | `4.13` | MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation (`ContentResolver`, `Telephony.Mms`, SAF, WorkManager, Compose UI, and headless native graphics screenshots). |
| AndroidX Test Core KTX | `androidx.test:core-ktx` | `1.6.1` | Apache-2.0 | `testImplementation` | Provides `ApplicationProvider.getApplicationContext()` in Robolectric tests. |
