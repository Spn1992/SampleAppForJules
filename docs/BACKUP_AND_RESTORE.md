# Backup and Restore Guide & Specification (`.psmsbak`)

This document specifies the encrypted `.psmsbak` archive formats (`PSMSBAK1` and streaming `PSMSBK01`), primary Storage Access Framework (SAF) folder configuration, optional visible Google Drive (`drive.file`) mirroring, protocol-aware canonical restore fingerprints (`RestoreFingerprinter`), browser download steps, and independent restore steps on a second phone (even when rebuilding a sideloaded APK with a brand-new signing keystore).

---

## 1. Architecture Overview: Why SAF Primary + Visible `drive.file`

Backups in **MySMSApp** are strictly opt-in and **end-to-end encrypted on-device** before leaving app memory (`SPEC.md` Section 4.11 & Section 5.1). Neither Google nor any storage provider ever receives plaintext messages, MMS attachments, categories, rules, reminders, financial records, or encryption keys.

Sideloaded Android builds face two critical failure modes when relying solely on hidden Google Drive `appDataFolder` backups:

1. **7-Day OAuth Token Expiry in External Testing Mode**: Google Cloud OAuth clients in External *Testing* mode expire refresh tokens after 7 days (`invalid_grant`), breaking unattended background backups unless re-authenticated weekly.
2. **APK Signing-Key (SHA-1) & Cloud Project Lock-In**: Android OAuth clients bind authorization to `(package_name, certificate_sha1)`. Rebuilding a sideloaded APK on a new laptop with a different keystore triggers `client_user_mismatch` and strands backups inside hidden `appDataFolder` storage, which cannot be viewed or downloaded from `drive.google.com`.

To guarantee uninterrupted backups and independent recovery:
- **Primary Destination — Persistent SAF Folder (`:feature:backup`)**: Uses `Intent.ACTION_OPEN_DOCUMENT_TREE` and `ContentResolver.takePersistableUriPermission` (`FLAG_GRANT_READ_URI_PERMISSION | FLAG_GRANT_WRITE_URI_PERMISSION`). Scheduled `WorkManager` jobs run completely offline without Google OAuth credentials across:
  - **Local device / SD storage** (`com.android.externalstorage.documents`)
  - **Syncthing** (`com.nutomic.syncthingandroid.documents` / Syncthing-Fork)
  - **Nextcloud** (`org.nextcloud.documents`)
  - **Google Drive `DocumentsProvider`** (`com.google.android.apps.docs.storage`)
- **Optional Secondary Mirror — Visible Google Drive Folder (`drive.file`)**: Available in the `standard` build flavor (`INTERNET` is omitted from the `offline` flavor; `BuildConfig.ALLOW_CLOUD_BACKUP == false` / `BuildConfig.ENABLE_DRIVE_SYNC == false`). Uses `https://www.googleapis.com/auth/drive.file` to mirror encrypted `.psmsbak` archives into a visible `PrivateSMS Backups` folder in Google Drive that can be downloaded in any web browser.
- **Advanced Legacy Option — Hidden `appDataFolder` (`drive.appdata`)**: Available only after acknowledging an explicit signing-key lock-in warning dialog. Broad `drive` scope and `MANAGE_EXTERNAL_STORAGE` are never requested.
- **Proactive OAuth Health Monitoring**: Backup Settings tracks token issuance age and surfaces a warm amber expiry banner before day 7 in Testing mode, as well as actionable alerts on `invalid_grant` or `client_user_mismatch` errors, while primary SAF backups continue uninterrupted.

---

## 2. Encrypted `.psmsbak` Archive Specifications (v1)

Every `.psmsbak` archive is encrypted locally on-device **before** writing to SAF or uploading over HTTPS. Keys, passphrases, and printable recovery keys are never stored in plaintext or written to logs.

### 2.1 `PSMSBAK1` Structured JSON-Header Envelope (`PsmsbakArchiveCodec`)

```text
+-------------------------------------------------------------------+
| Offset | Length   | Field                                         |
+--------+----------+-----------------------------------------------+
| 0      | 8 bytes  | ASCII Magic Header: "PSMSBAK1"                |
| 8      | 4 bytes  | Big-endian uint32: UTF-8 JSON Header length N |
| 12     | N bytes  | UTF-8 JSON Header (PsmsbakHeader)             |
| 12 + N | Variable | Tink AES-256-GCM Ciphertext (12B IV + CT +    |
|        |          | 16B GCM Tag), with Header bound as AAD        |
+-------------------------------------------------------------------+
```

- **Slot 1 (Passphrase KEK)**: **Argon2id** (`v=0x13`, default `65,536 KiB` memory, `3` iterations, `parallelism = 2`, 16-byte random salt) or **PBKDF2-HMAC-SHA256** (`>= 600,000` iterations) wrapping a fresh 256-bit DEK via Tink `AES-256-GCM`.
- **Slot 2 (Printable Recovery Key KEK)**: 256-bit printable recovery key wrapping the same DEK with an independent 16-byte salt.
- **Post-Backup Verification & Rotation**: Immediately re-opens the written `.psmsbak` file, verifies Tink AEAD decryption + `SHA-256(plaintext) == payloadSha256Hex`, and only **after** verification succeeds prunes older `.psmsbak` archives beyond `keepLastN` (default `10`).

