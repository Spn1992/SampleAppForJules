# Verified Dependencies

Per `SPEC.md` Section 3, every Gradle plugin and library dependency is audited for active maintenance, permissive open-source licensing, compatibility with `minSdk 26` / `compileSdk 35`, and absence of network/telemetry side effects before inclusion in `gradle/libs.versions.toml`.

| Dependency / Plugin | Coordinate | Version | License | Scope | Purpose |
|---|---|---|---|---|---|
| Android Gradle Plugin | `com.android.library` | `8.5.2` | Apache-2.0 | Build plugin | Builds `:core:telephony` and `:feature:backup` Android libraries (`minSdk 26`, `compileSdk 35`). |
| Kotlin Android Plugin & Stdlib | `org.jetbrains.kotlin.android` | `2.0.21` | Apache-2.0 | Build / Runtime | Kotlin 2.0 language support including `@JvmInline value class` (`EpochMillis`, `RestoreFingerprint`). |
| JUnit Jupiter (JUnit 5) | `org.junit.jupiter:junit-jupiter-*` | `5.11.3` | EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Pure JVM unit tests for timestamp normalization, retention cutoffs, address canonicalization, and restore fingerprints. |
| JUnit 4 + Vintage Engine | `junit:junit` / `org.junit.vintage:junit-vintage-engine` | `4.13.2` / `5.11.3` | EPL-1.0 / EPL-2.0 | `testImplementation` / `testRuntimeOnly` | Executes `@RunWith(RobolectricTestRunner::class)` tests alongside JUnit 5 on JUnit Platform. |
| Robolectric | `org.robolectric:robolectric` | `4.14.1` | MIT / Apache-2.0 | `testImplementation` | Local Android framework simulation for `ContentResolver`, `Cursor`, `ContentValues`, `Telephony.Mms`, and streaming `Part` file descriptors. |
| AndroidX Test Core KTX | `androidx.test:core-ktx` | `1.6.1` | Apache-2.0 | `testImplementation` | Provides `ApplicationProvider.getApplicationContext()` in Robolectric tests. |
