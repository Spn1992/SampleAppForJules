package com.mysmsapp.privatesms.core.common

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.ConcurrentHashMap

object PreferencesDataStoreRegistry {
    private data class StoreKey(
        val canonicalDir: String,
        val prefsName: String,
    )

    private val stores = ConcurrentHashMap<StoreKey, DataStore<Preferences>>()

    fun getOrCreate(
        context: Context,
        prefsName: String,
    ): DataStore<Preferences> {
        val appContext = context.applicationContext ?: context
        val canonicalDir =
            runCatching { appContext.filesDir.canonicalPath }
                .getOrElse { appContext.filesDir.absolutePath }
        return stores.computeIfAbsent(StoreKey(canonicalDir = canonicalDir, prefsName = prefsName)) {
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                produceFile = { appContext.preferencesDataStoreFile(prefsName) },
            )
        }
    }
}
