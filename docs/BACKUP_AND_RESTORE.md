# End-to-End Encrypted Backup, Restore & Migration (`docs/BACKUP_AND_RESTORE.md`)

This document specifies the encrypted `.psmsbak` archive formats (`PSMSBK01` streaming NDJSON envelope with deduplicated encrypted sidecar MMS `blobs/` and backward-compatible `PSMSBAK1` read support), full Vault (`VAULT_OWNED`) & Recycle Bin (`TRASH_OWNED`) archive coverage (`EncryptedBackupService`), primary Storage Access Framework (SAF) folder configuration, optional visible Google Drive (`drive.file`) mirroring, protocol-aware canonical restore fingerprints (`RestoreFingerprinter`), browser download steps from `drive.google.com`, independent cross-keystore restore on a second phone, and third-party migration.

---

## 1. Security Invariant & Architecture Overview: SAF Primary + Visible `drive.file`

`MySMSApp` (`com.mysmsapp.privatesms`) encrypts all backup archives **end-to-end on the device** before writing a single byte to Storage Access Framework (SAF) folders or Google Drive (`SPEC.md` Section 4.11 & Section 5.1). Transport-layer HTTPS is **not** end-to-end encryption: neither Google Drive nor any storage provider ever receives plaintext messages, MMS attachments, Vault/Trash envelopes, categories, rules, reminders, financial records, encryption keys, or passphrases.

Backups in **MySMSApp** are strictly opt-in and **end-to-end encrypted on-device** before leaving app memory (`SPEC.md` Section 4.11 & Section 5.1):
- **Vault & Trash Archive Coverage (`EncryptedBackupService`)**: Backups include `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` SMS/MMS envelopes (`pdu`, ordered `addr` roles, SMIL/text `part` rows, and decrypted-in-stream MMS attachments with `plaintextSha256`) plus `VaultedThreadRule` entries.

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

## 2. Encrypted `.psmsbak` Archive Specifications & Sidecar `blobs/` Layout

Every `.psmsbak` metadata archive and every `blobs/<sha256>.psmsblob` attachment file is encrypted locally on-device **before** writing to SAF or uploading over HTTPS. Keys, passphrases, and printable recovery keys are never stored in plaintext or written to logs.

### 2.1 `PSMSBK01` Streaming Envelope + Sidecar `blobs/` Directory Layout (Default)

All new backups stream structured metadata into a `PSMSBK01` `.psmsbak` archive while storing deduplicated encrypted MMS binary attachments in a sibling `blobs/` subfolder (`100,000+` SMS messages and `260 MiB+` MMS media under `-Xmx256m`):

```text
<SAF Folder or PrivateSMS Backups/>
├── sms-backup-20261209-020000-<epochMs>.psmsbak   (PSMSBK01 encrypted NDJSON metadata)
├── sms-backup-20261208-020000-<epochMs>.psmsbak   (retained prior snapshot)
└── blobs/
    ├── <sha256_hex_1>.psmsblob                    (Tink AES256_GCM_HKDF_1MB encrypted MMS part)
    └── <sha256_hex_2>.psmsblob                    (content-addressed, shared across snapshots)
```

1. **Binary Header Layout (`PSMSBK01`) & Key Commitment (`HMAC_SHA256_256BITTAG`)**:
   - Magic `"PSMSBK01"` (`8` B), `formatVersion = 1` (`uint16`), `headerTotalLength` (`int32`, enforced `128..16,384`), `backupId` (`UUID`), `createdAtEpochMillis` (`int64`).
   - Wraps the DEK keyset via `TinkProtoKeysetFormat.serializeEncryptedKeyset` into Slot 1 (Argon2id v1.3 via `argon2kt` 16 KB-aligned native JNI, with transparent BouncyCastle / PBKDF2 `>= 600,000` fallback) and Slot 2 (256-bit Crockford Base32 recovery key via `HKDF-SHA256`).
   - Authenticates the entire canonical header prefix with `PredefinedMacParameters.HMAC_SHA256_256BITTAG` derived from the DEK and binds the full header as `associatedData`.
2. **Streaming NDJSON Metadata (`AES256_GCM_HKDF_1MB`)**:
   - Generates a fresh 256-bit DEK using Tink `PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB` and streams compact newline-delimited JSON (`header`, `sms`, `mms` with address roles & part descriptors, `rule`, `reminder`, `finance`, and `blob` reference table records) in `1 MiB` authenticated segments with truncation-resistant `isLastSegment` (`0x01`) tags.
