package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `retries transient FileNotFoundException and loads persisted theme state`() =
        runTest {
            val attempts = AtomicInteger(0)
            val flakyStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            if (attempts.incrementAndGet() == 1) {
                                throw FileNotFoundException("simulated concurrent edit race")
                            }
                            emit(
                                preferencesOf(
                                    stringPreferencesKey("theme_preference") to ThemePreference.DARK.name,
                                    booleanPreferencesKey("dynamic_color") to true,
                                ),
                            )
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        transform(preferencesOf())
                }

            val store =
                DataStoreThemePreferenceStore(
                    dataStore = flakyStore,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertEquals(2, attempts.get())
            assertEquals(ThemePreference.DARK, store.currentThemeStateSync().themePreference)
            assertTrue(store.currentThemeStateSync().dynamicColor)
        }

    @Test
    fun `handles persistent FileNotFoundException without crashing and keeps default theme state`() =
        runTest {
            val attempts = AtomicInteger(0)
            val brokenStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            attempts.incrementAndGet()
                            throw FileNotFoundException("simulated deleted dataDir")
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        transform(preferencesOf())
                }

            val store =
                DataStoreThemePreferenceStore(
                    dataStore = brokenStore,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertEquals(4, attempts.get())
            assertEquals(ThemePreference.SYSTEM, store.currentThemeStateSync().themePreference)
            assertFalse(store.currentThemeStateSync().dynamicColor)
        }

    @Test
    fun `does not mutate in-memory state when dataStore edit throws IOException`() =
        runTest {
            val failingWriteStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            emit(
                                preferencesOf(
                                    stringPreferencesKey("theme_preference") to ThemePreference.LIGHT.name,
                                    booleanPreferencesKey("dynamic_color") to false,
                                ),
                            )
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        throw IOException("simulated disk write failure")
                }

            val store =
                DataStoreThemePreferenceStore(
                    dataStore = failingWriteStore,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertEquals(ThemePreference.LIGHT, store.currentThemeStateSync().themePreference)
            assertFalse(store.currentThemeStateSync().dynamicColor)

            var themeWriteError: IOException? = null
            try {
                store.setThemePreference(ThemePreference.DARK)
            } catch (error: IOException) {
                themeWriteError = error
            }
            assertTrue(themeWriteError is IOException)
            assertEquals(ThemePreference.LIGHT, store.currentThemeStateSync().themePreference)
            assertEquals(ThemePreference.LIGHT, store.themeState.value.themePreference)

            var dynamicColorWriteError: IOException? = null
            try {
                store.setDynamicColor(true)
            } catch (error: IOException) {
                dynamicColorWriteError = error
            }
            assertTrue(dynamicColorWriteError is IOException)
            assertFalse(store.currentThemeStateSync().dynamicColor)
            assertFalse(store.themeState.value.dynamicColor)
        }
}
