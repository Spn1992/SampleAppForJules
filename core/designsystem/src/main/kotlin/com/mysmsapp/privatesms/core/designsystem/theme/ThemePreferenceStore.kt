package com.mysmsapp.privatesms.core.designsystem.theme

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mysmsapp.privatesms.core.common.MirroredPreferencesDataStore
import com.mysmsapp.privatesms.core.common.PreferencesDataStoreRegistry
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class ThemePreferenceState(
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = false,
)

interface ThemePreferenceStore {
    val themeState: StateFlow<ThemePreferenceState>

    fun currentThemeStateSync(): ThemePreferenceState = themeState.value

    suspend fun setThemePreference(preference: ThemePreference)

    suspend fun setDynamicColor(enabled: Boolean)
}

@Singleton
class DataStoreThemePreferenceStore(
    dataStore: DataStore<Preferences>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ThemePreferenceStore {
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
            initialState = ThemePreferenceState(),
            ioDispatcher = ioDispatcher,
            readState = { prefs ->
                val modeName = prefs[KEY_THEME_PREFERENCE]
                val preference =
                    ThemePreference.entries.firstOrNull { it.name == modeName }
                        ?: ThemePreference.SYSTEM
                val dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: false
                ThemePreferenceState(
                    themePreference = preference,
                    dynamicColor = dynamicColor,
                )
            },
            onReadError = { current, _ -> current },
        )

    override val themeState: StateFlow<ThemePreferenceState> = mirroredStore.state

    override fun currentThemeStateSync(): ThemePreferenceState = mirroredStore.currentStateSync()

    override suspend fun setThemePreference(preference: ThemePreference) {
        mirroredStore.edit(
            transformPreferences = { prefs ->
                prefs[KEY_THEME_PREFERENCE] = preference.name
            },
            transformState = { current ->
                current.copy(themePreference = preference)
            },
        )
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        mirroredStore.edit(
            transformPreferences = { prefs ->
                prefs[KEY_DYNAMIC_COLOR] = enabled
            },
            transformState = { current ->
                current.copy(dynamicColor = enabled)
            },
        )
    }

    private companion object {
        const val PREFS_NAME = "mysms_theme_prefs"
        val KEY_THEME_PREFERENCE = stringPreferencesKey("theme_preference")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    }
}

class InMemoryThemePreferenceStore(
    initialState: ThemePreferenceState = ThemePreferenceState(),
) : ThemePreferenceStore {
    private val _themeState = MutableStateFlow(initialState)
    override val themeState: StateFlow<ThemePreferenceState> = _themeState.asStateFlow()

    override suspend fun setThemePreference(preference: ThemePreference) {
        _themeState.value = _themeState.value.copy(themePreference = preference)
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        _themeState.value = _themeState.value.copy(dynamicColor = enabled)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ThemePreferenceModule {
    @Binds
    @Singleton
    abstract fun bindThemePreferenceStore(impl: DataStoreThemePreferenceStore): ThemePreferenceStore
}
