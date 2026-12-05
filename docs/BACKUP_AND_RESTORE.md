# Backup and Restore Guide & Specification (`.psmsbak`)

This document specifies the encrypted `.psmsbak` archive format, primary Storage Access Framework (SAF) folder configuration, optional visible Google Drive (`drive.file`) mirroring, protocol-aware canonical restore fingerprints (`RestoreFingerprinter`), browser download steps, and independent restore steps on a second phone (even when rebuilding a sideloaded APK with a brand-new signing keystore).

---

## 1. Architecture Overview: Why SAF Primary + Visible `drive.file`

Backups in **MySMSApp** are strictly opt-in and **end-to-end encrypted on-device** before leaving app memory (`SPEC.md` Section 4.11 & Section 5.1).

Sideloaded Android builds face two critical failure modes when relying solely on hidden Google Drive `appDataFolder` backups:

1. **7-Day OAuth Token Expiry in External Testing Mode**: Google Cloud OAuth clients in External *Testing* mode expire refresh tokens after 7 days (`invalid_grant`), breaking unattended background backups unless re-authenticated weekly.
2. **APK Signing-Key (SHA-1) & Cloud Project Lock-In**: Android OAuth clients bind authorization to `(package_name, certificate_sha1)`. Rebuilding a sideloaded APK on a new laptop with a different keystore triggers `client_user_mismatch` and strands backups inside hidden `appDataFolder` storage, which cannot be viewed or downloaded from `drive.google.com`.

To guarantee uninterrupted backups and independent recovery:
- **Primary Destination — Persistent SAF Folder (`:feature:backup`)**: Uses `Intent.ACTION_OPEN_DOCUMENT_TREE` and `ContentResolver.takePersistableUriPermission` (`FLAG_GRANT_READ_URI_PERMISSION | FLAG_GRANT_WRITE_URI_PERMISSION`). Scheduled `WorkManager` jobs run completely offline without Google OAuth credentials across:
  - **Local device / SD storage** (`com.android.externalstorage.documents`)
  - **Syncthing** (`com.nutomic.syncthingandroid.documents` / Syncthing-Fork)
  - **Nextcloud** (`org.nextcloud.documents`)
  - **Google Drive `DocumentsProvider`** (`com.google.android.apps.docs.storage`)
- **Optional Secondary Mirror — Visible Google Drive Folder (`drive.file`)**: Available in the `standard` build flavor (`INTERNET` is omitted from the `offline` flavor). Uses `https://www.googleapis.com/auth/drive.file` to mirror encrypted `.psmsbak` archives into a visible `PrivateSMS Backups` folder in Google Drive that can be downloaded in any web browser.
- **Advanced Legacy Option — Hidden `appDataFolder` (`drive.appdata`)**: Available only after acknowledging an explicit signing-key lock-in warning dialog. Broad `drive` scope and `MANAGE_EXTERNAL_STORAGE` are never requested.
- **Proactive OAuth Health Monitoring**: Backup Settings tracks token issuance age and surfaces a warm amber expiry banner before day 7 in Testing mode, as well as actionable alerts on `invalid_grant` or `client_user_mismatch` errors, while primary SAF backups continue uninterrupted.

---

## 2. Encrypted `.psmsbak` File Format Specification (v1)

Every `.psmsbak` archive is encrypted locally on-device **before** writing to SAF or uploading over HTTPS. Keys, passphrases, and printable recovery keys are never stored in plaintext or written to logs.

### 2.1 Binary Layout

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

### 2.2 Key Derivation & Dual Unlock Slots

1. **Random Data Encryption Key (DEK)**: A fresh 256-bit (32-byte) key generated via `SecureRandom` for every backup run.
2. **Passphrase Key-Encryption Key (KEK)**:
   - **Primary KDF**: **Argon2id** (`v=0x13`, default `65,536 KiB` memory, `3` iterations, `parallelism = 2`, 16-byte random salt, 32-byte output).
   - **Fallback KDF**: **PBKDF2-HMAC-SHA256** with a strict minimum of **`600,000` iterations**, 16-byte random salt, 32-byte output.
   - Wraps the DEK via Google Tink `AES-256-GCM` (`AesGcmJce`) using domain-separated AAD `"psmsbak-v1-dek-slot-passphrase"`.
