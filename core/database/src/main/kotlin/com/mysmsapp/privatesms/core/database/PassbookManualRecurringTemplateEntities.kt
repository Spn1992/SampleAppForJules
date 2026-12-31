package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Encrypted Room entity persisting user-authored manual recurring expense and income templates
 * inside SQLCipher (`passbook_manual_recurring_templates`).
 *
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_manual_recurring_templates",
    indices = [
        Index(value = ["lifecycle_state", "direction"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookManualRecurringTemplateEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "direction")
    val direction: String,
    @ColumnInfo(name = "merchant_name")
    val merchantName: String,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "category_key")
    val categoryKey: String? = null,
    @ColumnInfo(name = "cadence")
    val cadence: String,
    @ColumnInfo(name = "start_date_iso")
    val startDateIso: String,
    @ColumnInfo(name = "end_date_iso")
    val endDateIso: String? = null,
    @ColumnInfo(name = "remaining_count")
    val remainingCount: Int? = null,
    @ColumnInfo(name = "posting_mode")
    val postingMode: String,
    @ColumnInfo(name = "lifecycle_state")
    val lifecycleState: String,
    @ColumnInfo(name = "note")
    val note: String = "",
    @ColumnInfo(name = "tags_json")
    val tagsJson: String = "[]",
    @ColumnInfo(name = "last_processed_due_date_iso")
    val lastProcessedDueDateIso: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "reminder_enabled", defaultValue = "1")
    val reminderEnabled: Boolean = true,
    @ColumnInfo(name = "reminder_lead_days")
    val reminderLeadDays: Int? = null,
)

