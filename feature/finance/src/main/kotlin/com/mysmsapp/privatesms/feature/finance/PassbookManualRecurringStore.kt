@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringOccurrenceEntity
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateDao
import com.mysmsapp.privatesms.core.database.PassbookManualRecurringTemplateEntity
import com.mysmsapp.privatesms.core.model.TransactionDirection
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import java.time.LocalDate
import javax.inject.Singleton

data class ProcessedManualRecurringEntry(
    val templateId: String,
    val dueDate: LocalDate,
    val status: PassbookManualRecurringOccurrenceStatus,
    val postedExpenseId: String? = null,
)

/**
 * Local-only encrypted SQLCipher persistence for user-authored manual recurring expense and
 * income templates and their idempotent processed occurrence log.
 */
interface PassbookManualRecurringStore {
    val templates: StateFlow<List<ManualRecurringTemplate>>
    val occurrences: StateFlow<Map<String, ManualRecurringOccurrenceRecord>>

    fun upsertTemplate(template: ManualRecurringTemplate)

    fun deleteTemplate(templateId: String)

    fun setLifecycleState(
        templateId: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    )

    fun recordOccurrenceProcessed(entry: ProcessedManualRecurringEntry) {
        recordOccurrencesProcessedBatch(listOf(entry))
    }

    fun recordOccurrencesProcessedBatch(entries: List<ProcessedManualRecurringEntry>)

    fun unskipOccurrence(
        templateId: String,
        dueDate: LocalDate,
    ): Boolean = false
}

