package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ThemePreferenceStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `defaults to SYSTEM and dynamicColor false, updates immediately, and persists across store instances`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val dataStoreFile = File(tempFolder.newFolder("theme_prefs"), "mysms_theme_prefs.preferences_pb")

            val firstDataStore =
                PreferenceDataStoreFactory.create(
                    scope = backgroundScope,
                    produceFile = { dataStoreFile },
                )
            val store1 =
                DataStoreThemePreferenceStore(
                    dataStore = firstDataStore,
                    ioDispatcher = dispatcher,
                )

            assertEquals(ThemePreference.SYSTEM, store1.currentThemeStateSync().themePreference)
            assertFalse(store1.currentThemeStateSync().dynamicColor)

            store1.setThemePreference(ThemePreference.AMOLED)
            store1.setDynamicColor(true)

            assertEquals(ThemePreference.AMOLED, store1.themeState.value.themePreference)
            assertTrue(store1.themeState.value.dynamicColor)

            // Re-instantiate store over the same DataStore to simulate fresh collector / restart
            val store2 =
                DataStoreThemePreferenceStore(
                    dataStore = firstDataStore,
                    ioDispatcher = dispatcher,
                )

            val persisted =
                store2.themeState.first {
                    it.themePreference == ThemePreference.AMOLED && it.dynamicColor
                }
            assertEquals(ThemePreference.AMOLED, persisted.themePreference)
            assertTrue(persisted.dynamicColor)
        }
}
