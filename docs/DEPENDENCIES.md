# Project Dependencies & 16 KB Native Page-Size Compliance

Per `SPEC.md` Section 3, every Gradle plugin and library dependency across the Android multi-module project (`:app`, `:core:model`, `:core:telephony`, `:core:security`, `:core:designsystem`, `:feature:backup`) is pinned in `gradle/libs.versions.toml`, audited for permissive open-source licensing (Apache-2.0, MIT, BSD-style, or EPL-2.0), strict module/flavor scoping, and verified for Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled.

---

## 1. Pinned Dependency Inventory

| Artifact | Pinned Version | License | Module Scope | Purpose & Security Assessment |
|---|---|---|---|---|
| `com.android.application` / `com.android.library` (AGP) | `8.5.2` | Apache-2.0 | Build plugin | Android Gradle Plugin (`minSdk 26`, `compileSdk 35`, `standard` & `offline` flavors). |
| `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | All Android/Kotlin modules | Kotlin 2.0 runtime, `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`), coroutines, and Compose compiler plugin. |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.7.3` | Apache-2.0 | `:core:model`, `:core:security`, `:feature:backup` | Type-safe JSON serialization for `.psmsbak` headers and encrypted payloads. |
| `com.google.crypto.tink:tink-android` | `1.24.0` | Apache-2.0 | `:core:security`, `:feature:backup` | Provides `AesGcmJce`, `StreamingAead` (`AES256_GCM_HKDF_1MB`), `TinkProtoKeysetFormat` encrypted keyset wrapping (`AES256_GCM`), `HMAC_SHA256_256BITTAG` header commitment, and `Hkdf` (`HMACSHA256`). Pure Java/Kotlin. |
| `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | MIT | `:core:security` | Android JNI wrapper around PHC reference `libargon2` (Argon2id v1.3) for Slot 1 passphrase KEK derivation. Ships `0x4000` (16 KB) aligned `PT_LOAD` segments across all ABIs. |
| `org.bouncycastle:bcprov-jdk18on` | `1.78.1` | MIT-style (Bouncy Castle License) | `:core:security` | Pure-JVM `Argon2BytesGenerator` (RFC 9106 Argon2id v1.3) KDF engine and fallback when Android JNI `libargon2jni.so` is unavailable. |
| `net.zetetic:sqlcipher-android` | `4.21.0` | BSD-style (SQLCipher Community Edition) | Pinned in catalog & verified by `:verifyNative16KbAlignment` | Full-database AES-256 encryption for Room (`SPEC.md` Section 3 & 5.1). Ships `0x4000` (16 KB) aligned `libsqlcipher.so`. |
| `com.google.ai.edge.litert:litert` | `2.4.1` | Apache-2.0 | Pinned in catalog & verified by `:verifyNative16KbAlignment` | On-device offline LiteRT runtime (`SPEC.md` Section 3). Ships `0x4000` (16 KB) aligned `libLiteRt.so`. |
| `androidx.documentfile:documentfile` | `1.0.1` | Apache-2.0 | `:feature:backup` | Storage Access Framework (`DocumentFile`) tree traversal and `.psmsbak` rotation. |
| `androidx.work:work-runtime-ktx` | `2.9.1` | Apache-2.0 | `:feature:backup` | Unattended scheduled SAF backups (`PeriodicWorkRequest`, offline-capable). |
| `androidx.compose:compose-bom` | `2024.09.03` | Apache-2.0 | `:core:designsystem`, `:feature:backup`, `:app` | Material 3 UI components for Backup & Restore settings. |
| `com.squareup.okhttp3:okhttp` | `4.12.0` | Apache-2.0 | `:feature:backup` (`standardImplementation` ONLY) | HTTPS REST client for optional Google Drive `drive.file` / `drive.appdata` sync; excluded from `offline` flavor and all non-backup modules. |
| `org.junit.jupiter:junit-jupiter-*` / `junit-vintage-engine` | `5.11.3` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | JUnit 5 + Vintage test runners executing unit, security, Robolectric, and Compose tests under `-Xmx256m`. |
| `org.robolectric:robolectric` | `4.13` | MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation (`ContentResolver`, `Telephony.Mms`, SAF, WorkManager, Compose UI, and headless native graphics screenshots). |
| `androidx.test:core-ktx` | `1.6.1` | Apache-2.0 | `testImplementation` | Provides `ApplicationProvider.getApplicationContext()` in Robolectric tests. |

---

## 2. Android 15+ 16 KB (`0x4000`) ELF Page-Size Verification

Android 15+ devices configured with 16 KB memory pages require all native shared libraries (`.so`) to be linked with `PT_LOAD` program header alignment `>= 0x4000` (`16,384` bytes) and congruent virtual-address/file-offset modulo alignment (`(p_vaddr - p_offset) % p_align == 0`). Google Play enforces 16 KB compliance across 64-bit ABIs (`arm64-v8a` and `x86_64`).

### Automated Gradle Enforcement
Root `build.gradle.kts` registers the **`verifyNative16KbAlignment`** task and hooks it into `check` (`./gradlew verifyNative16KbAlignment` / `./gradlew check`). On every build, Gradle:
1. Resolves `net.zetetic:sqlcipher-android:4.21.0`, `com.lambdapioneer.argon2kt:argon2kt:1.6.0`, and `com.google.ai.edge.litert:litert:2.4.1`.
2. Verifies both `arm64-v8a` and `x86_64` ABIs are present in every native AAR.
3. Parses the binary ELF32/ELF64 headers of every `jni/**/*.so` entry and fails the build if any `PT_LOAD` segment has `p_align < 0x4000`, non-power-of-two alignment, or incongruent `p_vaddr`/`p_offset`.

### Verified Native Shared Library Matrix

| AAR Artifact | ABI | Shared Library | Verified `PT_LOAD` `p_align` | Status |
|---|---|---|---|---|
| `argon2kt-1.6.0.aar` | `arm64-v8a` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `argon2kt-1.6.0.aar` | `x86_64` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `argon2kt-1.6.0.aar` | `armeabi-v7a`, `x86` | `libargon2jni.so`, `libargon2native.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.21.0.aar` | `arm64-v8a` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.21.0.aar` | `x86_64` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `sqlcipher-android-4.21.0.aar` | `armeabi-v7a`, `x86` | `libsqlcipher.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `arm64-v8a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `x86_64` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
| `litert-2.4.1.aar` | `armeabi-v7a` | `libLiteRt.so` | `0x4000` (`16,384` B) | Compliant |