3. **Deduplicated Content-Addressed Sidecar MMS Blobs (`blobs/<sha256>.psmsblob`)**:
   - Each MMS binary part is hashed in `8 KiB` chunks via `PartPayloadHasher` to compute its canonical lowercase 64-hex `SHA-256` digest.
   - New parts are encrypted as `blobs/<sha256>.psmsblob` exclusively with Tink `AES256_GCM_HKDF_1MB` using a fresh random per-blob 256-bit key stored **only** inside the encrypted `PSMSBK01` NDJSON `blob` reference table, with `PSMSBLOB01:<sha256>:<originBackupId>` bound as Associated Data.
   - Repeated daily backups with unchanged MMS media reuse existing `(key, originBackupId)` references from retained `PSMSBK01` manifests and skip re-encrypting and re-uploading unchanged blobs.
4. **Post-Backup Verification & Mark-and-Sweep GC Rotation (`keepLastN`)**:
   - `StreamingBackupEngine.createAndVerifyBackup` immediately re-reads the written `.psmsbak` archive through `newDecryptingStream` and verifies constant-time `SHA-256` and byte-count equality before rotating older snapshots beyond `keepLastN` (default `10`).
   - After rotating stale `.psmsbak` files, `SafBackupStorage` runs mark-and-sweep garbage collection: it authenticates **every** retained `.psmsbak` manifest to collect all referenced `sha256` digests and deletes only unreferenced `blobs/<sha256>.psmsblob` files. If any retained manifest cannot be verified, pruning aborts safely with zero blobs deleted.

### 2.2 Legacy `PSMSBAK1` Read-Only Restore Compatibility (`PsmsbakArchiveCodec`)

Older single-shot `PSMSBAK1` archives (`"PSMSBAK1"` magic + UTF-8 JSON `PsmsbakHeader` + `AES-256-GCM` ciphertext) remain supported for **read-only restore** via magic-header dispatch in `BackupRestoreManager`, using `BackupKeyDerivation` (`argon2kt` native JNI) for key derivation. New backups always emit `PSMSBK01`.

### 2.2 `PSMSBK01` Transactional Staging, Fail-Closed Argon2id & Ephemeral Encrypted Restore (`StreamingBackupEngine`)

For transactional staging and ephemeral encrypted restore verification:
1. **Binary Header Layout (`PSMSBK01`) & Fail-Closed Argon2id**:
   - Magic `"PSMSBK01"` (`8` B), `formatVersion = 1` (`uint16`), `headerTotalLength` (`int32`, enforced `128..16,384`), `backupId` (`UUID`), `createdAtEpochMillis` (`int64`).
   - `BackupKeyDerivation.deriveNewSlot1PassphraseKek` uses fail-closed Argon2id v1.3 via `argon2kt` JNI with `LinkageError`-only BouncyCastle fallback, throwing `Argon2DerivationFailedException` if Argon2id fails (retaining read-only legacy `PBKDF2 >= 600,000` unlock in `deriveSlot1KekFromHeader`).
2. **Transactional Backup Staging & Ephemeral Encrypted Pre-Verified Restore**:
   - `StreamingBackupEngine.createAndVerifyBackup` stages candidate archives (`LocalFileBackupStore` sibling `.part-<uuid>` + `fd.sync()` + atomic rename; `SafDocumentBackupStore` staging + rollback in `noBackupFilesDir` + mode `"wt"`, `Os.ftruncate`, `Os.fsync`, and post-commit URI re-verification) and seals Tink's `0x01` final segment tag only on clean source EOF.
   - `StreamingBackupEngine.restoreBackup` authenticates 100% of segments while re-encrypting under an ephemeral RAM-only `AES256_GCM_HKDF_1MB` `StreamingAead` key into `noBackupFilesDir/verified-restore-<uuid>.enc.tmp` before stream-decrypting into `BackupArchiveRestorer.applyVerifiedArchive`, zero-wiping staging files in `finally` and sweeping orphaned `verified-restore-*` and `*.part-*` files asynchronously on `PrivateSmsApplication` startup.

---

## 3. Storage Destinations & Build Flavors

