# End-to-End Encrypted Backup, Restore & Migration (`docs/BACKUP_AND_RESTORE.md`)

This document specifies the encrypted `.psmsbak` archive formats (`PSMSBK01` streaming NDJSON envelope with deduplicated encrypted sidecar MMS `blobs/` and backward-compatible `PSMSBAK1` read support), full Vault (`VAULT_OWNED`) & Recycle Bin (`TRASH_OWNED`) archive coverage (`EncryptedBackupService`), primary Storage Access Framework (SAF) folder configuration, optional visible Google Drive (`drive.file`) mirroring, protocol-aware canonical restore fingerprints (`RestoreFingerprinter`), browser download steps from `drive.google.com`, independent cross-keystore restore on a second phone, and third-party migration.

---

## 1. Security Invariant & Architecture Overview: SAF Primary + Visible `drive.file`

Backups in `MySMSApp` (`com.mysmsapp.privatesms`) are strictly opt-in and **end-to-end encrypted on the device** before writing a single byte to Storage Access Framework (SAF) folders or Google Drive (`SPEC.md` Section 4.11 & Section 5.1). Transport-layer HTTPS is **not** end-to-end encryption: neither Google Drive nor any storage provider ever receives plaintext messages, MMS attachments, Vault/Trash envelopes, categories, rules, reminders, financial records, encryption keys, or passphrases.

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
- **Non-Destructive Idempotent Restore**: Integrity and AEAD authentication tags across 100% of ciphertext chunks are verified **before** any database or Telephony provider write. Existing messages are **never overwritten** without explicit user confirmation; incoming records are merged idempotently via protocol-aware **Restore Fingerprints** (`RestoreFingerprinter` & `RestoreDeduplicator`).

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

---

## 3. Storage Destinations & Build Flavors

| Build Flavor | Primary SAF Folder (`LOCAL_SAF`) | Optional Google Drive Sync (`drive.file` default / `drive.appdata` legacy) | Network Permissions in Manifest |
|---|---|---|---|
| **`standard`** | Persistent `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` (Local, Syncthing, Nextcloud, Drive `DocumentsProvider`) | Supported (`https://www.googleapis.com/auth/drive.file` visible `PrivateSMS Backups` folder by default; legacy `drive.appdata` gated behind keystore lock-in warning) | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped strictly to `:feature:backup`) |
| **`offline`** | Persistent `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` (USB OTG, SD card, Syncthing, Nextcloud) | Disabled (`BuildConfig.ALLOW_CLOUD_BACKUP == false` / `BuildConfig.ENABLE_DRIVE_SYNC == false`) | **None** (`tools:node="remove"`) |

---

## 4. Protocol-Aware Canonical Restore Fingerprints (`v2`)

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`CanonicalFrameDigester` in `:feature:backup`).

### 4.1 Why Protocol-Aware Restore Fingerprints Are Required

A naive `hash(address + timestamp + body)` rule breaks on Android's dual SMS/MMS provider architecture for three root reasons:

1. **Epoch-second truncation in `MmsProvider`:**
   AOSP `SmsProvider.java:L783` stores `Telephony.Sms.DATE` in **milliseconds**, whereas `MmsProvider.java:L476-L480` divides timestamps by `1000L` and stores `Telephony.Mms.DATE` in **whole seconds**. An MMS backed up with millisecond precision (e.g., `1796485331456` ms) and written to `content://mms` is persisted as `1796485331` s (`1796485331000` ms when normalized). Hashing raw millisecond timestamps on MMS causes a sub-second mismatch (`456 ms` delta), duplicating every restored MMS.
2. **Child-table schema in `Telephony.Mms`:**
   `Telephony.BaseMmsColumns` defines neither a top-level `address` column nor a `body` column. Participant roles (`FROM`, `TO`, `CC`, `BCC`) live in `content://mms/<id>/addr` (`Telephony.Mms.Addr`), and text/media attachments live in `content://mms/<id>/part` (`Telephony.Mms.Part`).
3. **Media-only MMS burst collisions:**
   Two distinct image-only or video-only MMS messages received from the same sender within the same second have empty text bodies (`""`). Without hashing ordered `Telephony.Mms.Part` binary payload digests (and MMS message identifiers), both messages collapse to the same hash and the second attachment is silently dropped—violating the Golden Rule (`SPEC.md` Section 4).

