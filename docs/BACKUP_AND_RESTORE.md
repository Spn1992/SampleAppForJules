# End-to-End Encrypted Backup, Restore & Migration (`docs/BACKUP_AND_RESTORE.md`)

## 1. Security Invariant
**Encrypt everything on-device before a single byte leaves app memory** (`SPEC.md` Section 4.11 & Section 5.1). Transport-layer HTTPS is **not** end-to-end encryption. Neither Google Drive nor local storage ever receives plaintext backup archives, encryption keys, or passphrases.

---

## 2. Versioned Backup Archive Specification (`.psmsbkp` v1)

### 2.1 Cryptographic Construction
1. **User Secret**:
   - User creates a high-entropy **Backup Passphrase** (with offline entropy meter) **and/or** downloads/prints a random 256-bit **Recovery Key** encoded as 8 groups of 8 Base32 characters (`XXXX-XXXX-...`).
2. **Key Derivation Function (KDF)**:
   - Primary KDF: **Argon2id** (`memory = 64 MiB`, `iterations = 3`, `parallelism = 2`, 16-byte CSPRNG salt) → 32-byte Key-Encryption Key (`KEK`).
   - Portable Fallback KDF (recorded in header `kdf_id`): **PBKDF2-HMAC-SHA256** with **`600,000` iterations** + 16-byte CSPRNG salt → 32-byte `KEK`.
3. **Envelope Encryption (`Google Tink` Streaming AEAD / Chunked AES-256-GCM)**:
   - Random 256-bit Data-Encryption Key (`DEK`) encrypts the compressed payload stream in 1 MiB authenticated `AES-256-GCM` chunks (12-byte nonce prefix + chunk counter + 128-bit GCM tag, preventing chunk reordering or truncation).
   - `DEK` is wrapped independently under both the Passphrase `KEK` and the Recovery Key so **either** credential can restore the backup on a new phone.
4. **Binary Header Layout (Authenticated via GCM AAD)**:
   ```text
   Magic (8B): "PSMSBKP\x01"
   Format Version (2B uint16): 0x0001
   Header JSON Length (4B uint32)
   Header JSON (UTF-8, authenticated as AAD):
     {
       "formatVersion": 1,
       "appVersion": "0.1.0",
       "createdAtEpochMillis": 1796485200000,
       "kdf": { "algorithm": "ARGON2ID", "memoryKiB": 65536, "iterations": 3, "parallelism": 2, "saltBase64": "..." },
       "wrappedDekByPassphraseBase64": "...",
       "wrappedDekByRecoveryKeyBase64": "...",
       "manifestSections": ["sms", "mms_meta", "categories", "rules", "favorites", "blocked", "reminders", "finance", "settings"],
       "payloadPlaintextSha256": "..."
     }
   Encrypted Payload Stream (Chunked AES-256-GCM of Zstd/Gzip NDJSON + attachment blobs)
   ```

### 2.2 Post-Backup Verification
Immediately after writing to Local SAF or uploading to Google Drive `appDataFolder`, the backup worker streams the written archive back, verifies the GCM authentication tags across every chunk, and compares the decrypted stream SHA-256 against `payloadPlaintextSha256` before marking `BackupRecord.verified = 1`.

---

## 3. Supported Destinations & Flavors

| Destination | `standard` Flavor | `offline` Flavor | Notes |
|---|---|---|---|
| **Local File / USB / Nextcloud / Syncthing via SAF** | Supported | Supported | Uses `Intent.ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT` (`takePersistableUriPermission` for scheduled folder backups); zero storage permissions needed. |
| **Google Drive (`appDataFolder`)** | Supported *(opt-in)* | **Not included** *(zero `INTERNET`)* | Uses OAuth scope `https://www.googleapis.com/auth/drive.appdata` only; supports listing backup history and deleting cloud backups directly from Settings. |

---

## 4. Why Protocol-Aware Restore Fingerprints Are Required

A naive `hash(address + timestamp + body)` rule breaks on Android's dual SMS/MMS provider architecture for three root reasons:

