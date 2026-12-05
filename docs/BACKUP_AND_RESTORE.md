# End-to-End Encrypted Backup, Restore & Migration (`docs/BACKUP_AND_RESTORE.md`)

## 1. Security Invariant
**Encrypt everything on-device before a single byte leaves app memory.** Transport-layer HTTPS is **not** end-to-end encryption. Neither Google Drive nor local storage ever receives plaintext backup archives, encryption keys, or passphrases.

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

## 4. Duplicate-Free Restore & Safety Rules
1. **Pre-Restore Integrity Gate**: Entire `.psmsbkp` archive is authenticated and verified **before** modifying any local database row or Telephony provider record.
2. **Idempotent Merge Key**: SMS messages are fingerprinted via `SHA-256(normalized_address + "|" + timestamp_millis + "|" + normalized_body)` so restoring onto a phone that already contains partial SMS history merges cleanly **without creating duplicate messages**.
3. **Non-Destructive Confirmation**: Existing messages, user rules, or reminders are **never** overwritten or deleted during restore without explicit user confirmation.

---

## 5. Step-by-Step Manual Recovery Procedure on a New Phone
1. Install `MySMSApp` (`standard` or `offline` edition matching your preference) on the new Android phone.
2. Complete Onboarding and grant Default SMS Role (`RoleManager.ROLE_SMS`) so Android permits restoring SMS messages into the system Telephony store.
3. Open **Settings → Backup & Restore → Restore Backup**:
   - Choose **Local File (SAF)** and pick your `.psmsbkp` file, **or** choose **Google Drive (`standard` edition)** to list encrypted cloud snapshots.
4. Enter either your **Backup Passphrase** or your **64-character Printable Recovery Key**.
5. Review the archive summary (creation timestamp, message count, included categories/rules/reminders/passbook items) and tap **Verify & Merge Restore**.
6. Wait for the progress bar to complete; verify conversations, categories, reminders, and Passbook accounts in the inbox.

---

## 6. Third-Party Import, Export & SMS Organizer Migration
- **Migrating from Microsoft SMS Organizer**:
  - Standard SMS/MMS messages already live in Android's system Telephony store, so when you switch your Default SMS App on the **same phone** from SMS Organizer to `MySMSApp`, **100% of your messages appear immediately** and `MySMSApp` re-classifies history and rebuilds OTP/Reminder/Passbook cards in the background.
  - SMS Organizer's proprietary Google Drive `.bak` format is undocumented; we intentionally do not attempt fragile reverse-engineered imports (`SPEC.md` Section 4.11). If moving from an old phone running SMS Organizer, first restore SMS Organizer on the new phone (or transfer SMS via Android Switch / *SMS Backup & Restore* XML) so messages populate Android's SMS store, then set `MySMSApp` as Default SMS App.
- **Import**: Supports *SMS Backup & Restore* `.xml` format in addition to `.psmsbkp`.
- **Plaintext Exports (PDF / TXT / CSV / JSON)**: Require an explicit unencrypted-data confirmation dialog and automatically redact all detected OTP codes as `••••••`.
