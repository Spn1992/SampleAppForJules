# Release Guide (`docs/RELEASE_GUIDE.md`)

## 1. Product Flavors

| Flavor | Application ID | Network Permissions | Intended Use |
|---|---|---|---|
| `standard` | `com.MySMSApp.privatesms` | `INTERNET`, `ACCESS_NETWORK_STATE` (scoped to `:feature:backup` Drive E2EE backup) | Daily driver with optional Google Drive `appDataFolder` + local SAF backups |
| `offline` | `com.MySMSApp.privatesms.offline` | **None** (`INTERNET` stripped at manifest level) | Strict air-gapped / zero-network sideload builds (local SAF backups only) |

## 2. Building Debug & Release Artifacts

```bash
# Build debug APKs for both flavors
./gradlew assembleStandardDebug assembleOfflineDebug

# Run full verification suite before cutting a release
./gradlew test lintDebug :app:lintStandardDebug :app:lintOfflineDebug
```

## 3. Signing & R8 Notes

- Release builds enable R8 (`isMinifyEnabled = true`, `isShrinkResources = true`) with `proguard-rules.pro` preserving SQLCipher JNI bindings, Tink keyset serialization classes, and Room generated adapters while stripping `android.util.Log.d/v` calls.
- Never commit `.jks` or `.keystore` files or signing passwords to Git; pass signing credentials via CI secrets or untracked `local.properties`.
