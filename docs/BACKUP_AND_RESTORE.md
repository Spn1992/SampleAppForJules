# Backup and Restore Specification (`docs/BACKUP_AND_RESTORE.md`)

MySMSApp encrypts all backup archives **end-to-end on the device** before writing a single byte to Storage Access Framework (SAF) local files or Google Drive (`appDataFolder`). Neither Google nor any storage provider ever receives plaintext messages, MMS attachments, Vault/Trash envelopes, categories, rules, reminders, financial records, or encryption keys.

---

## 1. Streaming Encryption & Dual-Slot Envelope Architecture (`StreamingBackupEngine`)

1. **Streaming Payload Encryption (`AES256_GCM_HKDF_1MB`)**:
   - Every backup generates a fresh cryptographically random 256-bit Data Encryption Key (DEK) using Google Tink `PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB` (`StreamingAeadConfig.register()`).
   - Archive streams are piped through `StreamingAead.newEncryptingStream` and `StreamingAead.newDecryptingStream` in bounded `1 MiB` (`1,048,576`-byte) chunks so multi-hundred-megabyte MMS archives (`260 MiB+`) process smoothly inside a `256 MiB` (`-Xmx256m`) JVM heap without `OutOfMemoryError`.
2. **Dual-Slot Envelope Header (`PSMSBK01`)**:
   - The DEK keyset is wrapped independently into **two KEK slots** using `TinkProtoKeysetFormat.serializeEncryptedKeyset`:
     - **Slot 1 (Passphrase KEK)**: Derived from the user's passphrase (`CharArray`) and a `16`-byte random salt via **Argon2id v1.3** (`com.lambdapioneer.argon2kt:argon2kt:1.6.0` on Android JNI, with automatic RFC 9106-compatible fallback to `org.bouncycastle.crypto.generators.Argon2BytesGenerator` or `600,000`-iteration `PBKDF2WithHmacSHA256` if Argon2id is unavailable).
     - **Slot 2 (Printable Recovery Key KEK)**: Derived from a `256`-bit (`32`-byte) printable Crockford Base32 recovery key (`XXXX-XXXX-...`, 13 groups of 4 chars) and an independent `16`-byte random salt via **HKDF-SHA256**.
3. **Header Key Commitment (`HMAC_SHA256_256BITTAG`)**:
   - A domain-separated `256`-bit HMAC key derived from the DEK via HKDF-SHA256 authenticates the entire canonical header prefix (including both Slot 1 and Slot 2) via `PredefinedMacParameters.HMAC_SHA256_256BITTAG`, and the full serialized header is bound as `associatedData` to `StreamingAead`.
4. **Vault & Trash Archive Coverage (`EncryptedBackupService`)**:
   - Backups include `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED` SMS/MMS envelopes (`pdu`, ordered `addr` roles, SMIL/text `part` rows, and decrypted-in-stream MMS attachments with `plaintextSha256`) plus `VaultedThreadRule` entries.

---

## 2. Binary File Format (`.psmsbak`, Format Version 1)

All multi-byte integer fields in `BackupEnvelopeHeader` use **big-endian** byte order, followed immediately by the Tink `AES256_GCM_HKDF_1MB` ciphertext stream:

| Offset | Field | Type / Size | Description & Validation Rules |
|---|---|---|---|
| `0..7` | `magic` | `8` bytes ASCII | Constant `"PSMSBK01"` (`50 53 4D 53 42 4B 30 31`). |
| `8..9` | `formatVersion` | `uint16` (`2` B) | Format version (`1`). Unknown versions fail fast. |
| `10..13` | `headerTotalLength` | `int32` (`4` B) | Total byte length of header including MAC tag (`in 128..16,384`). |
| `14..29` | `backupId` | `UUID` (`16` B) | Unique per-backup UUID used in HKDF/slot AAD domain separation. |
| `30..37` | `createdAtEpochMillis` | `int64` (`8` B) | Backup creation UTC timestamp in epoch milliseconds. |
| `38` | `slot1KdfAlgorithm` | `uint8` (`1` B) | `1` = `ARGON2ID_V13`, `2` = `PBKDF2_HMAC_SHA256`. |
| `39..42` | `slot1MemoryKiB` | `int32` (`4` B) | Argon2id memory cost in KiB (default `65,536` = 64 MiB; enforced `16,384..262,144`). |
| `43..46` | `slot1Iterations` | `int32` (`4` B) | Argon2id passes (`2..16`) or PBKDF2 iterations (`600,000..5,000,000`). |
| `47..50` | `slot1Parallelism` | `int32` (`4` B) | Argon2id parallelism (`1..8`). |
| `51..66` | `slot1Salt` | `16` bytes | Random 128-bit salt for Slot 1 passphrase KDF. |
| `67..68` | `slot1WrappedKeysetLength` | `uint16` (`2` B) | Byte length `N` of Slot 1 wrapped keyset (`in 32..2,048`). |
| `69..(69+N-1)` | `slot1WrappedKeyset` | `N` bytes | `TinkProtoKeysetFormat.serializeEncryptedKeyset` under Slot 1 `AES256_GCM` KEK + AAD. |
| `69+N` | `slot2KdfAlgorithm` | `uint8` (`1` B) | `1` = `HKDF_SHA256`. |
| `70+N..(85+N)` | `slot2Salt` | `16` bytes | Random 128-bit salt for Slot 2 recovery-key HKDF-SHA256. |
| `86+N..(87+N)` | `slot2WrappedKeysetLength` | `uint16` (`2` B) | Byte length `M` of Slot 2 wrapped keyset (`in 32..2,048`). |
| `88+N..(88+N+M-1)` | `slot2WrappedKeyset` | `M` bytes | `TinkProtoKeysetFormat.serializeEncryptedKeyset` under Slot 2 `AES256_GCM` KEK + AAD. |
| `macOffset..(macOffset+1)` | `headerMacLength` | `uint16` (`2` B) | Byte length `K` of header MAC tag (`37` bytes for Tink `HMAC_SHA256_256BITTAG`). |
| `macOffset+2..(headerTotalLength-1)` | `headerMacTag` | `K` bytes | Tink `HMAC_SHA256_256BITTAG` computed over `rawHeaderBytes[0 until macOffset]`. |

