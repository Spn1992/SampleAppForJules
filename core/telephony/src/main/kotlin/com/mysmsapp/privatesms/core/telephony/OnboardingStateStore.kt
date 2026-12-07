package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Context.onboardingDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "mysms_onboarding_prefs",
)

enum class OnboardingCompletionState {
    Loading,
    Incomplete,
    Completed,
}

interface OnboardingStateStore {
    val onboardingState: StateFlow<OnboardingCompletionState>
    val isOnboardingCompleted: StateFlow<Boolean>
    fun isOnboardingCompletedSync(): Boolean =
        onboardingState.value == OnboardingCompletionState.Completed
    suspend fun markOnboardingCompleted()
    suspend fun resetOnboarding()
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
        dataStore = context.onboardingDataStore,
        ioDispatcher = Dispatchers.IO,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _onboardingState = MutableStateFlow(OnboardingCompletionState.Loading)
    override val onboardingState: StateFlow<OnboardingCompletionState> = _onboardingState.asStateFlow()

    private val _isOnboardingCompleted = MutableStateFlow(false)
    override val isOnboardingCompleted: StateFlow<Boolean> = _isOnboardingCompleted.asStateFlow()

    init {
        scope.launch {
            val prefs = dataStore.data
                .catch { emit(emptyPreferences()) }
                .first()
            val stored = prefs[KEY_ONBOARDING_COMPLETED] ?: false
            val resolved = if (stored) {
                OnboardingCompletionState.Completed
            } else {
                OnboardingCompletionState.Incomplete
            }
            if (_onboardingState.compareAndSet(OnboardingCompletionState.Loading, resolved)) {
                _isOnboardingCompleted.value = stored
            }
        }
    }

    override fun isOnboardingCompletedSync(): Boolean =
        _onboardingState.value == OnboardingCompletionState.Completed

    override suspend fun markOnboardingCompleted() {
        _onboardingState.value = OnboardingCompletionState.Completed
        _isOnboardingCompleted.value = true
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = true
        }
    }

    override suspend fun resetOnboarding() {
        _onboardingState.value = OnboardingCompletionState.Incomplete
        _isOnboardingCompleted.value = false
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = false
        }
    }

    private companion object {
        val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }
}
