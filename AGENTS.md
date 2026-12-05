# Project Conventions & Architecture Memory (`AGENTS.md`)

## Domain & Product
- **RupeeVault (`com.rupeevault.privatesms`)**: Offline-first, privacy-first Android SMS Organizer replacement (`SPEC.md`).
- **Baseline Compatibility**: Preserve `CalculatorApp.slnx`, `Calculator.Api/`, and `Calculator.Tests/` (`dotnet test CalculatorApp.slnx`).

## Multi-State Passbook Ledger Rules
1. `FinancialTransactionState` models five explicit states:
   - `POSTED_EXPENSE`: Settled bank or prepaid wallet debits counted in net spend.
   - `UPCOMING_MANDATE`: Future-tense 24h RBI pre-debit alerts (`"will be debited"`), surfaced in `"Upcoming AutoPay"` and synced to `:feature:reminders` (`OPEN` -> `SUPERSEDED` within 48h when a 12-digit `RRN` debit matches `(last4, normalizedMerchant, amount)`, or `EXPIRED` 48h after scheduled debit date).
   - `MANDATE_REGISTRATION`: `UMN` / `Mandate Ref` alerts with `"mandate registered"` or `"max amount"` (including the `15,000 INR` AFA cap), adding `0 INR` to spend and bank debits.
   - `CREDIT_CARD_UPI_SPEND`: UPI alerts referencing `"RuPay Credit Card"` or `"Avl Limit"`, tracked under card liability (`Available Limit`) without changing bank balances.
   - `INTERNAL_TRANSFER`: Credit card bill settlements (issuer VPAs or paired `RRN` receipts) and bank-to-wallet loads, updating account balances/card limits while excluded from net spend totals.
2. **Privacy & Security Invariants**:
   - Zero network calls in extraction, matching, or Passbook modules (`offline` flavor omits `INTERNET` completely).
   - Store strictly masked `last4` digits (`AccountMaskValidator`); never store full card/account numbers or log SMS bodies/OTPs/amounts.
   - SQLCipher master wrapping key in Android Keystore must keep `setUserAuthenticationRequired(false)` so biometric changes never invalidate the encrypted database.
   - Every Passbook row preserves `sourceSmsId` linking back to `All Messages`.