---

## 3. Protocol-Aware Canonical Restore Fingerprints (`RestoreFingerprinter`)

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`len:bytes\n`), with addresses normalized via `SenderAddressNormalizer`:

1. **SMS (`restore-fingerprint:v1:sms`)**:
   - Hashes `normalizeAddress(address)`, full millisecond `EpochMillis.value`, and `NFC(body)`.
2. **MMS (`restore-fingerprint:v1:mms`)**:
   - Aligns timestamps to whole seconds (`epochMillis.value / 1000L` matching AOSP `MmsProvider.java:L479` truncation), combined with `canonicalMessageId` (`MESSAGE_ID` -> `TRANSACTION_ID` -> `""`), sorted deduplicated `Telephony.Mms.Addr` `(type, normalizedAddress)` roles, and ordered `Telephony.Mms.Part` `(contentType, payloadSha256Hex)` digests streamed via `PartPayloadHasher`.

---

## 4. Verification, Privacy-Preserving Restore & Build Flavors

1. **Mandatory Post-Backup Verification**: Immediately re-opens the written `.psmsbak` store, unlocks `BackupEnvelopeHeader`, streams `newDecryptingStream` into `SHA-256`, and verifies exact byte count and digest equality before marking backup complete.
2. **Atomic Pre-Verified & Cleartext-Free Restore**:
   - Streams 100% of segments (including Tink's `isLastSegment == 0x01` end-of-stream tag) into an app-private staging file before touching any database rows; zero-wipes and unlinks staging files in `finally`.
   - Deduplicates incoming records via `RestoreDeduplicator` without overwriting existing messages.
   - **`VAULT_OWNED` and `TRASH_OWNED` records restore directly into SQLCipher + fresh Tink `.tink` files** alongside `SuppressionTombstoneEntity` rows — **never** written in cleartext to `TelephonyProvider`.
3. **Storage Destinations & Build Flavors**:

| Build Flavor | Local SAF (`LOCAL_SAF`) | Google Drive `appDataFolder` (`GOOGLE_DRIVE_APPDATA`) | Network Permissions in Manifest |
|---|---|---|---|
| **`standard`** | Supported | Supported (`https://www.googleapis.com/auth/drive.appdata` only) | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped to `:feature:backup`) |
| **`offline`** | Supported | Disabled (`BuildConfig.ALLOW_CLOUD_BACKUP == false`; throws `CloudBackupDisabledException`) | **None** |

---

## 5. Manual Recovery Procedure on a New Phone

1. Install **MySMSApp** (`standard` or `offline` APK) on the new Android phone and grant the Default SMS role if restoring `PROVIDER_BACKED` inbox messages.
2. Open **Settings → Backup & Restore → Restore Backup** (or **Settings → Vault & Recycle Bin**).
3. Select the `.psmsbak` archive from **Local File (SAF)** or **Google Drive (`appDataFolder`)**.
4. Unlock using either your **Backup Passphrase** (Slot 1) or your **52-character Printable Recovery Key** (Slot 2).
5. After `100%` streaming `AES256_GCM_HKDF_1MB` + `SHA-256` verification completes, `PROVIDER_BACKED` messages merge without duplicates, `Private Vault` threads reappear under biometric/PIN lock, and `Recycle Bin` items retain their remaining 30-day window.
