# Release Guide

## Building Debug & Release Artifacts

- **Offline Flavor (No `INTERNET` permission — recommended for sideloading):**
  - Debug APK: `./gradlew assembleOfflineDebug`
  - Release APK (R8 full mode + debug log stripping): `./gradlew assembleOfflineRelease`
- **Standard Flavor (Includes `:feature:backup` Drive capability):**
  - Debug APK: `./gradlew assembleStandardDebug`
  - Release APK: `./gradlew assembleStandardRelease`

## Pre-Release Verification Gate
Always run `./gradlew checkArchitectureGates verifyMergedManifestPermissions` and the full unit/Robolectric + Android Lint suite prior to signing any release APK or AAB. Never commit `.jks` or `.keystore` files to git.