class InMemoryPassbookManualRecurringStore(
    initialTemplates: List<ManualRecurringTemplate> = emptyList(),
    initialOccurrences: Map<String, ManualRecurringOccurrenceRecord> = emptyMap(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : PassbookManualRecurringStore {
    private val _templates = MutableStateFlow(initialTemplates)
    override val templates: StateFlow<List<ManualRecurringTemplate>> = _templates.asStateFlow()

    private val _occurrences = MutableStateFlow(initialOccurrences)
    override val occurrences: StateFlow<Map<String, ManualRecurringOccurrenceRecord>> = _occurrences.asStateFlow()

    override fun upsertTemplate(template: ManualRecurringTemplate) {
        val sanitized = sanitizeManualRecurringTemplate(template, clockMillis())
        if (sanitized.id.isEmpty() || sanitized.merchantName.isEmpty() || sanitized.amountPaise <= 0L) return
        val processedKeys = _occurrences.value.keys
        _templates.update { current ->
            val existing = current.firstOrNull { it.id == sanitized.id }
            val finalTemplate = reconcileUpsertedTemplate(sanitized, existing, processedKeys)
            listOf(finalTemplate) + current.filterNot { it.id == finalTemplate.id }
        }
    }

    override fun deleteTemplate(templateId: String) {
        val normalized = templateId.trim()
        if (normalized.isEmpty()) return
        _templates.update { current -> current.filterNot { it.id == normalized } }
        _occurrences.update { current -> current.filterValues { it.templateId != normalized } }
    }

    override fun setLifecycleState(
        templateId: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    ) {
        val normalized = templateId.trim()
        if (normalized.isEmpty()) return
        val now = clockMillis()
        _templates.update { current ->
            current.map { existing ->
                if (existing.id == normalized) {
                    existing.copy(lifecycleState = lifecycleState, updatedAtEpochMillis = now)
                } else {
                    existing
                }
            }
        }
    }

    override fun recordOccurrencesProcessedBatch(entries: List<ProcessedManualRecurringEntry>) {
        if (entries.isEmpty()) return
        val now = clockMillis()
        val updatedOccurrences = LinkedHashMap(_occurrences.value)
        val newEntriesByTemplate = LinkedHashMap<String, MutableList<ProcessedManualRecurringEntry>>()
        entries.forEach { entry ->
            val key = PassbookManualRecurringScheduleEngine.occurrenceKey(entry.templateId, entry.dueDate)
            if (!updatedOccurrences.containsKey(key)) {
                updatedOccurrences[key] =
                    ManualRecurringOccurrenceRecord(
                        occurrenceKey = key,
                        templateId = entry.templateId,
                        dueLocalDate = entry.dueDate,
                        status = entry.status,
                        postedExpenseId = entry.postedExpenseId,
                        processedAtEpochMillis = now,
                    )
                newEntriesByTemplate.getOrPut(entry.templateId) { mutableListOf() }.add(entry)
            }
        }
        if (newEntriesByTemplate.isEmpty()) return
        _occurrences.value = updatedOccurrences
        _templates.update { current ->
            current.map { template ->
                val applied = newEntriesByTemplate[template.id].orEmpty()
                if (applied.isEmpty()) {
                    template
                } else {
                    advanceTemplateAfterProcessedOccurrences(
                        template = template,
                        applied = applied,
                        processedKeys = updatedOccurrences.keys,
                        nowMillis = now,
                    )
                }
            }
        }
    }

    override fun unskipOccurrence(
        templateId: String,
        dueDate: LocalDate,
    ): Boolean {
        val normalizedId = templateId.trim()
        if (normalizedId.isEmpty()) return false
        val key = PassbookManualRecurringScheduleEngine.occurrenceKey(normalizedId, dueDate)
        val existing = _occurrences.value[key] ?: return false
        if (existing.status != PassbookManualRecurringOccurrenceStatus.SKIPPED) return false
        val now = clockMillis()
        val updatedOccurrences = LinkedHashMap(_occurrences.value).apply { remove(key) }
        _occurrences.value = updatedOccurrences
        _templates.update { current ->
            current.map { template ->
                if (template.id == normalizedId) {
                    revertTemplateAfterUnskippedOccurrence(
                        template = template,
                        unskippedDueDate = dueDate,
                        processedKeys = updatedOccurrences.keys,
                        nowMillis = now,
                    )
                } else {
                    template
                }
            }
        }
        return true
    }

    fun clearAllInMemory() {
        _templates.value = emptyList()
        _occurrences.value = emptyMap()
    }
}

class RoomPassbookManualRecurringStore(
    private val dao: PassbookManualRecurringTemplateDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : PassbookManualRecurringStore {
    private val _templates = MutableStateFlow<List<ManualRecurringTemplate>>(emptyList())
    override val templates: StateFlow<List<ManualRecurringTemplate>> = _templates.asStateFlow()

    private val _occurrences = MutableStateFlow<Map<String, ManualRecurringOccurrenceRecord>>(emptyMap())
    override val occurrences: StateFlow<Map<String, ManualRecurringOccurrenceRecord>> = _occurrences.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                _templates.value = emptyList()
                _occurrences.value = emptyMap()
            },
        )

    init {
        coordinator.observeStream(
            flow = dao.observeAllTemplates(),
            fetchSnapshot = { dao.getAllTemplatesSnapshot() },
            map = { entities -> entities.mapNotNull { it.toDomainOrNull() } },
            applyLocked = { mapped -> _templates.value = mapped },
        )
        coordinator.observeStream(
            flow = dao.observeAllOccurrences(),
            fetchSnapshot = { dao.getAllOccurrencesSnapshot() },
            map = { entities -> entities.toDomainMap() },
            applyLocked = { mapped -> _occurrences.value = mapped },
        )
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    override fun upsertTemplate(template: ManualRecurringTemplate) {
        coordinator.withLock {
            val sanitized = sanitizeManualRecurringTemplate(template, clockMillis())
            if (sanitized.id.isEmpty() || sanitized.merchantName.isEmpty() || sanitized.amountPaise <= 0L) return@withLock
            val existing = _templates.value.firstOrNull { it.id == sanitized.id }
            val finalTemplate = reconcileUpsertedTemplate(sanitized, existing, _occurrences.value.keys)
            _templates.value = listOf(finalTemplate) + _templates.value.filterNot { it.id == finalTemplate.id }
            val entity = finalTemplate.toEntity()
            coordinator.enqueuePersistLocked {
                dao.upsertTemplate(entity)
            }
        }
    }

    override fun deleteTemplate(templateId: String) {
        val normalized = templateId.trim()
        if (normalized.isEmpty()) return
        coordinator.withLock {
            _templates.value = _templates.value.filterNot { it.id == normalized }
            _occurrences.value = _occurrences.value.filterValues { it.templateId != normalized }
            coordinator.enqueuePersistLocked {
                dao.deleteOccurrencesForTemplate(normalized)
                dao.deleteTemplateById(normalized)
            }
        }
    }

    override fun setLifecycleState(
        templateId: String,
        lifecycleState: PassbookCommitmentLifecycleState,
    ) {
        val normalized = templateId.trim()
        if (normalized.isEmpty()) return
        coordinator.withLock {
            val now = clockMillis()
            var updatedEntity: PassbookManualRecurringTemplateEntity? = null
            _templates.value =
                _templates.value.map { existing ->
                    if (existing.id == normalized) {
                        val next = existing.copy(lifecycleState = lifecycleState, updatedAtEpochMillis = now)
                        updatedEntity = next.toEntity()
                        next
                    } else {
                        existing
                    }
                }
            val entityToSave = updatedEntity ?: return@withLock
            coordinator.enqueuePersistLocked {
                dao.upsertTemplate(entityToSave)
            }
        }
    }

    override fun recordOccurrencesProcessedBatch(entries: List<ProcessedManualRecurringEntry>) {
        if (entries.isEmpty()) return
        coordinator.withLock {
            val now = clockMillis()
            val updatedOccurrences = LinkedHashMap(_occurrences.value)
            val entitiesToInsert = ArrayList<PassbookManualRecurringOccurrenceEntity>()
            val newEntriesByTemplate = LinkedHashMap<String, MutableList<ProcessedManualRecurringEntry>>()
            entries.forEach { entry ->
                val key = PassbookManualRecurringScheduleEngine.occurrenceKey(entry.templateId, entry.dueDate)
                if (!updatedOccurrences.containsKey(key)) {
                    val record =
                        ManualRecurringOccurrenceRecord(
                            occurrenceKey = key,
                            templateId = entry.templateId,
                            dueLocalDate = entry.dueDate,
                            status = entry.status,
                            postedExpenseId = entry.postedExpenseId,
                            processedAtEpochMillis = now,
                        )
                    updatedOccurrences[key] = record
                    entitiesToInsert.add(record.toEntity())
                    newEntriesByTemplate.getOrPut(entry.templateId) { mutableListOf() }.add(entry)
                }
            }
            if (entitiesToInsert.isEmpty()) return@withLock
            _occurrences.value = updatedOccurrences
            val updatedTemplateEntities = ArrayList<PassbookManualRecurringTemplateEntity>()
            _templates.value =
                _templates.value.map { template ->
                    val applied = newEntriesByTemplate[template.id].orEmpty()
                    if (applied.isEmpty()) {
                        template
                    } else {
                        val next =
                            advanceTemplateAfterProcessedOccurrences(
                                template = template,
                                applied = applied,
                                processedKeys = updatedOccurrences.keys,
                                nowMillis = now,
                            )
                        updatedTemplateEntities.add(next.toEntity())
                        next
                    }
                }
            coordinator.enqueuePersistLocked {
                dao.upsertOccurrences(entitiesToInsert)
                updatedTemplateEntities.forEach { entity -> dao.upsertTemplate(entity) }
            }
        }
    }

    override fun unskipOccurrence(
        templateId: String,
        dueDate: LocalDate,
    ): Boolean {
        val normalizedId = templateId.trim()
        if (normalizedId.isEmpty()) return false
        return coordinator.withLock {
            val key = PassbookManualRecurringScheduleEngine.occurrenceKey(normalizedId, dueDate)
            val existing = _occurrences.value[key] ?: return@withLock false
            if (existing.status != PassbookManualRecurringOccurrenceStatus.SKIPPED) return@withLock false
            val now = clockMillis()
            val updatedOccurrences = LinkedHashMap(_occurrences.value).apply { remove(key) }
            _occurrences.value = updatedOccurrences
            var updatedTemplateEntity: PassbookManualRecurringTemplateEntity? = null
            _templates.value =
                _templates.value.map { template ->
                    if (template.id == normalizedId) {
                        val next =
                            revertTemplateAfterUnskippedOccurrence(
                                template = template,
                                unskippedDueDate = dueDate,
                                processedKeys = updatedOccurrences.keys,
                                nowMillis = now,
                            )
                        updatedTemplateEntity = next.toEntity()
                        next
                    } else {
                        template
                    }
                }
            val entityToPersist = updatedTemplateEntity
            coordinator.enqueuePersistLocked {
                dao.unskipOccurrenceAtomically(
                    occurrenceKey = key,
                    updatedTemplate = entityToPersist,
                )
            }
            true
        }
    }
}

private fun sanitizeManualRecurringTemplate(
    template: ManualRecurringTemplate,
    nowMillis: Long,
): ManualRecurringTemplate {
    val sanitizedEndDate = template.endDate?.takeIf { !it.isBefore(template.startDate) }
    val sanitizedRemaining = template.remainingCount?.coerceIn(0, MAX_REMAINING_INSTALLMENTS)
    val sanitizedCadence =
        if (template.cadence == PassbookRecurringCadence.IRREGULAR) {
            PassbookRecurringCadence.MONTHLY
        } else {
            template.cadence
        }
    return template.copy(
        id = template.id.trim(),
        merchantName = template.merchantName.trim(),
        cadence = sanitizedCadence,
        endDate = sanitizedEndDate,
        remainingCount = sanitizedRemaining,
        note = template.note.trim(),
        tags =
            template.tags
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct(),
        createdAtEpochMillis = if (template.createdAtEpochMillis > 0L) template.createdAtEpochMillis else nowMillis,
        updatedAtEpochMillis = nowMillis,
    )
}

private fun reconcileUpsertedTemplate(
    sanitized: ManualRecurringTemplate,
    existing: ManualRecurringTemplate?,
    processedKeys: Set<String>,
): ManualRecurringTemplate {
    val preservedCreated =
        if (existing != null && existing.createdAtEpochMillis > 0L) {
            existing.createdAtEpochMillis
        } else {
            sanitized.createdAtEpochMillis
        }
    val scheduleChanged =
        existing != null &&
            (sanitized.startDate != existing.startDate || sanitized.cadence != existing.cadence)
    val reconciledLastProcessed =
        if (scheduleChanged) {
            PassbookManualRecurringScheduleEngine.computeContiguousLastProcessedDueDate(
                template = sanitized.copy(lastProcessedDueDate = null),
                processedKeys = processedKeys,
            )
        } else {
            sanitized.lastProcessedDueDate
        }
    return sanitized.copy(
        createdAtEpochMillis = preservedCreated,
        lastProcessedDueDate = reconciledLastProcessed,
    )
}

private fun advanceTemplateAfterProcessedOccurrences(
    template: ManualRecurringTemplate,
    applied: List<ProcessedManualRecurringEntry>,
    processedKeys: Set<String>,
    nowMillis: Long,
): ManualRecurringTemplate {
    val nextLastProcessed =
        PassbookManualRecurringScheduleEngine.computeContiguousLastProcessedDueDate(
            template = template,
            processedKeys = processedKeys,
        )
    val nextRemaining = template.remainingCount?.let { (it - applied.size).coerceAtLeast(0) }
    return template.copy(
        lastProcessedDueDate = nextLastProcessed,
        remainingCount = nextRemaining,
        updatedAtEpochMillis = nowMillis,
    )
}

private fun revertTemplateAfterUnskippedOccurrence(
    template: ManualRecurringTemplate,
    unskippedDueDate: LocalDate,
    processedKeys: Set<String>,
    nowMillis: Long,
): ManualRecurringTemplate {
    val recomputedLastProcessed =
        PassbookManualRecurringScheduleEngine.computeContiguousLastProcessedDueDate(
            template = template.copy(lastProcessedDueDate = null),
            processedKeys = processedKeys,
        )
    val existingWatermark = template.lastProcessedDueDate
    val preserveEarlierLegacyWatermark =
        existingWatermark != null &&
            existingWatermark.isBefore(unskippedDueDate) &&
            PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, existingWatermark) !in processedKeys &&
            (recomputedLastProcessed == null || recomputedLastProcessed.isBefore(existingWatermark))
    val nextLastProcessed = if (preserveEarlierLegacyWatermark) existingWatermark else recomputedLastProcessed
    val nextRemaining = template.remainingCount?.let { (it + 1).coerceAtMost(MAX_REMAINING_INSTALLMENTS) }
    return template.copy(
        lastProcessedDueDate = nextLastProcessed,
        remainingCount = nextRemaining,
        updatedAtEpochMillis = nowMillis,
    )
}

private fun ManualRecurringTemplate.toEntity(): PassbookManualRecurringTemplateEntity =
    PassbookManualRecurringTemplateEntity(
        id = id,
        direction = direction.name,
        merchantName = merchantName,
        amountPaise = amountPaise,
        categoryKey = categoryKey?.rawKey,
        cadence = cadence.name,
        startDateIso = startDate.toString(),
        endDateIso = endDate?.toString(),
        remainingCount = remainingCount,
        postingMode = postingMode.name,
        lifecycleState = lifecycleState.name,
        note = note,
        tagsJson = encodeTagsJson(tags),
        lastProcessedDueDateIso = lastProcessedDueDate?.toString(),
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        reminderEnabled = reminderEnabled,
        reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
    )

fun PassbookManualRecurringTemplateEntity.toDomainOrNull(): ManualRecurringTemplate? {
    val parsedStart = parseIsoLocalDateOrNull(startDateIso) ?: return null
    val parsedDirection =
        TransactionDirection.entries.firstOrNull { it.name.equals(direction.trim(), ignoreCase = true) }
            ?: TransactionDirection.DEBIT
    val parsedCadence =
        PassbookRecurringCadence
            .fromPersistedNameOrNull(cadence)
            ?.takeIf { it != PassbookRecurringCadence.IRREGULAR }
            ?: PassbookRecurringCadence.MONTHLY
    return ManualRecurringTemplate(
        id = id,
        direction = parsedDirection,
        merchantName = merchantName,
        amountPaise = amountPaise,
        categoryKey = PassbookCategoryKey.fromPersistedOrNull(categoryKey),
        cadence = parsedCadence,
        startDate = parsedStart,
        endDate = parseIsoLocalDateOrNull(endDateIso),
        remainingCount = remainingCount?.coerceAtLeast(0),
        postingMode =
            PassbookManualRecurringPostingMode.fromPersistedNameOrNull(postingMode)
                ?: PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
        lifecycleState =
            PassbookCommitmentLifecycleState.fromPersistedNameOrNull(lifecycleState)
                ?: PassbookCommitmentLifecycleState.ACTIVE,
        note = note,
        tags = decodeTagsJson(tagsJson),
        lastProcessedDueDate = parseIsoLocalDateOrNull(lastProcessedDueDateIso),
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        reminderEnabled = reminderEnabled,
        reminderLeadDays = PassbookRecurringRenewalAlertKeys.sanitizeLeadDays(reminderLeadDays),
    )
}

private fun List<PassbookManualRecurringOccurrenceEntity>.toDomainMap(): Map<String, ManualRecurringOccurrenceRecord> {
    val result = LinkedHashMap<String, ManualRecurringOccurrenceRecord>(size)
    forEach { entity ->
        val dueDate = parseIsoLocalDateOrNull(entity.dueLocalDateIso) ?: return@forEach
        val status =
            PassbookManualRecurringOccurrenceStatus.fromPersistedNameOrNull(entity.status)
                ?: PassbookManualRecurringOccurrenceStatus.POSTED
        result[entity.occurrenceKey] =
            ManualRecurringOccurrenceRecord(
                occurrenceKey = entity.occurrenceKey,
                templateId = entity.templateId,
                dueLocalDate = dueDate,
                status = status,
                postedExpenseId = entity.postedExpenseId,
                processedAtEpochMillis = entity.processedAtEpochMillis,
            )
    }
    return result
}

private fun ManualRecurringOccurrenceRecord.toEntity(): PassbookManualRecurringOccurrenceEntity =
    PassbookManualRecurringOccurrenceEntity(
        occurrenceKey = occurrenceKey,
        templateId = templateId,
        dueLocalDateIso = dueLocalDate.toString(),
        status = status.name,
        postedExpenseId = postedExpenseId,
        processedAtEpochMillis = processedAtEpochMillis,
    )

private fun parseIsoLocalDateOrNull(raw: String?): LocalDate? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { LocalDate.parse(trimmed) }.getOrNull()
}

