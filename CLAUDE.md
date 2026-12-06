# CLAUDE.md — Claude Code Project Memory

See [`AGENTS.md`](./AGENTS.md) and [`SPEC.md`](./SPEC.md) for the authoritative specification, architecture guardrails, and Phase 1–8 delivery workflow.

## Quick Summary
- **App**: `MySMSApp` (`com.mysmsapp.privatesms`) — offline-first, privacy-first Android default SMS/MMS replacement for SMS Organizer.
- **Single-source branding**: Edit `gradle.properties` (`appName`, `applicationId`, `companyName`) before initial release; convention plugins in `build-logic/` propagate values to Android manifests and resources.
- **Legacy .NET baseline**: Archived from commit `0f87f2869deb1eb6961e539f46e6e9107a020acd` onto `legacy/dotnet-calculator` following owner sign-off per `SPEC.md` Section 12.
- **Flavors**:
  - `standard`: Local SAF backup + optional E2E-encrypted Google Drive (`appDataFolder`) backup in `:feature:backup` (sole module permitted network access).
  - `offline`: Strictly zero `android.permission.INTERNET` and zero HTTP clients anywhere in the APK.
- **Key Guardrails**:
  - SQLCipher key in `:core:security` / `:core:database` MUST keep `setUserAuthenticationRequired(false)`.
  - No analytics, ads, trackers, cloud AI APIs, or GPL/AGPL dependencies.
  - Private anonymised SMS test fixtures belong only in `sms_samples/private/` (gitignored).
  - Keep `docs/DEVELOPMENT_STATUS.md` and all 18 Section 13 documents accurate at every phase boundary.