### 4.2 Canonical Field Framing (`CanonicalFrameDigester`)

Every field $F$ (beginning with the protocol domain tag) is encoded in UTF-8 bytes $B = \text{UTF8}(F)$ and framed as:

$$\text{frame}(F) = \text{ASCII}(\text{len}(B)) \;\|\; \text{":"} \;\|\; B \;\|\; \text{"\textbackslash n"}$$

Length-prefixing guarantees that field boundaries are injective regardless of colons, newlines, or arbitrary Unicode characters inside message bodies or headers.

### 4.3 Address & Sender Normalization (`SenderAddressNormalizer`)

Before hashing SMS addresses or `Telephony.Mms.Addr` participant addresses:
1. Normalize text to **Unicode NFC**, strip invisible Unicode bidi/zero-width formatting controls (`U+200B`–`U+200F`, `U+202A`–`U+202E`, `U+2066`–`U+2069`, `U+FEFF`), and trim whitespace.
2. **AOSP MMS placeholders**: Filter `insert-address-token` (case-insensitive) to `""` before letter inspection.
3. **Email addresses** (containing `@`): lowercase in `Locale.ROOT`.
4. **Alphanumeric / TRAI sender headers** (containing any letter, e.g., `VM-HDFCBK-T`, `jd-zomato-s`): collapse internal whitespace runs to a single ASCII space and uppercase in `Locale.ROOT`.
5. **Phone numbers, toll-free numbers & short codes**:
   - Strip visual separators (` `, `\t`, `U+00A0`, `-`, `(`, `)`, `.`, `/`).
   - **ITU-T E.164 enforcement** (`+[1-9]...`, up to `15` digits): reject invalid `+0` country codes (`+0` / `+00` $\rightarrow$ `""`, while `+09876543210` / `+0091...` strip the bogus `+` and normalize cleanly) and strip redundant domestic trunk `0` after `+<defaultCountryCallingCode>` or `00<defaultCountryCallingCode>` (e.g., `+91 098765 43210` and `0091-098765-43210` $\rightarrow$ `+919876543210`).
   - **Indian DoT numbering rules**: preserve `<= 6`-digit shortcodes (`1909`, `121`, `181`) and `7`–`8`-digit Indian `5`-series shortcodes (`5676789`, `57575888`) verbatim; normalize `10`–`11`-digit `1800` and `1860` toll-free/shared-cost numbers (including `01800...`, `911800...`, `0911800...`) to `+91...`; normalize `10`-digit national subscriber numbers, `0`-trunk `11`-digit numbers, `<cc><10digits>`, and `091` + `10` subscriber digits to `+<defaultCountryCallingCode><10digits>` (default `"91"` per `SPEC.md` Section 0), and never blindly prepend `+` to unrecognized `7..15`-digit strings (ambiguous `11`-digit `0`-trunk numbers without `+` resolve under `defaultCountryCallingCode`; callers with SIM country metadata should pass that calling code).

### 4.4 Formula A: SMS Restore Fingerprint (`restore-fingerprint:v2:sms`)

SMS rows preserve full millisecond precision from `Telephony.Sms.DATE` and include `Telephony.Sms.TYPE` (`messageType`) so self-messages never collide across `INBOX` vs `SENT`:

$$\begin{aligned}
\text{Fingerprint}_{\text{SMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v2:sms"}) \\
  &\;\|\; \text{frame}(\text{normalizeAddress}(\text{address})) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.value})) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{messageType})) \\
  &\;\|\; \text{frame}(\text{NFC}(\text{body}))
\Big)
\end{aligned}$$

- **Sub-second & direction sensitivity**: Distinct SMS messages arriving within the same second (e.g., `1796485331120` vs `1796485331890`) and self-sent `INBOX` vs `SENT` copies retain distinct fingerprints.
- **Unicode equivalence**: Decomposed (`NFD`) and composed (`NFC`) SMS bodies produce identical digests.

### 4.5 Formula B: MMS Restore Fingerprint (`restore-fingerprint:v2:mms`)

