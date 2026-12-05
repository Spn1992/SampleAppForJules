# End-to-End Encrypted Backup, Restore & Migration (`docs/BACKUP_AND_RESTORE.md`)

## 1. Security Invariant & Architecture Overview

`MySMSApp` (`com.mysmsapp.privatesms`) encrypts all backup archives **end-to-end on the device** before writing a single byte to Storage Access Framework (SAF) local files or Google Drive (`appDataFolder`) (`SPEC.md` Section 4.11 & Section 5.1). Transport-layer HTTPS is **not** end-to-end encryption: neither Google Drive nor any storage provider ever receives plaintext messages, MMS attachments, categories, rules, reminders, financial records, encryption keys, or passphrases.

1. **Streaming Payload Encryption (`AES256_GCM_HKDF_1MB`)**:
   - Every backup generates a fresh cryptographically random 256-bit Data Encryption Key (DEK) using Google Tink `PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB` (`StreamingAeadConfig.register()`).
   - Archive streams are piped through `StreamingAead.newEncryptingStream` and `StreamingAead.newDecryptingStream` in bounded `1 MiB` (`1,048,576`-byte) chunks so multi-hundred-megabyte MMS archives (`260 MiB+`) process smoothly inside a `256 MiB` (`-Xmx256m`) JVM heap without `OutOfMemoryError`.
2. **Dual-Slot Envelope Header (`PSMSBK01`)**:
   - The DEK keyset is wrapped independently into **two KEK slots** using `TinkProtoKeysetFormat.serializeEncryptedKeyset`:
     - **Slot 1 (Passphrase KEK)**: Derived from the user's passphrase (`CharArray`) and a `16`-byte random salt via **Argon2id v1.3** (`com.lambdapioneer.argon2kt:argon2kt:1.6.0` on Android JNI, with automatic RFC 9106-compatible fallback to `org.bouncycastle.crypto.generators.Argon2BytesGenerator` or `600,000`-iteration `PBKDF2WithHmacSHA256` if Argon2id is unavailable).
     - **Slot 2 (Printable Recovery Key KEK)**: Derived from a `256`-bit (`32`-byte) printable Crockford Base32 recovery key and an independent `16`-byte random salt via **HKDF-SHA256**.
3. **Header Key Commitment (`HMAC_SHA256_256BITTAG`)**:
   - Because AES-GCM is not key-committing across distinct keys, a domain-separated `256`-bit HMAC key is derived from the DEK via HKDF-SHA256 and used with `PredefinedMacParameters.HMAC_SHA256_256BITTAG` to authenticate the entire canonical header prefix (including both Slot 1 and Slot 2).
   - Unwrapping via **either** slot verifies the `HMAC_SHA256_256BITTAG` tag before returning `StreamingAead`, preventing split-view envelopes and detecting tampering in the inactive slot.
   - The full serialized header (including the HMAC tag) is passed as `associatedData` to `StreamingAead.newEncryptingStream` / `newDecryptingStream`.

---

## 2. Binary File Format (`.psmsbak`, Format Version 1)

All multi-byte integer fields in the envelope header use **big-endian** network byte order. Immediately following byte `headerTotalLength - 1`, the Tink `AES256_GCM_HKDF_1MB` ciphertext stream begins.

### 2.1 Envelope Header Layout

