# Dependencies & License Inventory

All dependencies are maintained, permissive open-source libraries (Apache-2.0) with zero analytics, ad, or network SDKs.

| Artifact | Version | License | Purpose |
|---|---|---|---|
| `org.jetbrains.kotlin:kotlin-stdlib` / Compose plugin | `2.0.21` | Apache-2.0 | Kotlin language, coroutines & Compose compiler |
| `org.jetbrains.kotlinx:kotlinx-coroutines-*` | `1.9.0` | Apache-2.0 | Structured concurrency & `StateFlow` |
| `androidx.compose:compose-bom` (`ui`, `material3`, `material-icons-extended`) | `2024.10.01` | Apache-2.0 | Accessible Material 3 Compose UI & Stitch design implementation |
| `androidx.lifecycle:lifecycle-runtime-compose` / `viewmodel-compose` | `2.8.7` | Apache-2.0 | `LifecycleResumeEffect` foreground observation & MVVM state |
| `androidx.activity:activity-compose` | `1.9.3` | Apache-2.0 | `rememberLauncherForActivityResult` & edge-to-edge host |
| `androidx.navigation:navigation-compose` | `2.8.4` | Apache-2.0 | Onboarding, Inbox, and Settings navigation |
| `androidx.datastore:datastore-preferences` | `1.1.1` | Apache-2.0 | Local onboarding completion state persistence |
| `com.google.dagger:hilt-android` / `androidx.hilt:hilt-navigation-compose` | `2.52` / `1.2.0` | Apache-2.0 | Compile-time dependency injection |
| `junit:junit` | `4.13.2` | EPL-1.0 | Unit testing framework (test-only) |
| `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | Multi-API (28, 33, 34, 35) Android & native-graphics Compose UI testing (test-only) |
| `app.cash.turbine:turbine` | `1.2.0` | Apache-2.0 | Coroutine `Flow` testing (test-only) |
| `androidx.test.uiautomator:uiautomator` | `2.3.0` | Apache-2.0 | End-to-end instrumentation testing for restricted settings (androidTest-only) |
