# Release & Signing Guide (`docs/RELEASE_GUIDE.md`)

## 1. Product Flavors & `applicationId` Immutability Warning
Per the official [Android Guide for App Modules](https://developer.android.com/build/configure-app-module) and `SPEC.md` Section 0:

| Flavor | Application ID | Network Permissions | Intended Use |
|---|---|---|---|
| `standard` | `com.mysmsapp.privatesms` | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped exclusively to `:feature:backup` Drive E2EE backup) | Daily driver with optional Google Drive `appDataFolder` + local SAF backups |
| `offline` | `com.mysmsapp.privatesms.offline` | **None** (`INTERNET` and `ACCESS_NETWORK_STATE` stripped at manifest level) | Strict air-gapped / zero-network sideload builds (local SAF backups only) |

- If you want a custom reverse-DNS package identifier or custom `appName`, edit **`gradle.properties` BEFORE signing and installing your first production release**.
- **NEVER change `applicationId` after the first signed release**, or Android / Google Play will treat updates as an unrelated app, breaking upgrades and stranding your encrypted SQLCipher database and Tink attachment store.

---

## 2. Production Keystore Setup (Outside Version Control)
**Never commit `.jks`, `.keystore`, or `keystore.properties` files** (all are blocked in `.gitignore`).

1. Generate a 4096-bit RSA or ECDSA P-256 signing keystore stored in an encrypted password manager / hardware token backup:
   ```bash
   keytool -genkeypair -v \
     -keystore ~/secrets/privatesms-release.jks \
     -keyalg RSA -keysize 4096 -validity 10000 \
     -alias privatesms_upload
   ```
2. Record the SHA-256 signing certificate fingerprint so sideload users can verify APK authenticity:
   ```bash
   keytool -list -v -keystore ~/secrets/privatesms-release.jks -alias privatesms_upload | grep "SHA256:"
   ```
3. Supply signing credentials at release build time via environment variables (`ORG_GRADLE_PROJECT_RELEASE_STORE_FILE`, `ORG_GRADLE_PROJECT_RELEASE_STORE_PASSWORD`, `ORG_GRADLE_PROJECT_RELEASE_KEY_ALIAS`, `ORG_GRADLE_PROJECT_RELEASE_KEY_PASSWORD`) or an untracked `signing.properties` file wired in `AndroidApplicationConventionPlugin`.

---

## 3. Release Hardening & Pre-Release Verification Checklist
Before producing any release APK or AAB:

1. **Run Full Static, Checksum, License, Alignment & Unit Verification**:
   ```bash
   ./gradlew --dependency-verification=strict check test --max-workers=2
   ```
2. **Verify Release R8 Shrinking, Narrow Tink Seeds, Log Stripping & Metadata Stripping**:
   - `isMinifyEnabled = true` and `isShrinkResources = true` are active on `release` buildTypes in `AndroidApplicationConventionPlugin`, with `dependenciesInfo.includeInApk = false`, `dependenciesInfo.includeInBundle = false`, and `vcsInfo.include = false` omitting `sdkDependencyData.pb` and `META-INF/version-control-info.textproto`.
   - `core/logging/consumer-rules.pro` and `app/proguard-rules.pro` strip `PrivacySafeLogger` logcat calls and non-fatal `android.util.Log` (`v`, `d`, `i`, `w`, `e`) via `-assumenosideeffects` while preserving SQLCipher JNI bindings, and `core/security/consumer-rules.pro` scopes Tink keeps narrowly to registered key managers and active protobuf messages.
3. **Verify `offline` Release APK Contains Zero Network Permissions**:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/aapt2 dump permissions app/build/outputs/apk/offline/release/app-offline-release*.apk
   ```
   Confirm `android.permission.INTERNET` does **not** appear.
4. **Verify APK Signature v2/v3**:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/apksigner verify --verbose --print-certs app-standard-release.apk
   ```

---

## 4. Distribution Paths

### Path A: Personal Sideload (Primary Mode in `SPEC.md` Section 0)
1. Copy the verified `app-standard-release.apk` (or `app-offline-release.apk` if you only want local SAF backups) to your Android 14 phone.
2. Install via `adb install app-offline-release.apk` or your file manager.
3. Safe Preview containment note (until full Phase 3 SMS/MMS persistence ships):
   - `MySMSApp` launches in **Safe Preview Mode** (`SmsPersistenceCapability.IS_ENABLED = false`) with its `ROLE_SMS` manifest components disabled (`android:enabled="false"`). **Do not** set `MySMSApp` as your default SMS app (`RoleManager.ROLE_SMS`) yet—keep Google Messages or your stock messaging app active so live carrier OTPs and MMS messages continue arriving safely.
   - If you are upgrading an earlier sideloaded build that already holds `ROLE_SMS`, tap **Open Default Apps Settings** on the in-app role-handoff prompt immediately to restore your stock SMS handler.
   - Once Phase 3 persistence is enabled, on Android 13–15 sideloaded APKs where special permissions are greyed out, `MySMSApp`'s guided Restricted Settings onboarding (`:feature:onboarding`) walks you through **System Settings → Apps → MySMSApp → top-right `⋮` menu → Allow restricted settings**.

### Path B: Optional Google Play Publishing (`SPEC.md` Section 5.5)
If publishing to Google Play in Phase 8:
1. Upload a signed Android App Bundle (`./gradlew bundleStandardRelease`).
2. Complete the **Play Console Permissions Declaration Form** selecting *Default SMS handler* as core functionality (demonstrating `RoleManager.ROLE_SMS` onboarding, full SMS/MMS conversation support, and immediate cessation of SMS reads when no longer default).
3. Complete the **Data Safety Form** matching [`docs/PRIVACY_POLICY.md`](PRIVACY_POLICY.md) (zero developer server collection, zero third-party sharing, client-side AES-256-GCM E2E encrypted user Drive backup).
