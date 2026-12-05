# Agent Conventions & Architecture Memory (`AGENTS.md`)

## Branding, Baseline & Core Guardrails
1. **Single-Source Branding:** App name (`MySMSApp`) and application ID (`com.MySMSApp.privatesms`) are defined in `gradle.properties` and exposed via Gradle `resValue`/`BuildConfig`. Never hardcode divergent package IDs across `:app` or manifests.
2. **Baseline Compatibility:** Preserve `CalculatorApp.slnx`, `Calculator.Api/`, and `Calculator.Tests/` (`dotnet test CalculatorApp.slnx`).
3. **Restricted Settings Guardrail:** Never call `@SystemApi` `EnhancedConfirmationManager`, `MANAGE_ENHANCED_CONFIRMATION_STATES`, or reflection. Always detect sideloaded installs on API 33+ via `PackageManager.getInstallSourceInfo().packageSource` (`PACKAGE_SOURCE_LOCAL_FILE = 3` or `PACKAGE_SOURCE_DOWNLOADED_FILE = 4`) and trigger `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` **before** opening `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
4. **Offline & Data Safety:** Keep zero network permissions (`INTERNET`, `ACCESS_NETWORK_STATE`) in onboarding, telephony, settings, finance/passbook, and `:app` manifests. Never read, modify, or delete Telephony provider rows while onboarding is incomplete or when `RoleManager.ROLE_SMS` is not held (`TelephonyAccessGuard`).
5. **Accessibility:** All interactive Compose elements must maintain at least `48.dp` touch target height/size where applicable, heading semantics, and polite live-region announcements for onboarding state transitions.

## Multi-State Passbook Ledger Rules
1. `FinancialTransactionState` models five explicit states:
   - `POSTED_EXPENSE`: Settled bank or prepaid wallet debits counted in net spend.
   - `UPCOMING_MANDATE`: Future-tense 24h RBI pre-debit alerts (`"will be debited"`), surfaced in `"Upcoming AutoPay"` and synced to `:feature:reminders` (`OPEN` -> `SUPERSEDED` within 48h when a 12-digit `RRN` debit matches `(last4, normalizedMerchant, amount)`, or `EXPIRED` 48h after scheduled debit date).
   - `MANDATE_REGISTRATION`: `UMN` / `Mandate Ref` alerts with `"mandate registered"` or `"max amount"` (including the `15,000 INR` AFA cap), adding `0 INR` to spend and bank debits.
   - `CREDIT_CARD_UPI_SPEND`: UPI alerts referencing `"RuPay Credit Card"` or `"Avl Limit"`, tracked under card liability (`Available Limit`) without changing bank balances.
   - `INTERNAL_TRANSFER`: Credit card bill settlements (issuer VPAs or paired `RRN` receipts) and bank-to-wallet loads, updating account balances/card limits while excluded from net spend totals.
2. **Passbook Privacy & Security Invariants:**
   - Store strictly masked `last4` digits (`AccountMaskValidator`); never store full card/account numbers or log SMS bodies/OTPs/amounts.
   - SQLCipher master wrapping key in Android Keystore must keep `setUserAuthenticationRequired(false)` so biometric changes never invalidate the encrypted database.
   - Every Passbook row preserves `sourceSmsId` linking back to `All Messages`.

## Verification Commands
- Run `./gradlew verifyNative16KbAlignment :core:model:test :core:common:test :intelligence:extractors:test :core:security:testOfflineDebugUnitTest :feature:backup:testOfflineDebugUnitTest testDebugUnitTest`
- Run `./gradlew :app:lintDebug assembleDebug assembleDebugAndroidTest`
- Run `./scripts/ci/verify_restricted_onboarding.sh --self-test` and `dotnet test CalculatorApp.slnx`.
