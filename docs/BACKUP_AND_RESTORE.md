# Backup and Restore Specification

## 1. Overview & Security Model

Backups in **MySMSApp** are strictly opt-in and **end-to-end encrypted on-device** before leaving app memory (`SPEC.md` Section 4.11 & Section 5.1):

- **Module & flavor boundary:** `:feature:backup` is the sole module permitted to declare `INTERNET` and `ACCESS_NETWORK_STATE` (restricted strictly to the `standard` flavor). The `offline` flavor supports local encrypted archive backup and restore via Android's Storage Access Framework (SAF) with zero network permissions.
- **Key derivation:** User passphrase (or printable recovery key) stretched with **Argon2id** (fallback: `PBKDF2-HMAC-SHA256` with $\ge 600,000$ iterations) using a unique cryptographically random per-backup salt.
- **Authenticated encryption:** `AES-256-GCM` via Google Tink; keys are never persisted alongside backup archives in plaintext.
- **Destinations:** Local files via Android Storage Access Framework (SAF, works completely offline without Google Play Services) and optional Google Drive `appDataFolder` (`drive.appdata` scope only in the standard flavor).
- **Non-destructive restore:** Integrity and AEAD authentication tags are verified **before** any database or Telephony provider write. Existing messages are **never overwritten** without explicit user confirmation; incoming records are merged idempotently via protocol-aware **Restore Fingerprints**.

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

All restore fingerprints are 64-character lowercase hexadecimal `SHA-256` digests computed over a bijective, domain-separated, length-prefixed UTF-8 byte stream (`CanonicalFrameDigester` in `:feature:backup`).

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

---

### 3.3 Formula A: SMS Restore Fingerprint (`restore-fingerprint:v1:sms`)

SMS rows preserve full millisecond precision from `Telephony.Sms.DATE`:

$$\begin{aligned}
\text{Fingerprint}_{\text{SMS}} = \text{SHA256}\Big(
  &\text{frame}(\text{"restore-fingerprint:v1:sms"}) \\
  &\;\|\; \text{frame}(\text{normalizeAddress}(\text{address})) \\
  &\;\|\; \text{frame}(\text{ decimalString}(\text{epochMillis.value})) \\
  &\;\|\; \text{frame}(\text{NFC}(\text{body}))
\Big)
\end{aligned}$$

- **Sub-second sensitivity:** Distinct SMS messages arriving within the same second (e.g., `1796485331120` vs `1796485331890`) retain distinct fingerprints.
- **Unicode equivalence:** Decomposed (`NFD`) and composed (`NFC`) SMS bodies produce identical digests.

---

### 3.4 Formula B: MMS Restore Fingerprint (`restore-fingerprint:v1:mms`)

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

## 4. Telephony Provider Write-Back & Recovery Procedure

### 4.1 Writing Restored Messages to Telephony Provider
- **SMS (`content://sms`):** Write `EpochMillis.value` directly to `Telephony.Sms.DATE` and `Telephony.Sms.DATE_SENT`.
- **MMS (`content://mms`):** Convert `EpochMillis` via `toMmsProviderSeconds()` (`value / 1000L`) using `ContentValues.putMmsDate` / `MmsTimestampStore.buildMmsContentValues` so `content://mms` stores whole seconds matching `MmsProvider.java:L479`. Preserve `0L` when `DATE_SENT` is absent.

### 4.2 Manual Recovery Procedure on a New Phone
1. Install **MySMSApp** on the new device and grant the **Default SMS App** role (`RoleManager.ROLE_SMS`) when prompted so Android permits writing restored SMS/MMS rows into the system Telephony provider.
2. Open **Settings → Backup & Restore → Restore Backup** and choose either **Local File (SAF)** or **Google Drive (`appDataFolder`)**.
3. Select the encrypted `.msmsbak` archive and enter your **Backup Passphrase** or 64-character **Printable Recovery Key**.
4. The app verifies the archive header version, derives the decryption key via Argon2id, validates AES-256-GCM integrity across all chunks, and computes `RestoreFingerprint`s for existing messages on the phone.
5. `RestoreDeduplicator` skips any archive message whose canonical SMS or MMS `RestoreFingerprint` already exists on the device and inserts only missing messages, attachments, categories, rules, reminders, and passbook records—never overwriting existing messages.
