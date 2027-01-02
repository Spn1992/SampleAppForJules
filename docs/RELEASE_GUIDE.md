# Release & Signing Guide (`docs/RELEASE_GUIDE.md`)

## 1. Product Flavors & `applicationId` Immutability Warning
Per the official [Android Guide for App Modules](https://developer.android.com/build/configure-app-module) and `SPEC.md` Section 0:

| Flavor | Application ID | Network Permissions | Intended Use |
|---|---|---|---|
| `standard` | `com.mysmsapp.privatesms` | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped exclusively to `:feature:backup` Drive E2EE backup) | Daily driver with optional Google Drive `appDataFolder` + local SAF backups |
| `offline` | `com.mysmsapp.privatesms.offline` | **None** (`INTERNET` and `ACCESS_NETWORK_STATE` stripped at manifest level) | Strict air-gapped / zero-network sideload builds (local SAF backups only) |

- If you want a custom reverse-DNS package identifier or custom `appName`, edit **`gradle.properties` BEFORE signing and installing your first production release**.
- **NEVER change `applicationId` after the first signed release**, or Android / Google Play will treat updates as an unrelated app, breaking upgrades and stranding your encrypted SQLCipher database and Tink attachment store.

---

## 2. Production Keystore Setup (Outside Version Control)
**Never commit `.jks`, `.keystore`, or `keystore.properties` files** (all are blocked in `.gitignore`).

1. Generate a 4096-bit RSA or ECDSA P-256 signing keystore stored in an encrypted password manager / hardware token backup:
   ```bash
   keytool -genkeypair -v \
     -keystore ~/secrets/privatesms-release.jks \
     -keyalg RSA -keysize 4096 -validity 10000 \
     -alias privatesms_upload
   ```
2. Record the SHA-256 signing certificate fingerprint so sideload users can verify APK authenticity:
   ```bash
   keytool -list -v -keystore ~/secrets/privatesms-release.jks -alias privatesms_upload | grep "SHA256:"
   ```
3. Supply signing credentials at release build time:
   - **Local builds**: Set environment variables (`ORG_GRADLE_PROJECT_RELEASE_STORE_FILE`, `ORG_GRADLE_PROJECT_RELEASE_STORE_PASSWORD`, `ORG_GRADLE_PROJECT_RELEASE_KEY_ALIAS`, `ORG_GRADLE_PROJECT_RELEASE_KEY_PASSWORD`) or an untracked `signing.properties` file wired in `AndroidApplicationConventionPlugin`.
   - **Automated GitHub Releases (`.github/workflows/release.yml`)**:
     1. Create a protected GitHub Environment named **`release`** (**Settings → Environments → New environment → `release`**):
        - Configure **Required reviewers** so maintainers must explicitly approve both `sign-and-package` (signing secret access) and `publish-release` (GitHub Release publication).
        - Configure **Deployment branches and tags** to allow only the repository's default branch and `v*` tags.
     2. Store (or migrate from repository-wide scope) all four production signing secrets inside the **`release`** environment scope:
        - `RELEASE_KEYSTORE_BASE64` (`base64 -w 0 ~/secrets/privatesms-release.jks`)
        - `RELEASE_STORE_PASSWORD`
        - `RELEASE_KEY_ALIAS`
        - `RELEASE_KEY_PASSWORD`
        Both `sign-and-package` and `publish-release` declare `environment: release`. The release workflow fails immediately if any secret is unset and never falls back to an ephemeral keystore.

---

## 3. Release Hardening & Pre-Release Verification Checklist
Before producing any release APK or AAB:

1. **Run Full Static, Checksum, License, Alignment, Unit & Roborazzi Verification**:
   ```bash
   ./scripts/ci/verify_gradle_gates.sh --max-workers=2
   ```
   This runs all build, test (unit/Robolectric/Compose tests plus Roborazzi golden screenshot verification), and static stages. For release-only local verification (isolation gates, serialized release APK assembly, and 16 KB alignment without debug or AndroidTest APKs), run:
   ```bash
   ./scripts/ci/verify_gradle_gates.sh --stage release-build --max-workers=2
   ```
