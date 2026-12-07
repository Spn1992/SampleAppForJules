package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val completionState: StateFlow<OnboardingCompletionState>
        get() = MutableStateFlow(
            if (isOnboardingCompletedSync()) {
                OnboardingCompletionState.Completed
            } else {
                OnboardingCompletionState.Incomplete
            },
        )
    val isOnboardingCompleted: StateFlow<Boolean>
    fun isOnboardingCompletedSync(): Boolean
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
    private val completedAtomic = AtomicBoolean(false)
    private val explicitMutationOccurred = AtomicBoolean(false)

    private val _completionState = MutableStateFlow(OnboardingCompletionState.Loading)
    override val completionState: StateFlow<OnboardingCompletionState> = _completionState.asStateFlow()

    private val _isOnboardingCompleted = MutableStateFlow(false)
    override val isOnboardingCompleted: StateFlow<Boolean> = _isOnboardingCompleted.asStateFlow()

    init {
        scope.launch {
            val prefs = dataStore.data.first()
            if (!explicitMutationOccurred.get()) {
                val stored = prefs[KEY_ONBOARDING_COMPLETED] ?: false
                completedAtomic.set(stored)
                _isOnboardingCompleted.value = stored
                _completionState.value = if (stored) {
                    OnboardingCompletionState.Completed
                } else {
                    OnboardingCompletionState.Incomplete
                }
            }
        }
    }

    override fun isOnboardingCompletedSync(): Boolean = completedAtomic.get()

    override suspend fun markOnboardingCompleted() {
        explicitMutationOccurred.set(true)
        completedAtomic.set(true)
        _isOnboardingCompleted.value = true
        _completionState.value = OnboardingCompletionState.Completed
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = true
        }
    }

    override suspend fun resetOnboarding() {
        explicitMutationOccurred.set(true)
        completedAtomic.set(false)
        _isOnboardingCompleted.value = false
        _completionState.value = OnboardingCompletionState.Incomplete
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = false
        }
    }

    private companion object {
        val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }
}
