package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tri-state startup model preventing cold-start races where asynchronous DataStore reads were
 * previously indistinguishable from incomplete onboarding.
 */
enum class OnboardingCompletionState {
    Loading,
    Incomplete,
    Completed,
}

interface OnboardingStateStore {
    val completionState: StateFlow<OnboardingCompletionState>

    fun completionStateSync(): OnboardingCompletionState = completionState.value

    fun isOnboardingCompletedSync(): Boolean = completionStateSync() == OnboardingCompletionState.Completed

    suspend fun markOnboardingCompleted()

    suspend fun resetOnboarding()
}

internal object OnboardingDataStoreRegistry {
    private const val PREFS_NAME = "mysms_onboarding_prefs"
    private val storesByDir = ConcurrentHashMap<String, DataStore<Preferences>>()

    fun getOrCreate(context: Context): DataStore<Preferences> {
        val appContext = context.applicationContext ?: context
        val canonicalDir =
            runCatching { appContext.filesDir.canonicalPath }
                .getOrElse { appContext.filesDir.absolutePath }
        return storesByDir.computeIfAbsent(canonicalDir) {
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                produceFile = { appContext.preferencesDataStoreFile(PREFS_NAME) },
            )
        }
    }
}

@Singleton
class DataStoreOnboardingStateStore(
    private val dataStore: DataStore<Preferences>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OnboardingStateStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        dataStore = OnboardingDataStoreRegistry.getOrCreate(context),
        ioDispatcher = Dispatchers.IO,
    )

    constructor(
        context: Context,
        ioDispatcher: CoroutineDispatcher,
    ) : this(
        dataStore = OnboardingDataStoreRegistry.getOrCreate(context),
        ioDispatcher = ioDispatcher,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateAtomic = AtomicReference(OnboardingCompletionState.Loading)
    private val _completionState = MutableStateFlow(OnboardingCompletionState.Loading)
    override val completionState: StateFlow<OnboardingCompletionState> = _completionState.asStateFlow()

    init {
        scope.launch {
            dataStore.data
                .retryWhen { cause, attempt ->
                    cause is IOException && attempt < MAX_DATASTORE_READ_RETRIES
                }.catch { error ->
                    if (error is IOException) {
                        stateAtomic.compareAndSet(
                            OnboardingCompletionState.Loading,
                            OnboardingCompletionState.Incomplete,
                        )
                        _completionState.compareAndSet(
                            OnboardingCompletionState.Loading,
                            OnboardingCompletionState.Incomplete,
                        )
                    } else {
                        throw error
                    }
                }.collect { prefs ->
                    val resolved =
                        if (prefs[KEY_ONBOARDING_COMPLETED] == true) {
                            OnboardingCompletionState.Completed
                        } else {
                            OnboardingCompletionState.Incomplete
                        }
                    stateAtomic.set(resolved)
                    _completionState.value = resolved
                }
        }
    }

    override fun completionStateSync(): OnboardingCompletionState = stateAtomic.get()

    override suspend fun markOnboardingCompleted() {
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = true
        }
        stateAtomic.set(OnboardingCompletionState.Completed)
        _completionState.value = OnboardingCompletionState.Completed
    }

    override suspend fun resetOnboarding() {
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = false
        }
        stateAtomic.set(OnboardingCompletionState.Incomplete)
        _completionState.value = OnboardingCompletionState.Incomplete
    }

    private companion object {
        const val MAX_DATASTORE_READ_RETRIES = 3L
        val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }
}
