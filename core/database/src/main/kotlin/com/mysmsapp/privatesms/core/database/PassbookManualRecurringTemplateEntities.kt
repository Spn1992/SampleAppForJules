package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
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

@Dao
interface PassbookManualRecurringTemplateDao {
    @Query("SELECT * FROM passbook_manual_recurring_templates ORDER BY updated_at_epoch_millis DESC, id ASC")
    fun observeAllTemplates(): Flow<List<PassbookManualRecurringTemplateEntity>>

    @Query("SELECT * FROM passbook_manual_recurring_templates ORDER BY updated_at_epoch_millis DESC, id ASC")
    suspend fun getAllTemplatesSnapshot(): List<PassbookManualRecurringTemplateEntity>

    @Upsert
    suspend fun upsertTemplate(entity: PassbookManualRecurringTemplateEntity)

    @Query("DELETE FROM passbook_manual_recurring_templates WHERE id = :id")
    suspend fun deleteTemplateById(id: String)

    @Query("SELECT * FROM passbook_manual_recurring_occurrences ORDER BY due_local_date_iso DESC, occurrence_key ASC")
    fun observeAllOccurrences(): Flow<List<PassbookManualRecurringOccurrenceEntity>>

    @Query("SELECT * FROM passbook_manual_recurring_occurrences ORDER BY due_local_date_iso DESC, occurrence_key ASC")
    suspend fun getAllOccurrencesSnapshot(): List<PassbookManualRecurringOccurrenceEntity>

    @Upsert
    suspend fun upsertOccurrences(entities: List<PassbookManualRecurringOccurrenceEntity>)

    @Query("DELETE FROM passbook_manual_recurring_occurrences WHERE template_id = :templateId")
    suspend fun deleteOccurrencesForTemplate(templateId: String)

    @Query("DELETE FROM passbook_manual_recurring_templates")
    suspend fun clearAllTemplates()

    @Query("DELETE FROM passbook_manual_recurring_occurrences")
    suspend fun clearAllOccurrences()
}
