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

interface OnboardingStateStore {
    val isOnboardingCompleted: StateFlow<Boolean>
    fun isOnboardingCompletedSync(): Boolean
    suspend fun markOnboardingCompleted()
    suspend fun resetOnboarding()
}

@Singleton
class DataStoreOnboardingStateStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : OnboardingStateStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val completedAtomic = AtomicBoolean(false)
    private val _isOnboardingCompleted = MutableStateFlow(false)
    override val isOnboardingCompleted: StateFlow<Boolean> = _isOnboardingCompleted.asStateFlow()

    init {
        scope.launch {
            val prefs = context.onboardingDataStore.data.first()
            val stored = prefs[KEY_ONBOARDING_COMPLETED] ?: false
            completedAtomic.set(stored)
            _isOnboardingCompleted.value = stored
        }
    }

    override fun isOnboardingCompletedSync(): Boolean = completedAtomic.get()

    override suspend fun markOnboardingCompleted() {
        completedAtomic.set(true)
        _isOnboardingCompleted.value = true
        context.onboardingDataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = true
        }
    }

    override suspend fun resetOnboarding() {
        completedAtomic.set(false)
        _isOnboardingCompleted.value = false
        context.onboardingDataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_COMPLETED] = false
        }
    }

    private companion object {
        val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }
}