| Build Flavor | Primary SAF Folder (`LOCAL_SAF`) | Optional Google Drive Sync (`drive.file` default / `drive.appdata` legacy) | Network Permissions in Manifest |
|---|---|---|---|
| **`standard`** | Persistent `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` (Local, Syncthing, Nextcloud, Drive `DocumentsProvider`) | Supported (`https://www.googleapis.com/auth/drive.file` visible `PrivateSMS Backups` folder by default; legacy `drive.appdata` gated behind keystore lock-in warning) | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped strictly to `:feature:backup`) |
| **`offline`** | Persistent `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` (USB OTG, SD card, Syncthing, Nextcloud) | Disabled (`BuildConfig.ALLOW_CLOUD_BACKUP == false` / `BuildConfig.ENABLE_DRIVE_SYNC == false`) | **None** (`tools:node="remove"`) |

---

## 4. Protocol-Aware Canonical Restore Fingerprints (`v2`)

Android's Telephony provider stores **SMS** timestamps in **milliseconds** (`content://sms`) and **MMS** timestamps in **whole seconds** (`content://mms`, per AOSP `MmsProvider.java:L479`). All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`CanonicalFrameDigester` in `:feature:backup`):

$$\text{frame}(F) = \text{ASCII}(\text{len}(B)) \;\|\; \text{":"} \;\|\; B \;\|\; \text{"\textbackslash n"}$$

- **Address Normalization (`SenderAddressNormalizer`)**:
  - Filters AOSP `insert-address-token` MMS placeholders to `""` before letter inspection.
  - Normalizes Unicode NFC, strips invisible bidi/zero-width controls, lowercases email addresses (`user@domain`), and uppercases whitespace-collapsed alphanumeric/TRAI headers (`VM-HDFCBK-T`).
  - Enforces ITU-T E.164 (`+[1-9]...`, up to 15 digits): rejects invalid `+0` country codes and strips redundant domestic trunk `0` after `+<defaultCountryCallingCode>` or `00<defaultCountryCallingCode>` (e.g., `+91 098765 43210` and `0091-098765-43210` $\rightarrow$ `+919876543210`).
  - Enforces Indian DoT numbering rules: preserves `<= 6`-digit shortcodes (`1909`, `121`, `181`) and `7`–`8`-digit Indian `5`-series shortcodes (`5676789`, `57575888`) verbatim, normalizes `10`–`11`-digit `1800` and `1860` toll-free/shared-cost numbers (including `01800...`, `911800...`, `0911800...`) to `+91...`, normalizes `091` + `10` subscriber digits to `+91...`, and never blindly prepends `+` to unrecognized `7..15`-digit strings. Ambiguous `11`-digit `0`-trunk numbers without `+` resolve under `defaultCountryCallingCode` (callers with SIM country metadata should pass that calling code).
- **Formula A — SMS (`restore-fingerprint:v2:sms`)**: Hashes `normalizeAddress(address)`, full millisecond `EpochMillis.value`, `Telephony.Sms.TYPE` (`messageType`, preserving self-messages across `INBOX` vs `SENT`), and `NFC(body)`.
- **Formula B — MMS (`restore-fingerprint:v2:mms`)**: Hashes whole-second `epochMillis.toMmsProviderSeconds()` (`value / 1000L`), `Telephony.Mms.MESSAGE_BOX` (`messageBox`), canonical `NFC(messageId)` (ignoring ephemeral `SendReq` `Mms.TRANSACTION_ID` and normalizing literal `"null"` to `""`), decoded `NFC(subject)` (`Mms.SUBJECT` decoded via `Mms.SUBJECT_CHARSET`), sorted deduplicated `Telephony.Mms.Addr` `(type, normalizedAddress)` roles (omitting `TYPE_FROM` on non-inbox MMS rows when recipient roles exist so `insert-address-token` backups match resolved SIM MSISDNs), and ordered `Telephony.Mms.Part` `(contentType, coalescedFileName[fn/name/cl], canonicalByteSize, payloadSha256)` digests streamed via `PartPayloadHasher` (`text/*` and `application/smil` decoded as UTF-8 + NFC so `_data` files match inline `Part.TEXT`, with `8 KiB` chunked streaming for binary attachments and oversized text fallback under the `256 MiB` heap cap).

---

## 5. Setting Up Unattended SAF Backups & Browser Download Recovery

### 5.1 Configuring Primary SAF Backups
1. Open **Settings → Backup & restore**.
2. In **Primary Backup Folder · SAF**, tap **Choose folder** (or **Change folder**).
3. In the Android system picker (`ACTION_OPEN_DOCUMENT_TREE`), choose a folder in internal storage, **Syncthing**, **Nextcloud**, or **Google Drive** `DocumentsProvider`.
4. Tap **Use this folder** so the app persists read/write access via `takePersistableUriPermission`.
5. Verify the green **Active · No Google Auth Needed** badge appears, tap **Back up now**, and store your **printable recovery key** offline.

