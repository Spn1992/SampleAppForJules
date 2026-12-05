# Backup and Restore Specification (`docs/BACKUP_AND_RESTORE.md`)

## 1. Overview & End-to-End Encryption Envelope Format (`.psmsbak` v1)

Backups in **MySMSApp** are strictly opt-in and **end-to-end encrypted on-device** before leaving app memory or writing to disk/network (`SPEC.md` Section 4.11 & Section 5.1). Neither Google Drive nor local storage providers ever receive plaintext SMS/MMS bodies, addresses, or attachments.

### Binary Wire Layout (`EncryptedBackupService`)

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

### Post-Backup Verification
Immediately after writing a `.psmsbak` archive to a Storage Access Framework `OutputStream` or uploading to Google Drive `appDataFolder`, `EncryptedBackupService` reads the written bytes back, derives the key from the passphrase + header salt, verifies the AES-GCM authentication tag, parses the payload, and checks the SHA-256 checksum of every embedded MMS attachment before reporting backup success.

---

## 2. Why Protocol-Aware Restore Fingerprints Are Required

A naive `hash(address + timestamp + body)` rule breaks on Android's dual SMS/MMS provider architecture for three root reasons:

1. **Epoch-second truncation in `MmsProvider`:**
   AOSP `SmsProvider.java:L783` stores `Telephony.Sms.DATE` in **milliseconds**, whereas `MmsProvider.java:L476-L480` divides timestamps by `1000L` and stores `Telephony.Mms.DATE` in **whole seconds**. An MMS backed up with millisecond precision (e.g., `1796485331456` ms) and written to `content://mms` is persisted as `1796485331` s (`1796485331000` ms when normalized). Hashing raw millisecond timestamps on MMS causes a sub-second mismatch (`456 ms` delta), duplicating every restored MMS.
2. **Child-table schema in `Telephony.Mms`:**
   `Telephony.BaseMmsColumns` defines neither a top-level `address` column nor a `body` column. Participant roles (`FROM`, `TO`, `CC`, `BCC`) live in `content://mms/<id>/addr` (`Telephony.Mms.Addr`), and text/media attachments live in `content://mms/<id>/part` (`Telephony.Mms.Part`).
3. **Media-only MMS burst collisions:**
   Two distinct image-only or video-only MMS messages received from the same sender within the same second have empty text bodies (`""`). Without hashing ordered `Telephony.Mms.Part` binary payload digests (and MMS message identifiers), both messages collapse to the same hash and the second attachment is silently dropped—violating the Golden Rule (`SPEC.md` Section 4).

---

## 3. Canonical Restore Fingerprint Formulas (`v1`)

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`RestoreFingerprinter` / `CanonicalFrameDigester` in `:feature:backup`).

### 3.1 Canonical Field Framing

Every field $F$ (beginning with the protocol domain tag) is encoded in UTF-8 bytes $B = \text{UTF8}(F)$ and framed as:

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

1. **Canonical Message Identifier (`canonicalMessageId`):**
   - Use trimmed `NFC(Telephony.Mms.MESSAGE_ID)` when non-blank; otherwise trimmed `NFC(Telephony.Mms.TRANSACTION_ID)` when non-blank; otherwise `""`.
2. **Whole-Second Timestamp (`timestampSeconds`):**
   - `epochMillis.toMmsProviderSeconds()` (`epochMillis.value / 1000L`), ensuring pre-provider millisecond backups match post-provider rows stored in whole seconds.
3. **Sorted Participant Roles (`Telephony.Mms.Addr`):**
   - Normalize each non-blank `(type, address)` via `SenderAddressNormalizer`, deduplicate identical pairs, and sort ascending by `(type ASC, normalizedAddress ASC)`.
4. **Ordered Part Digests (`Telephony.Mms.Part`):**
   - Ordered by `SEQ ASC, _ID ASC`, streaming binary payloads through `PartPayloadHasher` in 8 KiB chunks into `SHA-256` (or hashing `UTF8(NFC(Part.TEXT))` when `_data` is `NULL`).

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

---

## 4. Privacy-Preserving Restore Behavior & Telephony Write-Back

When restoring onto the same or a new device:
1. Integrity and passphrase validity are verified before touching local databases (`AEADBadTagException` aborts cleanly on wrong passphrase or tampered bytes).
2. Duplicate detection (`RestoreDeduplicator` / envelope fingerprint) skips already-present messages so existing messages are never duplicated or overwritten silently.
3. **`VAULT_OWNED` and `TRASH_OWNED` records are restored directly into SQLCipher + fresh Tink `StreamingAead` `.tink` files** alongside `SuppressionTombstoneEntity` entries — **never** written into `TelephonyProvider` in cleartext.
4. `PROVIDER_BACKED` records are restored into `TelephonyProvider` (`content://sms` in milliseconds; `content://mms` in whole seconds via `toMmsProviderSeconds()`) and indexed in `PrivateSmsDatabase`.

## 5. Manual Recovery Procedure on a New Phone

1. Install **MySMSApp** (`standard` or `offline` flavor) on the new Android phone.
2. Grant the **Default SMS App** role (`RoleManager.ROLE_SMS`) if you want `PROVIDER_BACKED` inbox messages restored to system storage (optional if only restoring `Private Vault` messages).
3. Open **Settings → Vault & Recycle Bin** (or **Backup & Restore**), choose **Restore Encrypted Backup**, and select your `.psmsbak` file via Android's file picker (SAF) or Google Drive `appDataFolder`.
4. Enter your backup passphrase (or printable recovery key).
5. Verified `Private Vault` threads reappear under **Private Vault** (biometric/PIN locked), `Recycle Bin` items retain their remaining 30-day window, and `PROVIDER_BACKED` inbox threads merge cleanly without duplicates.
