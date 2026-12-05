# Project Dependencies & 16 KB Native Page-Size Compliance

All third-party libraries are pinned in `gradle/libs.versions.toml`. Every dependency is open-source under permissive licenses (Apache-2.0, MIT, BSD-style, JSON, or EPL-1.0/2.0), actively maintained, free of analytics/trackers or GPL/AGPL copyleft obligations, and verified for Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled.

---

## 1. Pinned Dependency Inventory

| Artifact / Plugin | Pinned Version | License | Module Scope | Purpose & Security Assessment |
|---|---|---|---|---|
| `com.android.application` / `com.android.library` (AGP) | `8.5.2` | Apache-2.0 | Build plugin | Android application & multi-module library builds (`minSdk 26`, `compileSdk 35`). |
| `org.jetbrains.kotlin.*` (`android`, `jvm`, `plugin.compose`) & Stdlib | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 K2 toolchain, `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`), & Compose compiler. |
| `com.google.devtools.ksp` | `2.0.21-1.0.27` | Apache-2.0 | Build plugin | Kotlin Symbol Processing for compile-time Hilt DI and Room DAO/schema code generation. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | All modules | Structured concurrency, `Flow` / `StateFlow`, & background backup/restore execution. |
| `androidx.core:core-ktx` | `1.15.0` | Apache-2.0 | `:app`, `:core:*`, `:feature:*` | Core Android Kotlin extensions. |
| `androidx.compose:compose-bom` (`ui`, `material3`, `material-icons-extended`) | `2024.10.01` | Apache-2.0 | `:app`, `:core:designsystem`, `:feature:*` | Accessible Material 3 Compose UI & Stitch design implementation across Onboarding, Settings, Reminders, Inbox, and Passbook. |
| `androidx.lifecycle:lifecycle-runtime-compose` / `viewmodel-compose` | `2.8.7` | Apache-2.0 | `:app`, `:feature:*` | `LifecycleResumeEffect` foreground observation & MVVM state collection. |
| `androidx.activity:activity-compose` | `1.9.3` | Apache-2.0 | `:app`, `:feature:onboarding`, `:feature:settings` | `rememberLauncherForActivityResult` & `ComponentActivity` Compose host. |
| `androidx.navigation:navigation-compose` | `2.8.4` | Apache-2.0 | `:app` | Onboarding, Inbox/Passbook workspace, and Settings navigation. |
| `androidx.datastore:datastore-preferences` | `1.1.1` | Apache-2.0 | `:core:telephony` | Local onboarding completion state persistence. |
| `com.google.dagger:hilt-android` / `androidx.hilt:hilt-navigation-compose` | `2.52` / `1.2.0` | Apache-2.0 | `:app`, `:core:telephony`, `:feature:onboarding`, `:feature:settings` | Compile-time dependency injection. |
| `androidx.room:*`, `androidx.sqlite:sqlite-ktx` | `2.6.1` / `2.4.0` | Apache-2.0 | `:core:database` | Local typed persistence, explicit schema migrations (`MIGRATION_1_2`), and reactive `Flow` queries for Passbook & Reminders. |
| `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style (SQLCipher Community Edition) | `:core:database` & `:verifyNative16KbAlignment` | Full-database AES-256 encryption at rest via `SupportOpenHelperFactory` (`SPEC.md` Section 5.1). Ships `0x4000` (16 KB) aligned `libsqlcipher.so`. |
| `com.google.crypto.tink:tink-android` | `1.24.0` | Apache-2.0 | `:core:security`, `:feature:backup` | Provides `StreamingAead` (`AES256_GCM_HKDF_1MB`), `TinkProtoKeysetFormat` encrypted keyset wrapping (`AES256_GCM`), `PredefinedMacParameters.HMAC_SHA256_256BITTAG` header commitment, and `Hkdf` (`HMACSHA256`). Pure Java/Kotlin. |
| `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | MIT | `:core:security` | Android JNI wrapper around PHC reference `libargon2` (Argon2id v1.3) for Slot 1 passphrase KEK derivation. Ships `0x4000` (16 KB) aligned `PT_LOAD` segments across all ABIs. |
| `org.bouncycastle:bcprov-jdk18on` | `1.87` | MIT-style (Bouncy Castle License) | `:core:security` | Pure-JVM `Argon2BytesGenerator` (RFC 9106 Argon2id v1.3) fallback when Android JNI `libargon2jni.so` is unavailable (e.g. host JVM unit tests). |
| `com.google.ai.edge.litert:litert` | `2.4.1` | Apache-2.0 | Verified by `:verifyNative16KbAlignment` | On-device offline LiteRT runtime (`SPEC.md` Section 3). Ships `0x4000` (16 KB) aligned `libLiteRt.so`. |
| `org.junit:junit-bom` / `org.junit.jupiter:junit-jupiter` / `junit-vintage-engine` | `5.11.4` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | JUnit 5 unit/security test runner & Vintage bridge for `@RunWith(RobolectricTestRunner::class)`. |
| `junit:junit` | `4.13.2` | EPL-1.0 | `testImplementation` | JUnit 4 runner for JVM extractor, Room, Robolectric, & Compose UI tests. |
| `org.robolectric:robolectric` & `io.github.takahirom.roborazzi:*` | `4.14.1` / `1.32.2` | MIT / Apache-2.0 | `testImplementation` | Multi-API Android framework, `Telephony.Mms` provider, Room, & native-graphics Compose UI screenshot verification. |
| `org.json:json` | `20240303` | JSON (MIT-compatible) | `testImplementation` | Parses synthetic JSON golden SMS benchmark suites in pure JVM unit tests. |
| `app.cash.turbine:turbine` | `1.2.0` | Apache-2.0 | `testImplementation` | Coroutine `Flow` testing. |
| `androidx.test.uiautomator:uiautomator` | `2.3.0` | Apache-2.0 | `androidTestImplementation` | End-to-end instrumentation testing for restricted settings. |