/**
 * Encrypted Room entity recording each posted or skipped occurrence keyed by
 * `(template_id, due_local_date_iso)` so repeated launches, process death, or clock skew never
 * duplicate manual cash ledger entries.
 *
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_manual_recurring_occurrences",
    indices = [
        Index(value = ["template_id", "due_local_date_iso"], unique = true),
    ],
)
data class PassbookManualRecurringOccurrenceEntity(
    @PrimaryKey
    @ColumnInfo(name = "occurrence_key")
    val occurrenceKey: String,
    @ColumnInfo(name = "template_id")
    val templateId: String,
    @ColumnInfo(name = "due_local_date_iso")
    val dueLocalDateIso: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "posted_expense_id")
    val postedExpenseId: String? = null,
    @ColumnInfo(name = "processed_at_epoch_millis")
    val processedAtEpochMillis: Long,
)

private const val MANUAL_RECURRING_LOOKUP_CHUNK_SIZE = 500

@Dao
@Suppress("TooManyFunctions")
interface PassbookManualRecurringTemplateDao {
    @Query("SELECT * FROM passbook_manual_recurring_templates ORDER BY updated_at_epoch_millis DESC, id ASC")
    fun observeAllTemplates(): Flow<List<PassbookManualRecurringTemplateEntity>>

    @Query("SELECT * FROM passbook_manual_recurring_templates ORDER BY updated_at_epoch_millis DESC, id ASC")
    suspend fun getAllTemplatesSnapshot(): List<PassbookManualRecurringTemplateEntity>

    suspend fun getTemplatesPageAfter(
        afterId: String,
        limit: Int,
    ): List<PassbookManualRecurringTemplateEntity> {
        if (limit <= 0) return emptyList()
        return getAllTemplatesSnapshot()
            .asSequence()
            .filter { it.id > afterId }
            .sortedBy { it.id }
            .take(limit)
            .toList()
    }

    suspend fun getTemplatesByIds(ids: List<String>): List<PassbookManualRecurringTemplateEntity> {
        if (ids.isEmpty()) return emptyList()
        val targets = ids.toSet()
        return getAllTemplatesSnapshot().filter { it.id in targets }
    }

    suspend fun getExistingTemplateIds(ids: List<String>): List<String> = getTemplatesByIds(ids).map { it.id }

    @Upsert
    suspend fun upsertTemplate(entity: PassbookManualRecurringTemplateEntity)

    suspend fun upsertTemplates(entities: List<PassbookManualRecurringTemplateEntity>) {
        entities.forEach { upsertTemplate(it) }
    }

    @Query("DELETE FROM passbook_manual_recurring_templates WHERE id = :id")
    suspend fun deleteTemplateById(id: String)

    @Query("SELECT * FROM passbook_manual_recurring_occurrences ORDER BY due_local_date_iso DESC, occurrence_key ASC")
    fun observeAllOccurrences(): Flow<List<PassbookManualRecurringOccurrenceEntity>>

    @Query("SELECT * FROM passbook_manual_recurring_occurrences ORDER BY due_local_date_iso DESC, occurrence_key ASC")
    suspend fun getAllOccurrencesSnapshot(): List<PassbookManualRecurringOccurrenceEntity>

    @Query("SELECT occurrence_key FROM passbook_manual_recurring_occurrences")
    suspend fun getAllOccurrenceKeysSnapshot(): List<String>

    suspend fun getOccurrencesPageAfter(
        afterKey: String,
        limit: Int,
    ): List<PassbookManualRecurringOccurrenceEntity> {
        if (limit <= 0) return emptyList()
        return getAllOccurrencesSnapshot()
            .asSequence()
            .filter { it.occurrenceKey > afterKey }
            .sortedBy { it.occurrenceKey }
            .take(limit)
            .toList()
    }

    suspend fun getOccurrencesByKeys(keys: List<String>): List<PassbookManualRecurringOccurrenceEntity> {
        if (keys.isEmpty()) return emptyList()
        val targets = keys.toSet()
        return getAllOccurrencesSnapshot().filter { it.occurrenceKey in targets }
    }

    @Upsert
    suspend fun upsertOccurrences(entities: List<PassbookManualRecurringOccurrenceEntity>)

    @Query("DELETE FROM passbook_manual_recurring_occurrences WHERE template_id = :templateId")
    suspend fun deleteOccurrencesForTemplate(templateId: String)

    @Query(
        "DELETE FROM passbook_manual_recurring_occurrences " +
            "WHERE occurrence_key = :occurrenceKey AND status = 'SKIPPED'",
    )
    suspend fun deleteSkippedOccurrenceByKey(occurrenceKey: String): Int

    @Transaction
    suspend fun unskipOccurrenceAtomically(
        occurrenceKey: String,
        updatedTemplate: PassbookManualRecurringTemplateEntity?,
    ): Boolean {
        val deletedRows = deleteSkippedOccurrenceByKey(occurrenceKey)
        if (deletedRows > 0 && updatedTemplate != null) {
            upsertTemplate(updatedTemplate)
        }
        return deletedRows > 0
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookManualRecurringTemplateDao : PassbookManualRecurringTemplateDao {
    @Query("SELECT * FROM passbook_manual_recurring_templates WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    override suspend fun getTemplatesPageAfter(
        afterId: String,
        limit: Int,
    ): List<PassbookManualRecurringTemplateEntity>

    @Query("SELECT * FROM passbook_manual_recurring_templates WHERE id IN (:ids)")
    suspend fun getTemplatesByIdsChunk(ids: List<String>): List<PassbookManualRecurringTemplateEntity>

    override suspend fun getTemplatesByIds(ids: List<String>): List<PassbookManualRecurringTemplateEntity> {
        val distinctIds = ids.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= MANUAL_RECURRING_LOOKUP_CHUNK_SIZE) {
            return getTemplatesByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(MANUAL_RECURRING_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getTemplatesByIdsChunk(chunk)
        }
    }

    @Query("SELECT id FROM passbook_manual_recurring_templates WHERE id IN (:ids)")
    suspend fun getExistingTemplateIdsChunk(ids: List<String>): List<String>

    override suspend fun getExistingTemplateIds(ids: List<String>): List<String> {
        val distinctIds = ids.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= MANUAL_RECURRING_LOOKUP_CHUNK_SIZE) {
            return getExistingTemplateIdsChunk(distinctIds)
        }
        return distinctIds.chunked(MANUAL_RECURRING_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getExistingTemplateIdsChunk(chunk)
        }
    }

    @Upsert
    override suspend fun upsertTemplates(entities: List<PassbookManualRecurringTemplateEntity>)

    @Query(
        "SELECT * FROM passbook_manual_recurring_occurrences " +
            "WHERE occurrence_key > :afterKey ORDER BY occurrence_key ASC LIMIT :limit",
    )
    override suspend fun getOccurrencesPageAfter(
        afterKey: String,
        limit: Int,
    ): List<PassbookManualRecurringOccurrenceEntity>

    @Query("SELECT * FROM passbook_manual_recurring_occurrences WHERE occurrence_key IN (:keys)")
    suspend fun getOccurrencesByKeysChunk(keys: List<String>): List<PassbookManualRecurringOccurrenceEntity>

    override suspend fun getOccurrencesByKeys(keys: List<String>): List<PassbookManualRecurringOccurrenceEntity> {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return emptyList()
        if (distinctKeys.size <= MANUAL_RECURRING_LOOKUP_CHUNK_SIZE) {
            return getOccurrencesByKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(MANUAL_RECURRING_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getOccurrencesByKeysChunk(chunk)
        }
    }
}
