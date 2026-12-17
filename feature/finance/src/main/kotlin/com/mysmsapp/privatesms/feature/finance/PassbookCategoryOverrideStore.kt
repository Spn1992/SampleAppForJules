package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.SharedPreferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.WeakHashMap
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
}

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

    fun getOrCreate(context: Context): PassbookCategoryOverrideStore {
        val appContext = context.applicationContext
        return synchronized(lock) {
            storesByAppContext.getOrPut(appContext) {
                SharedPreferencesPassbookCategoryOverrideStore(appContext)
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
    ): PassbookCategoryOverrideStore = PassbookCategoryOverrideStoreRegistry.getOrCreate(context)
}