2. **Verify Release R8 Shrinking, Narrow Tink Seeds, Log Stripping & Metadata Stripping**:
   - `isMinifyEnabled = true` and `isShrinkResources = true` are active on `release` buildTypes in `AndroidApplicationConventionPlugin`, with `dependenciesInfo.includeInApk = false`, `dependenciesInfo.includeInBundle = false`, and `vcsInfo.include = false` omitting `sdkDependencyData.pb` and `META-INF/version-control-info.textproto`.
   - `core/logging/consumer-rules.pro` and `app/proguard-rules.pro` strip `PrivacySafeLogger` logcat calls and non-fatal `android.util.Log` (`v`, `d`, `i`, `w`, `e`) via `-assumenosideeffects` while preserving SQLCipher JNI bindings, and `core/security/consumer-rules.pro` scopes Tink keeps narrowly to registered key managers and active protobuf messages.
3. **Verify `offline` Release APK Contains Zero Network Permissions**:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/aapt2 dump permissions app/build/outputs/apk/offline/release/app-offline-release*.apk
   ```
   Confirm `android.permission.INTERNET` does **not** appear.
4. **Verify APK Signature v2/v3**:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/apksigner verify --verbose --print-certs app-standard-release.apk
   ```

---

## 4. Automated Tag-Triggered GitHub Releases (`.github/workflows/release.yml`)
1. Update `versionName` and `versionCode` in `gradle.properties` and commit the change.
2. Push a semantic version tag matching `v<versionName>` (for example, `v0.1.0` when `versionName=0.1.0`):
   ```bash
   git tag -a v0.1.0 -m "Release v0.1.0"
   git push origin v0.1.0
   ```
   You can also trigger `.github/workflows/release.yml` manually via `workflow_dispatch`, subject to strict ref guardrails:
   - Manual dispatch is **only** permitted when run from the repository's default branch or an existing `v*` tag. Runs triggered from unreviewed feature branches fail immediately in `validate-version` before `sign-and-package` requests `release` environment approval or accesses signing secrets.
   - If `inputs.tag` (or the default `v<versionName>` tag) already exists in Git and points to a different commit than the checked-out commit, `validate-version` fails with an error.
   - **Automatic Pre-Release Classification (`vX.Y.Z-*`)**: Semver pre-release tags such as `v0.1.0-rc.1` or `v0.2.0-beta.1` are automatically detected in `validate-version` (`is_prerelease=true`) on both tag `push` and `workflow_dispatch` runs. `publish-release` passes `--prerelease --latest=false` during draft creation, draft retries, and draft promotion so pre-release tags publish as GitHub Pre-releases and never replace the current **Latest** stable release. Stable tags (`vX.Y.Z`) continue to publish as stable **Latest** releases unless `inputs.prerelease` is explicitly set to `true` via `workflow_dispatch`.
3. The workflow validates the ref and confirms that the Git tag matches `gradle.properties`, runs the unprivileged parallel verification suite (`verify-quick-and-version` with `gitleaks` and `verify_action_pins.sh`, sharded `verify-unit-tests` and `verify-roborazzi-tests`, `verify-android-lint` running `./scripts/ci/verify_gradle_gates.sh --stage static` with `STATIC_TRACK=lint-standard` for `standardRelease` Android Lint, `verify-android-lint-offline` running `./scripts/ci/verify_gradle_gates.sh --stage static` with `STATIC_TRACK=lint-offline` for `offlineRelease` Android Lint, and `verify-static-and-sbom` running `./scripts/ci/verify_gradle_gates.sh --stage static` with `STATIC_TRACK=quality-and-sbom` for Detekt, Spotless, Licensee, and `generateReleaseCycloneDxSbom`, plus `osv-scanner`), pauses for **`release` environment approval** before running `sign-and-package` (which requires all four environment-scoped signing secrets, runs `./scripts/ci/verify_gradle_gates.sh --stage release-build` for isolation gates, serialized release R8 assembly, and 16 KB alignment, and verifies `apksigner`, `zipalign`, `aapt2`, R8 Tink `seeds.txt`, and `SHA256SUMS.txt`), and then runs `publish-release` (also protected by `environment: release`) using an **idempotent draft-then-publish** flow:
   - Checks `gh release view "$RELEASE_TAG" --json isDraft` **before** emitting provenance attestations.
   - Creates a draft GitHub Release (`gh release create --draft`) and uploads all five release assets (`app-standard-release.apk`, `app-offline-release.apk`, `standardRelease.cdx.json`, `offlineRelease.cdx.json`, `SHA256SUMS.txt`).
   - Emits GitHub build provenance attestations via `actions/attest-build-provenance@v2` only after draft creation and asset upload succeed.
   - Promotes the draft to a published GitHub Release (`gh release edit "$RELEASE_TAG" --draft=false`) containing:
     - `app-standard-release.apk`
     - `app-offline-release.apk`
     - `standardRelease.cdx.json`
     - `offlineRelease.cdx.json`
     - `SHA256SUMS.txt`
     - Release notes with the production signing certificate SHA-256 fingerprint.
