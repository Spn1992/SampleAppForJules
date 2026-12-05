# Backup and Restore Specification (`docs/BACKUP_AND_RESTORE.md`)

## 1. End-to-End Encryption Envelope Format (`.psmsbak` v1)

Every backup is encrypted **on-device before writing to disk or network**. Neither Google Drive nor local storage providers ever receive plaintext SMS/MMS bodies, addresses, or attachments.

### Binary Wire Layout

| Offset | Field | Size | Description |
|---|---|---|---|
| `0..7` | Magic Header | 8 bytes | ASCII `"PSMSBAK1"` |
| `8..11` | Format Version | 4 bytes (Big-Endian `Int`) | `1` |
| `12..43` | KDF Salt | 32 bytes | Cryptographically random salt (`SecureRandom`) |
| `44..47` | KDF Iterations | 4 bytes (Big-Endian `Int`) | `600,000` (`PBKDF2WithHmacSHA256`) |
| `48..59` | Cipher IV | 12 bytes | Cryptographically random 96-bit nonce |
| `60..N` | Ciphertext + Auth Tag | Variable | `AES/GCM/NoPadding` (128-bit authentication tag, AAD = `"PSMSBAK1-v1"`) |

### Decrypted JSON Payload Schema (Version 1)
Inside the authenticated AES-256-GCM payload:
- `schemaVersion`: `1`
- `createdAtMillis`: Backup creation epoch timestamp
- `vaultedThreads`: List of `VaultedThreadRule` entries (`threadId`, `displayTitle`, `primaryAddress`)
- `records`: List of `BackupMessageRecord` entries covering `PROVIDER_BACKED`, `VAULT_OWNED`, and `TRASH_OWNED`:
  - Full `MessageMeta` metadata (`storageState`, `originBeforeTrash`, `trashedAtMillis`, `purgeEligibleAtMillis`, etc.)
  - Optional `SmsEnvelope` (all `Telephony.Sms` columns)
  - Optional `MmsEnvelope` (`pdu` fields, ordered `addr` list with `FROM`/`TO`/`CC`/`BCC`, SMIL/text `part` list, and Base64-encoded decrypted media bytes + `plaintextSha256` per attachment)

## 2. Post-Backup Verification

Immediately after writing a `.psmsbak` archive to a Storage Access Framework `OutputStream` or uploading to Google Drive `appDataFolder`, `EncryptedBackupService` reads the written bytes back, derives the key from the passphrase + header salt, verifies the AES-GCM authentication tag, parses the payload, and checks the SHA-256 checksum of every embedded MMS attachment before reporting backup success.

## 3. Privacy-Preserving Restore Behavior

When restoring onto the same or a new device:
1. Integrity and passphrase validity are verified before touching local databases (`AEADBadTagException` aborts cleanly on wrong passphrase or tampered bytes).
2. Duplicate detection computes an envelope fingerprint `(protocol, address, timestamp, preview/messageId)` so existing messages are never duplicated or overwritten silently.
3. **`VAULT_OWNED` and `TRASH_OWNED` records are restored directly into SQLCipher + fresh Tink `StreamingAead` `.tink` files** alongside `SuppressionTombstoneEntity` entries — **never** written into `TelephonyProvider` in cleartext.
4. `PROVIDER_BACKED` records are restored into `TelephonyProvider` and indexed in `PrivateSmsDatabase`.

## 4. Manual Recovery Procedure on a New Phone

1. Install **MySMSApp** (`standard` or `offline` flavor) on the new Android phone.
2. Grant the Default SMS role if you want `PROVIDER_BACKED` inbox messages restored to system storage (optional if only restoring `Private Vault` messages).
3. Open **Settings → Vault & Recycle Bin** (or **Backup & Restore**), choose **Restore Encrypted Backup**, and select your `.psmsbak` file via Android's file picker (SAF) or Google Drive `appDataFolder`.
4. Enter your backup passphrase (or printable recovery key).
5. Verified `Private Vault` threads reappear under **Private Vault** (biometric/PIN locked) and `Recycle Bin` items retain their remaining 30-day window.
