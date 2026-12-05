# Privacy Architecture (`docs/PRIVACY.md`)

- **100% On-Device Extraction & Matching**: All TRAI header parsing, RBI AutoPay lifecycle matching, RuPay Credit Card liability tracking, and internal transfer pairing execute locally on the device with zero network calls.
- **Honest System SMS Store Disclosure**: Android's system Telephony SMS provider is managed by Android OS file-based encryption rather than app-level SQLCipher. RupeeVault encrypts all derived Passbook ledgers, overrides, and Smart Reminders inside its own SQLCipher database and never uploads SMS content.
- **Balance Disclosure**: Every bank balance and RuPay credit limit is explicitly labeled `"as per last SMS on <date>"` — RupeeVault never polls live bank APIs or NPCI endpoints.

---

# Verified Dependencies (`docs/DEPENDENCIES.md`)

| Dependency | Version | License | Purpose |
|---|---|---|---|
| `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | Kotlin compiler, stdlib, Compose plugin |
| `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | Structured concurrency & reactive `StateFlow` |
| `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | Material 3 Jetpack Compose UI |
| `androidx.room:room-*` | `2.6.1` | Apache-2.0 | Typed SQLite persistence & explicit migrations |
| `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style | 256-bit AES database encryption at rest |
| `junit:junit` | `4.13.2` | EPL-1.0 | Deterministic unit & golden-suite testing |
| `org.robolectric:robolectric` | `4.14.1` | MIT | JVM Android & Native Skia Compose UI verification |
| `io.github.takahirom.roborazzi:*` | `1.32.2` | Apache-2.0 | Compose UI screenshot verification |

---

# Development Status (`docs/DEVELOPMENT_STATUS.md`)

| Feature / Module | Status | Notes |
|---|---|---|
| `:core:model` & `:core:common` | Tested | 5-state `FinancialTransactionState`, `AccountMaskValidator`, `MerchantNormalizer`, `SafeLogger` |
| `:core:database` | Tested | Room + SQLCipher `PrivateSmsDatabase`, `MIGRATION_1_2`, `OfflinePassbookRepository` |
| `:intelligence:extractors` | Tested | `IndianFinancialSmsExtractor` & 48h `PassbookLedgerEngine` (< 1 ms/SMS, >= 95% precision) |
| `:feature:reminders` & `:feature:inbox` | Tested | AutoPay Smart Reminders sync & `All Messages` source SMS preservation |
| `:feature:finance` & `:app` | Tested | Stitch-aligned `PassbookScreen`, 5-state detail override sheet, `offline` & `standard` flavors |
