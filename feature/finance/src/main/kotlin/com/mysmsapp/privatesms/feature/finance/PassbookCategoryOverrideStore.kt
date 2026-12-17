package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import dagger.Module
import dagger.Provides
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton

/**
 * Local-only persistence for per-transaction Passbook expense category overrides
 * (`transactionId -> PassbookExpenseCategory`).
 */
interface PassbookCategoryOverrideStore {
    val overrides: StateFlow<Map<String, PassbookExpenseCategory>>

    fun getCategoryOverride(transactionId: String): PassbookExpenseCategory? = overrides.value[transactionId]

    fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    )

    fun clearCategoryOverride(transactionId: String) {
        setCategoryOverride(transactionId, null)
    }
}

class InMemoryPassbookCategoryOverrideStore(
    initialOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
) : PassbookCategoryOverrideStore {
    private val _overrides = MutableStateFlow(initialOverrides)
    override val overrides: StateFlow<Map<String, PassbookExpenseCategory>> = _overrides.asStateFlow()

    override fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        if (transactionId.isBlank()) return
        _overrides.update { current ->
            if (category == null) {
                current - transactionId
            } else {
                current + (transactionId to category)
            }
        }
    }

    fun clearAllInMemory() {
        _overrides.value = emptyMap()
    }
}

/**
 * Encrypted Room-backed implementation of [PassbookCategoryOverrideStore] persisting category
 * overrides inside SQLCipher (`passbook_category_overrides`).
 *
 * Performs a one-time idempotent migration of any legacy plaintext `passbook_category_overrides`
 * SharedPreferences entries into Room and deletes the legacy plaintext preferences file so no
 * financial category metadata remains on disk in plaintext.
 */