### 5.2 Downloading Visible Google Drive Backups in Any Web Browser
When **Optional Google Drive Sync** is enabled with **Visible Drive folder (`drive.file`)** (the default):
1. Sign in to [https://drive.google.com](https://drive.google.com) in any browser.
2. Open **My Drive → PrivateSMS Backups**.
3. For **full SMS + MMS media recovery**, download **both** the newest `sms-backup-<timestamp>.psmsbak` archive **and** the `blobs/` subfolder (or download the entire `PrivateSMS Backups` folder as a `.zip` and extract it on your new phone so `blobs/` sits beside the `.psmsbak` file).
4. Transfer the extracted folder (or `.psmsbak` file) to your new phone (`Downloads/`, USB OTG, Syncthing, or Nextcloud).
5. **Single-File Browser Download Tradeoff**: Downloading **only** the standalone `.psmsbak` file without its sibling `blobs/` folder still succeeds and restores **100% of SMS messages and MMS text metadata**, while surfacing an explicit warning listing the count of missing MMS binary attachments until `blobs/` is copied alongside the `.psmsbak` file.

---

## 6. Telephony Provider Write-Back & Cross-Keystore Restore on a Second Phone

1. Install `MySMSApp` (`standard` or `offline` APK, signed with any keystore) on the new Android phone and grant the **Default SMS App** role (`RoleManager.ROLE_SMS`).
2. Open **Settings → Backup & restore** and tap **Restore from .psmsbak file** (or select the synced SAF backup folder containing both `.psmsbak` and `blobs/`).
3. Select the `.psmsbak` archive via SAF (`ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`) from `Downloads`, USB OTG, or your synced SAF folder.
4. Enter **either** your backup passphrase (Slot 1) **or** your printable recovery key (Slot 2 — case-insensitive, ignores spaces/hyphens, and normalizes `O` -> `0` and `I`/`L` -> `1`).
5. **Magic-Header Dispatch, Pre-Write Integrity Gate, Cleartext-Free Vault/Trash Restore & Safe Merge**:
   - `BackupRestoreManager` dispatches on the 8-byte magic header (`PSMSBK01` streaming NDJSON + sidecar `blobs/` vs legacy `PSMSBAK1`).
   - Authenticates 100% of AEAD tags and `SHA-256` checksums into an app-private staging file **before** modifying any database or Telephony row, then decrypts each referenced `blobs/<sha256>.psmsblob` with its per-blob key and `(sha256, originBackupId)` AAD.
   - If the `blobs/` subfolder is missing, degrades gracefully by restoring SMS + MMS text metadata and reporting explicit missing-attachment warnings.
   - Writes `EpochMillis.value` directly to `Telephony.Sms.DATE` / `DATE_SENT`, and converts `EpochMillis` via `toMmsProviderSeconds()` (`value / 1000L`) for `content://mms`.
   - Deduplicates `PROVIDER_BACKED` records via canonical `RestoreFingerprint`s (`RestoreDeduplicator`) and **never** overwrites conflicting messages without explicit user confirmation.
   - **`VAULT_OWNED` and `TRASH_OWNED` records restore directly into SQLCipher + fresh Tink `.tink` files** alongside `SuppressionTombstoneEntity` rows — **never** written in cleartext to `TelephonyProvider`, keeping Private Vault threads locked and Recycle Bin items within their remaining 30-day window.

---

## 7. Third-Party Import, Export & SMS Organizer Migration
- **Migrating from Microsoft SMS Organizer**:
  - Standard SMS/MMS messages already live in Android's system Telephony store, so when you switch your Default SMS App on the **same phone** from SMS Organizer to `MySMSApp`, **100% of your messages appear immediately** and `MySMSApp` re-classifies history and rebuilds OTP/Reminder/Passbook cards in the background.
  - SMS Organizer's proprietary Google Drive `.bak` format is undocumented; we intentionally do not attempt fragile reverse-engineered imports (`SPEC.md` Section 4.11). If moving from an old phone running SMS Organizer, first restore SMS Organizer on the new phone (or transfer SMS via Android Switch / *SMS Backup & Restore* XML) so messages populate Android's SMS store, then set `MySMSApp` as Default SMS App.
- **Import**: Supports *SMS Backup & Restore* `.xml` format in addition to `.psmsbak`.
- **Plaintext Exports (PDF / TXT / CSV / JSON)**: Require an explicit unencrypted-data confirmation dialog and automatically redact all detected OTP codes as `••••••`.
