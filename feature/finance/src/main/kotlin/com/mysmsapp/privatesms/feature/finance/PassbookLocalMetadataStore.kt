package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton

const val MANUAL_CASH_ID_PREFIX: String = "cash_"
const val MANUAL_CASH_ACCOUNT_ID: String = "manual_cash_wallet"
const val MANUAL_CASH_LAST4: String = "0000"
const val MANUAL_CASH_INSTITUTION: String = "Cash"

/**
 * User-logged cash expense stored locally in `feature/finance` without requiring a source SMS row.
 */
data class ManualCashExpense(
    val id: String = "$MANUAL_CASH_ID_PREFIX${UUID.randomUUID()}",
    val merchantName: String,
    val amountPaise: Long,
    val category: PassbookExpenseCategory? = null,
    val occurredAtEpochMillis: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    val state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
) {
    fun toFinancialTransaction(): FinancialTransaction {
        val trimmedMerchant = merchantName.trim()
        return FinancialTransaction(
            id = id,
            sourceSmsId = "manual_$id",
            accountId = MANUAL_CASH_ACCOUNT_ID,
            institution = MANUAL_CASH_INSTITUTION,
            accountKind = AccountKind.WALLET,
            last4 = MANUAL_CASH_LAST4,
            state = state,
            merchantRaw = trimmedMerchant,
            merchantNormalized = trimmedMerchant.lowercase(Locale.ROOT),
            merchantDisplayName = trimmedMerchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.WALLET,
            direction = TransactionDirection.DEBIT,
            userOverridden = state != FinancialTransactionState.POSTED_EXPENSE,
        )
    }
}

/**
 * Personal note and tags attached locally to any Passbook transaction (SMS-derived or manual cash).
 */
data class TransactionAnnotation(
    val transactionId: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = 0L,
) {
    val isEmpty: Boolean
        get() = note.isBlank() && tags.isEmpty()
}

fun isManualCashTransaction(txn: FinancialTransaction): Boolean = txn.id.startsWith(MANUAL_CASH_ID_PREFIX)

fun isManualCashTransactionId(transactionId: String): Boolean = transactionId.startsWith(MANUAL_CASH_ID_PREFIX)

/**
 * Parses comma- or hash-delimited user tag text into deduplicated, trimmed tag labels.
 */
fun parseTransactionTags(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val seen = HashSet<String>()
    val result = ArrayList<String>()
    raw.split(',', '#').forEach { token ->
        val cleaned = token.trim().removePrefix("#").trim()
        if (cleaned.isNotEmpty() && seen.add(cleaned.lowercase(Locale.ROOT))) {
            result.add(cleaned)
        }
    }
    return result
}

fun formatTransactionTags(tags: List<String>): String = tags.joinToString(", ")

/**
 * Resolves the user-visible label for [account], preferring a non-blank custom nickname
 * and falling back cleanly to the original [FinancialAccountRef.displayName].
 */
fun resolveAccountDisplayName(
    account: FinancialAccountRef,
    accountNicknames: Map<String, String>,
): String =
    accountNicknames[account.accountId]
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: account.displayName

internal const val MAX_ACCOUNT_NICKNAME_LENGTH: Int = 48

internal fun normalizeAccountNickname(raw: String): String = raw.trim().take(MAX_ACCOUNT_NICKNAME_LENGTH).trim()

/**
 * Local-only persistence for manual cash expenses, per-transaction personal notes/tags,
 * hidden account IDs, and custom bank account nicknames.
 */
interface PassbookLocalMetadataStore {
    val manualCashExpenses: StateFlow<List<ManualCashExpense>>
    val annotations: StateFlow<Map<String, TransactionAnnotation>>
    val hiddenAccountIds: StateFlow<Set<String>>
    val accountNicknames: StateFlow<Map<String, String>>

    fun upsertManualCashExpense(expense: ManualCashExpense)

    fun deleteManualCashExpense(expenseId: String)

    fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
    )

    fun clearAnnotation(transactionId: String) {
        setAnnotation(transactionId = transactionId, note = "", tags = emptyList())
    }

    fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    )

    fun restoreAllHiddenAccounts()

    fun setAccountNickname(
        accountId: String,
        nickname: String,
    )

    fun clearAccountNickname(accountId: String) {
        setAccountNickname(accountId = accountId, nickname = "")
    }

    fun clearAll()
}