4. **Retry Recovery for Partially Failed Releases**:
   - If `publish-release` fails mid-way (for example, due to a transient GitHub API or network error after creating the draft or uploading assets), rerun the failed job in GitHub Actions.
   - Intermediate `release-sboms` and `release-bundle` workflow artifacts expire after **14 days**; if an approval wait or retry exceeds 14 days, start a new release workflow run.
   - `publish-release` detects the existing draft release (`isDraft=true`), refreshes the release notes with `gh release edit`, re-uploads all five assets with `gh release upload --clobber` (avoiding `already_exists` errors), emits provenance attestations, and promotes the draft with `gh release edit --draft=false`.
   - If a non-draft release already exists for `$RELEASE_TAG` (`isDraft=false`), rerunning `publish-release` fails cleanly before emitting duplicate attestations or modifying published assets.

> **Note on Pull Request CI Artifacts**: All runs of `.github/workflows/ci.yml` always sign verification APKs with an ephemeral keystore and upload them as `apk-standard-ci-ephemeral` and `apk-offline-ci-ephemeral` (with a `sha256sums-ci-ephemeral` manifest). Production signing secrets are never read in CI; only GitHub Releases published by `.github/workflows/release.yml` are production-signed.

---

## 5. Distribution Paths

### Path A: Personal Sideload (Primary Mode in `SPEC.md` Section 0)
1. Download `app-standard-release.apk` (or `app-offline-release.apk` if you only want local SAF backups) and `SHA256SUMS.txt` from the official GitHub Release.
2. **Verify SHA-256 checksums** before installing:
   ```bash
   sha256sum -c SHA256SUMS.txt
   ```
   If you downloaded only a single flavor APK alongside `SHA256SUMS.txt`, pass `--ignore-missing`:
   ```bash
   sha256sum -c --ignore-missing SHA256SUMS.txt
   ```
3. **Verify GitHub build provenance attestations** using the [GitHub CLI (`gh`)](https://cli.github.com/):
   ```bash
   gh attestation verify app-standard-release.apk --repo Spn1992/SampleAppForJules
   gh attestation verify app-offline-release.apk --repo Spn1992/SampleAppForJules
   gh attestation verify standardRelease.cdx.json --repo Spn1992/SampleAppForJules
   gh attestation verify offlineRelease.cdx.json --repo Spn1992/SampleAppForJules
   ```
4. **Verify APK signature and signing certificate fingerprint** against the SHA-256 fingerprint published in the GitHub Release notes:
   ```bash
   $ANDROID_HOME/build-tools/35.0.0/apksigner verify --verbose --print-certs app-standard-release.apk
   ```
5. Copy the verified APK to your Android 14 phone and install via `adb install app-offline-release.apk` or your file manager.
6. Note on Android 13–15 Restricted Settings for sideloaded APKs:
   - If Android greys out special permissions on a sideloaded APK, `MySMSApp`'s guided Restricted Settings onboarding (`:feature:onboarding`) walks you through **System Settings → Apps → MySMSApp → top-right `⋮` menu → Allow restricted settings** and automatically resumes `RoleManager.ROLE_SMS` setup.

### Path B: Optional Google Play Publishing (`SPEC.md` Section 5.5)
If publishing to Google Play in Phase 8:
1. Upload a signed Android App Bundle (`./gradlew bundleStandardRelease`).
2. Complete the **Play Console Permissions Declaration Form** selecting *Default SMS handler* as core functionality (demonstrating `RoleManager.ROLE_SMS` onboarding, full SMS/MMS conversation support, and immediate cessation of SMS reads when no longer default).
3. Complete the **Data Safety Form** matching [`docs/PRIVACY_POLICY.md`](PRIVACY_POLICY.md) (zero developer server collection, zero third-party sharing, client-side AES-256-GCM E2E encrypted user Drive backup).