### 2.2 `PSMSBK01` Streaming Envelope for Multi-Hundred-MB MMS Archives (`StreamingBackupEngine`)

For bounded-memory streaming of multi-hundred-megabyte MMS archives (`260 MiB+` inside `-Xmx256m`):
1. **Streaming Payload Encryption (`AES256_GCM_HKDF_1MB`)**:
   - Generates a fresh 256-bit DEK using Tink `PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB` and streams `1 MiB` (`1,048,576`-byte) authenticated segments with truncation-resistant `isLastSegment` tags.
2. **Dual-Slot Envelope Header (`PSMSBK01`) & Key Commitment (`HMAC_SHA256_256BITTAG`)**:
   - Wraps the DEK keyset via `TinkProtoKeysetFormat.serializeEncryptedKeyset` into Slot 1 (Argon2id v1.3 via `argon2kt` JNI / BouncyCastle fallback / PBKDF2 >= 600,000) and Slot 2 (256-bit Crockford Base32 recovery key via `HKDF-SHA256`).
   - Authenticates the entire canonical header prefix with `PredefinedMacParameters.HMAC_SHA256_256BITTAG` derived from the DEK and binds the full header as `associatedData`.
3. **Mandatory Post-Backup Verification & Atomic Pre-Verified Restore**:
   - `StreamingBackupEngine.createAndVerifyBackup` re-reads the destination stream through `newDecryptingStream` and verifies constant-time `SHA-256` and byte-count equality.
   - `StreamingBackupEngine.restoreBackup` authenticates 100% of segments into an app-private staging file before invoking `BackupArchiveRestorer.applyVerifiedArchive`, zero-wiping and deleting staging files in `finally`.

---

## 3. Protocol-Aware Canonical Restore Fingerprints (`v1`)

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`CanonicalFrameDigester` in `:feature:backup`):

$$\text{frame}(F) = \text{ASCII}(\text{len}(B)) \;\|\; \text{":"} \;\|\; B \;\|\; \text{"\textbackslash n"}$$

- **Address Normalization (`SenderAddressNormalizer`)**: Normalizes Unicode NFC, strips invisible bidi controls, lowercases email addresses, uppercases alphanumeric/TRAI headers (`VM-HDFCBK-T`), preserves short codes (`1909`), and canonicalizes national/international phone numbers to E.164 (`+91...`).
- **Formula A — SMS (`restore-fingerprint:v1:sms`)**: Hashes `normalizeAddress(address)`, full millisecond `EpochMillis.value`, and `NFC(body)`.
- **Formula B — MMS (`restore-fingerprint:v1:mms`)**: Hashes `canonicalMessageId` (`MESSAGE_ID` -> `TRANSACTION_ID` -> `""`), whole-second `epochMillis.toMmsProviderSeconds()` (`value / 1000L`, matching `MmsProvider.java:L479`), sorted `Telephony.Mms.Addr` `(type, normalizedAddress)` roles, and ordered `Telephony.Mms.Part` `(contentType, sha256(payload))` digests.

---

## 4. Setting Up Unattended SAF Backups

1. Open **Settings → Backup & restore**.
2. In **Primary Backup Folder · SAF**, tap **Choose folder** (or **Change folder**).
3. In the Android system picker (`ACTION_OPEN_DOCUMENT_TREE`), choose a folder in internal storage, **Syncthing**, **Nextcloud**, or **Google Drive** `DocumentsProvider`.
4. Tap **Use this folder** so the app persists read/write access via `takePersistableUriPermission`.
5. Verify the green **Active · No Google Auth Needed** badge appears, tap **Back up now**, and store your **printable recovery key** offline.

---

## 5. Downloading Visible Google Drive Backups in Any Web Browser

When **Optional Google Drive Sync** is enabled with **Visible Drive folder (`drive.file`)** (the default):
1. Sign in to [https://drive.google.com](https://drive.google.com) in any browser.
2. Open **My Drive → PrivateSMS Backups** and download the newest `sms-backup-<timestamp>.psmsbak` archive.
3. Transfer the `.psmsbak` file to your new phone (`Downloads/`, USB OTG, Syncthing, or Nextcloud).

---

## 6. Restoring on a Second Phone (Including After APK Keystore Change)

1. Install the app (`standard` or `offline` APK, signed with any keystore) on the new phone and grant the **Default SMS App** role (`RoleManager.ROLE_SMS`).
2. Open **Settings → Backup & restore** and tap **Restore from .psmsbak file**.
3. Select the `.psmsbak` file via SAF (`ACTION_OPEN_DOCUMENT`) from `Downloads` or your synced SAF folder.
4. Enter **either** your backup passphrase **or** your printable recovery key.
5. **Pre-Write Integrity Check & Safe Merge**: The app authenticates AEAD tags and `SHA-256` checksums before modifying data, deduplicates via canonical `RestoreFingerprint`s, and **never** overwrites conflicting messages without explicit user confirmation.