---

## 2. Android 15+ 16 KB (`0x4000`) ELF Page-Size Verification

Android 15+ devices configured with 16 KB memory pages require all native shared libraries (`.so`) to be linked with `PT_LOAD` program header alignment `>= 0x4000` (`16,384` bytes) and congruent virtual-address/file-offset modulo alignment (`(p_vaddr - p_offset) % p_align == 0`). Google Play enforces 16 KB compliance across 64-bit ABIs (`arm64-v8a` and `x86_64`).

### Automated Gradle Enforcement
Root `build.gradle.kts` registers the **`verifyNative16KbAlignment`** task and hooks it into `check` (`./gradlew verifyNative16KbAlignment` / `./gradlew check`). On every build, Gradle:
1. Resolves `net.zetetic:sqlcipher-android:4.6.1`, `com.lambdapioneer.argon2kt:argon2kt:1.6.0`, and `com.google.ai.edge.litert:litert:2.4.1`.
2. Verifies both `arm64-v8a` and `x86_64` ABIs are present in every native AAR.
3. Parses the binary ELF32/ELF64 headers of every `jni/**/*.so` entry and fails the build if any `PT_LOAD` segment has `p_align < 0x4000`, non-power-of-two alignment, or incongruent `p_vaddr`/`p_offset`.

### Verified Native Shared Library Matrix

| AAR Artifact | ABI | Shared Library | Verified `PT_LOAD` `p_align` | Status |
|---|---|---|---|---|
| `argon2kt-1.6.0.aar` | `arm64-v8a` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `argon2kt-1.6.0.aar` | `x86_64` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `argon2kt-1.6.0.aar` | `armeabi-v7a`, `x86` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.6.1.aar` | `arm64-v8a` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.6.1.aar` | `x86_64` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.6.1.aar` | `armeabi-v7a`, `x86` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `arm64-v8a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `x86_64` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `armeabi-v7a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