3. **Printable Recovery Key KEK**:
   - Generated as an 8-group, 32-character unambiguous Base32 key (`XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX`).
   - Normalized (hyphens/spaces stripped, uppercased) and passed through Argon2id (or PBKDF2-HMAC-SHA256 >= 600,000 iterations) with an independent 16-byte random salt.
   - Wraps the same 256-bit DEK via Tink `AES-256-GCM` using domain-separated AAD `"psmsbak-v1-dek-slot-recovery"`.
4. **Authenticated Payload Encryption & Checksum**:
   - The serialized UTF-8 JSON `BackupPayload` (containing schema version, creation timestamp, SMS records, categories/labels, sender rules, smart reminders, finance transactions, and app settings) is hashed with `SHA-256` (`payloadSha256Hex` in header).
   - Encrypted with Google Tink `AES-256-GCM` under `DEK`, passing the exact `headerBytes` as **Associated Data (AAD)** so any tampering with KDF parameters, salts, or metadata immediately fails GCM tag authentication.

### 2.3 Post-Backup Verification & Archive Rotation

- Immediately after writing `sms-backup-<YYYYMMDD-HHMMSS>-<epochMs>.psmsbak`, `:feature:backup` re-opens the file from the destination stream, decrypts the payload via Tink `AES-256-GCM`, and verifies `SHA-256(plaintext) == payloadSha256Hex`.
- Only **after** verification succeeds does rotation prune older `.psmsbak` archives beyond `keepLastN` (default `10`). If verification fails, the corrupt output is removed and prior verified archives remain untouched.

---

## 3. Protocol-Aware Canonical Restore Fingerprints (`v1`)

A naive `hash(address + timestamp + body)` rule breaks on Android's dual SMS/MMS provider architecture for three root reasons:

1. **Epoch-second truncation in `MmsProvider`:**
   AOSP `SmsProvider.java:L783` stores `Telephony.Sms.DATE` in **milliseconds**, whereas `MmsProvider.java:L476-L480` divides timestamps by `1000L` and stores `Telephony.Mms.DATE` in **whole seconds**. An MMS backed up with millisecond precision (e.g., `1796485331456` ms) and written to `content://mms` is persisted as `1796485331` s (`1796485331000` ms when normalized). Hashing raw millisecond timestamps on MMS causes a sub-second mismatch (`456 ms` delta), duplicating every restored MMS.
2. **Child-table schema in `Telephony.Mms`:**
   `Telephony.BaseMmsColumns` defines neither a top-level `address` column nor a `body` column. Participant roles (`FROM`, `TO`, `CC`, `BCC`) live in `content://mms/<id>/addr` (`Telephony.Mms.Addr`), and text/media attachments live in `content://mms/<id>/part` (`Telephony.Mms.Part`).
3. **Media-only MMS burst collisions:**
   Two distinct image-only or video-only MMS messages received from the same sender within the same second have empty text bodies (`""`). Without hashing ordered `Telephony.Mms.Part` binary payload digests (and MMS message identifiers), both messages collapse to the same hash and the second attachment is silently dropped—violating the Golden Rule (`SPEC.md` Section 4).

### 3.1 Canonical Field Framing

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`CanonicalFrameDigester` in `:feature:backup`). Every field $F$ (beginning with the protocol domain tag) is encoded in UTF-8 bytes $B = \text{UTF8}(F)$ and framed as:

$$\text{frame}(F) = \text{ASCII}(\text{len}(B)) \;\|\; \text{":"} \;\|\; B \;\|\; \text{"\textbackslash n"}$$

Length-prefixing guarantees that field boundaries are injective regardless of colons, newlines, or arbitrary Unicode characters inside message bodies or headers.

### 3.2 Address & Sender Normalization (`SenderAddressNormalizer`)

