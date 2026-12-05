# Project Dependencies & 16 KB Native Page-Size Compliance (`docs/DEPENDENCIES.md`)

Per `SPEC.md` Section 3, all third-party Gradle plugins and library dependencies are pinned in `gradle/libs.versions.toml`, audited for permissive open-source licenses (Apache-2.0, MIT, BSD-style, EPL-1.0/2.0 test-only), free of ad/analytics/telemetry SDKs or GPL/AGPL copyleft obligations, and verified for Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled.

---

## 1. Pinned Dependency Inventory

| Dependency / Plugin | Coordinate | Pinned Version | License | Scope | Purpose |
|---|---|---|---|---|---|
| Android Gradle Plugin | `com.android.application`, `com.android.library` | `8.5.2` | Apache-2.0 | Build plugin | Builds `:app`, `:core:*`, and `:feature:*` modules (`minSdk 26`, `compileSdk 35`). |
| Kotlin & Compose Compiler | `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin K2 compiler (`@JvmInline value class`) and Compose plugin. |
| Kotlin Symbol Processing | `com.google.devtools.ksp` | `2.0.21-1.0.28` | Apache-2.0 | Build plugin | KSP code generation for Hilt DI and Room (`PrivateSmsDatabase`). |
| Dagger Hilt & Hilt Navigation Compose | `com.google.dagger:hilt-android`, `androidx.hilt:hilt-navigation-compose` | `2.52` / `1.2.0` | Apache-2.0 | `:app`, `:core:telephony`, `:feature:onboarding`, `:feature:settings` | Compile-time dependency injection and Compose ViewModel wiring. |
| Google Tink Android | `com.google.crypto.tink:tink-android` | `1.24.0` | Apache-2.0 | `:core:security`, `:feature:backup` | `StreamingAead` (`AES256_GCM_HKDF_1MB`), `TinkProtoKeysetFormat` keyset wrapping, `HMAC_SHA256_256BITTAG` header commitment, and `Hkdf`. |
| Argon2Kt | `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | MIT | `:core:security` | Android JNI Argon2id v1.3 KDF for Slot 1 passphrase KEK (`0x4000` 16 KB aligned). |
| Bouncy Castle Provider | `org.bouncycastle:bcprov-jdk18on` | `1.87` | MIT-style | `:core:security` | Pure-JVM RFC 9106 `Argon2BytesGenerator` fallback when JNI `libargon2jni.so` is unavailable. |
| SQLCipher for Android | `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style | `:core:database` | Full-database AES-256 encryption for Room (`0x4000` 16 KB aligned `libsqlcipher.so`). |
| Google AI Edge LiteRT | `com.google.ai.edge.litert:litert` | `2.4.1` | Apache-2.0 | Native audit | On-device offline LiteRT runtime (`0x4000` 16 KB aligned `libLiteRt.so`). |
| Kotlin Coroutines | `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | Runtime / Test | Structured concurrency and reactive `Flow` streams. |
| AndroidX Core / Activity / Lifecycle / Navigation | `androidx.core:core-ktx`, `activity-compose`, `lifecycle-*`, `navigation-compose` | `1.15.0` / `1.9.3` / `2.8.7` / `2.8.4` | Apache-2.0 | Runtime | Core Android KTX, `LifecycleResumeEffect`, MVVM state, and Compose navigation. |
| AndroidX DataStore Preferences | `androidx.datastore:datastore-preferences` | `1.1.1` | Apache-2.0 | `:core:telephony` | Local onboarding completion state persistence (`OnboardingStateStore`). |
| Compose BOM | `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | Runtime / Test | Jetpack Compose UI, Material 3, icons, and UI testing. |
| Room & AndroidX SQLite | `androidx.room:room-*`, `androidx.sqlite:sqlite-*` | `2.6.1` / `2.4.0` | Apache-2.0 | Runtime / KSP / Test | Local persistence, `@Transaction` safety, FTS4 search, and explicit migrations. |
| AndroidX Biometric | `androidx.biometric:biometric` | `1.1.0` | Apache-2.0 | `:core:security` | Biometric prompt authentication for Private Vault session gate. |
| WorkManager | `androidx.work:work-*` | `2.9.1` | Apache-2.0 | `:core:telephony`, `:app` | Persistent 30-day Recycle Bin purge scheduling (`TrashPurgeWorker`). |
| JUnit 5 BOM & Jupiter + Vintage | `org.junit:junit-bom`, `junit:junit` | `5.11.4` / `4.13.2` | EPL-2.0 / EPL-1.0 | Test-only | JUnit Platform running pure JVM JUnit 5 tests (`-Xmx256m`) alongside Robolectric & Compose UI tests. |
| AndroidX Test / UIAutomator / Robolectric / Roborazzi / Turbine | `androidx.test:*`, `uiautomator`, `robolectric`, `roborazzi`, `turbine` | `1.6.1` / `2.3.0` / `4.14.1` / `1.39.0` / `1.2.0` | Apache-2.0 / MIT | Test-only | Multi-API Android framework simulation, coroutine Flow testing, visual screenshot verification, and restricted-settings instrumentation testing. |

---

## 2. Android 15+ 16 KB (`0x4000`) ELF Page-Size Verification

Root `build.gradle.kts` registers the **`verifyNative16KbAlignment`** task and hooks it into `check` (`./gradlew verifyNative16KbAlignment`). On every build, Gradle resolves `net.zetetic:sqlcipher-android:4.6.1`, `com.lambdapioneer.argon2kt:argon2kt:1.6.0`, and `com.google.ai.edge.litert:litert:2.4.1`, verifies `arm64-v8a` and `x86_64` ABI coverage, and inspects every `jni/**/*.so` ELF header to enforce `PT_LOAD` `p_align >= 0x4000` (`16,384` bytes) and congruent `(p_vaddr - p_offset) % p_align == 0`.