private fun encodeTagsJson(tags: List<String>): String {
    val array = JSONArray()
    tags.forEach { tag ->
        val trimmed = tag.trim()
        if (trimmed.isNotEmpty()) array.put(trimmed)
    }
    return array.toString()
}

private fun decodeTagsJson(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
    return runCatching {
        val array = JSONArray(trimmed)
        buildList(array.length()) {
            for (i in 0 until array.length()) {
                val item = array.optString(i).trim()
                if (item.isNotEmpty()) add(item)
            }
        }
    }.getOrElse { parseTransactionTags(trimmed) }
}

internal object PassbookManualRecurringStoreRegistry :
    PassbookStoreRegistry<PassbookManualRecurringStore>(
        createFallback = { InMemoryPassbookManualRecurringStore() },
        onEraseFallback = { store -> (store as? InMemoryPassbookManualRecurringStore)?.clearAllInMemory() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookManualRecurringModule {
    @Provides
    @Singleton
    fun providePassbookManualRecurringStore(
        @ApplicationContext context: Context,
        dao: PassbookManualRecurringTemplateDao,
    ): PassbookManualRecurringStore =
        RoomPassbookManualRecurringStore(dao = dao).also { store ->
            PassbookManualRecurringStoreRegistry.register(context, store)
        }
}
