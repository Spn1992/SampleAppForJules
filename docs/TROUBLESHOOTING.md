# Troubleshooting Guide (`docs/TROUBLESHOOTING.md`)

## 1. Build & Android Studio Issues

### Gradle cannot locate the Android SDK (`SDK location not found`)
- Ensure `ANDROID_HOME` points to your Android SDK installation containing `platforms/android-35` and `build-tools/35.0.0`, or create an untracked `local.properties` at the repository root:
  ```properties
  sdk.dir=/path/to/Android/sdk
  ```
- `local.properties` is gitignored and must never be committed.

### `./gradlew verifyNetworkIsolation` or `ForbiddenHttpClientOutsideBackup` Lint fails
- By design (`SPEC.md` Section 5.2), **only `:feature:backup` (`standardImplementation`)** may depend on HTTP clients (`okhttp`) or declare `android.permission.INTERNET`.
- Move any backup cloud transport code into `feature/backup/src/standard/`, or remove the network dependency if working in any other module (MMS uses OS `SmsManager` binder IPC in `:core:telephony` with zero HTTP libraries).

### `Invalid applicationId` error during Gradle configuration
- `AndroidApplicationConventionPlugin` enforces Android's permanent identifier rules: `applicationId` in `gradle.properties` must be **100% lowercase** reverse-DNS (`^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$`, default `com.mysmsapp.privatesms`). Uppercase letters such as `com.MySMSApp.privatesms` are intentionally rejected.

---

## 2. Common MMS Issues & Resolutions

1. **`MMS_ERROR_NO_DATA_NETWORK` (Mobile Data Off)**:
   - MMS requires a cellular data / IMS bearer on the active SIM even when Wi-Fi is connected (unless your carrier supports MMS over Wi-Fi Calling). Enable mobile data on the target SIM and tap **Retry**.
2. **`MMS_ERROR_INVALID_APN` or `MMS_ERROR_CONFIGURATION_ERROR`**:
   - Open Android **Settings → Network & Internet → SIMs → Access Point Names (APNs)**, tap the three-dot menu, select **Reset to default**, and retry (`docs/COMPATIBILITY.md`).
3. **Dual-SIM Secondary SIM Download Fails (Jio + Airtel / Vi)**:
   - On Xiaomi (MIUI/HyperOS), Samsung (One UI), and ColorOS/Realme UI devices, enable **"Receive MMS when mobile data is on the other SIM"** / **"Auto data switching"** in SIM settings so the radio can bring up `TYPE_MMS` on the non-data SIM.

---

## 3. Device Installation & Default SMS Role Issues

### Contacts using Google Messages still send RCS chats that don't arrive as SMS
- Third-party Android SMS apps have no public RCS API. Before switching from Google Messages to `MySMSApp`:
  1. Open **Google Messages → Profile icon → Messages settings → RCS chats**.
  2. Toggle **Turn on RCS chats** to **OFF** (or deregister at Google's official *Disable RCS chats* portal `https://messages.google.com/disable-chat` if you already switched phones).
  3. Contacts' phones will immediately fall back to standard SMS/MMS delivered to `MySMSApp`.

### Android 13–15 blocks special permissions on a sideloaded APK ("Restricted setting")
- Android's Enhanced Confirmation Mode restricts sideloaded APKs installed via browser/file-manager until confirmed:
  - Follow `MySMSApp`'s in-app **Restricted Settings Unlock Guide** to open **Settings → Apps → MySMSApp → `⋮` (top right) → Allow restricted settings**, authenticate with your fingerprint/PIN, then return to `MySMSApp` (or install directly via `adb install`).

### Incoming OTPs are intercepted or hidden on Xiaomi / HyperOS / MIUI
- Open Xiaomi **Security / Settings → Apps → Permissions → Other permissions / Service SMS** and ensure third-party Default SMS apps are permitted to receive service/verification SMS, and enable **Autostart** (`docs/COMPATIBILITY.md`).

### Reminders or Scheduled SMS arrive late
1. Check **Settings → Apps → Special app access → Alarms & reminders → MySMSApp** and enable **Allow setting alarms and reminders** (`SCHEDULE_EXACT_ALARM` on Android 12–15).
2. Set battery optimization for `MySMSApp` to **Unrestricted** on Xiaomi, Samsung, Realme/Oppo/OnePlus, and Vivo devices (`docs/COMPATIBILITY.md`).
3. If the phone was powered off past a scheduled SMS window, check **Scheduled Messages** — messages interrupted mid-flight are placed in **Needs attention** so they are never sent twice automatically.

---

## 4. Private Vault, Recycle Bin & Default SMS Switching

### Hidden messages not visible after switching Default SMS App
- **Cause**: `Private Vault` (`VAULT_OWNED`) and `Recycle Bin` (`TRASH_OWNED`) items are deliberately removed from Android's shared `TelephonyProvider` so other apps cannot read them in cleartext.
- **Resolution**: Set `MySMSApp` back as your Default SMS app temporarily, open **Settings → Vault & Recycle Bin → Restore or backup before switching**, select the conversations you want visible in other SMS apps, and tap **Restore selected & switch SMS app**.

### Cannot move Inbox message to Vault or Recycle Bin
- **Cause**: Android restricts `DELETE` and `INSERT` operations on `content://sms` and `content://mms` exclusively to the active Default SMS role holder.
- **Resolution**: Tap the **Default SMS role inactive** banner (or **Check default SMS status** in **Vault & Recycle Bin**) to grant `RoleManager.ROLE_SMS`.

### Forgot Private Vault PIN
- **Cause**: Vault PIN is stored only as an irreversible salted PBKDF2-HMAC-SHA256 hash.
- **Resolution**: Use Android's `BiometricPrompt` (fingerprint / face / device lock-screen credential fallback) to unlock the Private Vault session and set a new PIN. Because SQLCipher and Tink keys are wrapped without biometric-enrollment invalidation, updating system biometrics will never corrupt your encrypted vault.

---

## 5. Database, Encryption & Privacy Diagnostics

### SQLCipher `UnsatisfiedLinkError: dlopen failed: library "libsqlcipher.so" not found`
- Confirm `SqlCipherDatabaseFactory` / `DatabaseModule` / `PrivateSmsDatabase.buildEncrypted` calls `System.loadLibrary("sqlcipher")` prior to `SupportOpenHelperFactory`, and ensure ABI splits (if enabled in custom builds) include your device's architecture (`arm64-v8a` for modern phones, `x86_64` for emulators).

### Exporting Redacted Diagnostics Safely
- Never run raw `adb bugreport` or share unredacted `logcat` dumps publicly if other apps log SMS intents.
- Use `MySMSApp`'s built-in **Settings → About → Export Redacted Diagnostics** which passes every line through `SensitiveDataRedactor` (`:core:logging`) and strips OTPs, phone numbers, sender headers, amounts, and message text.