1. **Epoch-second truncation in `MmsProvider`:**
   AOSP `SmsProvider.java:L783` stores `Telephony.Sms.DATE` in **milliseconds**, whereas `MmsProvider.java:L476-L480` divides timestamps by `1000L` and stores `Telephony.Mms.DATE` in **whole seconds**. An MMS backed up with millisecond precision (e.g., `1796485331456` ms) and written to `content://mms` is persisted as `1796485331` s (`1796485331000` ms when normalized). Hashing raw millisecond timestamps on MMS causes a sub-second mismatch (`456 ms` delta), duplicating every restored MMS.
2. **Child-table schema in `Telephony.Mms`:**
   `Telephony.BaseMmsColumns` defines neither a top-level `address` column nor a `body` column. Participant roles (`FROM`, `TO`, `CC`, `BCC`) live in `content://mms/<id>/addr` (`Telephony.Mms.Addr`), and text/media attachments live in `content://mms/<id>/part` (`Telephony.Mms.Part`).
3. **Media-only MMS burst collisions:**
   Two distinct image-only or video-only MMS messages received from the same sender within the same second have empty text bodies (`""`). Without hashing ordered `Telephony.Mms.Part` binary payload digests (and MMS message identifiers), both messages collapse to the same hash and the second attachment is silently dropped—violating the Golden Rule (`SPEC.md` Section 4).

---

## 5. Canonical Restore Fingerprint Formulas (`v1`)

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`CanonicalFrameDigester` in `:feature:backup`).

### 5.1 Canonical Field Framing

Every field $F$ (beginning with the protocol domain tag) is encoded in UTF-8 bytes $B = \text{UTF8}(F)$ and framed as:

$$\text{frame}(F) = \text{ASCII}(\text{len}(B)) \;\|\; \text{":"} \;\|\; B \;\|\; \text{"\textbackslash n"}$$

Length-prefixing guarantees that field boundaries are injective regardless of colons, newlines, or arbitrary Unicode characters inside message bodies or headers.

### 5.2 Address & Sender Normalization (`SenderAddressNormalizer`)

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

### 5.3 Formula A: SMS Restore Fingerprint (`restore-fingerprint:v1:sms`)

SMS rows preserve full millisecond precision from `Telephony.Sms.DATE`:

$$\begin{aligned}
\text{Fingerprint}_{\text{SMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v1:sms"}) \\
  &\;\|\; \text{frame}(\text{normalizeAddress}(\text{address})) \\
  &\;\|\; \text{frame}(\text{decimalString}(\text{epochMillis.value})) \\
  &\;\|\; \text{frame}(\text{NFC}(\text{body}))
\Big)
\end{aligned}$$

- **Sub-second sensitivity:** Distinct SMS messages arriving within the same second (e.g., `1796485331120` vs `1796485331890`) retain distinct fingerprints.
- **Unicode equivalence:** Decomposed (`NFD`) and composed (`NFC`) SMS bodies produce identical digests.

### 5.4 Formula B: MMS Restore Fingerprint (`restore-fingerprint:v1:mms`)

MMS rows align timestamps to whole seconds (`timestampSeconds = epochMillis.value / 1000L`) and incorporate message identifiers, sorted participant roles, and ordered attachment digests:

1. **Canonical Message Identifier (`canonicalMessageId`):**
   - Use trimmed `NFC(Telephony.Mms.MESSAGE_ID)` when non-blank.
   - Otherwise, use trimmed `NFC(Telephony.Mms.TRANSACTION_ID)` when non-blank.
   - When both `MESSAGE_ID` and `TRANSACTION_ID` are `null` or blank, emit `""` so deduplication falls back deterministically to `timestampSeconds`, participant roles, and attachment digests.
2. **Whole-Second Timestamp (`timestampSeconds`):**
   - `epochMillis.toMmsProviderSeconds()` (`epochMillis.value / 1000L`), ensuring pre-provider millisecond backups (`...456` ms) match post-provider rows stored in whole seconds (`...000` ms).
3. **Sorted Participant Roles (`Telephony.Mms.Addr`):**
   - Query `content://mms/<id>/addr` for `(TYPE, ADDRESS)` (e.g., `137 = FROM`, `151 = TO`, `130 = CC`, `129 = BCC`).
   - Normalize each non-blank address via `SenderAddressNormalizer`, deduplicate identical `(type, normalizedAddress)` pairs, and sort ascending by `(type ASC, normalizedAddress ASC)`.
4. **Ordered Part Digests (`Telephony.Mms.Part`):**
   - Query `content://mms/<id>/part` ordered by `SEQ ASC, _ID ASC`.
   - Normalize `CONTENT_TYPE` by trimming and lowercasing in `Locale.ROOT` (defaulting to `"application/octet-stream"` if absent).
   - Compute `payloadSha256Hex`:
     - Stream binary payloads from `ContentResolver.openInputStream(content://mms/part/<partId>)` in 8 KiB chunks directly into `SHA-256` (`PartPayloadHasher`).
     - When `_data` is `NULL` (inline AOSP `text/plain` or `application/smil` parts where `openInputStream` throws `FileNotFoundException` or returns `null`), hash `UTF8(NFC(Part.TEXT))` with `SHA-256`.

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

## 6. Telephony Provider Write-Back & Manual Recovery Procedure

### 6.1 Writing Restored Messages to Telephony Provider
1. **Pre-Restore Integrity Gate**: Entire `.psmsbkp` archive is authenticated and verified across all chunks **before** modifying any local database row or Telephony provider record.
2. **SMS (`content://sms`):** Write `EpochMillis.value` directly to `Telephony.Sms.DATE` and `Telephony.Sms.DATE_SENT`.
3. **MMS (`content://mms`):** Convert `EpochMillis` via `toMmsProviderSeconds()` (`value / 1000L`) using `ContentValues.putMmsDate` / `MmsTimestampStore.buildMmsContentValues` so `content://mms` stores whole seconds matching `MmsProvider.java:L479`. Preserve `0L` when `DATE_SENT` is absent.
4. **Non-Destructive Deduplication**: `RestoreDeduplicator` skips any archive message whose canonical SMS or MMS `RestoreFingerprint` already exists on the device and **never** overwrites existing messages, user rules, or reminders without explicit user confirmation.

### 6.2 Step-by-Step Manual Recovery Procedure on a New Phone
1. Install `MySMSApp` (`standard` or `offline` edition matching your preference) on the new Android phone.
2. Complete Onboarding and grant Default SMS Role (`RoleManager.ROLE_SMS`) so Android permits restoring SMS/MMS messages into the system Telephony store.
3. Open **Settings → Backup & Restore → Restore Backup**:
   - Choose **Local File (SAF)** and pick your `.psmsbkp` file, **or** choose **Google Drive (`standard` edition)** to list encrypted cloud snapshots.
4. Enter either your **Backup Passphrase** or your **64-character Printable Recovery Key**.
5. Review the archive summary (creation timestamp, message count, included categories/rules/reminders/passbook items) and tap **Verify & Merge Restore**.
6. Wait for the progress bar to complete; verify conversations, categories, reminders, and Passbook accounts in the inbox.

---

## 7. Third-Party Import, Export & SMS Organizer Migration
- **Migrating from Microsoft SMS Organizer**:
  - Standard SMS/MMS messages already live in Android's system Telephony store, so when you switch your Default SMS App on the **same phone** from SMS Organizer to `MySMSApp`, **100% of your messages appear immediately** and `MySMSApp` re-classifies history and rebuilds OTP/Reminder/Passbook cards in the background.
  - SMS Organizer's proprietary Google Drive `.bak` format is undocumented; we intentionally do not attempt fragile reverse-engineered imports (`SPEC.md` Section 4.11). If moving from an old phone running SMS Organizer, first restore SMS Organizer on the new phone (or transfer SMS via Android Switch / *SMS Backup & Restore* XML) so messages populate Android's SMS store, then set `MySMSApp` as Default SMS App.
- **Import**: Supports *SMS Backup & Restore* `.xml` format in addition to `.psmsbkp`.
- **Plaintext Exports (PDF / TXT / CSV / JSON)**: Require an explicit unencrypted-data confirmation dialog and automatically redact all detected OTP codes as `••••••`.