class InMemoryPassbookLocalMetadataStore(
    initialManualExpenses: List<ManualCashExpense> = emptyList(),
    initialAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    initialHiddenAccountIds: Set<String> = emptySet(),
    initialAccountNicknames: Map<String, String> = emptyMap(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : PassbookLocalMetadataStore {
    private val _manualCashExpenses = MutableStateFlow(initialManualExpenses)
    override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = _manualCashExpenses.asStateFlow()

    private val _annotations = MutableStateFlow(seedAnnotations(initialManualExpenses, initialAnnotations))
    override val annotations: StateFlow<Map<String, TransactionAnnotation>> = _annotations.asStateFlow()

    private val _hiddenAccountIds: MutableStateFlow<Set<String>> =
        MutableStateFlow(initialHiddenAccountIds.filterTo(LinkedHashSet()) { it.isNotBlank() })
    override val hiddenAccountIds: StateFlow<Set<String>> = _hiddenAccountIds.asStateFlow()

    private val _accountNicknames: MutableStateFlow<Map<String, String>> =
        MutableStateFlow(normalizeAccountNicknames(initialAccountNicknames))
    override val accountNicknames: StateFlow<Map<String, String>> = _accountNicknames.asStateFlow()

    override fun upsertManualCashExpense(expense: ManualCashExpense) {
        val sanitized = sanitizeManualExpense(expense, clockMillis()) ?: return
        _manualCashExpenses.update { current ->
            val filtered = current.filterNot { it.id == sanitized.id }
            (filtered + sanitized).sortedByDescending { it.occurredAtEpochMillis }
        }
        syncAnnotationForExpense(sanitized)
    }

    override fun deleteManualCashExpense(expenseId: String) {
        if (expenseId.isBlank()) return
        _manualCashExpenses.update { current -> current.filterNot { it.id == expenseId } }
        _annotations.update { current -> current - expenseId }
    }

    override fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
    ) {
        if (transactionId.isBlank()) return
        val normalizedNote = note.trim()
        val normalizedTags = normalizeTagList(tags)
        val now = clockMillis()
        _annotations.update { current ->
            if (normalizedNote.isEmpty() && normalizedTags.isEmpty()) {
                current - transactionId
            } else {
                current +
                    (
                        transactionId to
                            TransactionAnnotation(
                                transactionId = transactionId,
                                note = normalizedNote,
                                tags = normalizedTags,
                                updatedAtEpochMillis = now,
                            )
                    )
            }
        }
        if (isManualCashTransactionId(transactionId)) {
            _manualCashExpenses.update { current ->
                current.map { item ->
                    if (item.id == transactionId) {
                        item.copy(
                            note = normalizedNote,
                            tags = normalizedTags,
                            updatedAtEpochMillis = now,
                        )
                    } else {
                        item
                    }
                }
            }
        }
    }

    override fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    ) {
        val trimmed = accountId.trim()
        if (trimmed.isEmpty()) return
        _hiddenAccountIds.update { current ->
            if (hidden) current + trimmed else current - trimmed
        }
    }

    override fun restoreAllHiddenAccounts() {
        _hiddenAccountIds.value = emptySet()
    }

    override fun setAccountNickname(
        accountId: String,
        nickname: String,
    ) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        val normalized = normalizeAccountNickname(nickname)
        _accountNicknames.update { current ->
            if (normalized.isEmpty()) {
                current - trimmedId
            } else {
                current + (trimmedId to normalized)
            }
        }
    }

    override fun clearAll() {
        _manualCashExpenses.value = emptyList()
        _annotations.value = emptyMap()
        _hiddenAccountIds.value = emptySet()
        _accountNicknames.value = emptyMap()
    }

    private fun syncAnnotationForExpense(expense: ManualCashExpense) {
        _annotations.update { current ->
            if (expense.note.isBlank() && expense.tags.isEmpty()) {
                current - expense.id
            } else {
                current +
                    (
                        expense.id to
                            TransactionAnnotation(
                                transactionId = expense.id,
                                note = expense.note,
                                tags = expense.tags,
                                updatedAtEpochMillis = expense.updatedAtEpochMillis,
                            )
                    )
            }
        }
    }
}

/**
 * Encrypted Room-backed persistence for manual cash expenses, per-transaction personal notes/tags,
 * and hidden Passbook account IDs stored inside SQLCipher (`app_metadata`).
 *
 * Performs a one-time idempotent migration from legacy plaintext `passbook_local_metadata`
 * SharedPreferences into encrypted `app_metadata` rows and deletes both the `.xml` and `.xml.bak`
 * legacy files only after encrypted persistence succeeds.
 */
