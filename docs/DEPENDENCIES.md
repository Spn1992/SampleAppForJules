# Project Dependencies & 16 KB Native Page-Size Compliance

All third-party libraries are pinned in `gradle/libs.versions.toml`. Every dependency is open-source under permissive licenses (Apache-2.0, MIT, BSD-style, JSON, or EPL-2.0), actively maintained, free of GPL/AGPL copyleft obligations, and verified for Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled.

---

## 1. Pinned Dependency Inventory

| Artifact | Pinned Version | License | Module Scope | Purpose & Security Assessment |
|---|---|---|---|---|
| `com.android.application` / `com.android.library` (AGP) | `8.7.2` | Apache-2.0 | Build plugin | Builds `:app` (`offline` and `standard` flavors) and Android library modules (`minSdk 26`, `compileSdk 35`). |
| `org.jetbrains.kotlin.*` & Compose Compiler | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 K2 toolchain (`@JvmInline value class`) and Jetpack Compose compiler plugin. |
| `com.google.devtools.ksp` | `2.0.21-1.0.27` | Apache-2.0 | Build plugin | Annotation processing for Room schema & DAO code generation. |
| `com.google.crypto.tink:tink-android` | `1.24.0` | Apache-2.0 | `:core:security`, `:feature:backup` | Provides `StreamingAead` (`AES256_GCM_HKDF_1MB`), `TinkProtoKeysetFormat` encrypted keyset wrapping (`AES256_GCM`), `PredefinedMacParameters.HMAC_SHA256_256BITTAG` header commitment, and `Hkdf` (`HMACSHA256`). Pure Java/Kotlin. |
| `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | MIT | `:core:security` | Android JNI wrapper around PHC reference `libargon2` (Argon2id v1.3) for Slot 1 passphrase KEK derivation. Ships `0x4000` (16 KB) aligned `PT_LOAD` segments across all ABIs. |
| `org.bouncycastle:bcprov-jdk18on` | `1.87` | MIT-style (Bouncy Castle License) | `:core:security` | Pure-JVM `Argon2BytesGenerator` (RFC 9106 Argon2id v1.3) fallback when Android JNI `libargon2jni.so` is unavailable. |
| `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style (SQLCipher Community Edition) | `:core:database` & `:verifyNative16KbAlignment` | Full-database AES-256 encryption at rest via `SupportOpenHelperFactory` (`SPEC.md` Section 5.1). Ships `0x4000` (16 KB) aligned `libsqlcipher.so` compatible with `compileSdk 35`. |
| `com.google.ai.edge.litert:litert` | `2.4.1` | Apache-2.0 | Pinned & verified by `:verifyNative16KbAlignment` | On-device offline LiteRT runtime (`SPEC.md` Section 3). Ships `0x4000` (16 KB) aligned `libLiteRt.so`. |
| `androidx.room:*`, `androidx.sqlite:sqlite-ktx` | `2.6.1` / `2.4.0` | Apache-2.0 | `:core:database` | Local typed persistence, explicit schema migrations (`MIGRATION_1_2`), and reactive `Flow` queries. |
| `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | `:core:designsystem`, `:feature:*`, `:app` | Material 3 UI components, typography, adaptive layouts, and extended vector icons. |
| `androidx.core:core-ktx`, `androidx.lifecycle:*`, `androidx.activity:activity-compose` | `1.15.0` / `2.8.7` / `1.9.3` | Apache-2.0 | `:app`, `:feature:*` | Core Android KTX extensions, Compose lifecycle state collection, and `ComponentActivity` host. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | All modules | Structured concurrency and reactive `Flow` streams across repositories, engines, and ViewModels. |
| `org.junit:junit-bom` / `org.junit.jupiter:*` / `org.junit.vintage:junit-vintage-engine` | `5.11.4` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | JUnit 5 and JUnit 4 Vintage test execution on JUnit Platform (including `-Xmx256m` streaming backup verification). |
| `junit:junit`, `org.robolectric:robolectric`, `io.github.takahirom.roborazzi:*`, `androidx.test:*` | `4.13.2` / `4.14.1` / `1.32.2` / `1.6.1` | EPL-1.0 / MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation (`ContentResolver`, `Telephony.Mms`, Room) and native graphics Compose UI screenshot verification. |
| `org.json:json` | `20240303` | JSON (MIT-compatible) | `testImplementation` | Parses synthetic JSON golden SMS benchmark suites in pure JVM unit tests. |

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