| Offset | Field | Type / Size | Description & Validation Rules |
|---|---|---|---|
| `0..7` | `magic` | `8` bytes ASCII | Constant `"PSMSBK01"` (`50 53 4D 53 42 4B 30 31`). |
| `8..9` | `formatVersion` | `uint16` (`2` B) | Format version (`1`). Unknown versions fail fast. |
| `10..13` | `headerTotalLength` | `int32` (`4` B) | Total byte length of header including MAC tag. Enforced `in 128..16,384` prior to allocation. |
| `14..29` | `backupId` | `UUID` (`16` B) | Unique per-backup UUID (`mostSignificantBits`, `leastSignificantBits`); also used in HKDF/slot AAD domain separation. |
| `30..37` | `createdAtEpochMillis` | `int64` (`8` B) | Backup creation UTC timestamp in epoch milliseconds. |
| `38` | `slot1KdfAlgorithm` | `uint8` (`1` B) | `1` = `ARGON2ID_V13` (RFC 9106 v1.3), `2` = `PBKDF2_HMAC_SHA256`. |
| `39..42` | `slot1MemoryKiB` | `int32` (`4` B) | Argon2id memory cost in KiB (default `65,536` = 64 MiB; enforced `16,384..262,144`; `0` for PBKDF2). |
| `43..46` | `slot1Iterations` | `int32` (`4` B) | Argon2id passes (default `3`; enforced `2..16`) or PBKDF2 iterations (default `600,000`; enforced `600,000..5,000,000`). |
| `47..50` | `slot1Parallelism` | `int32` (`4` B) | Argon2id lanes/parallelism (default `2`; enforced `1..8`; `1` for PBKDF2). |
| `51..66` | `slot1Salt` | `16` bytes | Random 128-bit salt for Slot 1 passphrase KDF. |
| `67..68` | `slot1WrappedKeysetLength` | `uint16` (`2` B) | Byte length `N` of Slot 1 wrapped keyset (`in 32..2,048`). |
| `69..(69+N-1)` | `slot1WrappedKeyset` | `N` bytes | Output of `TinkProtoKeysetFormat.serializeEncryptedKeyset` under Slot 1 `AES256_GCM` KEK + Slot 1 AAD. |
| `69+N` | `slot2KdfAlgorithm` | `uint8` (`1` B) | `1` = `HKDF_SHA256`. |
| `70+N..(85+N)` | `slot2Salt` | `16` bytes | Random 128-bit salt for Slot 2 recovery-key HKDF-SHA256. |
| `86+N..(87+N)` | `slot2WrappedKeysetLength` | `uint16` (`2` B) | Byte length `M` of Slot 2 wrapped keyset (`in 32..2,048`). |
| `88+N..(88+N+M-1)` | `slot2WrappedKeyset` | `M` bytes | Output of `TinkProtoKeysetFormat.serializeEncryptedKeyset` under Slot 2 `AES256_GCM` KEK + Slot 2 AAD. |
| `macOffset..(macOffset+1)` | `headerMacLength` | `uint16` (`2` B) | Byte length `K` of header MAC tag (`37` bytes for Tink `HMAC_SHA256_256BITTAG`: 5-byte Tink prefix + 32-byte tag). |
| `macOffset+2..(headerTotalLength-1)` | `headerMacTag` | `K` bytes | Tink `HMAC_SHA256_256BITTAG` computed over `rawHeaderBytes[0 until macOffset]`. |

### 2.2 Tink `AES256_GCM_HKDF_1MB` Ciphertext Stream Layout
Immediately after `headerMacTag`, Tink `StreamingAead` writes:
1. **40-byte Tink stream header**: `1`-byte header length (`0x28`), `32`-byte random per-stream HKDF salt, and `7`-byte nonce prefix.
2. **Authenticated `1 MiB` ciphertext segments**: Each segment encrypts up to `1,048,536` plaintext bytes (`1,048,576` ciphertext bytes including the 16-byte GCM authentication tag; first segment additionally accounts for the 40-byte stream header) under a segment nonce encoding the 32-bit big-endian segment index and a `1`-byte `isLastSegment` flag (`0x00` for intermediate segments, `0x01` for the final segment).
3. **Truncation resistance**: If an upload is truncated on a segment boundary or mid-segment, `newDecryptingStream` detects either a GCM tag mismatch or a missing `isLastSegment == 0x01` marker and throws `IOException` before returning EOF (`-1`).

---

## 3. Verification and Atomic Restore Workflows

### 3.1 Mandatory Post-Backup Verification
`StreamingBackupEngine.createAndVerifyBackup`:
1. Computes a running `SHA-256` digest and exact byte count over the source plaintext stream while writing `1 MiB` chunks into `newEncryptingStream`.
2. Immediately re-opens the destination store (`LocalFileBackupStore`, `SafDocumentBackupStore`, or `GoogleDriveAppDataBackupStore`), parses and unlocks `BackupEnvelopeHeader`, streams `newDecryptingStream` in `1 MiB` buffers into a fresh `MessageDigest.getInstance("SHA-256")`, and verifies constant-time equality of both the `SHA-256` digest and plaintext byte count before marking the backup successful.

### 3.2 Atomic Pre-Verified Restore
`StreamingBackupEngine.restoreBackup`:
1. Streams the entire encrypted backup through `newDecryptingStream` in `1 MiB` buffers into an app-private staging file (`verified-restore-<uuid>.tmp`), computing its `SHA-256` digest.
2. Only **after** `newDecryptingStream` returns `-1` (proving every segment and the final `isLastSegment = 1` tag authenticated cleanly) does `BackupArchiveRestorer.applyVerifiedArchive` run to merge messages and metadata into Room/Telephony without duplicates.
3. If credentials are wrong, any header/slot byte is altered, any ciphertext bit is flipped, or the file is truncated at any offset, `newDecryptingStream` fails **before any database rows are written**, and the temporary staging file is zero-wiped and deleted in `finally`.