@Suppress("TooManyFunctions")
class RoomPassbookLocalMetadataStore(
    context: Context,
    private val appMetadataDao: AppMetadataDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val legacyPrefsName: String = LEGACY_PREFS_NAME,
) : PassbookLocalMetadataStore {
    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val persistScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val persistMutex = Mutex()
    private val migrationCompleted = AtomicBoolean(false)
    private var hasLocalMutation: Boolean = false
    private var lastPersistJob: Job? = null

    private val _manualCashExpenses = MutableStateFlow<List<ManualCashExpense>>(emptyList())
    override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = _manualCashExpenses.asStateFlow()

    private val _annotations = MutableStateFlow<Map<String, TransactionAnnotation>>(emptyMap())
    override val annotations: StateFlow<Map<String, TransactionAnnotation>> = _annotations.asStateFlow()

    private val _hiddenAccountIds = MutableStateFlow<Set<String>>(emptySet())
    override val hiddenAccountIds: StateFlow<Set<String>> = _hiddenAccountIds.asStateFlow()

    private val _accountNicknames = MutableStateFlow<Map<String, String>>(emptyMap())
    override val accountNicknames: StateFlow<Map<String, String>> = _accountNicknames.asStateFlow()

    private val erasureListener: () -> Unit = {
        clearAll()
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        val initialJob =
            persistScope.launch {
                runCatching {
                    persistMutex.withLock {
                        migrateAndHydrateLocked()
                    }
                }
            }
        synchronized(lock) {
            lastPersistJob = initialJob
        }
    }

    internal suspend fun awaitPendingWrites() {
        val job = synchronized(lock) { lastPersistJob }
        job?.join()
    }

    /**
     * One-time idempotent migration from legacy plaintext SharedPreferences into encrypted Room
     * (`app_metadata`), followed by deletion of the legacy `.xml` and `.xml.bak` files.
     * Safe to invoke directly in tests.
     */
    suspend fun migrateLegacySharedPreferencesIfNeeded() {
        withContext(ioDispatcher) {
            persistMutex.withLock {
                migrateAndHydrateLocked()
            }
        }
    }

    override fun upsertManualCashExpense(expense: ManualCashExpense) {
        val sanitized = sanitizeManualExpense(expense, clockMillis()) ?: return
        synchronized(lock) {
            hasLocalMutation = true
            val nextExpenses =
                (_manualCashExpenses.value.filterNot { it.id == sanitized.id } + sanitized)
                    .sortedByDescending { it.occurredAtEpochMillis }
            val nextAnnotations =
                if (sanitized.note.isBlank() && sanitized.tags.isEmpty()) {
                    _annotations.value - sanitized.id
                } else {
                    _annotations.value +
                        (
                            sanitized.id to
                                TransactionAnnotation(
                                    transactionId = sanitized.id,
                                    note = sanitized.note,
                                    tags = sanitized.tags,
                                    updatedAtEpochMillis = sanitized.updatedAtEpochMillis,
                                )
                        )
                }
            _manualCashExpenses.value = nextExpenses
            _annotations.value = nextAnnotations
            schedulePersist(nextExpenses, nextAnnotations, _hiddenAccountIds.value, _accountNicknames.value)
        }
    }

    override fun deleteManualCashExpense(expenseId: String) {
        if (expenseId.isBlank()) return
        synchronized(lock) {
            hasLocalMutation = true
            val nextExpenses = _manualCashExpenses.value.filterNot { it.id == expenseId }
            val nextAnnotations = _annotations.value - expenseId
            _manualCashExpenses.value = nextExpenses
            _annotations.value = nextAnnotations
            schedulePersist(nextExpenses, nextAnnotations, _hiddenAccountIds.value, _accountNicknames.value)
        }
    }

    override fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
    ) {
        if (transactionId.isBlank()) return
        val normalizedNote = note.trim()
        val normalizedTags = normalizeTagList(tags)
        val now = clockMillis()
        synchronized(lock) {
            hasLocalMutation = true
            val nextAnnotations =
                if (normalizedNote.isEmpty() && normalizedTags.isEmpty()) {
                    _annotations.value - transactionId
                } else {
                    _annotations.value +
                        (
                            transactionId to
                                TransactionAnnotation(
                                    transactionId = transactionId,
                                    note = normalizedNote,
                                    tags = normalizedTags,
                                    updatedAtEpochMillis = now,
                                )
                        )
                }
            val nextExpenses =
                if (isManualCashTransactionId(transactionId)) {
                    _manualCashExpenses.value.map { item ->
                        if (item.id == transactionId) {
                            item.copy(
                                note = normalizedNote,
                                tags = normalizedTags,
                                updatedAtEpochMillis = now,
                            )
                        } else {
                            item
                        }
                    }
                } else {
                    _manualCashExpenses.value
                }
            _annotations.value = nextAnnotations
            _manualCashExpenses.value = nextExpenses
            schedulePersist(nextExpenses, nextAnnotations, _hiddenAccountIds.value, _accountNicknames.value)
        }
    }

    override fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    ) {
        val trimmed = accountId.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val nextHidden = if (hidden) _hiddenAccountIds.value + trimmed else _hiddenAccountIds.value - trimmed
            if (nextHidden == _hiddenAccountIds.value) return
            hasLocalMutation = true
            _hiddenAccountIds.value = nextHidden
            schedulePersist(_manualCashExpenses.value, _annotations.value, nextHidden, _accountNicknames.value)
        }
    }

    override fun restoreAllHiddenAccounts() {
        synchronized(lock) {
            if (_hiddenAccountIds.value.isEmpty()) return
            hasLocalMutation = true
            _hiddenAccountIds.value = emptySet()
            schedulePersist(_manualCashExpenses.value, _annotations.value, emptySet(), _accountNicknames.value)
        }
    }

    override fun setAccountNickname(
        accountId: String,
        nickname: String,
    ) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        val normalized = normalizeAccountNickname(nickname)
        synchronized(lock) {
            val nextNicknames =
                if (normalized.isEmpty()) {
                    _accountNicknames.value - trimmedId
                } else {
                    _accountNicknames.value + (trimmedId to normalized)
                }
            if (nextNicknames == _accountNicknames.value) return
            hasLocalMutation = true
            _accountNicknames.value = nextNicknames
            schedulePersist(_manualCashExpenses.value, _annotations.value, _hiddenAccountIds.value, nextNicknames)
        }
    }

    override fun clearAll() {
        synchronized(lock) {
            hasLocalMutation = true
            _manualCashExpenses.value = emptyList()
            _annotations.value = emptyMap()
            _hiddenAccountIds.value = emptySet()
            _accountNicknames.value = emptyMap()
            val previousJob = lastPersistJob
            lastPersistJob =
                persistScope.launch {
                    previousJob?.join()
                    persistMutex.withLock {
                        runCatching {
                            appMetadataDao.deleteByKey(METADATA_KEY_MANUAL_EXPENSES)
                            appMetadataDao.deleteByKey(METADATA_KEY_ANNOTATIONS)
                            appMetadataDao.deleteByKey(METADATA_KEY_HIDDEN_ACCOUNTS)
                            appMetadataDao.deleteByKey(METADATA_KEY_ACCOUNT_NICKNAMES)
                        }
                    }
                }
        }
    }

    private suspend fun migrateAndHydrateLocked() {
        val prefsFile = resolveSharedPrefsFile(appContext, legacyPrefsName)
        val backupFile = File("${prefsFile.absolutePath}.bak")
        val shouldInspect = prefsFile.exists() || backupFile.exists() || isRobolectricRuntime()
        if (shouldInspect && migrationCompleted.compareAndSet(false, true)) {
            val migrationResult =
                runCatching {
                    PassbookLocalMetadataCodec.migrateLegacyIfPresent(
                        appContext = appContext,
                        legacyPrefsName = legacyPrefsName,
                        appMetadataDao = appMetadataDao,
                        nowMillis = clockMillis(),
                    )
                }
            if (migrationResult.isFailure) {
                migrationCompleted.set(false)
                throw migrationResult.exceptionOrNull()!!
            }
        }
        val persisted = PassbookLocalMetadataCodec.readSnapshot(appMetadataDao)
        synchronized(lock) {
            if (!hasLocalMutation) {
                _manualCashExpenses.value = persisted.expenses
                _annotations.value = seedAnnotations(persisted.expenses, persisted.annotations)
                _hiddenAccountIds.value = persisted.hiddenAccountIds
                _accountNicknames.value = persisted.accountNicknames
            }
        }
    }

    private fun schedulePersist(
        expenses: List<ManualCashExpense>,
        annotations: Map<String, TransactionAnnotation>,
        hiddenAccounts: Set<String>,
        accountNicknames: Map<String, String>,
    ) {
        val previousJob = lastPersistJob
        lastPersistJob =
            persistScope.launch {
                previousJob?.join()
                persistMutex.withLock {
                    PassbookLocalMetadataCodec.writeSnapshot(
                        appMetadataDao = appMetadataDao,
                        expenses = expenses,
                        annotations = annotations,
                        hiddenAccounts = hiddenAccounts,
                        accountNicknames = accountNicknames,
                        nowMillis = clockMillis(),
                    )
                }
            }
    }

    companion object {
        const val LEGACY_PREFS_NAME: String = "passbook_local_metadata"
        internal const val LEGACY_KEY_MANUAL_EXPENSES: String = "manual_cash_expenses_json"
        internal const val LEGACY_KEY_ANNOTATIONS: String = "transaction_annotations_json"
        internal const val LEGACY_KEY_HIDDEN_ACCOUNTS: String = "hidden_account_ids_json"

        internal const val METADATA_KEY_MANUAL_EXPENSES: String = "passbook_local_manual_cash_expenses_json"
        internal const val METADATA_KEY_ANNOTATIONS: String = "passbook_local_transaction_annotations_json"
        internal const val METADATA_KEY_HIDDEN_ACCOUNTS: String = "passbook_local_hidden_account_ids_json"
        internal const val METADATA_KEY_ACCOUNT_NICKNAMES: String = "passbook_local_account_nicknames_json"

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

private fun sanitizeManualExpense(
    expense: ManualCashExpense,
    nowMillis: Long,
): ManualCashExpense? {
    val merchant = expense.merchantName.trim()
    if (merchant.isEmpty() || expense.amountPaise <= 0L) return null
    val normalizedId =
        expense.id.trim().let { rawId ->
            when {
                rawId.isEmpty() -> "$MANUAL_CASH_ID_PREFIX${UUID.randomUUID()}"
                rawId.startsWith(MANUAL_CASH_ID_PREFIX) -> rawId
                else -> "$MANUAL_CASH_ID_PREFIX$rawId"
            }
        }
    val occurredAt = if (expense.occurredAtEpochMillis > 0L) expense.occurredAtEpochMillis else nowMillis
    return expense.copy(
        id = normalizedId,
        merchantName = merchant,
        occurredAtEpochMillis = occurredAt,
        note = expense.note.trim(),
        tags = normalizeTagList(expense.tags),
        updatedAtEpochMillis = nowMillis,
    )
}

internal fun normalizeTagList(tags: List<String>): List<String> {
    if (tags.isEmpty()) return emptyList()
    val seen = HashSet<String>()
    val normalized = ArrayList<String>(tags.size)
    tags.forEach { raw ->
        val cleaned = raw.trim().removePrefix("#").trim()
        if (cleaned.isNotEmpty() && seen.add(cleaned.lowercase(Locale.ROOT))) {
            normalized.add(cleaned)
        }
    }
    return normalized
}

internal fun normalizeAccountNicknames(nicknames: Map<String, String>): Map<String, String> {
    if (nicknames.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>(nicknames.size)
    nicknames.forEach { (accountId, rawName) ->
        val trimmedId = accountId.trim()
        val normalized = normalizeAccountNickname(rawName)
        if (trimmedId.isNotEmpty() && normalized.isNotEmpty()) {
            result[trimmedId] = normalized
        }
    }
    return result
}

internal fun seedAnnotations(
    expenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation>,
): Map<String, TransactionAnnotation> {
    if (expenses.isEmpty()) return annotations
    val merged = LinkedHashMap<String, TransactionAnnotation>(annotations)
    expenses.forEach { expense ->
        if ((expense.note.isNotBlank() || expense.tags.isNotEmpty()) && !merged.containsKey(expense.id)) {
            merged[expense.id] =
                TransactionAnnotation(
                    transactionId = expense.id,
                    note = expense.note.trim(),
                    tags = normalizeTagList(expense.tags),
                    updatedAtEpochMillis = expense.updatedAtEpochMillis,
                )
        }
    }
    return merged
}

internal object PassbookLocalMetadataStoreRegistry {
    private val lock = Any()
    private val storesByAppContext = WeakHashMap<Context, PassbookLocalMetadataStore>()

    fun register(
        context: Context,
        store: PassbookLocalMetadataStore,
    ) {
        val appContext = context.applicationContext
        synchronized(lock) {
            storesByAppContext[appContext] = store
        }
    }

    fun getOrCreate(context: Context): PassbookLocalMetadataStore {
        val appContext = context.applicationContext
        return synchronized(lock) {
            storesByAppContext.getOrPut(appContext) {
                InMemoryPassbookLocalMetadataStore().also { fallback ->
                    DatabaseDataErasureNotifier.registerListener {
                        fallback.clearAll()
                    }
                }
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object PassbookLocalMetadataModule {
    @Provides
    @Singleton
    fun providePassbookLocalMetadataStore(
        @ApplicationContext context: Context,
        appMetadataDao: AppMetadataDao,
    ): PassbookLocalMetadataStore =
        RoomPassbookLocalMetadataStore(
            context = context,
            appMetadataDao = appMetadataDao,
        ).also { store ->
            PassbookLocalMetadataStoreRegistry.register(context, store)
        }
}
