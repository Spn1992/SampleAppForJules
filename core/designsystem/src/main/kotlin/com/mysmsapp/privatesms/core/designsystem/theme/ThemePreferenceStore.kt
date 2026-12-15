package com.mysmsapp.privatesms.core.designsystem.theme

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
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

internal object ThemePreferenceDataStoreRegistry {
    private const val PREFS_NAME = "mysms_theme_prefs"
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
class DataStoreThemePreferenceStore(
    private val dataStore: DataStore<Preferences>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ThemePreferenceStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        dataStore = ThemePreferenceDataStoreRegistry.getOrCreate(context),
        ioDispatcher = Dispatchers.IO,
    )

    constructor(
        context: Context,
        ioDispatcher: CoroutineDispatcher,
    ) : this(
        dataStore = ThemePreferenceDataStoreRegistry.getOrCreate(context),
        ioDispatcher = ioDispatcher,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateAtomic = AtomicReference(ThemePreferenceState())
    private val _themeState = MutableStateFlow(ThemePreferenceState())
    override val themeState: StateFlow<ThemePreferenceState> = _themeState.asStateFlow()

    init {
        scope.launch {
            dataStore.data
                .retryWhen { cause, attempt ->
                    cause is IOException && attempt < MAX_DATASTORE_READ_RETRIES
                }.catch { error ->
                    if (error !is IOException) {
                        throw error
                    }
                }.collect { prefs ->
                    val modeName = prefs[KEY_THEME_PREFERENCE]
                    val preference =
                        ThemePreference.entries.firstOrNull { it.name == modeName }
                            ?: ThemePreference.SYSTEM
                    val dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: false
                    val resolved =
                        ThemePreferenceState(
                            themePreference = preference,
                            dynamicColor = dynamicColor,
                        )
                    stateAtomic.set(resolved)
                    _themeState.value = resolved
                }
        }
    }

    override fun currentThemeStateSync(): ThemePreferenceState = stateAtomic.get()

    override suspend fun setThemePreference(preference: ThemePreference) {
        val updated = stateAtomic.get().copy(themePreference = preference)
        stateAtomic.set(updated)
        _themeState.value = updated
        dataStore.edit { prefs ->
            prefs[KEY_THEME_PREFERENCE] = preference.name
        }
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        val updated = stateAtomic.get().copy(dynamicColor = enabled)
        stateAtomic.set(updated)
        _themeState.value = updated
        dataStore.edit { prefs ->
            prefs[KEY_DYNAMIC_COLOR] = enabled
        }
    }

    private companion object {
        const val MAX_DATASTORE_READ_RETRIES = 3L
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