---

## 4. Storage Destinations & Build Flavors

| Build Flavor | Local SAF (`LOCAL_SAF`) | Google Drive `appDataFolder` (`GOOGLE_DRIVE_APPDATA`) | Network Permissions in Manifest |
|---|---|---|---|
| **`standard`** | Supported (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT` / folder URI) | Supported (`https://www.googleapis.com/auth/drive.appdata` only) | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped strictly to `:feature:backup`) |
| **`offline`** | Supported (USB OTG, SD card, Nextcloud, Syncthing) | Disabled (`BuildConfig.ALLOW_CLOUD_BACKUP == false`; throws `CloudBackupDisabledException`) | **None** (`tools:node="remove"`) |

---

## 5. Canonical Protocol-Aware Restore Fingerprints (`v1`)

Android's Telephony provider stores **SMS** timestamps in **milliseconds** (`content://sms`) and **MMS** timestamps in **whole seconds** (`content://mms`, per AOSP `MmsProvider.java:L479`), while carrier MMS `m_id` / `tr_id` headers can be absent or rewritten across devices, and media-only MMS messages often have empty text bodies. `:feature:backup` therefore computes protocol-aware, collision-resistant SHA-256 restore fingerprints (`RestoreFingerprinter`) before merging archives.

### 5.1 Canonical Field Framing (`CanonicalFrameDigester`)

Every variable-length UTF-8 byte sequence $B$ is length-prefixed before feeding `SHA-256`:

$$\text{frame}(F) = \text{ASCII}(\text{len}(B)) \;\|\; \text{":"} \;\|\; B \;\|\; \text{"\textbackslash n"}$$

Length-prefixing guarantees that field boundaries are injective regardless of colons, newlines, or arbitrary Unicode characters inside message bodies or headers.

### 5.2 Address & Sender Normalization (`SenderAddressNormalizer`)

Before hashing SMS addresses or `Telephony.Mms.Addr` participant addresses:
1. Normalize text to **Unicode NFC** and strip invisible Unicode bidi/zero-width formatting controls (`U+200B`–`U+200F`, `U+202A`–`U+202E`, `U+2066`–`U+2069`, `U+FEFF`).
2. **Email addresses** (containing `@`): trim and lowercase in `Locale.ROOT`.
3. **Alphanumeric / TRAI sender headers** (containing any letter, e.g., `VM-HDFCBK-T`, `jd-zomato-s`, `insert-address-token`): trim, collapse internal whitespace runs to a single ASCII space, and uppercase in `Locale.ROOT`.
4. **Phone numbers & short codes**:
   - Strip visual separators (` `, `\t`, `U+00A0`, `-`, `(`, `)`, `.`, `/`).
   - Explicit `+` international numbers (`1..15` digits): preserve canonical E.164 `+<digits>`.
   - `00`-prefixed international numbers (`> 6` total digits): replace leading `00` with `+`.
   - Short codes (`1..6` digits without `+`, e.g., `1909`, `121`): preserve exact digits without prepending a country code.
   - 10-digit national subscriber numbers and `0`-prefixed 11-digit trunk numbers: normalize to `+<defaultCountryCallingCode><10digits>` (default `"91"` per `SPEC.md` Section 0).

### 5.3 Formula A: SMS Restore Fingerprint (`restore-fingerprint:v1:sms`)

$$\begin{aligned}
\text{Fingerprint}_{\text{SMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v1:sms"}) \\
  &\;\|\; \text{frame}(\text{normalizeAddress}(\text{address})) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.value})) \\
  &\;\|\; \text{frame}(\text{NFC}(\text{body}))
\Big)
\end{aligned}$$

- **Sub-second sensitivity**: Distinct SMS messages arriving within the same second (e.g., `1796485331120` vs `1796485331890`) retain distinct fingerprints.
- **Unicode equivalence**: Decomposed (`NFD`) and composed (`NFC`) SMS bodies produce identical digests.

### 5.4 Formula B: MMS Restore Fingerprint (`restore-fingerprint:v1:mms`)

