package com.mysmsapp.privatesms.core.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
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
import java.util.concurrent.atomic.AtomicReference

class MirroredPreferencesDataStore<T>(
    private val dataStore: DataStore<Preferences>,
    initialState: T,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val readState: (Preferences) -> T,
    private val onReadError: (currentState: T, error: IOException) -> T,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateAtomic = AtomicReference(initialState)
    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<T> = _state.asStateFlow()

    init {
        scope.launch {
            dataStore.data
                .retryWhen { cause, attempt ->
                    cause is IOException && attempt < MAX_DATASTORE_READ_RETRIES
                }.catch { error ->
                    if (error is IOException) {
                        applyReadErrorFallback(error)
                    } else {
                        throw error
                    }
                }.collect { prefs ->
                    val resolved = readState(prefs)
                    stateAtomic.set(resolved)
                    _state.value = resolved
                }
        }
    }

    fun currentStateSync(): T = stateAtomic.get()

    suspend fun edit(
        transformPreferences: (MutablePreferences) -> Unit,
        transformState: (T) -> T,
    ) {
        dataStore.edit(transformPreferences)
        val updated = stateAtomic.updateAndGet(transformState)
        _state.value = updated
    }

    private fun applyReadErrorFallback(error: IOException) {
        while (true) {
            val current = stateAtomic.get()
            val fallback = onReadError(current, error)
            if (fallback == current) {
                return
            }
            if (stateAtomic.compareAndSet(current, fallback)) {
                _state.compareAndSet(current, fallback)
                return
            }
        }
    }

    private companion object {
        const val MAX_DATASTORE_READ_RETRIES = 3L
    }
}
