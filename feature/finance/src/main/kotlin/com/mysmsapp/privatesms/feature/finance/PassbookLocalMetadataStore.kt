@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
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
import java.util.Locale
import java.util.UUID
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
 * Personal note, tags, spend exclusion, and split personal share attached locally to any Passbook
 * transaction (SMS-derived or manual cash).
 */
data class TransactionAnnotation(
    val transactionId: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = 0L,
    val excludedFromSpend: Boolean = false,
    val personalSharePaise: Long? = null,
) {
    val isEmpty: Boolean
        get() = note.isBlank() && tags.isEmpty() && !excludedFromSpend && personalSharePaise == null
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
 * and falling back cleanly to the formatted [FinancialAccountRef.displayName].
 */
fun resolveAccountDisplayName(
    account: FinancialAccountRef,
    accountNicknames: Map<String, String>,
): String =
    accountNicknames[account.accountId]
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: formatAccountDisplayLabel(account)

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
    val refundLinks: StateFlow<List<RefundLink>>
    val financialMonthStartDay: StateFlow<Int>

    fun upsertManualCashExpense(expense: ManualCashExpense)

    fun deleteManualCashExpense(expenseId: String)

    fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean = false,
        personalSharePaise: Long? = null,
    )

    fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    )

    fun restoreAllHiddenAccounts()

    fun setAccountNickname(
        accountId: String,
        nickname: String,
    )

    fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    )

    fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    )

    fun unlinkAllForTransaction(transactionId: String)

    fun setFinancialMonthStartDay(startDay: Int)

    fun clearAll()
}

