package com.mysmsapp.privatesms.core.telephony

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingStateStoreTest {
    @Test
    fun `retries transient FileNotFoundException and resolves Completed state`() =
        runTest {
            val attempts = AtomicInteger(0)
            val flakyStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            if (attempts.incrementAndGet() == 1) {
                                throw FileNotFoundException("simulated concurrent edit race")
                            }
                            emit(preferencesOf(booleanPreferencesKey("onboarding_completed") to true))
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        transform(preferencesOf())
                }

            val store =
                DataStoreOnboardingStateStore(
                    dataStore = flakyStore,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertEquals(2, attempts.get())
            assertEquals(OnboardingCompletionState.Completed, store.completionStateSync())
            assertEquals(OnboardingCompletionState.Completed, store.completionState.value)
        }

    @Test
    fun `handles persistent FileNotFoundException without crashing and transitions Loading to Incomplete`() =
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
                DataStoreOnboardingStateStore(
                    dataStore = brokenStore,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertEquals(4, attempts.get())
            assertEquals(OnboardingCompletionState.Incomplete, store.completionStateSync())
            assertEquals(OnboardingCompletionState.Incomplete, store.completionState.value)
        }

    @Test
    fun `does not mutate in-memory state when dataStore edit throws IOException`() =
        runTest {
            val failingWriteStore =
                object : DataStore<Preferences> {
                    override val data: Flow<Preferences> =
                        flow {
                            emit(preferencesOf(booleanPreferencesKey("onboarding_completed") to false))
                        }

                    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                        throw IOException("simulated disk write failure")
                }

            val store =
                DataStoreOnboardingStateStore(
                    dataStore = failingWriteStore,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            assertEquals(OnboardingCompletionState.Incomplete, store.completionStateSync())
            assertEquals(OnboardingCompletionState.Incomplete, store.completionState.value)

            var thrown: IOException? = null
            try {
                store.markOnboardingCompleted()
            } catch (error: IOException) {
                thrown = error
            }

            assertEquals(IOException::class.java, thrown?.javaClass)
            assertEquals(OnboardingCompletionState.Incomplete, store.completionStateSync())
            assertEquals(OnboardingCompletionState.Incomplete, store.completionState.value)
        }
}
