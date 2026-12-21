package com.mysmsapp.privatesms

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.DataStoreThemePreferenceStore
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.SharedPreferencesOtpExpiryBackupContributor
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThemePreferenceBackupContributorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun isolatedDataStoreContext(name: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val dir = tempFolder.newFolder(name)
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this

            override fun getFilesDir(): File = dir
        }
    }

    @Test
    fun `managedKeys are all allowlisted by BackupSettingsAllowlist`() {
        val store = DataStoreThemePreferenceStore(isolatedDataStoreContext("allowlist_check"), Dispatchers.Unconfined)
        val contributor = ThemePreferenceBackupContributor(store)

        assertEquals(
            setOf(
                ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE,
                ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR,
            ),
            contributor.managedKeys,
        )
        contributor.managedKeys.forEach { key ->
            assertTrue("Expected $key to be allowlisted", BackupSettingsAllowlist.isAllowedKey(key))
        }
    }

    @Test
    fun `round-trip export and restore updates DataStoreThemePreferenceStore immediately and persists`() =
        runBlocking {
            val sourceContext = isolatedDataStoreContext("roundtrip_source")
            val sourceStore = DataStoreThemePreferenceStore(sourceContext, Dispatchers.Unconfined)
            val sourceContributor = ThemePreferenceBackupContributor(sourceStore)

            val targetContext = isolatedDataStoreContext("roundtrip_target")
            val targetStore = DataStoreThemePreferenceStore(targetContext, Dispatchers.Unconfined)
            val targetContributor = ThemePreferenceBackupContributor(targetStore)

            for (preference in ThemePreference.entries) {
                val dynamicEnabled = preference == ThemePreference.DARK || preference == ThemePreference.AMOLED
                sourceStore.setThemePreference(preference)
                sourceStore.setDynamicColor(dynamicEnabled)

                val exported = sourceContributor.exportPreferences()
                assertEquals(preference.name, exported[ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE])
                assertEquals(dynamicEnabled.toString(), exported[ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR])

                val appliedCount = targetContributor.restorePreferences(exported)
                assertEquals(2, appliedCount)

                // Immediate in-memory & StateFlow reflection without app restart
                assertEquals(preference, targetStore.currentThemeStateSync().themePreference)
                assertEquals(dynamicEnabled, targetStore.currentThemeStateSync().dynamicColor)
                assertEquals(preference, targetStore.themeState.value.themePreference)
                assertEquals(dynamicEnabled, targetStore.themeState.value.dynamicColor)
            }

            // Re-instantiate store over the same isolated DataStore to verify disk persistence
            val reloadedStore = DataStoreThemePreferenceStore(targetContext, Dispatchers.Unconfined)
            val persisted =
                reloadedStore.themeState.first {
                    it.themePreference == ThemePreference.AMOLED && it.dynamicColor
                }
            assertEquals(ThemePreference.AMOLED, persisted.themePreference)
            assertTrue(persisted.dynamicColor)
        }

    @Test
    fun `restorePreferences normalizes whitespace and case for valid values`() =
        runBlocking {
            val store = DataStoreThemePreferenceStore(isolatedDataStoreContext("normalize"), Dispatchers.Unconfined)
            val contributor = ThemePreferenceBackupContributor(store)

            val applied =
                contributor.restorePreferences(
                    mapOf(
                        ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE to "  amoled  ",
                        ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR to "  TRUE ",
                    ),
                )

            assertEquals(2, applied)
            assertEquals(ThemePreference.AMOLED, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)
        }

    @Test
    fun `restorePreferences handles missing keys from legacy backups without overwriting existing state`() =
        runBlocking {
            val store = DataStoreThemePreferenceStore(isolatedDataStoreContext("legacy_missing"), Dispatchers.Unconfined)
            val contributor = ThemePreferenceBackupContributor(store)
            store.setThemePreference(ThemePreference.DARK)
            store.setDynamicColor(true)

            // Empty legacy settings map
            assertEquals(0, contributor.restorePreferences(emptyMap()))
            assertEquals(ThemePreference.DARK, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)

            // Partial backup with only theme_preference
            assertEquals(
                1,
                contributor.restorePreferences(
                    mapOf(ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE to ThemePreference.LIGHT.name),
                ),
            )
            assertEquals(ThemePreference.LIGHT, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)

            // Partial backup with only dynamic_color
            assertEquals(
                1,
                contributor.restorePreferences(
                    mapOf(ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR to "false"),
                ),
            )
            assertEquals(ThemePreference.LIGHT, store.currentThemeStateSync().themePreference)
            assertFalse(store.currentThemeStateSync().dynamicColor)
        }

    @Test
    fun `restorePreferences safely ignores invalid or unknown values without corrupting stored preferences`() =
        runBlocking {
            val store = DataStoreThemePreferenceStore(isolatedDataStoreContext("invalid_values"), Dispatchers.Unconfined)
            val contributor = ThemePreferenceBackupContributor(store)
            store.setThemePreference(ThemePreference.DARK)
            store.setDynamicColor(true)

            val appliedInvalidBoth =
                contributor.restorePreferences(
                    mapOf(
                        ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE to "NEON_RAINBOW",
                        ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR to "yes",
                        "vault_pin_hash" to "should_be_ignored",
                    ),
                )
            assertEquals(0, appliedInvalidBoth)
            assertEquals(ThemePreference.DARK, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)

            val appliedBlank =
                contributor.restorePreferences(
                    mapOf(
                        ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE to "   ",
                        ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR to "",
                    ),
                )
            assertEquals(0, appliedBlank)
            assertEquals(ThemePreference.DARK, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)

            // One valid key + one invalid key applies only the valid key
            val appliedMixed =
                contributor.restorePreferences(
                    mapOf(
                        ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE to ThemePreference.AMOLED.name,
                        ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR to "1",
                    ),
                )
            assertEquals(1, appliedMixed)
            assertEquals(ThemePreference.AMOLED, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)
        }

    @Test
    fun `Hilt SingletonComponent multibinds ThemePreferenceBackupContributor alongside OTP contributor`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val entryPoint =
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    BackupExternalPreferencesEntryPoint::class.java,
                )
            val contributors = entryPoint.externalPreferencesContributors()
            val themeStore = entryPoint.themePreferenceStore()

            val themeContributor = contributors.filterIsInstance<ThemePreferenceBackupContributor>().singleOrNull()
            val otpContributor = contributors.filterIsInstance<SharedPreferencesOtpExpiryBackupContributor>().singleOrNull()

            assertTrue(
                "Expected ThemePreferenceBackupContributor to be multibound into Hilt Set",
                themeContributor != null,
            )
            assertTrue(
                "Expected SharedPreferencesOtpExpiryBackupContributor to remain multibound into Hilt Set",
                otpContributor != null,
            )

            val previousState = themeStore.currentThemeStateSync()
            try {
                themeStore.setThemePreference(ThemePreference.LIGHT)
                themeStore.setDynamicColor(false)
                withTimeout(5_000L) {
                    themeStore.themeState.first { state ->
                        state.themePreference == ThemePreference.LIGHT && !state.dynamicColor
                    }
                }

                val exported = themeContributor!!.exportPreferences()
                assertEquals("LIGHT", exported[ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE])
                assertEquals("false", exported[ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR])

                val restored =
                    themeContributor.restorePreferences(
                        mapOf(
                            ThemePreferenceBackupContributor.KEY_THEME_PREFERENCE to "AMOLED",
                            ThemePreferenceBackupContributor.KEY_DYNAMIC_COLOR to "true",
                        ),
                    )
                assertEquals(2, restored)
                val settled =
                    withTimeout(5_000L) {
                        themeStore.themeState.first { state ->
                            state.themePreference == ThemePreference.AMOLED && state.dynamicColor
                        }
                    }
                assertEquals(ThemePreference.AMOLED, settled.themePreference)
                assertTrue(settled.dynamicColor)
                assertEquals(ThemePreference.AMOLED, themeStore.currentThemeStateSync().themePreference)
                assertTrue(themeStore.currentThemeStateSync().dynamicColor)
            } finally {
                themeStore.setThemePreference(previousState.themePreference)
                themeStore.setDynamicColor(previousState.dynamicColor)
            }
        }
}