@Suppress("TooManyFunctions", "LongParameterList")
class InMemoryPassbookLocalMetadataStore(
    initialManualExpenses: List<ManualCashExpense> = emptyList(),
    initialAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    initialHiddenAccountIds: Set<String> = emptySet(),
    initialAccountNicknames: Map<String, String> = emptyMap(),
    initialRefundLinks: List<RefundLink> = emptyList(),
    initialFinancialMonthStartDay: Int = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY,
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

    private val _refundLinks: MutableStateFlow<List<RefundLink>> =
        MutableStateFlow(normalizeRefundLinks(initialRefundLinks))
    override val refundLinks: StateFlow<List<RefundLink>> = _refundLinks.asStateFlow()

    private val _financialMonthStartDay: MutableStateFlow<Int> =
        MutableStateFlow(PassbookLocalMetadataJsonCodec.normalizeFinancialMonthStartDay(initialFinancialMonthStartDay))
    override val financialMonthStartDay: StateFlow<Int> = _financialMonthStartDay.asStateFlow()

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
        _refundLinks.update { current ->
            current.filterNot { it.debitTransactionId == expenseId || it.refundTransactionId == expenseId }
        }
    }

    override fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean,
        personalSharePaise: Long?,
    ) {
        if (transactionId.isBlank()) return
        val normalizedNote = note.trim()
        val normalizedTags = normalizeTagList(tags)
        val normalizedPersonalShare = if (excludedFromSpend) null else personalSharePaise?.takeIf { it > 0L }
        val now = clockMillis()
        _annotations.update { current ->
            val candidate =
                TransactionAnnotation(
                    transactionId = transactionId,
                    note = normalizedNote,
                    tags = normalizedTags,
                    updatedAtEpochMillis = now,
                    excludedFromSpend = excludedFromSpend,
                    personalSharePaise = normalizedPersonalShare,
                )
            if (candidate.isEmpty) {
                current - transactionId
            } else {
                current + (transactionId to candidate)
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

    override fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    ) {
        val sanitized = sanitizeRefundLink(refundTransactionId, debitTransactionId, appliedAmountPaise, clockMillis()) ?: return
        _refundLinks.update { current ->
            normalizeRefundLinks(current.filterNot { it.refundTransactionId == sanitized.refundTransactionId } + sanitized)
        }
    }

    override fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    ) {
        val trimmedRefund = refundTransactionId.trim()
        val trimmedDebit = debitTransactionId.trim()
        if (trimmedRefund.isEmpty() || trimmedDebit.isEmpty()) return
        _refundLinks.update { current ->
            current.filterNot { it.refundTransactionId == trimmedRefund && it.debitTransactionId == trimmedDebit }
        }
    }

    override fun unlinkAllForTransaction(transactionId: String) {
        val trimmed = transactionId.trim()
        if (trimmed.isEmpty()) return
        _refundLinks.update { current ->
            current.filterNot { it.refundTransactionId == trimmed || it.debitTransactionId == trimmed }
        }
    }

    override fun setFinancialMonthStartDay(startDay: Int) {
        _financialMonthStartDay.value = PassbookLocalMetadataJsonCodec.normalizeFinancialMonthStartDay(startDay)
    }

    override fun clearAll() {
        _manualCashExpenses.value = emptyList()
        _annotations.value = emptyMap()
        _hiddenAccountIds.value = emptySet()
        _accountNicknames.value = emptyMap()
        _refundLinks.value = emptyList()
        _financialMonthStartDay.value = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY
    }

    private fun syncAnnotationForExpense(expense: ManualCashExpense) {
        _annotations.update { current ->
            val existing = current[expense.id]
            val candidate =
                TransactionAnnotation(
                    transactionId = expense.id,
                    note = expense.note,
                    tags = expense.tags,
                    updatedAtEpochMillis = expense.updatedAtEpochMillis,
                    excludedFromSpend = existing?.excludedFromSpend ?: false,
                    personalSharePaise = existing?.personalSharePaise,
                )
            if (candidate.isEmpty) {
                current - expense.id
            } else {
                current + (expense.id to candidate)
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

    private val _refundLinks = MutableStateFlow<List<RefundLink>>(emptyList())
    override val refundLinks: StateFlow<List<RefundLink>> = _refundLinks.asStateFlow()

    private val _financialMonthStartDay =
        MutableStateFlow(PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY)
    override val financialMonthStartDay: StateFlow<Int> = _financialMonthStartDay.asStateFlow()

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
            val existingAnnotation = _annotations.value[sanitized.id]
            val candidateAnnotation =
                TransactionAnnotation(
                    transactionId = sanitized.id,
                    note = sanitized.note,
                    tags = sanitized.tags,
                    updatedAtEpochMillis = sanitized.updatedAtEpochMillis,
                    excludedFromSpend = existingAnnotation?.excludedFromSpend ?: false,
                    personalSharePaise = existingAnnotation?.personalSharePaise,
                )
            val nextAnnotations =
                if (candidateAnnotation.isEmpty) {
                    _annotations.value - sanitized.id
                } else {
                    _annotations.value + (sanitized.id to candidateAnnotation)
                }
            _manualCashExpenses.value = nextExpenses
            _annotations.value = nextAnnotations
            schedulePersist(
                nextExpenses,
                nextAnnotations,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                _refundLinks.value,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun deleteManualCashExpense(expenseId: String) {
        if (expenseId.isBlank()) return
        synchronized(lock) {
            hasLocalMutation = true
            val nextExpenses = _manualCashExpenses.value.filterNot { it.id == expenseId }
            val nextAnnotations = _annotations.value - expenseId
            val nextRefundLinks =
                _refundLinks.value.filterNot { it.debitTransactionId == expenseId || it.refundTransactionId == expenseId }
            _manualCashExpenses.value = nextExpenses
            _annotations.value = nextAnnotations
            _refundLinks.value = nextRefundLinks
            schedulePersist(
                nextExpenses,
                nextAnnotations,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                nextRefundLinks,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean,
        personalSharePaise: Long?,
    ) {
        if (transactionId.isBlank()) return
        val normalizedNote = note.trim()
        val normalizedTags = normalizeTagList(tags)
        val normalizedPersonalShare = if (excludedFromSpend) null else personalSharePaise?.takeIf { it > 0L }
        val now = clockMillis()
        synchronized(lock) {
            hasLocalMutation = true
            val candidate =
                TransactionAnnotation(
                    transactionId = transactionId,
                    note = normalizedNote,
                    tags = normalizedTags,
                    updatedAtEpochMillis = now,
                    excludedFromSpend = excludedFromSpend,
                    personalSharePaise = normalizedPersonalShare,
                )
            val nextAnnotations =
                if (candidate.isEmpty) {
                    _annotations.value - transactionId
                } else {
                    _annotations.value + (transactionId to candidate)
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
            schedulePersist(
                nextExpenses,
                nextAnnotations,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                _refundLinks.value,
                _financialMonthStartDay.value,
            )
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
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                nextHidden,
                _accountNicknames.value,
                _refundLinks.value,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun restoreAllHiddenAccounts() {
        synchronized(lock) {
            if (_hiddenAccountIds.value.isEmpty()) return
            hasLocalMutation = true
            _hiddenAccountIds.value = emptySet()
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                emptySet(),
                _accountNicknames.value,
                _refundLinks.value,
                _financialMonthStartDay.value,
            )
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
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                _hiddenAccountIds.value,
                nextNicknames,
                _refundLinks.value,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    ) {
        val sanitized = sanitizeRefundLink(refundTransactionId, debitTransactionId, appliedAmountPaise, clockMillis()) ?: return
        synchronized(lock) {
            val nextLinks =
                normalizeRefundLinks(
                    _refundLinks.value.filterNot { it.refundTransactionId == sanitized.refundTransactionId } + sanitized,
                )
            hasLocalMutation = true
            _refundLinks.value = nextLinks
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                nextLinks,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    ) {
        val trimmedRefund = refundTransactionId.trim()
        val trimmedDebit = debitTransactionId.trim()
        if (trimmedRefund.isEmpty() || trimmedDebit.isEmpty()) return
        synchronized(lock) {
            val nextLinks =
                _refundLinks.value.filterNot {
                    it.refundTransactionId == trimmedRefund && it.debitTransactionId == trimmedDebit
                }
            if (nextLinks.size == _refundLinks.value.size) return
            hasLocalMutation = true
            _refundLinks.value = nextLinks
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                nextLinks,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun unlinkAllForTransaction(transactionId: String) {
        val trimmed = transactionId.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val nextLinks =
                _refundLinks.value.filterNot {
                    it.refundTransactionId == trimmed || it.debitTransactionId == trimmed
                }
            if (nextLinks.size == _refundLinks.value.size) return
            hasLocalMutation = true
            _refundLinks.value = nextLinks
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                nextLinks,
                _financialMonthStartDay.value,
            )
        }
    }

    override fun setFinancialMonthStartDay(startDay: Int) {
        val normalized = PassbookLocalMetadataJsonCodec.normalizeFinancialMonthStartDay(startDay)
        synchronized(lock) {
            if (_financialMonthStartDay.value == normalized) return
            hasLocalMutation = true
            _financialMonthStartDay.value = normalized
            schedulePersist(
                _manualCashExpenses.value,
                _annotations.value,
                _hiddenAccountIds.value,
                _accountNicknames.value,
                _refundLinks.value,
                normalized,
            )
        }
    }

    override fun clearAll() {
        synchronized(lock) {
            hasLocalMutation = true
            _manualCashExpenses.value = emptyList()
            _annotations.value = emptyMap()
            _hiddenAccountIds.value = emptySet()
            _accountNicknames.value = emptyMap()
            _refundLinks.value = emptyList()
            _financialMonthStartDay.value = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY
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
                            appMetadataDao.deleteByKey(METADATA_KEY_REFUND_LINKS)
                            appMetadataDao.deleteByKey(METADATA_KEY_FINANCIAL_MONTH_START_DAY)
                        }
                    }
                }
        }
    }

    private suspend fun migrateAndHydrateLocked() {
        val shouldInspect =
            LegacyPassbookPrefsCleaner.shouldInspectLegacySharedPreferences(appContext, legacyPrefsName)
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
                _refundLinks.value = persisted.refundLinks
                _financialMonthStartDay.value = persisted.financialMonthStartDay
            }
        }
    }

    @Suppress("LongParameterList")
    private fun schedulePersist(
        expenses: List<ManualCashExpense>,
        annotations: Map<String, TransactionAnnotation>,
        hiddenAccounts: Set<String>,
        accountNicknames: Map<String, String>,
        refundLinks: List<RefundLink>,
        financialMonthStartDay: Int,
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
                        refundLinks = refundLinks,
                        financialMonthStartDay = financialMonthStartDay,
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

        internal const val METADATA_KEY_MANUAL_EXPENSES: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES
        internal const val METADATA_KEY_ANNOTATIONS: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS
        internal const val METADATA_KEY_HIDDEN_ACCOUNTS: String = "passbook_local_hidden_account_ids_json"
        internal const val METADATA_KEY_ACCOUNT_NICKNAMES: String = "passbook_local_account_nicknames_json"
        internal const val METADATA_KEY_REFUND_LINKS: String = "passbook_local_refund_links_json"
        internal const val METADATA_KEY_FINANCIAL_MONTH_START_DAY: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY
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

internal fun normalizeTagList(tags: List<String>): List<String> =
    com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
        .normalizeTagList(tags)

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

internal fun sanitizeRefundLink(
    refundTransactionId: String,
    debitTransactionId: String,
    appliedAmountPaise: Long,
    nowMillis: Long,
): RefundLink? {
    val trimmedRefund = refundTransactionId.trim()
    val trimmedDebit = debitTransactionId.trim()
    val hasValidIds = trimmedRefund.isNotEmpty() && trimmedDebit.isNotEmpty() && trimmedRefund != trimmedDebit
    if (!hasValidIds || appliedAmountPaise <= 0L) {
        return null
    }
    return RefundLink(
        refundTransactionId = trimmedRefund,
        debitTransactionId = trimmedDebit,
        appliedAmountPaise = appliedAmountPaise,
        updatedAtEpochMillis = nowMillis,
    )
}

internal fun normalizeRefundLinks(links: List<RefundLink>): List<RefundLink> {
    if (links.isEmpty()) return emptyList()
    val byRefundId = LinkedHashMap<String, RefundLink>(links.size)
    links.forEach { link ->
        val trimmedRefund = link.refundTransactionId.trim()
        val trimmedDebit = link.debitTransactionId.trim()
        val hasValidIds = trimmedRefund.isNotEmpty() && trimmedDebit.isNotEmpty() && trimmedRefund != trimmedDebit
        if (hasValidIds && link.appliedAmountPaise > 0L) {
            byRefundId[trimmedRefund] =
                link.copy(
                    refundTransactionId = trimmedRefund,
                    debitTransactionId = trimmedDebit,
                )
        }
    }
    return byRefundId.values.sortedWith(
        compareByDescending<RefundLink> { it.updatedAtEpochMillis }
            .thenBy { it.refundTransactionId },
    )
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

internal object PassbookLocalMetadataStoreRegistry :
    PassbookStoreRegistry<PassbookLocalMetadataStore>(
        createFallback = { InMemoryPassbookLocalMetadataStore() },
        onEraseFallback = { store -> store.clearAll() },
    )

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
