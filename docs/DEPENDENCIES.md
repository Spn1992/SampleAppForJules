# Dependencies & Licenses (`docs/DEPENDENCIES.md`)

All third-party dependencies are pinned in `gradle/libs.versions.toml` and verified to use permissive, commercial/open-source friendly licenses (Apache-2.0, BSD-style). Zero GPL/AGPL libraries, ad SDKs, or analytics trackers are included.

| Dependency | Version | License | Purpose |
|---|---|---|---|
| `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | Kotlin compiler, stdlib, Compose compiler plugin |
| `com.google.devtools.ksp` | `2.0.21-1.0.28` | Apache-2.0 | Kotlin Symbol Processing for Room compiler |
| `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | Structured concurrency and reactive `Flow` streams |
| `androidx.core:core-ktx` | `1.13.1` | Apache-2.0 | Core Android platform KTX utilities |
| `androidx.activity:activity-compose` | `1.9.3` | Apache-2.0 | Compose Activity integration |
| `androidx.lifecycle:lifecycle-*` | `2.8.7` | Apache-2.0 | Lifecycle-aware state collection and ViewModel integration |
| `androidx.navigation:navigation-compose` | `2.8.4` | Apache-2.0 | Type-safe Jetpack Compose screen navigation |
| `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | Jetpack Compose UI, Material 3, icons, UI testing |
| `androidx.room:room-*` | `2.6.1` | Apache-2.0 | Local persistence, `@Transaction` safety, FTS4, explicit migrations |
| `androidx.sqlite:sqlite-*` | `2.4.0` | Apache-2.0 | `SupportSQLiteOpenHelper` interfaces used by Room & SQLCipher |
| `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-3-Clause | Full-database AES-256 encryption for `PrivateSmsDatabase` |
| `com.google.crypto.tink:tink-android` | `1.15.0` | Apache-2.0 | `StreamingAead` (`AES256_GCM_HKDF_1MB`) encryption for MMS attachments |
| `androidx.biometric:biometric` | `1.1.0` | Apache-2.0 | Biometric prompt authentication for Private Vault session gate |
| `androidx.work:work-runtime-ktx` | `2.9.1` | Apache-2.0 | Persistent 30-day Recycle Bin purge scheduling (`TrashPurgeWorker`) |
| `junit:junit` | `4.13.2` | EPL-1.0 | Unit test runner (test-only) |
| `androidx.test:*` | `1.6.1` / `1.2.1` | Apache-2.0 | AndroidX test core and JUnit extensions (test-only) |
| `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | Local Android framework & native graphics test execution (test-only) |
| `io.github.takahirom.roborazzi:*` | `1.39.0` | Apache-2.0 | Compose visual regression & PNG screenshot verification (test-only) |
