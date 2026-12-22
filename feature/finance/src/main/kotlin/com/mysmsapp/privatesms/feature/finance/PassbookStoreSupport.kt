package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import java.io.File
import java.util.WeakHashMap

/**
 * Formats the default display label for [account], suppressing synthetic `··0000` suffixes
 * when real trailing account digits are unavailable.
 */
fun formatAccountDisplayLabel(account: FinancialAccountRef): String =
    if (account.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4 &&
        account.displayName.endsWith(" ··${IndianFinancialSmsExtractor.UNKNOWN_LAST4}")
    ) {
        account.institution
    } else {
        account.displayName
    }

/**
 * Shared thread-safe registry for Passbook stores keyed by `context.applicationContext` so
 * Activity contexts are never retained, with automatic erasure-listener registration for
 * fallback in-memory stores.
 */
internal open class PassbookStoreRegistry<T : Any>(
    private val createFallback: () -> T,
    private val onEraseFallback: (T) -> Unit,
) {
    private val lock = Any()
    private val storesByAppContext = WeakHashMap<Context, T>()

    fun register(
        context: Context,
        store: T,
    ) {
        val appContext = context.applicationContext
        synchronized(lock) {
            storesByAppContext[appContext] = store
        }
    }

    fun getOrCreate(context: Context): T {
        val appContext = context.applicationContext
        return synchronized(lock) {
            storesByAppContext.getOrPut(appContext) {
                createFallback().also { fallback ->
                    DatabaseDataErasureNotifier.registerListener {
                        onEraseFallback(fallback)
                    }
                }
            }
        }
    }
}

/**
 * Shared helper for locating and securely cleaning up legacy plaintext Passbook
 * `SharedPreferences` files (`.xml` and `.xml.bak`) after Room/SQLCipher migration.
 */
internal object LegacyPassbookPrefsCleaner {
    private fun isRobolectricRuntime(): Boolean = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    fun resolveSharedPrefsFile(
        context: Context,
        prefsName: String,
    ): File {
        val dataDir = context.applicationInfo?.dataDir
        return if (!dataDir.isNullOrBlank()) {
            File(File(dataDir, "shared_prefs"), "$prefsName.xml")
        } else {
            File(File(context.filesDir.parentFile, "shared_prefs"), "$prefsName.xml")
        }
    }

    fun shouldInspectLegacySharedPreferences(
        context: Context,
        prefsName: String,
    ): Boolean {
        val prefsFile = resolveSharedPrefsFile(context, prefsName)
        val backupFile = File("${prefsFile.absolutePath}.bak")
        return prefsFile.exists() || backupFile.exists() || isRobolectricRuntime()
    }

    fun deleteLegacySharedPreferencesFile(
        context: Context,
        prefsName: String,
    ) {
        runCatching {
            context
                .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                .edit(commit = true) {
                    clear()
                }
        }
        runCatching {
            context.deleteSharedPreferences(prefsName)
        }
        val xmlFile = resolveSharedPrefsFile(context, prefsName)
        if (xmlFile.exists()) {
            runCatching { xmlFile.delete() }
        }
        val backupFile = File("${xmlFile.absolutePath}.bak")
        if (backupFile.exists()) {
            runCatching { backupFile.delete() }
        }
    }
}