Before hashing SMS addresses or `Telephony.Mms.Addr` participant addresses:
1. Normalize text to **Unicode NFC** and strip invisible Unicode bidi/zero-width formatting controls (`U+200B`–`U+200F`, `U+202A`–`U+202E`, `U+2066`–`U+2069`, `U+FEFF`).
2. **Email addresses** (containing `@`): trim and lowercase in `Locale.ROOT`.
3. **Alphanumeric / TRAI sender headers** (containing any letter, e.g., `VM-HDFCBK-T`, `jd-zomato-s`, `insert-address-token`): trim, collapse internal whitespace runs to a single ASCII space, and uppercase in `Locale.ROOT`.
4. **Phone numbers & short codes:**
   - Strip visual separators (` `, `\t`, `U+00A0`, `-`, `(`, `)`, `.`, `/`).
   - Explicit `+` international numbers (`1..15` digits): preserve canonical E.164 `+<digits>`.
   - `00`-prefixed international numbers (`> 6` total digits): replace leading `00` with `+`.
   - Short codes (`1..6` digits without `+`, e.g., `1909`, `121`): preserve exact digits without prepending a country code.
   - 10-digit national subscriber numbers and `0`-prefixed 11-digit trunk numbers: normalize to `+<defaultCountryCallingCode><10digits>` (default `"91"` per `SPEC.md` Section 0).

### 3.3 Formula A: SMS Restore Fingerprint (`restore-fingerprint:v1:sms`)

SMS rows preserve full millisecond precision from `Telephony.Sms.DATE`:

$$\begin{aligned}
\text{Fingerprint}_{\text{SMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v1:sms"}) \\
  &\;\|\; \text{frame}(\text{normalizeAddress}(\text{address})) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.value})) \\
  &\;\|\; \text{frame}(\text{NFC}(\text{body}))
\Big)
\end{aligned}$$

### 3.4 Formula B: MMS Restore Fingerprint (`restore-fingerprint:v1:mms`)

MMS rows align timestamps to whole seconds (`timestampSeconds = epochMillis.value / 1000L`) and incorporate message identifiers, sorted participant roles, and ordered attachment digests:

1. **Canonical Message Identifier (`canonicalMessageId`):** Use trimmed `NFC(Telephony.Mms.MESSAGE_ID)` when non-blank, else trimmed `NFC(Telephony.Mms.TRANSACTION_ID)` when non-blank, else `""`.
2. **Whole-Second Timestamp (`timestampSeconds`):** `epochMillis.toMmsProviderSeconds()` (`epochMillis.value / 1000L`).
3. **Sorted Participant Roles (`Telephony.Mms.Addr`):** Query `content://mms/<id>/addr` for `(TYPE, ADDRESS)`, normalize each non-blank address via `SenderAddressNormalizer`, deduplicate identical `(type, normalizedAddress)` pairs, and sort ascending by `(type ASC, normalizedAddress ASC)`.
4. **Ordered Part Digests (`Telephony.Mms.Part`):** Query `content://mms/<id>/part` ordered by `SEQ ASC, _ID ASC`, normalize `CONTENT_TYPE` (lowercase, default `"application/octet-stream"`), and stream binary payloads via `ContentResolver.openInputStream(content://mms/part/<partId>)` in 8 KiB chunks into `SHA-256` (`PartPayloadHasher`, falling back to `UTF8(NFC(Part.TEXT))` when `_data` is `NULL`).

$$\begin{aligned}
\text{Fingerprint}_{\text{MMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v1:mms"}) \\
  &\;\|\; \text{frame}(\text{canonicalMessageId}) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.value} / 1000)) \\
  &\;\|\; \text{frame}(\text{decimalString}(|\text{addrs}|)) \\
  &\;\|\; \big\|_{i=1}^{|\text{addrs}|} \big(\text{frame}(\text{decimalString}(\text{type}_i)) \;\|\; \text{frame}(\text{normalizedAddress}_i)\big) \\
  &\;\|\; \text{frame}(\text{decimalString}(|\text{parts}|)) \\
  &\;\|\; \big\|_{j=1}^{|\text{parts}|} \big(\text{frame}(\text{contentType}_j) \;\|\; \text{frame}(\text{payloadSha256Hex}_j)\big)
\Big)
\end{aligned}$$

