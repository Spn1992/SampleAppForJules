package com.mysmsapp.privatesms.core.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class MirroredPreferencesDataStoreTest {
    private val valueKey = stringPreferencesKey("value")

    @Test
    fun `updates in-memory state only after dataStore edit succeeds`() =
        runTest {
            var observedSyncDuringEdit: String? = null
            var observedFlowDuringEdit: String? = null
            lateinit var mirrored: MirroredPreferencesDataStore<String>

            val store =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = emptyFlow()

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                        observedSyncDuringEdit = mirrored.currentStateSync()
                        observedFlowDuringEdit = mirrored.state.value
                        return transform(preferencesOf())
                    }
                }

            mirrored =
                MirroredPreferencesDataStore(
                    dataStore = store,
                    initialState = "initial",
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    readState = { prefs -> prefs[valueKey] ?: "initial" },
                    onReadError = { current, _ -> current },
                )

            mirrored.edit(
                transformPreferences = { prefs -> prefs[valueKey] = "updated" },
                transformState = { "updated" },
            )

            assertEquals("initial", observedSyncDuringEdit)
            assertEquals("initial", observedFlowDuringEdit)
            assertEquals("updated", mirrored.currentStateSync())
            assertEquals("updated", mirrored.state.value)
        }

    @Test
    fun `preserves prior in-memory state when dataStore edit throws IOException`() =
        runTest {
            val failingStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> = flow { emit(preferencesOf(valueKey to "persisted")) }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        throw IOException("disk full")
                }

            val mirrored =
                MirroredPreferencesDataStore(
                    dataStore = failingStore,
                    initialState = "initial",
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    readState = { prefs -> prefs[valueKey] ?: "initial" },
                    onReadError = { current, _ -> current },
                )

            assertEquals("persisted", mirrored.currentStateSync())
            assertEquals("persisted", mirrored.state.value)

            var thrown: IOException? = null
            try {
                mirrored.edit(
                    transformPreferences = { prefs -> prefs[valueKey] = "new-value" },
                    transformState = { "new-value" },
                )
            } catch (error: IOException) {
                thrown = error
            }

            assertInstanceOf(IOException::class.java, thrown)
            assertEquals("persisted", mirrored.currentStateSync())
            assertEquals("persisted", mirrored.state.value)
        }

    @Test
    fun `retries transient IOException up to 3 times and resolves persisted state`() =
        runTest {
            val attempts = AtomicInteger(0)
            val fallbackInvoked = AtomicBoolean(false)
            val flakyStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            if (attempts.incrementAndGet() <= 3) {
                                throw FileNotFoundException("transient read failure")
                            }
                            emit(preferencesOf(valueKey to "recovered"))
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        transform(preferencesOf())
                }

            val mirrored =
                MirroredPreferencesDataStore(
                    dataStore = flakyStore,
                    initialState = "loading",
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    readState = { prefs -> prefs[valueKey] ?: "default" },
                    onReadError = { _, _ ->
                        fallbackInvoked.set(true)
                        "fallback"
                    },
                )

            assertEquals(4, attempts.get())
            assertFalse(fallbackInvoked.get())
            assertEquals("recovered", mirrored.currentStateSync())
            assertEquals("recovered", mirrored.state.value)
        }

    @Test
    fun `invokes onReadError fallback after exhausting 3 IOException retries`() =
        runTest {
            val attempts = AtomicInteger(0)
            val capturedError = AtomicReference<IOException?>(null)
            val brokenStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            attempts.incrementAndGet()
                            throw FileNotFoundException("persistent failure")
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        transform(preferencesOf())
                }

            val mirrored =
                MirroredPreferencesDataStore(
                    dataStore = brokenStore,
                    initialState = "loading",
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    readState = { prefs -> prefs[valueKey] ?: "default" },
                    onReadError = { current, error ->
                        capturedError.set(error)
                        if (current == "loading") "fallback" else current
                    },
                )

            assertEquals(4, attempts.get())
            assertInstanceOf(FileNotFoundException::class.java, capturedError.get())
            assertEquals("fallback", mirrored.currentStateSync())
            assertEquals("fallback", mirrored.state.value)
        }

    @Test
    fun `does not retry non-IOException errors and rethrows them`() {
        val attempts = AtomicInteger(0)
        val fallbackInvoked = AtomicBoolean(false)
        val expectedError = IllegalStateException("corrupt preferences state")
        val brokenStore =
            object : DataStore<Preferences> {
                override val data: Flow<Preferences> =
                    flow {
                        attempts.incrementAndGet()
                        throw expectedError
                    }

                override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                    transform(preferencesOf())
            }

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                runTest {
                    MirroredPreferencesDataStore(
                        dataStore = brokenStore,
                        initialState = "initial",
                        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                        readState = { prefs -> prefs[valueKey] ?: "default" },
                        onReadError = { _, _ ->
                            fallbackInvoked.set(true)
                            "fallback"
                        },
                    )
                }
            }

        assertEquals(1, attempts.get())
        assertFalse(fallbackInvoked.get())
        assertSame(expectedError, thrown)
    }
}
