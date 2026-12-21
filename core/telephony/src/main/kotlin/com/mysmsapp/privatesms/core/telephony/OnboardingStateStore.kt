package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.mysmsapp.privatesms.core.common.MirroredPreferencesDataStore
import com.mysmsapp.privatesms.core.common.PreferencesDataStoreRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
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

@Singleton
class DataStoreOnboardingStateStore(
    dataStore: DataStore<Preferences>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OnboardingStateStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        dataStore = PreferencesDataStoreRegistry.getOrCreate(context, PREFS_NAME),
        ioDispatcher = Dispatchers.IO,
    )

    constructor(
        context: Context,
        ioDispatcher: CoroutineDispatcher,
    ) : this(
        dataStore = PreferencesDataStoreRegistry.getOrCreate(context, PREFS_NAME),
        ioDispatcher = ioDispatcher,
    )

    private val mirroredStore =
        MirroredPreferencesDataStore(
            dataStore = dataStore,
            initialState = OnboardingCompletionState.Loading,
            ioDispatcher = ioDispatcher,
            readState = { prefs ->
                if (prefs[KEY_ONBOARDING_COMPLETED] == true) {
                    OnboardingCompletionState.Completed
                } else {
                    OnboardingCompletionState.Incomplete
                }
            },
            onReadError = { current, _ ->
                if (current == OnboardingCompletionState.Loading) {
                    OnboardingCompletionState.Incomplete
                } else {
                    current
                }
            },
        )

    override val completionState: StateFlow<OnboardingCompletionState> = mirroredStore.state

    override fun completionStateSync(): OnboardingCompletionState = mirroredStore.currentStateSync()

    override suspend fun markOnboardingCompleted() {
        mirroredStore.edit(
            transformPreferences = { prefs ->
                prefs[KEY_ONBOARDING_COMPLETED] = true
            },
            transformState = { OnboardingCompletionState.Completed },
        )
    }

    override suspend fun resetOnboarding() {
        mirroredStore.edit(
            transformPreferences = { prefs ->
                prefs[KEY_ONBOARDING_COMPLETED] = false
            },
            transformState = { OnboardingCompletionState.Incomplete },
        )
    }

    private companion object {
        const val PREFS_NAME = "mysms_onboarding_prefs"
        val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }
}