$$\begin{aligned}
\text{Fingerprint}_{\text{MMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v1:mms"}) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.toMmsProviderSeconds()})) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{msgBox})) \\
  &\;\|\; \text{frame}(\text{NFC}(\text{messageId})) \;\|\; \text{frame}(\text{NFC}(\text{transactionId})) \;\|\; \text{frame}(\text{NFC}(\text{subject})) \\
  &\;\|\; \text{frame}(\text{sortedNormalizedParticipantRoles}(\text{participants})) \\
  &\;\|\; \text{frame}(\text{orderedPartDigests}(\text{parts}))
\Big)
\end{aligned}$$

- **Timestamp canonicalization**: Uses `epochMillis.toMmsProviderSeconds()` (`value / 1000L`) so sub-second backup timestamps match `content://mms` whole-second storage after restore.
- **Media-burst collision resistance**: Each MMS part contributes `(contentType, name/cl/fn, byteSize, payloadSha256)` streamed in `8 KiB` chunks via `PartPayloadHasher` (`ContentResolver.openInputStream(content://mms/part/<id>)`), preventing false duplicate drops when multiple photo-only MMS messages arrive within the same second.

---

## 6. Telephony Provider Write-Back & Manual Recovery Procedure

### 6.1 Writing Restored Messages to Telephony Provider
1. **Pre-Restore Integrity Gate**: Entire `.psmsbak` archive is authenticated and verified across all `1 MiB` `StreamingAead` segments **before** modifying any local database row or Telephony provider record.
2. **SMS (`content://sms`)**: Write `EpochMillis.value` directly to `Telephony.Sms.DATE` and `Telephony.Sms.DATE_SENT`.
3. **MMS (`content://mms`)**: Convert `EpochMillis` via `toMmsProviderSeconds()` (`value / 1000L`) using `ContentValues.putMmsDate` / `MmsTimestampStore.buildMmsContentValues` so `content://mms` stores whole seconds matching `MmsProvider.java:L479`. Preserve `0L` when `DATE_SENT` is absent.
4. **Non-Destructive Deduplication**: `RestoreDeduplicator` skips any archive message whose canonical SMS or MMS `RestoreFingerprint` already exists on the device and **never** overwrites existing messages, user rules, or reminders without explicit user confirmation.

### 6.2 Step-by-Step Manual Recovery Procedure on a New Phone

When setting up backup encryption, the user creates a passphrase and receives a **printable 256-bit recovery key** formatted as 13 groups of 4 Crockford Base32 characters:

```text
XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX
```

*(Input is case-insensitive, ignores spaces/hyphens, and normalizes `O` -> `0` and `I`/`L` -> `1` to prevent transcription mistakes from printed paper.)*

1. Install `MySMSApp` (`standard` or `offline` APK matching your preference) on the new Android phone and grant the Default SMS App role (`RoleManager.ROLE_SMS`) during onboarding.
2. Open **Settings -> Backup & Restore -> Restore Backup** (or select **Restore from Backup** during onboarding).
3. Choose the backup source:
   - **Local file (works completely offline)**: Tap **Choose Backup File (SAF)** and select the `.psmsbak` file from USB OTG, SD card, or Downloads.
   - **Google Drive (`standard` flavor only)**: Sign in to authorize `drive.appdata` access and select the `.psmsbak` snapshot from `appDataFolder`.
4. Choose unlock method:
   - **Unlock with Passphrase** (Slot 1), **or**
   - **Forgot Passphrase? Use Recovery Key** (Slot 2) and enter the 52-character recovery key from your printed recovery sheet.
5. Wait for **Integrity Verification** (`100%` streaming `AES256_GCM_HKDF_1MB` authentication + `SHA-256` check). If the file was truncated or corrupted in transit, restore stops safely without modifying any messages.
6. Confirm merge options (existing SMS/MMS on the phone are merged without duplicates and are never overwritten without explicit confirmation).

---

## 7. Third-Party Import, Export & SMS Organizer Migration
- **Migrating from Microsoft SMS Organizer**:
  - Standard SMS/MMS messages already live in Android's system Telephony store, so when you switch your Default SMS App on the **same phone** from SMS Organizer to `MySMSApp`, **100% of your messages appear immediately** and `MySMSApp` re-classifies history and rebuilds OTP/Reminder/Passbook cards in the background.
  - SMS Organizer's proprietary Google Drive `.bak` format is undocumented; we intentionally do not attempt fragile reverse-engineered imports (`SPEC.md` Section 4.11). If moving from an old phone running SMS Organizer, first restore SMS Organizer on the new phone (or transfer SMS via Android Switch / *SMS Backup & Restore* XML) so messages populate Android's SMS store, then set `MySMSApp` as Default SMS App.
- **Import**: Supports *SMS Backup & Restore* `.xml` format in addition to `.psmsbak`.
- **Plaintext Exports (PDF / TXT / CSV / JSON)**: Require an explicit unencrypted-data confirmation dialog and automatically redact all detected OTP codes as `••••••`.
