package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.SharedPreferences
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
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
    val category: PassbookExpenseCategory = PassbookExpenseCategory.OTHER,
    val occurredAtEpochMillis: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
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
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = trimmedMerchant,
            merchantNormalized = trimmedMerchant.lowercase(Locale.ROOT),
            merchantDisplayName = trimmedMerchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.WALLET,
            direction = TransactionDirection.DEBIT,
            userOverridden = false,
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
 * Local-only persistence for manual cash expenses and per-transaction personal notes/tags.
 */
interface PassbookLocalMetadataStore {
    val manualCashExpenses: StateFlow<List<ManualCashExpense>>
    val annotations: StateFlow<Map<String, TransactionAnnotation>>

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

    fun clearAll()
}

class InMemoryPassbookLocalMetadataStore(
    initialManualExpenses: List<ManualCashExpense> = emptyList(),
    initialAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : PassbookLocalMetadataStore {
    private val _manualCashExpenses = MutableStateFlow(initialManualExpenses)
    override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = _manualCashExpenses.asStateFlow()

    private val _annotations = MutableStateFlow(seedAnnotations(initialManualExpenses, initialAnnotations))
    override val annotations: StateFlow<Map<String, TransactionAnnotation>> = _annotations.asStateFlow()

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

    override fun clearAll() {
        _manualCashExpenses.value = emptyList()
        _annotations.value = emptyMap()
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
 * SharedPreferences-backed JSON persistence for manual cash expenses and per-transaction notes/tags.
 *
 * Scoped inside `feature/finance` so no `:core:database` schema migration is required, while
 * registering with [DatabaseDataErasureNotifier] so full data erasure clears all local metadata.
 */
class SharedPreferencesPassbookLocalMetadataStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : PassbookLocalMetadataStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val lock = Any()

    private val _manualCashExpenses = MutableStateFlow(loadManualExpenses(prefs))
    override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = _manualCashExpenses.asStateFlow()

    private val _annotations =
        MutableStateFlow(seedAnnotations(_manualCashExpenses.value, loadAnnotations(prefs)))
    override val annotations: StateFlow<Map<String, TransactionAnnotation>> = _annotations.asStateFlow()

    private val erasureListener: () -> Unit = {
        clearAll()
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
    }

    override fun upsertManualCashExpense(expense: ManualCashExpense) {
        val sanitized = sanitizeManualExpense(expense, clockMillis()) ?: return
        synchronized(lock) {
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
            persist(nextExpenses, nextAnnotations)
        }
    }

    override fun deleteManualCashExpense(expenseId: String) {
        if (expenseId.isBlank()) return
        synchronized(lock) {
            val nextExpenses = _manualCashExpenses.value.filterNot { it.id == expenseId }
            val nextAnnotations = _annotations.value - expenseId
            _manualCashExpenses.value = nextExpenses
            _annotations.value = nextAnnotations
            persist(nextExpenses, nextAnnotations)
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
            persist(nextExpenses, nextAnnotations)
        }
    }

    override fun clearAll() {
        synchronized(lock) {
            _manualCashExpenses.value = emptyList()
            _annotations.value = emptyMap()
            prefs.edit().clear().apply()
        }
    }

    private fun persist(
        expenses: List<ManualCashExpense>,
        annotations: Map<String, TransactionAnnotation>,
    ) {
        prefs
            .edit()
            .putString(KEY_MANUAL_EXPENSES, encodeManualExpenses(expenses))
            .putString(KEY_ANNOTATIONS, encodeAnnotations(annotations))
            .apply()
    }

    companion object {
        const val DEFAULT_PREFS_NAME: String = "passbook_local_metadata"
        private const val KEY_MANUAL_EXPENSES = "manual_cash_expenses_json"
        private const val KEY_ANNOTATIONS = "transaction_annotations_json"

        private fun encodeManualExpenses(expenses: List<ManualCashExpense>): String {
            val array = JSONArray()
            expenses.forEach { item ->
                val obj =
                    JSONObject()
                        .put("id", item.id)
                        .put("merchantName", item.merchantName)
                        .put("amountPaise", item.amountPaise)
                        .put("category", item.category.name)
                        .put("occurredAtEpochMillis", item.occurredAtEpochMillis)
                        .put("note", item.note)
                        .put("tags", JSONArray(item.tags))
                        .put("updatedAtEpochMillis", item.updatedAtEpochMillis)
                array.put(obj)
            }
            return array.toString()
        }

        private fun loadManualExpenses(prefs: SharedPreferences): List<ManualCashExpense> {
            val raw = prefs.getString(KEY_MANUAL_EXPENSES, null).orEmpty()
            if (raw.isBlank()) return emptyList()
            return try {
                val array = JSONArray(raw)
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val id = obj.optString("id").trim()
                        val merchant = obj.optString("merchantName").trim()
                        val amount = obj.optLong("amountPaise", 0L)
                        val occurredAt = obj.optLong("occurredAtEpochMillis", 0L)
                        val hasRequiredText = id.isNotEmpty() && merchant.isNotEmpty()
                        if (!hasRequiredText || amount <= 0L || occurredAt <= 0L) continue
                        val category =
                            PassbookExpenseCategory.fromPersistedNameOrNull(obj.optString("category"))
                                ?: PassbookExpenseCategory.OTHER
                        val note = obj.optString("note").trim()
                        val tags = decodeStringArray(obj.optJSONArray("tags"))
                        val updatedAt = obj.optLong("updatedAtEpochMillis", occurredAt)
                        add(
                            ManualCashExpense(
                                id = id,
                                merchantName = merchant,
                                amountPaise = amount,
                                category = category,
                                occurredAtEpochMillis = occurredAt,
                                note = note,
                                tags = tags,
                                updatedAtEpochMillis = updatedAt,
                            ),
                        )
                    }
                }.sortedByDescending { it.occurredAtEpochMillis }
            } catch (_: JSONException) {
                emptyList()
            }
        }

        private fun encodeAnnotations(annotations: Map<String, TransactionAnnotation>): String {
            val array = JSONArray()
            annotations.values.forEach { item ->
                if (item.isEmpty) return@forEach
                val obj =
                    JSONObject()
                        .put("transactionId", item.transactionId)
                        .put("note", item.note)
                        .put("tags", JSONArray(item.tags))
                        .put("updatedAtEpochMillis", item.updatedAtEpochMillis)
                array.put(obj)
            }
            return array.toString()
        }

        private fun loadAnnotations(prefs: SharedPreferences): Map<String, TransactionAnnotation> {
            val raw = prefs.getString(KEY_ANNOTATIONS, null).orEmpty()
            if (raw.isBlank()) return emptyMap()
            return try {
                val array = JSONArray(raw)
                val result = LinkedHashMap<String, TransactionAnnotation>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val txnId = obj.optString("transactionId").trim()
                    if (txnId.isEmpty()) continue
                    val note = obj.optString("note").trim()
                    val tags = decodeStringArray(obj.optJSONArray("tags"))
                    if (note.isEmpty() && tags.isEmpty()) continue
                    result[txnId] =
                        TransactionAnnotation(
                            transactionId = txnId,
                            note = note,
                            tags = tags,
                            updatedAtEpochMillis = obj.optLong("updatedAtEpochMillis", 0L),
                        )
                }
                result
            } catch (_: JSONException) {
                emptyMap()
            }
        }

        private fun decodeStringArray(array: JSONArray?): List<String> {
            if (array == null || array.length() == 0) return emptyList()
            val items = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val value = array.optString(i).trim()
                if (value.isNotEmpty()) items.add(value)
            }
            return normalizeTagList(items)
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

private fun normalizeTagList(tags: List<String>): List<String> {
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

private fun seedAnnotations(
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
    ): PassbookLocalMetadataStore =
        SharedPreferencesPassbookLocalMetadataStore(context = context).also { store ->
            PassbookLocalMetadataStoreRegistry.register(context, store)
        }
}
