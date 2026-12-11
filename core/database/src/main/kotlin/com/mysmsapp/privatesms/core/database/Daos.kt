package com.mysmsapp.privatesms.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ScopedMoveRuleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(entity: ScopedMoveRuleEntity)

    @Query("SELECT * FROM scoped_move_rules WHERE normalizedSender = :normalizedSender ORDER BY updatedAtEpochMs DESC")
    suspend fun getRulesForSender(normalizedSender: String): List<ScopedMoveRuleEntity>

    @Query("SELECT * FROM scoped_move_rules ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllRules(): List<ScopedMoveRuleEntity>

    @Query("SELECT * FROM scoped_move_rules ORDER BY updatedAtEpochMs DESC")
    fun observeAllRules(): Flow<List<ScopedMoveRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<ScopedMoveRuleEntity>)

    @Query("SELECT COUNT(*) FROM scoped_move_rules")
    suspend fun countAll(): Int

    @Query("DELETE FROM scoped_move_rules WHERE ruleId = :ruleId")
    suspend fun deleteRuleById(ruleId: String)
}

@Dao
interface SingleMessageOverrideDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOverride(entity: SingleMessageOverrideEntity)

    @Query("SELECT * FROM single_message_overrides")
    suspend fun getAllOverrides(): List<SingleMessageOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<SingleMessageOverrideEntity>)

    @Query("SELECT COUNT(*) FROM single_message_overrides")
    suspend fun countAll(): Int

    @Query("DELETE FROM single_message_overrides WHERE messageId = :messageId")
    suspend fun deleteByMessageId(messageId: String)
}

@Dao
interface ClassificationAuditDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(records: List<ClassificationAuditEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(records: List<ClassificationAuditEntity>)

    @Query("SELECT * FROM classification_audit_records WHERE messageId = :messageId LIMIT 1")
    suspend fun getByMessageId(messageId: String): ClassificationAuditEntity?

    @Query("SELECT * FROM classification_audit_records WHERE visibleInAllMessages = 1 ORDER BY evaluatedAtEpochMs DESC")
    suspend fun getAllReachableInAllMessages(): List<ClassificationAuditEntity>

    @Query("SELECT COUNT(*) FROM classification_audit_records")
    suspend fun countAll(): Int
}

@Dao
interface ReminderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(reminders: List<ReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(reminder: ReminderEntity)

    @Query("SELECT * FROM reminders ORDER BY event_epoch_millis ASC")
    suspend fun getAllReminders(): List<ReminderEntity>

    @Query("DELETE FROM reminders WHERE reminder_id = :reminderId")
    suspend fun deleteById(reminderId: String)
}
