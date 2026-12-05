# Verified Dependencies Inventory

All dependencies added for the Android multi-module project (`:app`, `:core:model`, `:core:security`, `:core:designsystem`, `:feature:backup`) are actively maintained, permissively licensed, and scoped to the narrowest required Gradle module and flavor.

| Dependency | Version | License | Module Scope | Purpose & Security Notes |
|---|---|---|---|---|
| `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | All Android/Kotlin modules | Kotlin language runtime, coroutines, Compose compiler plugin |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.7.3` | Apache-2.0 | `:core:model`, `:core:security`, `:feature:backup` | Type-safe JSON serialization for `.psmsbak` headers and encrypted payloads |
| `com.google.crypto.tink:tink-android` | `1.15.0` | Apache-2.0 | `:core:security` | Authenticated `AES-256-GCM` AEAD encryption (`AesGcmJce`) with Associated Data |
| `org.bouncycastle:bcprov-jdk18on` | `1.78.1` | MIT-style (Bouncy Castle License) | `:core:security` | Memory-hard `Argon2id` (`Argon2BytesGenerator`) key derivation |
| `androidx.documentfile:documentfile` | `1.0.1` | Apache-2.0 | `:feature:backup` | Storage Access Framework (`DocumentFile`) tree traversal and rotation |
| `androidx.work:work-runtime-ktx` | `2.9.1` | Apache-2.0 | `:feature:backup` | Unattended scheduled SAF backups (`PeriodicWorkRequest`, offline-capable) |
| `androidx.compose:compose-bom` | `2024.09.03` | Apache-2.0 | `:core:designsystem`, `:feature:backup`, `:app` | Material 3 UI components for Backup & Restore settings |
| `com.squareup.okhttp3:okhttp` | `4.12.0` | Apache-2.0 | `:feature:backup` (`standardImplementation` ONLY) | HTTPS REST client for optional Google Drive `drive.file` / `drive.appdata` sync; excluded from `offline` flavor and all non-backup modules |
| `org.robolectric:robolectric` | `4.13` | MIT / Apache-2.0 | `:feature:backup` (`testImplementation`) | Local JVM Android framework, SAF, WorkManager, Compose UI, and headless native graphics screenshot verification |