MMS rows align timestamps to whole seconds (`timestampSeconds = epochMillis.toMmsProviderSeconds()`) and incorporate `Telephony.Mms.MESSAGE_BOX`, canonical `MESSAGE_ID`, decoded `SUBJECT`, sorted participant roles, and ordered attachment digests (`RestoreFingerprinter.fingerprintMms`):

1. **Whole-Second Timestamp (`timestampSeconds`) & Box (`messageBox`)**:
   - `epochMillis.toMmsProviderSeconds()` (`epochMillis.value / 1000L`), ensuring pre-provider millisecond backups (`...456` ms) match post-provider rows stored in whole seconds (`...000` ms), paired with `Telephony.Mms.MESSAGE_BOX`.
2. **Canonical Message Identifier (`canonicalMessageId`) & Decoded Subject (`canonicalSubject`)**:
   - Normalizes trimmed `NFC(Telephony.Mms.MESSAGE_ID)` when non-blank, treating literal `"null"` as `""` and ignoring ephemeral outgoing `SendReq` `Telephony.Mms.TRANSACTION_ID` values.
   - Decodes `Telephony.Mms.SUBJECT` via `Telephony.Mms.SUBJECT_CHARSET` (IANA MIBenum) when `PduPersister` stored raw PDU bytes as `ISO-8859-1`, then trims and normalizes to Unicode NFC.
3. **Sorted Participant Roles (`Telephony.Mms.Addr`)**:
   - Query `content://mms/<id>/addr` for `(TYPE, ADDRESS)` (e.g., `137 = FROM`, `151 = TO`, `130 = CC`, `129 = BCC`), normalize via `SenderAddressNormalizer` (filtering blank / `insert-address-token` entries), deduplicate `(type, normalizedAddress)` pairs, omit `TYPE_FROM` on non-inbox MMS rows when recipient roles exist (so `insert-address-token` backups match resolved SIM MSISDNs), and sort ascending by `(type ASC, normalizedAddress ASC)`.
4. **Ordered Part Digests (`Telephony.Mms.Part`)**:
   - Query `content://mms/<id>/part` ordered deterministically by `(SEQ ASC, _ID ASC)`.
   - Normalize `CONTENT_TYPE` by trimming and lowercasing in `Locale.ROOT` (defaulting to `"application/octet-stream"` if absent) and coalesce normalized NFC filename metadata `coalescedFileName` (`fn` $\rightarrow$ `name` $\rightarrow$ `cl`, treating literal `"null"` as `""`).
   - Compute `(canonicalByteSize, payloadSha256Hex)` via `PartPayloadHasher`: `text/*` and `application/smil` payloads are decoded as UTF-8 and normalized to Unicode NFC so `_data` files match inline `Part.TEXT`, while binary attachments (and oversized text fallback under the `256 MiB` heap cap) stream in `8 KiB` chunks directly into `SHA-256`.

