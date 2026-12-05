# Verified Dependencies & 16 KB Native Page-Size Compliance

Per `SPEC.md` Section 3, all third-party Gradle plugins and libraries are pinned in `gradle/libs.versions.toml`. Every dependency is audited for active maintenance, permissive open-source licensing (Apache-2.0, MIT, BSD-style, or EPL-1.0/2.0 — free of GPL/AGPL copyleft obligations), compatibility with `minSdk 26` / `compileSdk 35`, absence of telemetry/network side effects, and Android 15+ `16 KB` (`0x4000`) ELF page alignment where native `.so` binaries are bundled.

---

## 1. Pinned Dependency Inventory

| Artifact / Plugin | Pinned Version | License | Module Scope | Purpose & Security Assessment |
|---|---|---|---|---|
| `com.android.library` (AGP) | `8.5.2` | Apache-2.0 | Build plugin | Builds `:core:security`, `:core:telephony`, and `:feature:backup` Android libraries (`minSdk 26`, `compileSdk 35`). |
| `org.jetbrains.kotlin.android` | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 K2 compiler toolchain including `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`). |
| `com.google.crypto.tink:tink-android` | `1.24.0` | Apache-2.0 | `:core:security`, `:feature:backup` | Provides `StreamingAead` (`AES256_GCM_HKDF_1MB`), `TinkProtoKeysetFormat` encrypted keyset wrapping (`AES256_GCM`), `PredefinedMacParameters.HMAC_SHA256_256BITTAG` header commitment, and `Hkdf` (`HMACSHA256`). Pure Java/Kotlin (no unaligned JNI `.so`). |
| `com.lambdapioneer.argon2kt:argon2kt` | `1.6.0` | MIT | `:core:security` | Android JNI wrapper around PHC reference `libargon2` (Argon2id v1.3) for Slot 1 passphrase KEK derivation. Ships `0x4000` (16 KB) aligned `PT_LOAD` segments across all ABIs. |
| `org.bouncycastle:bcprov-jdk18on` | `1.87` | MIT-style (Bouncy Castle License) | `:core:security` | Pure-JVM `Argon2BytesGenerator` (RFC 9106 Argon2id v1.3) fallback when Android JNI `libargon2jni.so` is unavailable (e.g. host JVM unit tests or restricted device loaders). |
| `net.zetetic:sqlcipher-android` | `4.21.0` | BSD-style (SQLCipher Community Edition) | Pinned in catalog & verified by `:verifyNative16KbAlignment` (for `:core:database`) | Full-database AES-256 encryption for Room (`SPEC.md` Section 3 & 5.1). Ships `0x4000` (16 KB) aligned `libsqlcipher.so`. |
| `com.google.ai.edge.litert:litert` | `2.4.1` | Apache-2.0 | Pinned in catalog & verified by `:verifyNative16KbAlignment` (for `:intelligence:classifier`) | On-device offline LiteRT (formerly TensorFlow Lite) runtime (`SPEC.md` Section 3). Replaces older unaligned `tensorflow-lite` artifacts with `0x4000` (16 KB) aligned `libLiteRt.so`. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | `1.9.0` | Apache-2.0 | `:feature:backup` | Structured concurrency for background backup/restore execution (`kotlinx-coroutines-test` in unit tests). |
| `org.junit:junit-bom` / `org.junit.jupiter:junit-jupiter-*` | `5.11.4` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | JUnit 5 unit and security test runner executing under `-Xmx256m` across encryption, timestamp normalization, retention cutoffs, address canonicalization, and restore fingerprints. |
| `junit:junit` + `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.4` | EPL-1.0 / EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Executes `@RunWith(RobolectricTestRunner::class)` tests alongside JUnit 5 on JUnit Platform. |
| `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation for `ContentResolver`, `Cursor`, `ContentValues`, `Telephony.Mms`, and streaming `Part` file descriptors. |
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