### 3.5 Writing Restored Messages to Telephony Provider
- **SMS (`content://sms`):** Write `EpochMillis.value` directly to `Telephony.Sms.DATE` and `Telephony.Sms.DATE_SENT`.
- **MMS (`content://mms`):** Convert `EpochMillis` via `toMmsProviderSeconds()` (`value / 1000L`) using `ContentValues.putMmsDate` / `MmsTimestampStore.buildMmsContentValues` so `content://mms` stores whole seconds matching `MmsProvider.java:L479`. Preserve `0L` when `DATE_SENT` is absent.

---

## 4. Setting Up Unattended SAF Backups

1. Open **Settings → Backup & restore**.
2. In **Primary Backup Folder · SAF**, tap **Choose folder** (or **Change folder**).
3. In the Android system picker (`ACTION_OPEN_DOCUMENT_TREE`), choose a folder in:
   - Internal storage (e.g., `Documents/SMSBackups`),
   - A **Syncthing** or **Nextcloud** synced folder for zero-Google off-device replication, or
   - Your **Google Drive** provider folder.
4. Tap **Use this folder** and confirm access. The app calls `takePersistableUriPermission` so `WorkManager` retains read/write access across reboots without OAuth tokens.
5. Verify the green **Active · No Google Auth Needed** badge appears and tap **Back up now** to create and verify your first `.psmsbak` archive.
6. Tap **View printable recovery key** under **Schedule & Encryption** and store the 32-character recovery key offline (printed on paper or in a separate password manager).

---

## 5. Downloading Visible Google Drive Backups in Any Web Browser

When **Optional Google Drive Sync** is enabled with **Visible Drive folder (`drive.file`)** (the default), you can retrieve your encrypted archives even if your phone is lost, broken, or you rebuild the APK with a new keystore:

1. Open any desktop or mobile web browser and sign in to [https://drive.google.com](https://drive.google.com).
2. Open **My Drive → PrivateSMS Backups**.
3. Locate the newest `sms-backup-<timestamp>.psmsbak` file (or inspect timestamps to pick an earlier rotated archive).
4. Right-click (or tap the three-dot menu) and choose **Download**.
5. Transfer the downloaded `.psmsbak` file to your new phone (USB cable, LocalSend, Syncthing, Nextcloud, or local `Downloads/` folder). Because the file is encrypted end-to-end with AES-256-GCM, Google Drive and transfer channels never see plaintext SMS data.

---

## 6. Restoring on a Second Phone (Including After APK Keystore Change)

Restoring via SAF requires **zero Google Cloud configuration** and works across completely different APK signing keys:

1. Install the app (`standard` or `offline` APK, signed with any debug or release keystore) on the new phone, complete onboarding, and grant the **Default SMS App** role (`RoleManager.ROLE_SMS`) when writing restored rows to the system Telephony provider.
2. Open **Settings → Backup & restore**.
3. Tap **Restore from .psmsbak file** at the bottom of the screen.
4. In the Android file picker (`ACTION_OPEN_DOCUMENT`), navigate to:
   - Your `Downloads` folder (if downloaded from `drive.google.com` in a browser), or
   - Your synced **Syncthing** / **Nextcloud** / **Local** / **Drive** SAF directory,
   and select the desired `.psmsbak` archive.
5. Enter **either** your backup passphrase **or** your 32-character printable recovery key.
6. **Integrity Check**: The app verifies the `PSMSBAK1` header, authenticates the Tink `AES-256-GCM` tag (including header AAD), and confirms the `SHA-256` payload checksum before reading any records.
7. **Safe Merge & Deduplication**:
   - Messages are deduplicated via canonical `RestoreFingerprint`s (`RestoreFingerprinter` / `RestoreDeduplicator` / `BackupRestoreManager`) so repeated restores and cross-format phone numbers (`+91 98765-43210` vs `9876543210`) never create duplicate SMS or MMS entries.
   - **Overwrite Protection**: Existing SMS/MMS messages on the device are **never** overwritten silently. If any archive record conflicts with an existing message slot, Backup & Restore pauses and prompts you to choose **Merge & keep existing** (default) or **Overwrite conflicts**.
   - Categories, labels, sender rules, smart reminders, and finance passbook records are merged idempotently alongside your messages.