$$\begin{aligned}
\text{Fingerprint}_{\text{MMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v2:mms"}) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.value} / 1000)) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{messageBox})) \\
  &\;\|\; \text{frame}(\text{canonicalMessageId}) \\
  &\;\|\; \text{frame}(\text{canonicalSubject}) \\
  &\;\|\; \text{frame}(\text{decimalString}(|\text{addrs}|)) \\
  &\;\|\; \big\|_{i=1}^{|\text{addrs}|} \big(\text{frame}(\text{decimalString}(\text{type}_i)) \;\|\; \text{frame}(\text{normalizedAddress}_i)\big) \\
  &\;\|\; \text{frame}(\text{decimalString}(|\text{parts}|)) \\
  &\;\|\; \big\|_{j=1}^{|\text{parts}|} \big(\text{frame}(\text{contentType}_j) \;\|\; \text{frame}(\text{coalescedFileName}_j) \;\|\; \text{frame}(\text{decimalString}(\text{canonicalByteSize}_j)) \;\|\; \text{frame}(\text{payloadSha256Hex}_j)\big)
\Big)
\end{aligned}$$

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

When setting up backup encryption, the user creates a passphrase (Slot 1) and receives a printable 256-bit Crockford Base32 recovery key (Slot 2) formatted in 4-character groups:

```text
XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX
```

*(Input is case-insensitive, ignores spaces/hyphens, and normalizes `O` → `0` and `I`/`L` → `1` to prevent transcription mistakes from printed paper.)*

1. Install `MySMSApp` (`standard` or `offline` APK, signed with any keystore) on the new Android phone and grant the **Default SMS App** role (`RoleManager.ROLE_SMS`) during onboarding so Android permits writing restored SMS/MMS rows into the system Telephony provider.
2. Open **Settings → Backup & restore** and tap **Restore from .psmsbak file** (or select **Restore from Backup** during onboarding, or select the synced SAF backup folder containing both `.psmsbak` and `blobs/`).
3. Choose the backup source:
   - **Local / Synced SAF file or folder (works completely offline across any APK keystore)**: Select the `.psmsbak` archive (or synced SAF folder containing `.psmsbak` and `blobs/`) via SAF (`ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`) from `Downloads` (including archives downloaded from `drive.google.com`), USB OTG, SD card, Syncthing, or Nextcloud.
   - **Google Drive (`standard` flavor only)**: Authorize `drive.file` (or legacy `drive.appdata`) access to select an encrypted `.psmsbak` snapshot directly.
4. Choose unlock method:
   - **Unlock with Passphrase** (Slot 1 — Argon2id), **or**
   - **Forgot Passphrase? Use Recovery Key** (Slot 2 — HKDF-SHA256) and enter the printable recovery key from your recovery sheet.
5. **Magic-Header Dispatch, Pre-Write Integrity Gate, Cleartext-Free Vault/Trash Restore & Safe Merge**:
   - `BackupRestoreManager` dispatches on the 8-byte magic header (`PSMSBK01` streaming NDJSON + sidecar `blobs/` vs legacy `PSMSBAK1`).
   - Authenticates 100% of AEAD / `AES256_GCM_HKDF_1MB` tags, `HMAC_SHA256_256BITTAG` header key commitment, and `SHA-256` checksums into an app-private staging file **before** modifying any database or Telephony row, then decrypts each referenced `blobs/<sha256>.psmsblob` with its per-blob key and `(sha256, originBackupId)` AAD. If the file was truncated or corrupted in transit, restore stops safely without modifying any messages.
   - If the `blobs/` subfolder is missing, degrades gracefully by restoring SMS + MMS text metadata and reporting explicit missing-attachment warnings.
   - Writes `EpochMillis.value` directly to `Telephony.Sms.DATE` / `DATE_SENT`, and converts `EpochMillis` via `toMmsProviderSeconds()` (`value / 1000L`) for `content://mms`.
   - `RestoreDeduplicator` skips any `PROVIDER_BACKED` archive message whose canonical SMS or MMS `RestoreFingerprint` already exists on the device and inserts only missing messages, attachments, categories, rules, reminders, and passbook records—**never** overwriting conflicting messages without explicit user confirmation.
   - **`VAULT_OWNED` and `TRASH_OWNED` records restore directly into SQLCipher + fresh Tink `.tink` files** alongside `SuppressionTombstoneEntity` rows — **never** written in cleartext to `TelephonyProvider`, keeping Private Vault threads locked and Recycle Bin items within their remaining 30-day window.

---

## 7. Third-Party Import, Export & SMS Organizer Migration
- **Migrating from Microsoft SMS Organizer**:
  - Standard SMS/MMS messages already live in Android's system Telephony store, so when you switch your Default SMS App on the **same phone** from SMS Organizer to `MySMSApp`, **100% of your messages appear immediately** and `MySMSApp` re-classifies history and rebuilds OTP/Reminder/Passbook cards in the background.
  - SMS Organizer's proprietary Google Drive `.bak` format is undocumented; we intentionally do not attempt fragile reverse-engineered imports (`SPEC.md` Section 4.11). If moving from an old phone running SMS Organizer, first restore SMS Organizer on the new phone (or transfer SMS via Android Switch / *SMS Backup & Restore* XML) so messages populate Android's SMS store, then set `MySMSApp` as Default SMS App.
- **Import**: Supports *SMS Backup & Restore* `.xml` format in addition to `.psmsbak`.
- **Plaintext Exports (PDF / TXT / CSV / JSON)**: Require an explicit unencrypted-data confirmation dialog and automatically redact all detected OTP codes as `••••••`.
