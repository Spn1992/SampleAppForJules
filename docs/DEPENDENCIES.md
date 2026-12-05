# Dependencies Registry

All dependencies are audited for maintenance status, Apache-2.0 / MIT / BSD licensing, Android `minSdk 26` compatibility, and offline-only operation (zero analytics, ads, or network client SDKs).

| Artifact | Version | License | Purpose |
|---|---|---|---|
| `org.jetbrains.kotlin:*` | `2.0.21` | Apache-2.0 | Kotlin language, Compose compiler plugin, and serialization plugin |
| `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | Structured concurrency and StateFlow |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.7.3` | Apache-2.0 | Offline parsing of versioned DLT & intent JSON rule packs |
| `androidx.compose:compose-bom` | `2024.10.01` | Apache-2.0 | Material 3 UI, adaptive layouts, and Compose UI tests |
| `androidx.room:room-*` | `2.6.1` | Apache-2.0 | Typed local SQLite persistence with explicit non-destructive migrations |
| `net.zetetic:sqlcipher-android` | `4.6.1` | BSD-style | Encrypted-at-rest SQLite database engine |
| `androidx.sqlite:sqlite-ktx` | `2.4.0` | Apache-2.0 | `SupportSQLiteOpenHelper` integration for Room + SQLCipher |
| `junit:junit` | `4.13.2` | EPL-1.0 | Deterministic unit and golden-file testing |
| `org.robolectric:robolectric` | `4.14.1` | MIT | Local Android framework & native-graphics Compose UI testing |
| `io.github.takahirom.roborazzi:*` | `1.32.2` | Apache-2.0 | Headless visual screenshot verification for Compose UI |