class RoomPassbookCategoryOverrideStore(
    context: Context,
    private val dao: PassbookCategoryOverrideDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val legacyPrefsName: String = LEGACY_PREFS_NAME,
) : PassbookCategoryOverrideStore {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val migrationCompleted = AtomicBoolean(false)
    private val _overrides = MutableStateFlow<Map<String, PassbookExpenseCategory>>(emptyMap())
    override val overrides: StateFlow<Map<String, PassbookExpenseCategory>> = _overrides.asStateFlow()

    private val erasureListener: () -> Unit = {
        _overrides.value = emptyMap()
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        scope.launch {
            migrateLegacySharedPreferencesIfNeeded()
            dao.observeAll().collect { entities ->
                val mapped = LinkedHashMap<String, PassbookExpenseCategory>(entities.size)
                for (entity in entities) {
                    val parsed = PassbookExpenseCategory.fromPersistedNameOrNull(entity.categoryName)
                    if (entity.transactionId.isNotBlank() && parsed != null) {
                        mapped[entity.transactionId] = parsed
                    }
                }
                _overrides.value = mapped
            }
        }
    }

    override fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        if (transactionId.isBlank()) return
        _overrides.update { current ->
            if (category == null) {
                current - transactionId
            } else {
                current + (transactionId to category)
            }
        }
        scope.launch {
            if (category == null) {
                dao.deleteByTransactionId(transactionId)
            } else {
                dao.upsert(
                    PassbookCategoryOverrideEntity(
                        transactionId = transactionId,
                        categoryName = category.name,
                        updatedAtEpochMillis = clockMillis(),
                    ),
                )
            }
        }
    }

    /**
     * One-time idempotent migration from legacy plaintext SharedPreferences into encrypted Room,
     * followed by deletion of the legacy SharedPreferences file. Safe to call directly in tests.
     */
    suspend fun migrateLegacySharedPreferencesIfNeeded() {
        if (!migrationCompleted.compareAndSet(false, true)) return
        withContext(ioDispatcher) {
            val prefsFile = resolveSharedPrefsFile(appContext, legacyPrefsName)
            val shouldInspect = prefsFile.exists() || isRobolectricRuntime()
            if (!shouldInspect) return@withContext

            val legacyPrefs = appContext.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
            val entries = legacyPrefs.all
            if (entries.isNotEmpty()) {
                val existingIds = dao.getAllSnapshot().mapTo(HashSet()) { it.transactionId }
                val now = clockMillis()
                val toInsert =
                    entries.mapNotNull { (txnId, rawValue) ->
                        if (txnId.isBlank() || txnId in existingIds) return@mapNotNull null
                        val parsed =
                            PassbookExpenseCategory.fromPersistedNameOrNull(rawValue as? String)
                                ?: return@mapNotNull null
                        PassbookCategoryOverrideEntity(
                            transactionId = txnId,
                            categoryName = parsed.name,
                            updatedAtEpochMillis = now,
                        )
                    }
                if (toInsert.isNotEmpty()) {
                    dao.upsertAll(toInsert)
                }
            }
            deleteLegacySharedPreferencesFile(appContext, legacyPrefsName)
        }
    }

    companion object {
        const val LEGACY_PREFS_NAME: String = "passbook_category_overrides"

        private fun isRobolectricRuntime(): Boolean = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

        internal fun resolveSharedPrefsFile(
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

        internal fun deleteLegacySharedPreferencesFile(
            context: Context,
            prefsName: String,
        ) {
            runCatching {
                context
                    .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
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
}

@Deprecated(
    message = "Replaced by RoomPassbookCategoryOverrideStore for encrypted SQLCipher storage.",
)
class SharedPreferencesPassbookCategoryOverrideStore(
    private val prefs: SharedPreferences,
) : PassbookCategoryOverrideStore {
    constructor(
        context: Context,
        prefsName: String = DEFAULT_PREFS_NAME,
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
    )

    private val _overrides = MutableStateFlow(loadPersistedOverrides(prefs))
    override val overrides: StateFlow<Map<String, PassbookExpenseCategory>> = _overrides.asStateFlow()

    override fun setCategoryOverride(
        transactionId: String,
        category: PassbookExpenseCategory?,
    ) {
        if (transactionId.isBlank()) return
        _overrides.update { current ->
            if (category == null) {
                current - transactionId
            } else {
                current + (transactionId to category)
            }
        }
        prefs.edit().apply {
            if (category == null) {
                remove(transactionId)
            } else {
                putString(transactionId, category.name)
            }
            apply()
        }
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "passbook_category_overrides"

        private fun loadPersistedOverrides(prefs: SharedPreferences): Map<String, PassbookExpenseCategory> {
            val result = LinkedHashMap<String, PassbookExpenseCategory>()
            prefs.all.forEach { (txnId, rawValue) ->
                if (txnId.isNotBlank()) {
                    val parsed = PassbookExpenseCategory.fromPersistedNameOrNull(rawValue as? String)
                    if (parsed != null) {
                        result[txnId] = parsed
                    }
                }
            }
            return result
        }
    }
}

internal object PassbookCategoryOverrideStoreRegistry {
    private val lock = Any()
    private val storesByAppContext = WeakHashMap<Context, PassbookCategoryOverrideStore>()

    fun register(
        context: Context,
        store: PassbookCategoryOverrideStore,
    ) {
        val appContext = context.applicationContext
        synchronized(lock) {
            storesByAppContext[appContext] = store
        }
    }

    fun getOrCreate(context: Context): PassbookCategoryOverrideStore {
        val appContext = context.applicationContext
        return synchronized(lock) {
            storesByAppContext.getOrPut(appContext) {
                InMemoryPassbookCategoryOverrideStore().also { fallback ->
                    DatabaseDataErasureNotifier.registerListener {
                        fallback.clearAllInMemory()
                    }
                }
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object PassbookCategoryOverrideModule {
    @Provides
    @Singleton
    fun providePassbookCategoryOverrideStore(
        @ApplicationContext context: Context,
        dao: PassbookCategoryOverrideDao,
    ): PassbookCategoryOverrideStore =
        RoomPassbookCategoryOverrideStore(
            context = context,
            dao = dao,
        ).also { store ->
            PassbookCategoryOverrideStoreRegistry.register(context, store)
        }
}
