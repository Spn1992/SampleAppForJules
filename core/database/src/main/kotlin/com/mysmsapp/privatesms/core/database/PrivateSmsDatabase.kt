package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import android.os.UserManager
import androidx.core.database.getStringOrNull
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.DatabaseConfiguration
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import javax.inject.Provider
import javax.inject.Singleton

@Entity(
    tableName = "app_metadata",
    indices = [Index(value = ["updated_at_epoch_millis"])],
)
data class AppMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "metadata_key")
    val metadataKey: String,
    @ColumnInfo(name = "metadata_value")
    val metadataValue: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Computes the exact exclusive UTF-8/ASCII upper bound for a half-open SQLite B-tree range scan
 * (`metadata_key >= :prefixStart AND metadata_key < :prefixEnd`).
 *
 * Increments the last character below [Char.MAX_VALUE] (skipping the UTF-16 surrogate gap
 * `0xD800..0xDFFF` so the resulting bound remains valid UTF-8).
 */
fun computeMetadataPrefixUpperBound(prefix: String): String {
    require(prefix.isNotEmpty()) { "Metadata key prefix must not be empty." }
    for (index in prefix.lastIndex downTo 0) {
        val code = prefix[index].code
        if (code < Char.MAX_VALUE.code) {
            val nextCode = if (code == 0xD7FF) 0xE000 else code + 1
            return prefix.substring(0, index) + Char(nextCode)
        }
    }
    throw IllegalArgumentException("Cannot compute exclusive upper bound for prefix consisting solely of U+FFFF.")
}

/**
 * Extracts a literal prefix from a simple SQLite `LIKE` prefix pattern (such as
 * `"unanswered_nudge_state:%"` or `"reply_draft:%"`) when it can be safely rewritten to an
 * indexed half-open B-tree range scan.
 *
 * Returns `null` if the pattern does not end with `%`, is empty before `%`, contains an interior
 * `%` wildcard, or has no representable exclusive UTF-16 upper bound.
 */
internal fun extractLiteralPrefixFromLikePattern(prefixPattern: String): String? {
    val candidate = prefixPattern.removeSuffix("%")
    val isSimpleLiteralPrefix =
        prefixPattern.endsWith("%") &&
            candidate.isNotEmpty() &&
            '%' !in candidate &&
            candidate.any { it < Char.MAX_VALUE }
    return candidate.takeIf { isSimpleLiteralPrefix }
}

data class MetadataPrefixAggregate(
    @ColumnInfo(name = "row_count")
    val rowCount: Int,
    @ColumnInfo(name = "max_updated_at")
    val maxUpdatedAt: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface AppMetadataDao {
    @Query("SELECT * FROM app_metadata WHERE metadata_key = :key LIMIT 1")
    fun observeByKey(key: String): Flow<AppMetadataEntity?>

    fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return flowOf(emptyList())
        return combine(distinctKeys.map { key -> observeByKey(key) }) { entities ->
            entities.filterNotNull()
        }.distinctUntilChanged()
    }

    @Query("SELECT * FROM app_metadata WHERE metadata_key = :key LIMIT 1")
    suspend fun getByKey(key: String): AppMetadataEntity?

    suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return emptyList()
        return distinctKeys.mapNotNull { key -> getByKey(key) }
    }

    suspend fun getByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): List<AppMetadataEntity> = emptyList()

    suspend fun getAggregateByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): MetadataPrefixAggregate {
        val rows = getByKeyPrefixRange(prefixStart = prefixStart, prefixEnd = prefixEnd)
        return MetadataPrefixAggregate(
            rowCount = rows.size,
            maxUpdatedAt = rows.maxOfOrNull { it.updatedAtEpochMillis } ?: 0L,
        )
    }

    fun observeByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): Flow<List<AppMetadataEntity>> = flowOf(emptyList())

    suspend fun getByKeyPrefix(prefix: String): List<AppMetadataEntity> {
        if (prefix.isEmpty()) return emptyList()
        val prefixEnd = computeMetadataPrefixUpperBound(prefix)
        return getByKeyPrefixRange(prefixStart = prefix, prefixEnd = prefixEnd)
            .filter { it.metadataKey.startsWith(prefix) }
    }

    suspend fun getByKeyAndTwoPrefixRanges(
        exactKey: String,
        prefix1Start: String,
        prefix1End: String,
        prefix2Start: String,
        prefix2End: String,
    ): List<AppMetadataEntity> {
        val result = ArrayList<AppMetadataEntity>()
        getByKey(exactKey)?.let(result::add)
        result.addAll(getByKeyPrefixRange(prefixStart = prefix1Start, prefixEnd = prefix1End))
        result.addAll(getByKeyPrefixRange(prefixStart = prefix2Start, prefixEnd = prefix2End))
        return result.distinctBy { it.metadataKey }
    }

    suspend fun getByKeyAndTwoPrefixes(
        exactKey: String,
        prefix1: String,
        prefix2: String,
    ): List<AppMetadataEntity> {
        require(prefix1.isNotEmpty() && prefix2.isNotEmpty()) {
            "Metadata key prefixes must not be empty."
        }
        val prefix1End = computeMetadataPrefixUpperBound(prefix1)
        val prefix2End = computeMetadataPrefixUpperBound(prefix2)
        return getByKeyAndTwoPrefixRanges(
            exactKey = exactKey,
            prefix1Start = prefix1,
            prefix1End = prefix1End,
            prefix2Start = prefix2,
            prefix2End = prefix2End,
        ).filter { entity ->
            entity.metadataKey == exactKey ||
                entity.metadataKey.startsWith(prefix1) ||
                entity.metadataKey.startsWith(prefix2)
        }
    }

    fun observeByKeyPrefixIndexed(prefix: String): Flow<List<AppMetadataEntity>> {
        if (prefix.isEmpty()) return flowOf(emptyList())
        val prefixEnd = computeMetadataPrefixUpperBound(prefix)
        return observeByKeyPrefixRange(prefixStart = prefix, prefixEnd = prefixEnd)
            .map { rows -> rows.filter { it.metadataKey.startsWith(prefix) } }
            .distinctUntilChanged()
    }

    @Upsert
    suspend fun upsert(entity: AppMetadataEntity)

    @Transaction
    suspend fun upsertValue(
        key: String,
        value: String,
        nowMillis: Long,
    ) {
        val existing = getByKey(key)
        upsert(
            AppMetadataEntity(
                metadataKey = key,
                metadataValue = value,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        )
    }

    @Transaction
    suspend fun upsertAll(entities: List<AppMetadataEntity>) {
        entities.forEach { upsert(it) }
    }

    @Query("DELETE FROM app_metadata WHERE metadata_key = :key")
    suspend fun deleteByKey(key: String)

    suspend fun deleteByKeys(keys: List<String>) {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return
        for (key in distinctKeys) {
            deleteByKey(key)
        }
    }

    fun observeByKeyPrefix(prefixPattern: String): Flow<List<AppMetadataEntity>> = flowOf(emptyList())
}

@Dao
@Suppress("OptionalAbstractKeyword", "TooManyFunctions")
internal interface RoomAppMetadataDao : AppMetadataDao {
    @Query("SELECT * FROM app_metadata WHERE metadata_key IN (:keys) ORDER BY metadata_key ASC")
    fun observeByKeysRaw(keys: List<String>): Flow<List<AppMetadataEntity>>

    @Query("SELECT * FROM app_metadata WHERE metadata_key IN (:keys) ORDER BY metadata_key ASC")
    suspend fun getByKeysChunk(keys: List<String>): List<AppMetadataEntity>

    @Query("DELETE FROM app_metadata WHERE metadata_key IN (:keys)")
    suspend fun deleteByKeysChunk(keys: List<String>)

    @Transaction
    override suspend fun deleteByKeys(keys: List<String>) {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return
        if (distinctKeys.size <= APP_METADATA_BATCH_CHUNK_SIZE) {
            deleteByKeysChunk(distinctKeys)
        } else {
            for (chunk in distinctKeys.chunked(APP_METADATA_BATCH_CHUNK_SIZE)) {
                deleteByKeysChunk(chunk)
            }
        }
    }

    @Query(
        """
        SELECT * FROM app_metadata
        WHERE metadata_key >= :prefixStart AND metadata_key < :prefixEnd
        ORDER BY metadata_key ASC
        """,
    )
    abstract override suspend fun getByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): List<AppMetadataEntity>

    @Query(
        """
        SELECT COUNT(*) AS row_count, COALESCE(MAX(updated_at_epoch_millis), 0) AS max_updated_at
        FROM app_metadata
        WHERE metadata_key >= :prefixStart AND metadata_key < :prefixEnd
        """,
    )
    abstract override suspend fun getAggregateByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): MetadataPrefixAggregate

    @Query(
        """
        SELECT * FROM app_metadata
        WHERE metadata_key = :exactKey
           OR (metadata_key >= :prefix1Start AND metadata_key < :prefix1End)
           OR (metadata_key >= :prefix2Start AND metadata_key < :prefix2End)
        ORDER BY metadata_key ASC
        """,
    )
    abstract override suspend fun getByKeyAndTwoPrefixRanges(
        exactKey: String,
        prefix1Start: String,
        prefix1End: String,
        prefix2Start: String,
        prefix2End: String,
    ): List<AppMetadataEntity>

    @Query(
        """
        SELECT * FROM app_metadata
        WHERE metadata_key >= :prefixStart AND metadata_key < :prefixEnd
        ORDER BY metadata_key ASC
        """,
    )
    abstract override fun observeByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): Flow<List<AppMetadataEntity>>

    @Query("SELECT * FROM app_metadata WHERE metadata_key LIKE :prefixPattern ORDER BY metadata_key ASC")
    fun observeByKeyPrefixLike(prefixPattern: String): Flow<List<AppMetadataEntity>>
}

@Suppress("TooManyFunctions")
private class DeduplicatingAppMetadataDao(
    private val delegate: RoomAppMetadataDao,
) : AppMetadataDao {
    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = delegate.observeByKey(key).distinctUntilChanged()

    override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return flowOf(emptyList())
        val rawFlow =
            if (distinctKeys.size <= BATCH_CHUNK_SIZE) {
                delegate.observeByKeysRaw(distinctKeys)
            } else {
                combine(distinctKeys.chunked(BATCH_CHUNK_SIZE).map { delegate.observeByKeysRaw(it) }) { chunks ->
                    chunks.flatMap { it }
                }
            }
        return rawFlow.distinctUntilChanged()
    }

    override suspend fun getByKey(key: String): AppMetadataEntity? = delegate.getByKey(key)

    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return emptyList()
        if (distinctKeys.size <= BATCH_CHUNK_SIZE) {
            return delegate.getByKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(BATCH_CHUNK_SIZE).flatMap { delegate.getByKeysChunk(it) }
    }

    override suspend fun getByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): List<AppMetadataEntity> = delegate.getByKeyPrefixRange(prefixStart, prefixEnd)

    override suspend fun getAggregateByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): MetadataPrefixAggregate = delegate.getAggregateByKeyPrefixRange(prefixStart, prefixEnd)

    override suspend fun getByKeyAndTwoPrefixRanges(
        exactKey: String,
        prefix1Start: String,
        prefix1End: String,
        prefix2Start: String,
        prefix2End: String,
    ): List<AppMetadataEntity> =
        delegate.getByKeyAndTwoPrefixRanges(
            exactKey = exactKey,
            prefix1Start = prefix1Start,
            prefix1End = prefix1End,
            prefix2Start = prefix2Start,
            prefix2End = prefix2End,
        )

    override fun observeByKeyPrefixRange(
        prefixStart: String,
        prefixEnd: String,
    ): Flow<List<AppMetadataEntity>> = delegate.observeByKeyPrefixRange(prefixStart, prefixEnd).distinctUntilChanged()

    override suspend fun upsert(entity: AppMetadataEntity) = delegate.upsert(entity)

    override suspend fun upsertValue(
        key: String,
        value: String,
        nowMillis: Long,
    ) = delegate.upsertValue(key = key, value = value, nowMillis = nowMillis)

    override suspend fun upsertAll(entities: List<AppMetadataEntity>) = delegate.upsertAll(entities)

    override suspend fun deleteByKey(key: String) = delegate.deleteByKey(key)

    override suspend fun deleteByKeys(keys: List<String>) {
        if (keys.isEmpty()) return
        delegate.deleteByKeys(keys)
    }

    override fun observeByKeyPrefix(prefixPattern: String): Flow<List<AppMetadataEntity>> {
        val literalPrefix = extractLiteralPrefixFromLikePattern(prefixPattern)
        return if (literalPrefix != null) {
            observeByKeyPrefixIndexed(literalPrefix)
        } else {
            delegate.observeByKeyPrefixLike(prefixPattern).distinctUntilChanged()
        }
    }

    private companion object {
        const val BATCH_CHUNK_SIZE: Int = APP_METADATA_BATCH_CHUNK_SIZE
    }
}

private const val APP_METADATA_BATCH_CHUNK_SIZE: Int = 500

/**
 * Explicit Room migration registry.
 * Per SPEC.md Section 6: NEVER call fallbackToDestructiveMigration — user data must always survive upgrades.
 */
object DatabaseMigrations {
    const val DATABASE_NAME = "privatesms_encrypted.db"
    const val ALLOW_DESTRUCTIVE_MIGRATION = false

    /**
     * Non-destructive migration from v1 (`app_metadata` and optional legacy `message_meta`)
     * to consolidated v2 (scoped inbox rules, classification audit, multi-state Passbook +
     * Smart Reminders, and SQLCipher Vault/Trash archive, tombstone, and FTS4 tables).
     */
    val MIGRATION_1_2: Migration =
        object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_metadata` (
                        `metadata_key` TEXT NOT NULL,
                        `metadata_value` TEXT NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`metadata_key`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scoped_move_rules` (
                        `ruleId` TEXT NOT NULL,
                        `normalizedSender` TEXT NOT NULL,
                        `displaySender` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `targetCategory` TEXT NOT NULL,
                        `customFolderName` TEXT,
                        `normalizedTemplateHash` TEXT NOT NULL,
                        `scopedCompositeKey` TEXT NOT NULL,
                        `intentLabelsCsv` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`ruleId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender` ON `scoped_move_rules` (`normalizedSender`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender_scope_scopedCompositeKey` ON `scoped_move_rules` (`normalizedSender`, `scope`, `scopedCompositeKey`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `single_message_overrides` (
                        `messageId` TEXT NOT NULL,
                        `targetCategory` TEXT NOT NULL,
                        `customFolderName` TEXT,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `classification_audit_records` (
                        `messageId` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `customFolderName` TEXT,
                        `labelsCsv` TEXT NOT NULL,
                        `transactionScore` REAL NOT NULL,
                        `promotionScore` REAL NOT NULL,
                        `confidence` REAL NOT NULL,
                        `traiSuffix` TEXT NOT NULL,
                        `traiPriorWeight` REAL NOT NULL,
                        `winningRuleId` TEXT NOT NULL,
                        `rulePackVersion` TEXT NOT NULL,
                        `normalizedTemplateHash` TEXT NOT NULL,
                        `phishingFlagged` INTEGER NOT NULL,
                        `passbookEligible` INTEGER NOT NULL,
                        `visibleInAllMessages` INTEGER NOT NULL,
                        `evaluatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_category` ON `classification_audit_records` (`category`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_normalizedTemplateHash` ON `classification_audit_records` (`normalizedTemplateHash`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sms_message_meta` (
                        `smsId` TEXT NOT NULL,
                        `senderAddress` TEXT NOT NULL,
                        `previewBody` TEXT NOT NULL,
                        `timestampEpochMillis` INTEGER NOT NULL,
                        `simSlot` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`smsId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sms_message_meta_timestampEpochMillis` ON `sms_message_meta` (`timestampEpochMillis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `financial_accounts` (
                        `accountId` TEXT NOT NULL,
                        `institution` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `accountKind` TEXT NOT NULL,
                        `last4` TEXT NOT NULL,
                        `reportedBalancePaise` INTEGER,
                        `availableCreditLimitPaise` INTEGER,
                        `cycleUpiSpendPaise` INTEGER NOT NULL,
                        `lastSmsTimestampMillis` INTEGER NOT NULL,
                        `lastSmsId` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_financial_accounts_institution_last4_accountKind` ON `financial_accounts` (`institution`, `last4`, `accountKind`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `financial_transactions` (
                        `id` TEXT NOT NULL,
                        `sourceSmsId` TEXT NOT NULL,
                        `pairedSourceSmsId` TEXT,
                        `accountId` TEXT NOT NULL,
                        `counterpartyAccountId` TEXT,
                        `institution` TEXT NOT NULL,
                        `accountKind` TEXT NOT NULL,
                        `last4` TEXT NOT NULL,
                        `counterpartyLast4` TEXT,
                        `state` TEXT NOT NULL,
                        `mandateStatus` TEXT NOT NULL,
                        `supersededByTransactionId` TEXT,
                        `matchedMandateId` TEXT,
                        `umnOrMandateRef` TEXT,
                        `rrn` TEXT,
                        `merchantRaw` TEXT NOT NULL,
                        `merchantNormalized` TEXT NOT NULL,
                        `merchantDisplayName` TEXT NOT NULL,
                        `amountPaise` INTEGER NOT NULL,
                        `maxMandateCapPaise` INTEGER,
                        `scheduledDebitEpochMillis` INTEGER,
                        `occurredAtEpochMillis` INTEGER NOT NULL,
                        `paymentRail` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `reportedBalanceAfterPaise` INTEGER,
                        `availableLimitAfterPaise` INTEGER,
                        `confidence` REAL NOT NULL,
                        `userOverridden` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`sourceSmsId`) REFERENCES `sms_message_meta`(`smsId`) ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_sourceSmsId` ON `financial_transactions` (`sourceSmsId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_state_mandateStatus` ON `financial_transactions` (`state`, `mandateStatus`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_last4_merchantNormalized_amountPaise` ON `financial_transactions` (`last4`, `merchantNormalized`, `amountPaise`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_rrn` ON `financial_transactions` (`rrn`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_occurredAtEpochMillis` ON `financial_transactions` (`occurredAtEpochMillis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_transaction_overrides` (
                        `transactionId` TEXT NOT NULL,
                        `overriddenState` TEXT,
                        `overriddenMerchantName` TEXT,
                        `updatedAtEpochMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`transactionId`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `smart_reminders` (
                        `reminderId` TEXT NOT NULL,
                        `sourceSmsId` TEXT NOT NULL,
                        `linkedTransactionId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        `amountPaise` INTEGER NOT NULL,
                        `dueAtEpochMillis` INTEGER NOT NULL,
                        `umnOrMandateRef` TEXT,
                        `accountLast4` TEXT NOT NULL,
                        `state` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`reminderId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_smart_reminders_linkedTransactionId` ON `smart_reminders` (`linkedTransactionId`)",
                )

                val existingMessageMetaColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`message_meta`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingMessageMetaColumns += cursor.getString(nameIndex)
                        }
                    }
                }

                if (existingMessageMetaColumns.isEmpty()) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `message_meta` (
                            `message_meta_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `thread_id` INTEGER NOT NULL,
                            `address` TEXT NOT NULL,
                            `protocol` TEXT NOT NULL,
                            `provider_message_id` INTEGER,
                            `storage_state` TEXT NOT NULL,
                            `origin_before_trash` TEXT,
                            `timestamp_millis` INTEGER NOT NULL,
                            `is_read` INTEGER NOT NULL,
                            `display_title` TEXT NOT NULL,
                            `preview_summary` TEXT NOT NULL,
                            `attachment_count` INTEGER NOT NULL,
                            `mms_photo_count` INTEGER NOT NULL,
                            `trashed_at_millis` INTEGER,
                            `purge_eligible_at_millis` INTEGER,
                            `created_at_millis` INTEGER NOT NULL,
                            `updated_at_millis` INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                } else {
                    if ("storage_state" !in existingMessageMetaColumns) {
                        db.execSQL(
                            "ALTER TABLE `message_meta` ADD COLUMN `storage_state` TEXT NOT NULL DEFAULT 'PROVIDER_BACKED'",
                        )
                    }
                    if ("origin_before_trash" !in existingMessageMetaColumns) {
                        db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `origin_before_trash` TEXT")
                    }
                    if ("trashed_at_millis" !in existingMessageMetaColumns) {
                        db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `trashed_at_millis` INTEGER")
                    }
                    if ("purge_eligible_at_millis" !in existingMessageMetaColumns) {
                        db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `purge_eligible_at_millis` INTEGER")
                    }
                }

                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state` ON `message_meta` (`storage_state`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_thread_id_storage_state` ON `message_meta` (`thread_id`, `storage_state`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_protocol_provider_message_id` ON `message_meta` (`protocol`, `provider_message_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_purge_eligible_at_millis` ON `message_meta` (`purge_eligible_at_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `archived_sms_envelope` (
                        `message_meta_id` INTEGER NOT NULL,
                        `original_provider_id` INTEGER NOT NULL,
                        `original_thread_id` INTEGER NOT NULL,
                        `address` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `date_millis` INTEGER NOT NULL,
                        `date_sent_millis` INTEGER NOT NULL,
                        `sms_type` INTEGER NOT NULL,
                        `read` INTEGER NOT NULL,
                        `seen` INTEGER NOT NULL,
                        `status` INTEGER NOT NULL,
                        `subject` TEXT,
                        `service_center` TEXT,
                        `protocol_id` INTEGER,
                        `reply_path_present` INTEGER NOT NULL,
                        `locked` INTEGER NOT NULL,
                        `sub_id` INTEGER NOT NULL,
                        `error_code` INTEGER NOT NULL,
                        `creator` TEXT,
                        `person` INTEGER,
                        PRIMARY KEY(`message_meta_id`),
                        FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_archived_sms_envelope_message_meta_id` ON `archived_sms_envelope` (`message_meta_id`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `archived_mms_pdu` (
                        `message_meta_id` INTEGER NOT NULL,
                        `original_pdu_id` INTEGER NOT NULL,
                        `original_thread_id` INTEGER NOT NULL,
                        `msg_box` INTEGER NOT NULL,
                        `date_seconds` INTEGER NOT NULL,
                        `date_sent_seconds` INTEGER NOT NULL,
                        `read` INTEGER NOT NULL,
                        `seen` INTEGER NOT NULL,
                        `m_id` TEXT,
                        `sub` TEXT,
                        `sub_cs` INTEGER,
                        `ct_t` TEXT NOT NULL,
                        `ct_l` TEXT,
                        `exp` INTEGER,
                        `m_cls` TEXT,
                        `m_type` INTEGER NOT NULL,
                        `v` INTEGER NOT NULL,
                        `m_size` INTEGER,
                        `pri` INTEGER NOT NULL,
                        `rr` INTEGER,
                        `rpt_a` INTEGER,
                        `resp_st` INTEGER,
                        `st` INTEGER,
                        `tr_id` TEXT,
                        `retr_st` INTEGER,
                        `retr_txt` TEXT,
                        `retr_txt_cs` INTEGER,
                        `read_status` INTEGER,
                        `ct_cls` INTEGER,
                        `resp_txt` TEXT,
                        `d_tm` INTEGER,
                        `d_rpt` INTEGER,
                        `locked` INTEGER NOT NULL,
                        `sub_id` INTEGER NOT NULL,
                        `text_only` INTEGER NOT NULL,
                        `creator` TEXT,
                        PRIMARY KEY(`message_meta_id`),
                        FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_archived_mms_pdu_message_meta_id` ON `archived_mms_pdu` (`message_meta_id`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `archived_mms_addr` (
                        `archived_addr_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `message_meta_id` INTEGER NOT NULL,
                        `seq_order` INTEGER NOT NULL,
                        `address` TEXT NOT NULL,
                        `addr_type` INTEGER NOT NULL,
                        `charset` INTEGER NOT NULL,
                        FOREIGN KEY(`message_meta_id`) REFERENCES `archived_mms_pdu`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_archived_mms_addr_message_meta_id_seq_order` ON `archived_mms_addr` (`message_meta_id`, `seq_order`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `archived_mms_part` (
                        `archived_part_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `message_meta_id` INTEGER NOT NULL,
                        `seq_order` INTEGER NOT NULL,
                        `seq` INTEGER NOT NULL,
                        `ct` TEXT NOT NULL,
                        `name` TEXT,
                        `chset` INTEGER,
                        `cd` TEXT,
                        `fn` TEXT,
                        `cid` TEXT,
                        `cl` TEXT,
                        `ctt_t` TEXT,
                        `text_content` TEXT,
                        `original_part_id` INTEGER,
                        `encrypted_file_relative_path` TEXT,
                        `plaintext_sha256` TEXT,
                        `ciphertext_sha256` TEXT,
                        `plaintext_byte_size` INTEGER,
                        `associated_data` TEXT,
                        FOREIGN KEY(`message_meta_id`) REFERENCES `archived_mms_pdu`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_archived_mms_part_message_meta_id_seq_order` ON `archived_mms_part` (`message_meta_id`, `seq_order`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `suppression_tombstone` (
                        `tombstone_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `message_meta_id` INTEGER NOT NULL,
                        `protocol` TEXT NOT NULL,
                        `suppressed_provider_id` INTEGER NOT NULL,
                        `suppressed_provider_uri` TEXT NOT NULL,
                        `envelope_fingerprint` TEXT NOT NULL,
                        `ownership_state` TEXT NOT NULL,
                        `created_at_millis` INTEGER NOT NULL,
                        FOREIGN KEY(`message_meta_id`) REFERENCES `message_meta`(`message_meta_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_suppression_tombstone_message_meta_id` ON `suppression_tombstone` (`message_meta_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_protocol_suppressed_provider_id` ON `suppression_tombstone` (`protocol`, `suppressed_provider_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_suppressed_provider_uri` ON `suppression_tombstone` (`suppressed_provider_uri`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_envelope_fingerprint` ON `suppression_tombstone` (`envelope_fingerprint`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `vaulted_thread_rule` (
                        `thread_id` INTEGER NOT NULL,
                        `normalized_address_key` TEXT NOT NULL,
                        `locked_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`thread_id`)
                    )
                    """.trimIndent(),
                )

                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS `message_search_fts` USING FTS4(
                        `sender_address` TEXT NOT NULL,
                        `display_title` TEXT NOT NULL,
                        `searchable_body` TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

    /**
     * Non-destructive v2 -> v3 migration adding credential-encrypted `reminders`,
     * `reminder_schedules`, `scheduled_messages`, and `scheduled_message_parts` tables.
     */
    val MIGRATION_2_3: Migration =
        object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reminders` (
                        `reminder_id` TEXT NOT NULL,
                        `source_message_id` INTEGER,
                        `reminder_type` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `provider_name` TEXT,
                        `event_epoch_millis` INTEGER NOT NULL,
                        `amount_paise` INTEGER,
                        `reference_code` TEXT,
                        `status` TEXT NOT NULL,
                        `recurrence_rule` TEXT,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`reminder_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_status_time` ON `reminders` (`status`, `event_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_source_msg` ON `reminders` (`source_message_id`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reminder_schedules` (
                        `schedule_id` TEXT NOT NULL,
                        `reminder_id` TEXT NOT NULL,
                        `trigger_epoch_millis` INTEGER NOT NULL,
                        `exact_alarm_granted` INTEGER NOT NULL,
                        `fired_at_epoch_millis` INTEGER,
                        `fired_in_direct_boot` INTEGER NOT NULL,
                        `snoozed_until_millis` INTEGER,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`schedule_id`),
                        FOREIGN KEY(`reminder_id`) REFERENCES `reminders`(`reminder_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_sched_reminder` ON `reminder_schedules` (`reminder_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_sched_trigger` ON `reminder_schedules` (`trigger_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_messages` (
                        `schedule_uuid` TEXT NOT NULL,
                        `conversation_id` INTEGER NOT NULL,
                        `recipient_address` TEXT NOT NULL,
                        `recipient_display_name` TEXT NOT NULL,
                        `body_text` TEXT NOT NULL,
                        `sub_id` INTEGER,
                        `sim_label` TEXT,
                        `scheduled_for_epoch_millis` INTEGER NOT NULL,
                        `exact_alarm_granted` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `attempt_count` INTEGER NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`schedule_uuid`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_state_time` ON `scheduled_messages` (`state`, `scheduled_for_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_message_parts` (
                        `schedule_uuid` TEXT NOT NULL,
                        `part_index` INTEGER NOT NULL,
                        `total_parts` INTEGER NOT NULL,
                        `char_start_offset` INTEGER NOT NULL,
                        `char_end_offset` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `request_code` INTEGER NOT NULL,
                        `attempt_count` INTEGER NOT NULL,
                        `dispatched_at_epoch_millis` INTEGER,
                        `completed_at_epoch_millis` INTEGER,
                        `radio_result_code` INTEGER,
                        `failure_reason` TEXT,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`schedule_uuid`, `part_index`),
                        FOREIGN KEY(`schedule_uuid`) REFERENCES `scheduled_messages`(`schedule_uuid`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_parts_uuid` ON `scheduled_message_parts` (`schedule_uuid`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_parts_state` ON `scheduled_message_parts` (`state`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_parts_req_code` ON `scheduled_message_parts` (`request_code`)",
                )
            }
        }

    /**
     * Non-destructive v3 -> v4 migration adding nullable `provider_message_uri` to
     * `scheduled_messages` so scheduled SMS share the same `Telephony.Sms` Outbox/Sent/Failed
     * custody row lifecycle as immediate outbound SMS.
     */
    val MIGRATION_3_4: Migration =
        object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`scheduled_messages`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("provider_message_uri" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `provider_message_uri` TEXT",
                    )
                }
            }
        }

    /**
     * Non-destructive v4 -> v5 migration adding `block_rules` (sender, header, prefix, keyword),
     * `custom_folders`, and `recent_search_queries` tables inside the encrypted SQLCipher database.
     */
    val MIGRATION_4_5: Migration =
        object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `block_rules` (
                        `rule_id` TEXT NOT NULL,
                        `rule_type` TEXT NOT NULL,
                        `pattern` TEXT NOT NULL,
                        `normalized_pattern` TEXT NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`rule_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_block_rules_rule_type_normalized_pattern` ON `block_rules` (`rule_type`, `normalized_pattern`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_block_rules_created_at_epoch_millis` ON `block_rules` (`created_at_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custom_folders` (
                        `folder_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `normalized_name` TEXT NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`folder_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_custom_folders_normalized_name` ON `custom_folders` (`normalized_name`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_custom_folders_updated_at_epoch_millis` ON `custom_folders` (`updated_at_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recent_search_queries` (
                        `normalized_query` TEXT NOT NULL,
                        `query_text` TEXT NOT NULL,
                        `last_used_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`normalized_query`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recent_search_queries_last_used_epoch_millis` ON `recent_search_queries` (`last_used_epoch_millis`)",
                )
            }
        }

    /**
     * Non-destructive v5 -> v6 migration adding `starred_messages` to persist user-starred
     * message IDs across sessions (`SPEC.md` Section 4.2 & 4.4).
     */
    val MIGRATION_5_6: Migration =
        object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `starred_messages` (
                        `message_id` TEXT NOT NULL,
                        `starred_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`message_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_starred_messages_starred_at_epoch_millis` ON `starred_messages` (`starred_at_epoch_millis`)",
                )
            }
        }

    /**
     * Non-destructive v6 -> v7 migration adding the encrypted `thread_triage_state` table for
     * per-thread pin, star, and archive metadata without mutating or deleting TelephonyProvider rows.
     */
    val MIGRATION_6_7: Migration =
        object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `thread_triage_state` (
                        `thread_key` TEXT NOT NULL,
                        `is_pinned` INTEGER NOT NULL,
                        `pinned_at_millis` INTEGER NOT NULL,
                        `is_starred` INTEGER NOT NULL,
                        `is_archived` INTEGER NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`thread_key`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_thread_triage_state_is_pinned` ON `thread_triage_state` (`is_pinned`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_thread_triage_state_is_starred` ON `thread_triage_state` (`is_starred`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_thread_triage_state_is_archived` ON `thread_triage_state` (`is_archived`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_thread_triage_state_updated_at_millis` ON `thread_triage_state` (`updated_at_millis`)",
                )
            }
        }

    /**
     * Non-destructive v7 -> v8 migration adding the encrypted `inbox_thread_summaries` table so
     * synced conversation thread summaries persist across cold restarts without full rescans.
     */
    val MIGRATION_7_8: Migration =
        object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `inbox_thread_summaries` (
                        `thread_key` TEXT NOT NULL,
                        `thread_id` INTEGER NOT NULL,
                        `latest_message_row_id` INTEGER NOT NULL,
                        `latest_message_is_mms` INTEGER NOT NULL,
                        `sender_address` TEXT NOT NULL,
                        `snippet` TEXT NOT NULL,
                        `timestamp_epoch_ms` INTEGER NOT NULL,
                        `latest_message_is_read` INTEGER NOT NULL,
                        `sub_id` INTEGER NOT NULL,
                        `mms_download_state` TEXT NOT NULL,
                        `unread_count` INTEGER NOT NULL,
                        `is_otp` INTEGER NOT NULL,
                        `has_autopay_notice` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `updated_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`thread_key`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_thread_id` ON `inbox_thread_summaries` (`thread_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_timestamp_epoch_ms` ON `inbox_thread_summaries` (`timestamp_epoch_ms`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_category` ON `inbox_thread_summaries` (`category`)",
                )
            }
        }

    /**
     * Non-destructive v8 -> v9 migration adding nullable `subscription_id` and `sim_slot` columns
     * plus a composite index on `message_meta` for accurate dual-SIM offline search filtering.
     */
    val MIGRATION_8_9: Migration =
        object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `subscription_id` INTEGER")
                db.execSQL("ALTER TABLE `message_meta` ADD COLUMN `sim_slot` INTEGER")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_sim_slot` " +
                        "ON `message_meta` (`storage_state`, `sim_slot`)",
                )
            }
        }

    /**
     * Non-destructive v9 -> v10 migration adding composite/sort indexes for hot inbox, vault,
     * recycle bin, passbook sender, reminder schedule, and classification audit queries, and
     * rebuilding `sms_message_meta` with `COLLATE NOCASE` on `senderAddress` while preserving
     * all rows and `financial_transactions` `RESTRICT` foreign keys.
     */
    val MIGRATION_9_10: Migration =
        object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Rebuild sms_message_meta with COLLATE NOCASE on senderAddress without
                // violating financial_transactions(sourceSmsId) ON DELETE RESTRICT.
                db.execSQL("DROP TABLE IF EXISTS `_tmp_financial_transactions_v9_backup`")
                db.execSQL("DROP TABLE IF EXISTS `sms_message_meta_new`")
                db.execSQL(
                    "CREATE TABLE `_tmp_financial_transactions_v9_backup` AS SELECT * FROM `financial_transactions`",
                )
                db.execSQL("DELETE FROM `financial_transactions`")
                db.execSQL(
                    """
                    CREATE TABLE `sms_message_meta_new` (
                        `smsId` TEXT NOT NULL,
                        `senderAddress` TEXT NOT NULL COLLATE NOCASE,
                        `previewBody` TEXT NOT NULL,
                        `timestampEpochMillis` INTEGER NOT NULL,
                        `simSlot` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`smsId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO `sms_message_meta_new` (
                        `smsId`,
                        `senderAddress`,
                        `previewBody`,
                        `timestampEpochMillis`,
                        `simSlot`,
                        `category`,
                        `createdAt`,
                        `updatedAt`
                    )
                    SELECT
                        `smsId`,
                        `senderAddress`,
                        `previewBody`,
                        `timestampEpochMillis`,
                        `simSlot`,
                        `category`,
                        `createdAt`,
                        `updatedAt`
                    FROM `sms_message_meta`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `sms_message_meta`")
                db.execSQL("ALTER TABLE `sms_message_meta_new` RENAME TO `sms_message_meta`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sms_message_meta_timestampEpochMillis` " +
                        "ON `sms_message_meta` (`timestampEpochMillis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sms_message_meta_senderAddress_timestampEpochMillis` " +
                        "ON `sms_message_meta` (`senderAddress`, `timestampEpochMillis`)",
                )
                db.execSQL(
                    "INSERT INTO `financial_transactions` SELECT * FROM `_tmp_financial_transactions_v9_backup`",
                )
                db.execSQL("DROP TABLE `_tmp_financial_transactions_v9_backup`")

                // 2. Replace single-column message_meta(storage_state) index with composite and sort indexes.
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_timestamp_millis` " +
                        "ON `message_meta` (`storage_state`, `timestamp_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_timestamp_millis` " +
                        "ON `message_meta` (`timestamp_millis`)",
                )
                db.execSQL("DROP INDEX IF EXISTS `index_message_meta_storage_state`")

                // 3. Add composite index for pending unfired reminder schedules.
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_sched_fired_reminder` " +
                        "ON `reminder_schedules` (`fired_at_epoch_millis`, `reminder_id`)",
                )

                // 4. Add composite index for reachable classification audit records ordered by evaluatedAtEpochMs.
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_visibleInAllMessages_evaluatedAtEpochMs` " +
                        "ON `classification_audit_records` (`visibleInAllMessages`, `evaluatedAtEpochMs`)",
                )
            }
        }

    /**
     * Non-destructive v10 -> v11 migration adding the encrypted `extracted_offers` table
     * with cascading deletion from `sms_message_meta` and indexes on expiry and status.
     */
    val MIGRATION_10_11: Migration =
        object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `extracted_offers` (
                        `offer_id` TEXT NOT NULL,
                        `source_sms_id` TEXT NOT NULL,
                        `sender_address` TEXT NOT NULL,
                        `merchant_normalized` TEXT NOT NULL,
                        `merchant_display_name` TEXT NOT NULL,
                        `coupon_code` TEXT,
                        `discount_summary` TEXT NOT NULL,
                        `expiry_epoch_millis` INTEGER,
                        `confidence` REAL NOT NULL,
                        `status` TEXT NOT NULL,
                        `source_body_preview` TEXT NOT NULL,
                        `received_at_epoch_millis` INTEGER NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`offer_id`),
                        FOREIGN KEY(`source_sms_id`) REFERENCES `sms_message_meta`(`smsId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_source_sms_id` " +
                        "ON `extracted_offers` (`source_sms_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_status_expiry_epoch_millis` " +
                        "ON `extracted_offers` (`status`, `expiry_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_expiry_epoch_millis` " +
                        "ON `extracted_offers` (`expiry_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_merchant_normalized` " +
                        "ON `extracted_offers` (`merchant_normalized`)",
                )
            }
        }

    /**
     * Non-destructive v11 -> v12 migration adding:
     * - `thread_triage_state.is_muted` (`INTEGER NOT NULL DEFAULT 0`) + index
     * - `inbox_thread_summaries.custom_folder_name` (`TEXT`) + index
     * - 100k-scale indexes on `message_meta(storage_state, address)` and
     *   `sms_message_meta(category, timestampEpochMillis)`
     */
    val MIGRATION_11_12: Migration =
        object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `thread_triage_state` ADD COLUMN `is_muted` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_thread_triage_state_is_muted` " +
                        "ON `thread_triage_state` (`is_muted`)",
                )
                db.execSQL(
                    "ALTER TABLE `inbox_thread_summaries` ADD COLUMN `custom_folder_name` TEXT",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_custom_folder_name` " +
                        "ON `inbox_thread_summaries` (`custom_folder_name`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_address` " +
                        "ON `message_meta` (`storage_state`, `address`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sms_message_meta_category_timestampEpochMillis` " +
                        "ON `sms_message_meta` (`category`, `timestampEpochMillis`)",
                )
            }
        }

    /**
     * Non-destructive v12 -> v13 migration adding 5 targeted Passbook & suppression indexes:
     * - `classification_audit_records(passbookEligible, phishingFlagged, messageId)`
     * - `financial_transactions(pairedSourceSmsId)`
     * - `financial_transactions(accountId)`
     * - `smart_reminders(sourceSmsId)`
     * - `suppression_tombstone(ownership_state, protocol, suppressed_provider_id)`
     */
    val MIGRATION_12_13: Migration =
        object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_passbookEligible_phishingFlagged_messageId` " +
                        "ON `classification_audit_records` (`passbookEligible`, `phishingFlagged`, `messageId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_pairedSourceSmsId` " +
                        "ON `financial_transactions` (`pairedSourceSmsId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_accountId` " +
                        "ON `financial_transactions` (`accountId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_smart_reminders_sourceSmsId` " +
                        "ON `smart_reminders` (`sourceSmsId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id` " +
                        "ON `suppression_tombstone` (`ownership_state`, `protocol`, `suppressed_provider_id`)",
                )
            }
        }

    /**
     * Non-destructive v13 -> v14 migration adding 5 targeted Vault/Trash and Offers indexes:
     * - `message_meta(storage_state, origin_before_trash)`
     * - `message_meta(storage_state, purge_eligible_at_millis)`
     * - `vaulted_thread_rule(normalized_address_key)`
     * - `extracted_offers(expiry_epoch_millis ASC, received_at_epoch_millis DESC)`
     * - `extracted_offers(received_at_epoch_millis)`
     */
    val MIGRATION_13_14: Migration =
        object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_origin_before_trash` " +
                        "ON `message_meta` (`storage_state`, `origin_before_trash`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_purge_eligible_at_millis` " +
                        "ON `message_meta` (`storage_state`, `purge_eligible_at_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_vaulted_thread_rule_normalized_address_key` " +
                        "ON `vaulted_thread_rule` (`normalized_address_key`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_expiry_epoch_millis_received_at_epoch_millis` " +
                        "ON `extracted_offers` (`expiry_epoch_millis` ASC, `received_at_epoch_millis` DESC)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_received_at_epoch_millis` " +
                        "ON `extracted_offers` (`received_at_epoch_millis`)",
                )
            }
        }

    /**
     * Non-destructive v14 -> v15 migration adding encrypted SQLCipher tables for Passbook category
     * overrides (`passbook_category_overrides`), monthly spend budgets (`passbook_monthly_budgets`),
     * and keyword sorting rules (`keyword_sorting_rules`).
     */
    val MIGRATION_14_15: Migration =
        object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_category_overrides` (
                        `transaction_id` TEXT NOT NULL,
                        `category_name` TEXT NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`transaction_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_category_overrides_updated_at_epoch_millis` " +
                        "ON `passbook_category_overrides` (`updated_at_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_monthly_budgets` (
                        `scope_key` TEXT NOT NULL,
                        `year_month` TEXT NOT NULL,
                        `limit_paise` INTEGER NOT NULL,
                        `dismissed_alert_level` TEXT,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`scope_key`, `year_month`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_monthly_budgets_year_month` " +
                        "ON `passbook_monthly_budgets` (`year_month`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_monthly_budgets_updated_at_epoch_millis` " +
                        "ON `passbook_monthly_budgets` (`updated_at_epoch_millis`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `keyword_sorting_rules` (
                        `rule_id` TEXT NOT NULL,
                        `keyword` TEXT NOT NULL,
                        `target_category` TEXT NOT NULL,
                        `custom_folder_name` TEXT,
                        `match_mode` TEXT NOT NULL,
                        `is_enabled` INTEGER NOT NULL,
                        `priority` INTEGER NOT NULL,
                        `created_at_epoch_ms` INTEGER NOT NULL,
                        `updated_at_epoch_ms` INTEGER NOT NULL,
                        PRIMARY KEY(`rule_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_keyword_sorting_rules_is_enabled` " +
                        "ON `keyword_sorting_rules` (`is_enabled`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_keyword_sorting_rules_updated_at_epoch_ms` " +
                        "ON `keyword_sorting_rules` (`updated_at_epoch_ms`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_keyword_sorting_rules_custom_folder_name` " +
                        "ON `keyword_sorting_rules` (`custom_folder_name`)",
                )
            }
        }

    /**
     * Non-destructive v15 -> v16 migration consolidating:
     * - Composite index `message_meta(storage_state, message_meta_id)` for keyset pagination
     * - `trusted_senders` allowlist table with unique `normalized_address` index
     * - `extracted_offers` category & bookmark columns (`category`, `is_saved`, `saved_at_epoch_millis`),
     *   supporting indexes, and deterministic brand category backfill.
     */
    val MIGRATION_15_16: Migration =
        object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_message_meta_id` " +
                        "ON `message_meta` (`storage_state`, `message_meta_id`)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `trusted_senders` (
                        `trusted_id` TEXT NOT NULL,
                        `display_address` TEXT NOT NULL,
                        `normalized_address` TEXT NOT NULL,
                        `note` TEXT,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`trusted_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_trusted_senders_normalized_address` " +
                        "ON `trusted_senders` (`normalized_address`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_trusted_senders_created_at_epoch_millis` " +
                        "ON `trusted_senders` (`created_at_epoch_millis`)",
                )

                db.execSQL(
                    "ALTER TABLE `extracted_offers` ADD COLUMN `category` TEXT NOT NULL DEFAULT 'OTHER'",
                )
                db.execSQL(
                    "ALTER TABLE `extracted_offers` ADD COLUMN `is_saved` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `extracted_offers` ADD COLUMN `saved_at_epoch_millis` INTEGER",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_category` " +
                        "ON `extracted_offers` (`category`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_is_saved_saved_at_epoch_millis` " +
                        "ON `extracted_offers` (`is_saved`, `saved_at_epoch_millis`)",
                )

                db.execSQL(
                    """
                    UPDATE `extracted_offers`
                    SET `category` = CASE LOWER(`merchant_normalized`)
                        WHEN 'swiggy' THEN 'FOOD'
                        WHEN 'zomato' THEN 'FOOD'
                        WHEN 'dominos' THEN 'FOOD'
                        WHEN 'bigbasket' THEN 'GROCERY'
                        WHEN 'blinkit' THEN 'GROCERY'
                        WHEN 'zepto' THEN 'GROCERY'
                        WHEN 'myntra' THEN 'SHOPPING'
                        WHEN 'ajio' THEN 'SHOPPING'
                        WHEN 'amazon' THEN 'SHOPPING'
                        WHEN 'flipkart' THEN 'SHOPPING'
                        WHEN 'nykaa' THEN 'SHOPPING'
                        WHEN 'lenskart' THEN 'SHOPPING'
                        WHEN 'meesho' THEN 'SHOPPING'
                        WHEN 'uber' THEN 'TRAVEL'
                        WHEN 'ola' THEN 'TRAVEL'
                        WHEN 'makemytrip' THEN 'TRAVEL'
                        WHEN 'bookmyshow' THEN 'ENTERTAINMENT'
                        WHEN 'pharmeasy' THEN 'HEALTH'
                        WHEN 'tata_1mg' THEN 'HEALTH'
                        WHEN 'paytm' THEN 'FINANCE'
                        WHEN 'phonepe' THEN 'FINANCE'
                        WHEN 'cred' THEN 'FINANCE'
                        ELSE 'OTHER'
                    END
                    WHERE `category` = 'OTHER'
                    """.trimIndent(),
                )
            }
        }

    /**
     * Non-destructive v16 -> v17 migration adding `conversation_notification_preferences`
     * for encrypted per-chat notification overrides (alert level, mute, custom sound/vibration,
     * DND bypass, and dynamic per-thread channel ID).
     */
    val MIGRATION_16_17: Migration =
        object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conversation_notification_preferences` (
                        `thread_key` TEXT NOT NULL,
                        `alert_level` TEXT NOT NULL DEFAULT 'DEFAULT',
                        `is_muted` INTEGER NOT NULL DEFAULT 0,
                        `sound_uri` TEXT,
                        `vibration_enabled` INTEGER,
                        `bypass_dnd` INTEGER NOT NULL DEFAULT 0,
                        `custom_channel_id` TEXT,
                        `updated_at_epoch_millis` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`thread_key`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_notification_preferences_is_muted` " +
                        "ON `conversation_notification_preferences` (`is_muted`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_notification_preferences_alert_level` " +
                        "ON `conversation_notification_preferences` (`alert_level`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_notification_preferences_updated_at_epoch_millis` " +
                        "ON `conversation_notification_preferences` (`updated_at_epoch_millis`)",
                )
            }
        }

    /**
     * Non-destructive v17 -> v18 migration adding nullable `deal_url` to `extracted_offers`
     * so merchant deal links can be persisted alongside extracted promotional coupons.
     */
    val MIGRATION_17_18: Migration =
        object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `extracted_offers` ADD COLUMN `deal_url` TEXT")
            }
        }

    /**
     * Non-destructive migration from v18 to v19: adds nullable `latest_message_is_outbound` to
     * `inbox_thread_summaries` so inbox unanswered nudges evaluate directly from persisted thread
     * summaries without querying `TelephonyProvider`. Legacy rows default to `NULL` (unknown
     * direction) and skip nudge display until the next sync populates them.
     */
    val MIGRATION_18_19: Migration =
        object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `inbox_thread_summaries` ADD COLUMN `latest_message_is_outbound` INTEGER")
            }
        }

    /**
     * Non-destructive migration from v19 to v20: adds composite index `idx_sched_state_conv_time`
     * on `scheduled_messages (state, conversation_id, scheduled_for_epoch_millis)` so conversation
     * view can observe only scheduled messages for the active thread without hydrating
     * `scheduled_message_parts`.
     */
    val MIGRATION_19_20: Migration =
        object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_state_conv_time` " +
                        "ON `scheduled_messages` (`state`, `conversation_id`, `scheduled_for_epoch_millis`)",
                )
            }
        }

    /**
     * Non-destructive migration from v20 to v21: adds nullable `user_modified_at_epoch_millis` to
     * `reminders` so SMS inbox resyncs preserve user-edited reminders while unedited reminders
     * remain updatable. Existing rows default to `NULL`.
     */
    val MIGRATION_20_21: Migration =
        object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `reminders` ADD COLUMN `user_modified_at_epoch_millis` INTEGER")
            }
        }

    /**
     * Non-destructive migration from v21 to v22: rebuilds `message_meta` with `COLLATE NOCASE`
     * on `address` so `index_message_meta_storage_state_address` matches case-insensitive
     * `address = :address COLLATE NOCASE` lookups, while preserving all `message_meta` rows
     * and all cascading foreign-key child tables (`archived_sms_envelope`, `archived_mms_pdu`,
     * `archived_mms_addr`, `archived_mms_part`, and `suppression_tombstone`).
     */
    val MIGRATION_21_22: Migration =
        object : Migration(21, 22) {
            @Suppress("LongMethod")
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `_tmp_archived_sms_envelope_v21_backup`")
                db.execSQL("DROP TABLE IF EXISTS `_tmp_archived_mms_pdu_v21_backup`")
                db.execSQL("DROP TABLE IF EXISTS `_tmp_archived_mms_addr_v21_backup`")
                db.execSQL("DROP TABLE IF EXISTS `_tmp_archived_mms_part_v21_backup`")
                db.execSQL("DROP TABLE IF EXISTS `_tmp_suppression_tombstone_v21_backup`")
                db.execSQL("DROP TABLE IF EXISTS `message_meta_new`")

                // Back up all cascading FK child tables before rebuilding message_meta.
                db.execSQL(
                    "CREATE TABLE `_tmp_archived_sms_envelope_v21_backup` AS SELECT * FROM `archived_sms_envelope`",
                )
                db.execSQL(
                    "CREATE TABLE `_tmp_archived_mms_pdu_v21_backup` AS SELECT * FROM `archived_mms_pdu`",
                )
                db.execSQL(
                    "CREATE TABLE `_tmp_archived_mms_addr_v21_backup` AS SELECT * FROM `archived_mms_addr`",
                )
                db.execSQL(
                    "CREATE TABLE `_tmp_archived_mms_part_v21_backup` AS SELECT * FROM `archived_mms_part`",
                )
                db.execSQL(
                    "CREATE TABLE `_tmp_suppression_tombstone_v21_backup` AS SELECT * FROM `suppression_tombstone`",
                )

                db.execSQL("DELETE FROM `archived_mms_addr`")
                db.execSQL("DELETE FROM `archived_mms_part`")
                db.execSQL("DELETE FROM `archived_mms_pdu`")
                db.execSQL("DELETE FROM `archived_sms_envelope`")
                db.execSQL("DELETE FROM `suppression_tombstone`")

                db.execSQL(
                    """
                    CREATE TABLE `message_meta_new` (
                        `message_meta_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `thread_id` INTEGER NOT NULL,
                        `address` TEXT NOT NULL COLLATE NOCASE,
                        `protocol` TEXT NOT NULL,
                        `provider_message_id` INTEGER,
                        `storage_state` TEXT NOT NULL,
                        `origin_before_trash` TEXT,
                        `timestamp_millis` INTEGER NOT NULL,
                        `is_read` INTEGER NOT NULL,
                        `display_title` TEXT NOT NULL,
                        `preview_summary` TEXT NOT NULL,
                        `attachment_count` INTEGER NOT NULL,
                        `mms_photo_count` INTEGER NOT NULL,
                        `trashed_at_millis` INTEGER,
                        `purge_eligible_at_millis` INTEGER,
                        `created_at_millis` INTEGER NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL,
                        `subscription_id` INTEGER,
                        `sim_slot` INTEGER
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO `message_meta_new` (
                        `message_meta_id`,
                        `thread_id`,
                        `address`,
                        `protocol`,
                        `provider_message_id`,
                        `storage_state`,
                        `origin_before_trash`,
                        `timestamp_millis`,
                        `is_read`,
                        `display_title`,
                        `preview_summary`,
                        `attachment_count`,
                        `mms_photo_count`,
                        `trashed_at_millis`,
                        `purge_eligible_at_millis`,
                        `created_at_millis`,
                        `updated_at_millis`,
                        `subscription_id`,
                        `sim_slot`
                    )
                    SELECT
                        `message_meta_id`,
                        `thread_id`,
                        `address`,
                        `protocol`,
                        `provider_message_id`,
                        `storage_state`,
                        `origin_before_trash`,
                        `timestamp_millis`,
                        `is_read`,
                        `display_title`,
                        `preview_summary`,
                        `attachment_count`,
                        `mms_photo_count`,
                        `trashed_at_millis`,
                        `purge_eligible_at_millis`,
                        `created_at_millis`,
                        `updated_at_millis`,
                        `subscription_id`,
                        `sim_slot`
                    FROM `message_meta`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `message_meta`")
                db.execSQL("ALTER TABLE `message_meta_new` RENAME TO `message_meta`")

                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_timestamp_millis` " +
                        "ON `message_meta` (`storage_state`, `timestamp_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_timestamp_millis` " +
                        "ON `message_meta` (`timestamp_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_thread_id_storage_state` " +
                        "ON `message_meta` (`thread_id`, `storage_state`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_protocol_provider_message_id` " +
                        "ON `message_meta` (`protocol`, `provider_message_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_purge_eligible_at_millis` " +
                        "ON `message_meta` (`purge_eligible_at_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_sim_slot` " +
                        "ON `message_meta` (`storage_state`, `sim_slot`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_address` " +
                        "ON `message_meta` (`storage_state`, `address`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_origin_before_trash` " +
                        "ON `message_meta` (`storage_state`, `origin_before_trash`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_purge_eligible_at_millis` " +
                        "ON `message_meta` (`storage_state`, `purge_eligible_at_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_message_meta_id` " +
                        "ON `message_meta` (`storage_state`, `message_meta_id`)",
                )

                // Restore dependent tables in parent-to-leaf FK order.
                db.execSQL(
                    "INSERT INTO `archived_sms_envelope` SELECT * FROM `_tmp_archived_sms_envelope_v21_backup`",
                )
                db.execSQL(
                    "INSERT INTO `archived_mms_pdu` SELECT * FROM `_tmp_archived_mms_pdu_v21_backup`",
                )
                db.execSQL(
                    "INSERT INTO `archived_mms_addr` SELECT * FROM `_tmp_archived_mms_addr_v21_backup`",
                )
                db.execSQL(
                    "INSERT INTO `archived_mms_part` SELECT * FROM `_tmp_archived_mms_part_v21_backup`",
                )
                db.execSQL(
                    "INSERT INTO `suppression_tombstone` SELECT * FROM `_tmp_suppression_tombstone_v21_backup`",
                )

                db.execSQL("DROP TABLE `_tmp_archived_sms_envelope_v21_backup`")
                db.execSQL("DROP TABLE `_tmp_archived_mms_pdu_v21_backup`")
                db.execSQL("DROP TABLE `_tmp_archived_mms_addr_v21_backup`")
                db.execSQL("DROP TABLE `_tmp_archived_mms_part_v21_backup`")
                db.execSQL("DROP TABLE `_tmp_suppression_tombstone_v21_backup`")
            }
        }

    /**
     * v22 -> v23: Add composite indexes on `message_meta` to eliminate SQLite temp B-tree sorts
     * for trash-lead queries and serve reminder suppression `NOT EXISTS` lookups from a covering index.
     */
    val MIGRATION_22_23: Migration =
        object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_storage_state_trashed_at_millis_timestamp_millis` " +
                        "ON `message_meta` (`storage_state`, `trashed_at_millis`, `timestamp_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_protocol_provider_message_id_storage_state` " +
                        "ON `message_meta` (`protocol`, `provider_message_id`, `storage_state`)",
                )
            }
        }

    /**
     * v23 -> v24: Add composite index on `inbox_thread_summaries (unread_count, timestamp_epoch_ms)`
     * to support indexed unread-only widget projection queries without full-table scans.
     */
    val MIGRATION_23_24: Migration =
        object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_inbox_thread_summaries_unread_count_timestamp_epoch_ms` " +
                        "ON `inbox_thread_summaries` (`unread_count`, `timestamp_epoch_ms`)",
                )
            }
        }

    /**
     * v24 -> v25: Add `currencyCode` column (defaulting to `'INR'`) to `financial_transactions`
     * for native multi-currency SMS transaction persistence without altering existing INR rows.
     */
    val MIGRATION_24_25: Migration =
        object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`financial_transactions`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("currencyCode" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `financial_transactions` ADD COLUMN `currencyCode` TEXT NOT NULL DEFAULT 'INR'",
                    )
                }
            }
        }

    /**
     * v25 -> v26: Add sort indexes on `financial_accounts (accountKind, displayName)` and
     * `smart_reminders (dueAtEpochMillis)` to eliminate SQLite temp B-tree sorts for
     * Passbook account and reminder observation queries.
     */
    val MIGRATION_25_26: Migration =
        object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_financial_accounts_accountKind_displayName` " +
                        "ON `financial_accounts` (`accountKind`, `displayName`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_smart_reminders_dueAtEpochMillis` " +
                        "ON `smart_reminders` (`dueAtEpochMillis`)",
                )
            }
        }

    /**
     * v26 -> v27: Add nullable `matched_transaction_id` column to `reminders` to persist
     * Passbook payment provenance for auto-reconciled bill reminders without data loss.
     */
    val MIGRATION_26_27: Migration =
        object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`reminders`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("matched_transaction_id" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `reminders` ADD COLUMN `matched_transaction_id` TEXT",
                    )
                }
            }
        }

    /**
     * v27 -> v28: Add nullable `recurrence_rule` column to `scheduled_messages` to persist
     * canonical RFC 5545 repeat rules for recurring scheduled SMS without data loss.
     */
    val MIGRATION_27_28: Migration =
        object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`scheduled_messages`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("recurrence_rule" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `recurrence_rule` TEXT",
                    )
                }
            }
        }

    /**
     * v28 -> v29: Extend `scheduled_messages` with MMS mode, optional subject, ordered group
     * recipients JSON, attachment count, and MMS transport correlation columns, and create the
     * `scheduled_message_attachments` child table for encrypted staged attachment metadata.
     */
    val MIGRATION_28_29: Migration =
        object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`scheduled_messages`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("is_mms" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `is_mms` INTEGER NOT NULL DEFAULT 0",
                    )
                }
                if ("mms_subject" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `mms_subject` TEXT",
                    )
                }
                if ("group_recipients_json" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `group_recipients_json` TEXT",
                    )
                }
                if ("attachment_count" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `attachment_count` INTEGER NOT NULL DEFAULT 0",
                    )
                }
                if ("mms_transfer_id" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `mms_transfer_id` TEXT",
                    )
                }
                if ("provider_mms_id" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `provider_mms_id` INTEGER",
                    )
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_provider_mms_id` ON `scheduled_messages` (`provider_mms_id`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_message_attachments` (
                        `attachment_uuid` TEXT NOT NULL,
                        `schedule_uuid` TEXT NOT NULL,
                        `sort_order` INTEGER NOT NULL,
                        `content_type` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `relative_file_path` TEXT NOT NULL,
                        `plaintext_sha256` TEXT NOT NULL,
                        `ciphertext_sha256` TEXT NOT NULL,
                        `plaintext_byte_size` INTEGER NOT NULL,
                        `associated_data` TEXT NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`attachment_uuid`),
                        FOREIGN KEY(`schedule_uuid`) REFERENCES `scheduled_messages`(`schedule_uuid`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_att_uuid` ON `scheduled_message_attachments` (`schedule_uuid`)",
                )
            }
        }

    /**
     * Adds nullable `muted_until_epoch_millis` and index to `conversation_notification_preferences`
     * and migrates legacy `chat_snooze:*` entries from `app_metadata` into the unified column while
     * preserving existing indefinite mutes (`muted_until_epoch_millis IS NULL`).
     */
    val MIGRATION_29_30: Migration =
        object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`conversation_notification_preferences`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("muted_until_epoch_millis" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `conversation_notification_preferences` ADD COLUMN `muted_until_epoch_millis` INTEGER",
                    )
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversation_notification_preferences_muted_until_epoch_millis` " +
                        "ON `conversation_notification_preferences` (`muted_until_epoch_millis`)",
                )
                migrateLegacyChatSnoozeMetadata(db)
            }
        }

    /**
     * Non-destructive v30 -> v31 migration adding aligned composite indexes for
     * `inbox_thread_summaries(timestamp_epoch_ms DESC, thread_key ASC)` and
     * `financial_transactions(state, mandateStatus, occurredAtEpochMillis)` to eliminate
     * SQLite temporary B-tree sorts on secondary DAO queries.
     */
    val MIGRATION_30_31: Migration =
        object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_timestamp_epoch_ms_thread_key` " +
                        "ON `inbox_thread_summaries` (`timestamp_epoch_ms` DESC, `thread_key` ASC)",
                )
                db.execSQL(
                    "DROP INDEX IF EXISTS `index_financial_transactions_state_mandateStatus`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_state_mandateStatus_occurredAtEpochMillis` " +
                        "ON `financial_transactions` (`state`, `mandateStatus`, `occurredAtEpochMillis`)",
                )
            }
        }

    private fun migrateLegacyChatSnoozeMetadata(db: SupportSQLiteDatabase) {
        val (snoozeEntries, migratedMetadataKeys) = readLegacyChatSnoozeRows(db)
        for ((threadKey, pair) in snoozeEntries) {
            upsertMigratedTimedMute(db = db, threadKey = threadKey, untilMillis = pair.first, updatedAt = pair.second)
        }
        for (metadataKey in migratedMetadataKeys) {
            db.execSQL("DELETE FROM `app_metadata` WHERE `metadata_key` = ?", arrayOf(metadataKey))
        }
    }

    private fun readLegacyChatSnoozeRows(db: SupportSQLiteDatabase): Pair<Map<String, Pair<Long, Long>>, List<String>> {
        val snoozeEntries = LinkedHashMap<String, Pair<Long, Long>>()
        val migratedMetadataKeys = mutableListOf<String>()
        db
            .query(
                "SELECT `metadata_key`, `metadata_value`, `updated_at_epoch_millis` FROM `app_metadata` " +
                    "WHERE `metadata_key` LIKE 'chat_snooze:%'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val rawKey = cursor.getString(0) ?: continue
                    migratedMetadataKeys += rawKey
                    val untilMillis =
                        cursor
                            .getString(1)
                            ?.trim()
                            ?.toLongOrNull()
                            ?.takeIf { it > 0L } ?: continue
                    val canonicalKey = canonicalizeLegacySnoozeKey(rawKey) ?: continue
                    val updatedAt = cursor.getLong(2)
                    val existing = snoozeEntries[canonicalKey]
                    if (existing == null || untilMillis > existing.first) {
                        snoozeEntries[canonicalKey] = untilMillis to maxOf(updatedAt, existing?.second ?: 0L)
                    }
                }
            }
        return snoozeEntries to migratedMetadataKeys
    }

    private fun canonicalizeLegacySnoozeKey(metadataKey: String): String? {
        val suffix = metadataKey.removePrefix("chat_snooze:").trim()
        if (suffix.isEmpty()) return null
        return when {
            suffix.startsWith("thread:", ignoreCase = true) -> {
                val id = suffix.substring("thread:".length).trim().toLongOrNull() ?: return null
                if (id > 0L) "thread:$id" else null
            }
            suffix.startsWith("thread_", ignoreCase = true) -> {
                val id = suffix.substring("thread_".length).trim().toLongOrNull() ?: return null
                if (id > 0L) "thread:$id" else null
            }
            suffix.startsWith("sender:", ignoreCase = true) -> {
                val sender = suffix.substring("sender:".length).trim().lowercase(java.util.Locale.ROOT)
                if (sender.isNotEmpty()) "sender:$sender" else null
            }
            else -> "sender:${suffix.lowercase(java.util.Locale.ROOT)}"
        }
    }

    private fun upsertMigratedTimedMute(
        db: SupportSQLiteDatabase,
        threadKey: String,
        untilMillis: Long,
        updatedAt: Long,
    ) {
        var rowExists = false
        db
            .query(
                "SELECT 1 FROM `conversation_notification_preferences` WHERE `thread_key` = ? LIMIT 1",
                arrayOf(threadKey),
            ).use { cursor ->
                rowExists = cursor.moveToFirst()
            }
        if (rowExists) {
            db.execSQL(
                """
                UPDATE `conversation_notification_preferences`
                SET `is_muted` = 1,
                    `alert_level` = 'MUTED',
                    `muted_until_epoch_millis` = CASE
                        WHEN `muted_until_epoch_millis` IS NULL OR `muted_until_epoch_millis` < ? THEN ?
                        ELSE `muted_until_epoch_millis`
                    END,
                    `updated_at_epoch_millis` = MAX(`updated_at_epoch_millis`, ?)
                WHERE `thread_key` = ?
                """.trimIndent(),
                arrayOf<Any>(untilMillis, untilMillis, updatedAt, threadKey),
            )
        } else {
            db.execSQL(
                """
                INSERT INTO `conversation_notification_preferences` (
                    `thread_key`, `alert_level`, `is_muted`, `sound_uri`, `vibration_enabled`,
                    `bypass_dnd`, `custom_channel_id`, `updated_at_epoch_millis`, `muted_until_epoch_millis`
                ) VALUES (?, 'MUTED', 1, NULL, NULL, 0, NULL, ?, ?)
                """.trimIndent(),
                arrayOf<Any>(threadKey, updatedAt, untilMillis),
            )
        }
    }

    /**
     * v31 -> v32: Extend `financial_accounts` with `totalCreditLimitPaise`, `cycleTotalSpendPaise`,
     * and `billingCycleDay` columns for schema-backed credit card limits, utilization, and per-card
     * billing cycles, backfilling `cycleTotalSpendPaise` from existing `cycleUpiSpendPaise`.
     */
    val MIGRATION_31_32: Migration =
        object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`financial_accounts`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("totalCreditLimitPaise" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `financial_accounts` ADD COLUMN `totalCreditLimitPaise` INTEGER",
                    )
                }
                if ("cycleTotalSpendPaise" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `financial_accounts` ADD COLUMN `cycleTotalSpendPaise` INTEGER NOT NULL DEFAULT 0",
                    )
                }
                if ("billingCycleDay" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `financial_accounts` ADD COLUMN `billingCycleDay` INTEGER",
                    )
                }
                db.execSQL(
                    """
                    UPDATE `financial_accounts`
                    SET `cycleTotalSpendPaise` = `cycleUpiSpendPaise`
                    WHERE `cycleTotalSpendPaise` = 0 AND `cycleUpiSpendPaise` > 0
                    """.trimIndent(),
                )
            }
        }

    /**
     * v32 -> v33: Add `passbook_recurring_commitments` table to persist user lifecycle state
     * (`ACTIVE`, `PAUSED`, `CANCELLED`), optional EMI remaining installment counts, and user
     * recurring cadence/kind overrides inside SQLCipher.
     */
    val MIGRATION_32_33: Migration =
        object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_recurring_commitments` (
                        `merchant_key` TEXT NOT NULL,
                        `lifecycle_state` TEXT NOT NULL,
                        `remaining_installments` INTEGER,
                        `cadence_override` TEXT,
                        `commitment_kind_override` TEXT,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`merchant_key`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_passbook_recurring_commitments_lifecycle_state`
                    ON `passbook_recurring_commitments` (`lifecycle_state`)
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_passbook_recurring_commitments_updated_at_epoch_millis`
                    ON `passbook_recurring_commitments` (`updated_at_epoch_millis`)
                    """.trimIndent(),
                )
            }
        }

    /**
     * v33 -> v34: Add `scheduled_message_recipients` lookup table storing normalized recipient
     * keys per `schedule_uuid` with cascading delete to `scheduled_messages`, and backfill all
     * existing rows across `recipient_address` and safely decoded `group_recipients_json`.
     */
    val MIGRATION_33_34: Migration =
        object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_message_recipients` (
                        `schedule_uuid` TEXT NOT NULL,
                        `normalized_address_key` TEXT NOT NULL,
                        PRIMARY KEY(`schedule_uuid`, `normalized_address_key`),
                        FOREIGN KEY(`schedule_uuid`) REFERENCES `scheduled_messages`(`schedule_uuid`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `idx_sched_recip_addr_uuid`
                    ON `scheduled_message_recipients` (`normalized_address_key`, `schedule_uuid`)
                    """.trimIndent(),
                )
                val rowsToBackfill = mutableListOf<Triple<String, String, String?>>()
                db
                    .query(
                        """
                        SELECT `schedule_uuid`, `recipient_address`, `group_recipients_json`
                        FROM `scheduled_messages`
                        """.trimIndent(),
                    ).use { cursor ->
                        val uuidIndex = cursor.getColumnIndex("schedule_uuid")
                        val addressIndex = cursor.getColumnIndex("recipient_address")
                        val groupIndex = cursor.getColumnIndex("group_recipients_json")
                        while (cursor.moveToNext()) {
                            val scheduleUuid = if (uuidIndex >= 0 && !cursor.isNull(uuidIndex)) cursor.getString(uuidIndex) else ""
                            if (scheduleUuid.isEmpty()) continue
                            val recipientAddress =
                                if (addressIndex >= 0 && !cursor.isNull(addressIndex)) {
                                    cursor.getString(addressIndex)
                                } else {
                                    ""
                                }
                            val groupRecipientsJson =
                                if (groupIndex >= 0 && !cursor.isNull(groupIndex)) {
                                    cursor.getString(groupIndex)
                                } else {
                                    null
                                }
                            rowsToBackfill += Triple(scheduleUuid, recipientAddress, groupRecipientsJson)
                        }
                    }
                for ((scheduleUuid, recipientAddress, groupRecipientsJson) in rowsToBackfill) {
                    val normalizedKeys =
                        ScheduledMessageVaultMatcher.extractNormalizedRecipientKeys(
                            recipientAddress = recipientAddress,
                            groupRecipientsJson = groupRecipientsJson,
                        )
                    for (normalizedKey in normalizedKeys) {
                        db.execSQL(
                            """
                            INSERT OR IGNORE INTO `scheduled_message_recipients` (
                                `schedule_uuid`, `normalized_address_key`
                            ) VALUES (?, ?)
                            """.trimIndent(),
                            arrayOf<Any>(scheduleUuid, normalizedKey),
                        )
                    }
                }
            }
        }

    /**
     * v34 -> v35: Add indexed `normalized_address` column on `message_meta` and composite index
     * `(storage_state, normalized_address, timestamp_millis)` so unresolved-thread address search
     * and older-message existence checks use direct index seeks instead of full `PROVIDER_BACKED`
     * scans. Backfills existing rows by distinct `(storage_state, address)` groups via
     * [SenderAddressNormalizer.DEFAULT].
     */
    val MIGRATION_34_35: Migration =
        object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`message_meta`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("normalized_address" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `message_meta` ADD COLUMN `normalized_address` TEXT NOT NULL DEFAULT ''",
                    )
                }
                val distinctGroups = mutableListOf<Pair<String, String>>()
                db.query("SELECT DISTINCT `storage_state`, `address` FROM `message_meta`").use { cursor ->
                    while (cursor.moveToNext()) {
                        val state = cursor.getStringOrNull(0) ?: continue
                        val rawAddress = cursor.getStringOrNull(1).orEmpty()
                        distinctGroups += state to rawAddress
                    }
                }
                for ((state, rawAddress) in distinctGroups) {
                    val normalized = SenderAddressNormalizer.DEFAULT.normalize(rawAddress)
                    db.execSQL(
                        """
                        UPDATE `message_meta`
                        SET `normalized_address` = ?
                        WHERE `storage_state` = ?
                          AND `address` = ?
                          AND `normalized_address` != ?
                        """.trimIndent(),
                        arrayOf<Any>(normalized, state, rawAddress, normalized),
                    )
                }
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_normalized_address_timestamp_millis`
                    ON `message_meta` (`storage_state`, `normalized_address`, `timestamp_millis`)
                    """.trimIndent(),
                )
            }
        }

    /**
     * Non-destructive migration from v35 to v36: adds nullable `has_outbound_message` to
     * `inbox_thread_summaries` so unknown-sender quarantine preserves threads where the user
     * previously sent an outbound SMS or MMS. Legacy rows default to `NULL` and fall back to
     * `latest_message_is_outbound` until the next provider sync populates them.
     */
    val MIGRATION_35_36: Migration =
        object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`inbox_thread_summaries`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("has_outbound_message" !in existingColumns) {
                    db.execSQL("ALTER TABLE `inbox_thread_summaries` ADD COLUMN `has_outbound_message` INTEGER")
                }
            }
        }

    /**
     * Non-destructive migration from v36 to v37: rebuilds `classification_audit_records` with
     * `COLLATE NOCASE` on `customFolderName` and adds covering indexes on
     * `(customFolderName, messageId)` and `(winningRuleId, messageId)` so custom-folder and
     * rule-scoped rematerialization use indexed seeks instead of full-table scans.
     */
    val MIGRATION_36_37: Migration =
        object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `classification_audit_records_new`")
                db.execSQL(
                    """
                    CREATE TABLE `classification_audit_records_new` (
                        `messageId` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `customFolderName` TEXT COLLATE NOCASE,
                        `labelsCsv` TEXT NOT NULL,
                        `transactionScore` REAL NOT NULL,
                        `promotionScore` REAL NOT NULL,
                        `confidence` REAL NOT NULL,
                        `traiSuffix` TEXT NOT NULL,
                        `traiPriorWeight` REAL NOT NULL,
                        `winningRuleId` TEXT NOT NULL,
                        `rulePackVersion` TEXT NOT NULL,
                        `normalizedTemplateHash` TEXT NOT NULL,
                        `phishingFlagged` INTEGER NOT NULL,
                        `passbookEligible` INTEGER NOT NULL,
                        `visibleInAllMessages` INTEGER NOT NULL,
                        `evaluatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`messageId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO `classification_audit_records_new` (
                        `messageId`,
                        `category`,
                        `customFolderName`,
                        `labelsCsv`,
                        `transactionScore`,
                        `promotionScore`,
                        `confidence`,
                        `traiSuffix`,
                        `traiPriorWeight`,
                        `winningRuleId`,
                        `rulePackVersion`,
                        `normalizedTemplateHash`,
                        `phishingFlagged`,
                        `passbookEligible`,
                        `visibleInAllMessages`,
                        `evaluatedAtEpochMs`
                    )
                    SELECT
                        `messageId`,
                        `category`,
                        `customFolderName`,
                        `labelsCsv`,
                        `transactionScore`,
                        `promotionScore`,
                        `confidence`,
                        `traiSuffix`,
                        `traiPriorWeight`,
                        `winningRuleId`,
                        `rulePackVersion`,
                        `normalizedTemplateHash`,
                        `phishingFlagged`,
                        `passbookEligible`,
                        `visibleInAllMessages`,
                        `evaluatedAtEpochMs`
                    FROM `classification_audit_records`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `classification_audit_records`")
                db.execSQL("ALTER TABLE `classification_audit_records_new` RENAME TO `classification_audit_records`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_category` " +
                        "ON `classification_audit_records` (`category`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_normalizedTemplateHash` " +
                        "ON `classification_audit_records` (`normalizedTemplateHash`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_visibleInAllMessages_evaluatedAtEpochMs` " +
                        "ON `classification_audit_records` (`visibleInAllMessages`, `evaluatedAtEpochMs`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_passbookEligible_phishingFlagged_messageId` " +
                        "ON `classification_audit_records` (`passbookEligible`, `phishingFlagged`, `messageId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_customFolderName_messageId` " +
                        "ON `classification_audit_records` (`customFolderName`, `messageId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_winningRuleId_messageId` " +
                        "ON `classification_audit_records` (`winningRuleId`, `messageId`)",
                )
            }
        }

    /**
     * Non-destructive migration from v37 to v38: creates the `pinned_messages` table for single
     * active pinned-message-per-thread persistence with covering lookup indexes on `message_id`
     * and `pinned_at_epoch_millis`.
     */
    val MIGRATION_37_38: Migration =
        object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pinned_messages` (
                        `thread_id` INTEGER NOT NULL,
                        `message_id` TEXT NOT NULL,
                        `preview_text` TEXT NOT NULL,
                        `message_timestamp_epoch_millis` INTEGER NOT NULL,
                        `pinned_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`thread_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pinned_messages_message_id` " +
                        "ON `pinned_messages` (`message_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pinned_messages_pinned_at_epoch_millis` " +
                        "ON `pinned_messages` (`pinned_at_epoch_millis`)",
                )
            }
        }

    val MIGRATION_38_39: Migration =
        object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_financial_transactions_state_accountKind_occurredAtEpochMillis` " +
                        "ON `financial_transactions` (`state`, `accountKind`, `occurredAtEpochMillis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_financial_transactions_state_accountKind_counterpartyLast4` " +
                        "ON `financial_transactions` (`state`, `accountKind`, `counterpartyLast4`)",
                )
            }
        }

    /**
     * v39 -> v40: Extend `scheduled_messages` with nullable recurrence end-rule columns
     * (`recurrence_end_epoch_millis`, `recurrence_max_occurrences`) and occurrence progress
     * tracking (`recurrence_completed_count`) without data loss.
     */
    val MIGRATION_39_40: Migration =
        object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`scheduled_messages`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("recurrence_end_epoch_millis" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `recurrence_end_epoch_millis` INTEGER",
                    )
                }
                if ("recurrence_max_occurrences" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `recurrence_max_occurrences` INTEGER",
                    )
                }
                if ("recurrence_completed_count" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `recurrence_completed_count` INTEGER",
                    )
                }
            }
        }

    /**
     * v40 -> v41: Extend `user_transaction_overrides` with nullable `overriddenAmountPaise` and
     * `financial_transactions` with nullable `parsedAmountPaise` for non-destructive, reversible
     * local SMS amount overrides without modifying raw SMS records.
     */
    val MIGRATION_40_41: Migration =
        object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val overrideColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`user_transaction_overrides`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            overrideColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("overriddenAmountPaise" !in overrideColumns) {
                    db.execSQL(
                        "ALTER TABLE `user_transaction_overrides` ADD COLUMN `overriddenAmountPaise` INTEGER",
                    )
                }

                val transactionColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`financial_transactions`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            transactionColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("parsedAmountPaise" !in transactionColumns) {
                    db.execSQL(
                        "ALTER TABLE `financial_transactions` ADD COLUMN `parsedAmountPaise` INTEGER",
                    )
                }
            }
        }

    /**
     * v41 -> v42: Non-destructive table rebuild of `inbox_thread_summaries` adding `COLLATE NOCASE`
     * to `sender_address` and three composite indexes (`(sender_address ASC, timestamp_epoch_ms DESC)`,
     * `(has_outbound_message, sender_address)`, and `(latest_message_is_outbound, sender_address)`)
     * so unread, sender-lookup, and outbound-participation queries use indexed seeks instead of full scans.
     */
    val MIGRATION_41_42: Migration =
        object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                rebuildInboxThreadSummariesWithNocaseSender(db)
                createInboxThreadSummaryIndexes(db)
            }
        }

    /**
     * v42 -> v43: Add non-destructive index on `passbook_category_overrides(category_name)` so
     * deleting a custom category via `deleteByCategoryName` uses an index lookup instead of a
     * full table scan.
     */
    val MIGRATION_42_43: Migration =
        object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_passbook_category_overrides_category_name` " +
                        "ON `passbook_category_overrides` (`category_name`)",
                )
            }
        }

    private fun hasNocaseSenderAddressColumn(db: SupportSQLiteDatabase): Boolean {
        db
            .query(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'inbox_thread_summaries'",
            ).use { cursor ->
                if (!cursor.moveToFirst() || cursor.isNull(0)) {
                    return false
                }
                val createTableSql = cursor.getString(0)
                return Regex(
                    """`?sender_address`?\s+TEXT\s+NOT\s+NULL\s+COLLATE\s+NOCASE""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(createTableSql)
            }
    }

    private fun rebuildInboxThreadSummariesWithNocaseSender(db: SupportSQLiteDatabase) {
        if (hasNocaseSenderAddressColumn(db)) {
            return
        }
        db.execSQL("DROP TABLE IF EXISTS `inbox_thread_summaries_new`")
        db.execSQL(
            """
            CREATE TABLE `inbox_thread_summaries_new` (
                `thread_key` TEXT NOT NULL,
                `thread_id` INTEGER NOT NULL,
                `latest_message_row_id` INTEGER NOT NULL,
                `latest_message_is_mms` INTEGER NOT NULL,
                `sender_address` TEXT NOT NULL COLLATE NOCASE,
                `snippet` TEXT NOT NULL,
                `timestamp_epoch_ms` INTEGER NOT NULL,
                `latest_message_is_read` INTEGER NOT NULL,
                `sub_id` INTEGER NOT NULL,
                `mms_download_state` TEXT NOT NULL,
                `unread_count` INTEGER NOT NULL,
                `is_otp` INTEGER NOT NULL,
                `has_autopay_notice` INTEGER NOT NULL,
                `category` TEXT NOT NULL,
                `updated_at_epoch_ms` INTEGER NOT NULL,
                `custom_folder_name` TEXT,
                `latest_message_is_outbound` INTEGER,
                `has_outbound_message` INTEGER,
                PRIMARY KEY(`thread_key`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `inbox_thread_summaries_new` (
                `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                `custom_folder_name`, `latest_message_is_outbound`, `has_outbound_message`
            )
            SELECT
                `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                `has_autopay_notice`, `category`, `updated_at_epoch_ms`,
                `custom_folder_name`, `latest_message_is_outbound`, `has_outbound_message`
            FROM `inbox_thread_summaries`
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE `inbox_thread_summaries`")
        db.execSQL("ALTER TABLE `inbox_thread_summaries_new` RENAME TO `inbox_thread_summaries`")
    }

    private fun createInboxThreadSummaryIndexes(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_thread_id` " +
                "ON `inbox_thread_summaries` (`thread_id`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_timestamp_epoch_ms` " +
                "ON `inbox_thread_summaries` (`timestamp_epoch_ms`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_timestamp_epoch_ms_thread_key` " +
                "ON `inbox_thread_summaries` (`timestamp_epoch_ms` DESC, `thread_key` ASC)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_category` " +
                "ON `inbox_thread_summaries` (`category`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_custom_folder_name` " +
                "ON `inbox_thread_summaries` (`custom_folder_name`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_unread_count_timestamp_epoch_ms` " +
                "ON `inbox_thread_summaries` (`unread_count`, `timestamp_epoch_ms`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_sender_address_timestamp_epoch_ms` " +
                "ON `inbox_thread_summaries` (`sender_address` ASC, `timestamp_epoch_ms` DESC)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_has_outbound_message_sender_address` " +
                "ON `inbox_thread_summaries` (`has_outbound_message`, `sender_address`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_inbox_thread_summaries_latest_message_is_outbound_sender_address` " +
                "ON `inbox_thread_summaries` (`latest_message_is_outbound`, `sender_address`)",
        )
    }

    /**
     * v43 -> v44: Non-destructive migration adding `thread_auto_delete_timers` for opt-in
     * per-conversation auto-delete timer settings keyed by canonical `thread_key`.
     */
    val MIGRATION_43_44: Migration =
        object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `thread_auto_delete_timers` (
                        `thread_key` TEXT NOT NULL,
                        `retention_days` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`thread_key`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_thread_auto_delete_timers_updated_at_epoch_millis` " +
                        "ON `thread_auto_delete_timers` (`updated_at_epoch_millis`)",
                )
            }
        }

    /**
     * v44 -> v45: Non-destructive migration normalizing legacy mixed-case `targetCategory` values
     * in `single_message_overrides` to uppercase and adding four composite indexes for hot Room
     * queries (`keyword_sorting_rules`, `scoped_move_rules`, `single_message_overrides`, and
     * `message_meta`).
     */
    val MIGRATION_44_45: Migration =
        object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE `single_message_overrides` " +
                        "SET `targetCategory` = UPPER(TRIM(`targetCategory`)) " +
                        "WHERE `targetCategory` != UPPER(TRIM(`targetCategory`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_keyword_sorting_rules_is_enabled_priority_updated_at_epoch_ms` " +
                        "ON `keyword_sorting_rules` (`is_enabled` ASC, `priority` DESC, `updated_at_epoch_ms` DESC)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_scoped_move_rules_normalizedSender_updatedAtEpochMs` " +
                        "ON `scoped_move_rules` (`normalizedSender` ASC, `updatedAtEpochMs` DESC)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_single_message_overrides_targetCategory_messageId` " +
                        "ON `single_message_overrides` (`targetCategory`, `messageId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_storage_state_thread_id` " +
                        "ON `message_meta` (`storage_state`, `thread_id`)",
                )
            }
        }

    /**
     * v45 -> v46: Non-destructive additive migration adding nullable reconciled payment watermark
     * columns (`last_reconciled_payment_epoch_millis`, `last_reconciled_transaction_id`) to
     * `reminders` so recurring bill reminders do not re-reconcile against previously consumed
     * Passbook payments across full rebuilds.
     */
    val MIGRATION_45_46: Migration =
        object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`reminders`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("last_reconciled_payment_epoch_millis" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `reminders` ADD COLUMN `last_reconciled_payment_epoch_millis` INTEGER",
                    )
                }
                if ("last_reconciled_transaction_id" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `reminders` ADD COLUMN `last_reconciled_transaction_id` TEXT",
                    )
                }
            }
        }

    /**
     * v46 -> v47: Non-destructive additive migration adding nullable `is_outbound` (`INTEGER`) and
     * composite index `index_message_meta_storage_state_is_outbound_timestamp_millis` to
     * `message_meta` so Global Search can filter `Sent` vs `Received` messages directly in SQLite
     * while preserving `PROVIDER_BACKED` isolation and keyset pagination.
     */
    val MIGRATION_46_47: Migration =
        object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`message_meta`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("is_outbound" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `message_meta` ADD COLUMN `is_outbound` INTEGER",
                    )
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_storage_state_is_outbound_timestamp_millis` " +
                        "ON `message_meta` (`storage_state`, `is_outbound`, `timestamp_millis`)",
                )
            }
        }

    /**
     * v47 -> v48: Non-destructive additive migration adding nullable `dismissed_year_month` (`TEXT`)
     * to `passbook_monthly_budgets` so recurring budget alert dismissals (`year_month = ""`) are
     * scoped to the active billing month instead of silencing all future months.
     */
    val MIGRATION_47_48: Migration =
        object : Migration(47, 48) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`passbook_monthly_budgets`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("dismissed_year_month" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `passbook_monthly_budgets` ADD COLUMN `dismissed_year_month` TEXT",
                    )
                }
            }
        }

    /**
     * v48 -> v49: Non-destructive additive migration adding `is_enabled` (`INTEGER NOT NULL DEFAULT 1`)
     * to `block_rules` so users can pause and resume block rules without deleting them.
     */
    val MIGRATION_48_49: Migration =
        object : Migration(48, 49) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`block_rules`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("is_enabled" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `block_rules` ADD COLUMN `is_enabled` INTEGER NOT NULL DEFAULT 1",
                    )
                }
            }
        }

    /**
     * v49 -> v50: Non-destructive additive migration adding nullable `icon_key` (`TEXT`),
     * nullable `accent_color_key` (`TEXT`), and `sort_order` (`INTEGER NOT NULL DEFAULT 0`)
     * to `custom_folders`, deterministically backfilling `sort_order` from alphabetical order.
     */
    val MIGRATION_49_50: Migration =
        object : Migration(49, 50) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`custom_folders`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("icon_key" !in existingColumns) {
                    db.execSQL("ALTER TABLE `custom_folders` ADD COLUMN `icon_key` TEXT")
                }
                if ("accent_color_key" !in existingColumns) {
                    db.execSQL("ALTER TABLE `custom_folders` ADD COLUMN `accent_color_key` TEXT")
                }
                if ("sort_order" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `custom_folders` ADD COLUMN `sort_order` INTEGER NOT NULL DEFAULT 0",
                    )
                    val orderedFolderIds = mutableListOf<String>()
                    db
                        .query(
                            "SELECT `folder_id` FROM `custom_folders` " +
                                "ORDER BY `display_name` COLLATE NOCASE ASC, `folder_id` ASC",
                        ).use { cursor ->
                            while (cursor.moveToNext()) {
                                orderedFolderIds += cursor.getString(0)
                            }
                        }
                    orderedFolderIds.forEachIndexed { index, folderId ->
                        db.execSQL(
                            "UPDATE `custom_folders` SET `sort_order` = ? WHERE `folder_id` = ?",
                            arrayOf<Any>(index, folderId),
                        )
                    }
                }
            }
        }

    /**
     * v50 -> v51: Non-destructive additive migration creating `trai_1909_reports` to persist a
     * local offline ledger of TRAI DND 1909 spam complaint attempts, dispatch outcomes, and
     * carrier acknowledgement reference IDs.
     */
    val MIGRATION_50_51: Migration =
        object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `trai_1909_reports` (
                        `report_id` TEXT NOT NULL,
                        `sender_address` TEXT NOT NULL,
                        `normalized_sender` TEXT NOT NULL,
                        `complaint_excerpt` TEXT NOT NULL,
                        `dispatched_payload` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `failure_reason` TEXT,
                        `carrier_reference_id` TEXT,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        `acknowledged_at_epoch_millis` INTEGER,
                        PRIMARY KEY(`report_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_trai_1909_reports_created_at_epoch_millis` " +
                        "ON `trai_1909_reports` (`created_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_trai_1909_reports_normalized_sender_created_at_epoch_millis` " +
                        "ON `trai_1909_reports` (`normalized_sender`, `created_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_trai_1909_reports_status_created_at_epoch_millis` " +
                        "ON `trai_1909_reports` (`status`, `created_at_epoch_millis`)",
                )
            }
        }

    /**
     * v51 -> v52: Non-destructive additive migration creating `passbook_savings_goals` and
     * `passbook_savings_goal_contributions` (with cascading foreign-key delete) to persist
     * target-based Passbook savings goals and contribution logs inside SQLCipher.
     */
    val MIGRATION_51_52: Migration =
        object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_savings_goals` (
                        `goal_id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `target_amount_paise` INTEGER NOT NULL,
                        `currency_code` TEXT NOT NULL DEFAULT 'INR',
                        `target_date_epoch_millis` INTEGER,
                        `note` TEXT,
                        `is_archived` INTEGER NOT NULL DEFAULT 0,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`goal_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_savings_goals_is_archived_updated_at_epoch_millis` " +
                        "ON `passbook_savings_goals` (`is_archived`, `updated_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_savings_goals_target_date_epoch_millis` " +
                        "ON `passbook_savings_goals` (`target_date_epoch_millis`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_savings_goal_contributions` (
                        `contribution_id` TEXT NOT NULL,
                        `goal_id` TEXT NOT NULL,
                        `amount_paise` INTEGER NOT NULL,
                        `note` TEXT,
                        `occurred_at_epoch_millis` INTEGER NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`contribution_id`),
                        FOREIGN KEY(`goal_id`) REFERENCES `passbook_savings_goals`(`goal_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_savings_goal_contributions_goal_id_occurred_at_epoch_millis` " +
                        "ON `passbook_savings_goal_contributions` (`goal_id`, `occurred_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_savings_goal_contributions_updated_at_epoch_millis` " +
                        "ON `passbook_savings_goal_contributions` (`updated_at_epoch_millis`)",
                )
            }
        }

    /**
     * Non-destructive migration from v52 to v53 (Wave N646): creates `passbook_iou_entries` and
     * `passbook_iou_settlement_links` tables and indexes for persisting offline Passbook IOU
     * (lent / borrowed) entries and repayment settlement links inside SQLCipher.
     */
    val MIGRATION_52_53: Migration =
        object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_iou_entries` (
                        `iou_id` TEXT NOT NULL,
                        `counterparty_name` TEXT NOT NULL,
                        `normalized_counterparty_key` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `principal_amount_paise` INTEGER NOT NULL,
                        `currency_code` TEXT NOT NULL DEFAULT 'INR',
                        `source_transaction_id` TEXT,
                        `due_date_epoch_millis` INTEGER,
                        `note` TEXT,
                        `settlement_status` TEXT NOT NULL DEFAULT 'OPEN',
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`iou_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_entries_normalized_counterparty_key_updated_at_epoch_millis` " +
                        "ON `passbook_iou_entries` (`normalized_counterparty_key`, `updated_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_entries_settlement_status_updated_at_epoch_millis` " +
                        "ON `passbook_iou_entries` (`settlement_status`, `updated_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_entries_source_transaction_id` " +
                        "ON `passbook_iou_entries` (`source_transaction_id`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_iou_settlement_links` (
                        `settlement_id` TEXT NOT NULL,
                        `iou_id` TEXT NOT NULL,
                        `repayment_transaction_id` TEXT,
                        `amount_paise` INTEGER NOT NULL,
                        `note` TEXT,
                        `settled_at_epoch_millis` INTEGER NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`settlement_id`),
                        FOREIGN KEY(`iou_id`) REFERENCES `passbook_iou_entries`(`iou_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_settlement_links_iou_id_settled_at_epoch_millis` " +
                        "ON `passbook_iou_settlement_links` (`iou_id`, `settled_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_settlement_links_repayment_transaction_id` " +
                        "ON `passbook_iou_settlement_links` (`repayment_transaction_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_settlement_links_updated_at_epoch_millis` " +
                        "ON `passbook_iou_settlement_links` (`updated_at_epoch_millis`)",
                )
            }
        }

    /**
     * v53 -> v54: Non-destructive additive migration adding `rollover_policy` (`TEXT NOT NULL DEFAULT 'NONE'`)
     * and nullable `rollover_start_year_month` (`TEXT`) to `passbook_monthly_budgets` so users can opt into
     * per-budget monthly surplus/deficit rollover without affecting existing budgets.
     */
    val MIGRATION_53_54: Migration =
        object : Migration(53, 54) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`passbook_monthly_budgets`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("rollover_policy" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `passbook_monthly_budgets` " +
                            "ADD COLUMN `rollover_policy` TEXT NOT NULL DEFAULT 'NONE'",
                    )
                }
                if ("rollover_start_year_month" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `passbook_monthly_budgets` " +
                            "ADD COLUMN `rollover_start_year_month` TEXT",
                    )
                }
            }
        }

    /**
     * v54 -> v55: Non-destructive additive migration adding `failed_message_count`
     * (`INTEGER NOT NULL DEFAULT 0`) to `inbox_thread_summaries` so inbox rows surface
     * failed outbound SMS and MMS delivery states immediately on cold start.
     */
    val MIGRATION_54_55: Migration =
        object : Migration(54, 55) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`inbox_thread_summaries`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("failed_message_count" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `inbox_thread_summaries` " +
                            "ADD COLUMN `failed_message_count` INTEGER NOT NULL DEFAULT 0",
                    )
                }
            }
        }

    /**
     * v55 -> v56: Non-destructive additive migration adding nullable `vibration_pattern` (`TEXT`)
     * to `conversation_notification_preferences` so per-chat vibration patterns (`DEFAULT`,
     * `SHORT`, `LONG`, `OFF`) persist across app restarts and notification channel rotations.
     */
    val MIGRATION_55_56: Migration =
        object : Migration(55, 56) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`conversation_notification_preferences`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("vibration_pattern" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `conversation_notification_preferences` " +
                            "ADD COLUMN `vibration_pattern` TEXT",
                    )
                }
            }
        }

    /**
     * v56 -> v57: Non-destructive additive migration creating `passbook_manual_accounts` and
     * `passbook_net_worth_snapshots` tables for offline Passbook net worth tracking while keeping
     * SMS-derived ledger tables untouched.
     */
    val MIGRATION_56_57: Migration =
        object : Migration(56, 57) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_manual_accounts` (
                        `account_id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `side` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `current_balance_paise` INTEGER NOT NULL,
                        `currency_code` TEXT NOT NULL DEFAULT 'INR',
                        `note` TEXT,
                        `is_hidden` INTEGER NOT NULL DEFAULT 0,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`account_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_manual_accounts_is_hidden_side_updated_at_epoch_millis` " +
                        "ON `passbook_manual_accounts` (`is_hidden`, `side`, `updated_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_manual_accounts_updated_at_epoch_millis` " +
                        "ON `passbook_manual_accounts` (`updated_at_epoch_millis`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_net_worth_snapshots` (
                        `snapshot_id` TEXT NOT NULL,
                        `month_key` TEXT NOT NULL,
                        `liquid_assets_paise` INTEGER NOT NULL,
                        `manual_assets_paise` INTEGER NOT NULL,
                        `card_dues_paise` INTEGER NOT NULL,
                        `manual_liabilities_paise` INTEGER NOT NULL,
                        `net_worth_paise` INTEGER NOT NULL,
                        `captured_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`snapshot_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_net_worth_snapshots_month_key` " +
                        "ON `passbook_net_worth_snapshots` (`month_key`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_net_worth_snapshots_captured_at_epoch_millis` " +
                        "ON `passbook_net_worth_snapshots` (`captured_at_epoch_millis`)",
                )
            }
        }

    /**
     * v57 -> v58: Non-destructive additive migration creating `imported_statement_batches` and
     * `imported_financial_transactions` tables for offline Passbook CSV statement imports without
     * modifying `financial_transactions` or `sms_message_meta`.
     */
    val MIGRATION_57_58: Migration =
        object : Migration(57, 58) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `imported_statement_batches` (
                        `batch_id` TEXT NOT NULL,
                        `file_name` TEXT NOT NULL,
                        `source_preset` TEXT NOT NULL,
                        `total_rows` INTEGER NOT NULL,
                        `imported_count` INTEGER NOT NULL,
                        `duplicate_skipped_count` INTEGER NOT NULL,
                        `error_count` INTEGER NOT NULL,
                        `imported_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`batch_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_statement_batches_imported_at_epoch_millis` " +
                        "ON `imported_statement_batches` (`imported_at_epoch_millis`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `imported_financial_transactions` (
                        `id` TEXT NOT NULL,
                        `batch_id` TEXT NOT NULL,
                        `row_number` INTEGER NOT NULL,
                        `account_id` TEXT NOT NULL,
                        `institution` TEXT NOT NULL,
                        `account_kind` TEXT NOT NULL,
                        `last4` TEXT NOT NULL,
                        `state` TEXT NOT NULL,
                        `rrn` TEXT,
                        `merchant_raw` TEXT NOT NULL,
                        `merchant_normalized` TEXT NOT NULL,
                        `merchant_display_name` TEXT NOT NULL,
                        `amount_paise` INTEGER NOT NULL,
                        `occurred_at_epoch_millis` INTEGER NOT NULL,
                        `payment_rail` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `currency_code` TEXT NOT NULL DEFAULT 'INR',
                        `category_name` TEXT,
                        `tags_serialized` TEXT,
                        `note` TEXT,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`batch_id`) REFERENCES `imported_statement_batches`(`batch_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_financial_transactions_batch_id` " +
                        "ON `imported_financial_transactions` (`batch_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_financial_transactions_occurred_at_epoch_millis` " +
                        "ON `imported_financial_transactions` (`occurred_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_financial_transactions_account_id_occurred_at_epoch_millis` " +
                        "ON `imported_financial_transactions` (`account_id`, `occurred_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_imported_financial_transactions_last4_merchant_normalized_amount_paise_occurred_at_epoch_millis` " +
                        "ON `imported_financial_transactions` (`last4`, `merchant_normalized`, `amount_paise`, `occurred_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_imported_financial_transactions_rrn` " +
                        "ON `imported_financial_transactions` (`rrn`)",
                )
            }
        }

    /**
     * v58 -> v59: Non-destructive additive migration adding composite index
     * `index_message_meta_storage_state_thread_id_timestamp_millis` on
     * `message_meta(storage_state, thread_id, timestamp_millis)` so thread-scoped search and
     * batched grouped reconciliation seek directly into a thread's provider-backed messages in
     * timestamp order without scanning unrelated threads or sorting in a temporary B-tree.
     */
    val MIGRATION_58_59: Migration =
        object : Migration(58, 59) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_meta_storage_state_thread_id_timestamp_millis` " +
                        "ON `message_meta` (`storage_state`, `thread_id`, `timestamp_millis`)",
                )
            }
        }

    /**
     * v59 -> v60: Non-destructive additive migration creating encrypted SQLCipher tables
     * `passbook_manual_recurring_templates` and `passbook_manual_recurring_occurrences` for
     * offline user-authored recurring expense and income schedules with deterministic
     * `(template_id, due_local_date_iso)` occurrence tracking.
     */
    val MIGRATION_59_60: Migration =
        object : Migration(59, 60) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `passbook_manual_recurring_templates` (" +
                        "`id` TEXT NOT NULL, " +
                        "`direction` TEXT NOT NULL, " +
                        "`merchant_name` TEXT NOT NULL, " +
                        "`amount_paise` INTEGER NOT NULL, " +
                        "`category_key` TEXT, " +
                        "`cadence` TEXT NOT NULL, " +
                        "`start_date_iso` TEXT NOT NULL, " +
                        "`end_date_iso` TEXT, " +
                        "`remaining_count` INTEGER, " +
                        "`posting_mode` TEXT NOT NULL, " +
                        "`lifecycle_state` TEXT NOT NULL, " +
                        "`note` TEXT NOT NULL, " +
                        "`tags_json` TEXT NOT NULL, " +
                        "`last_processed_due_date_iso` TEXT, " +
                        "`created_at_epoch_millis` INTEGER NOT NULL, " +
                        "`updated_at_epoch_millis` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_manual_recurring_templates_lifecycle_state_direction` " +
                        "ON `passbook_manual_recurring_templates` (`lifecycle_state`, `direction`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_manual_recurring_templates_updated_at_epoch_millis` " +
                        "ON `passbook_manual_recurring_templates` (`updated_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `passbook_manual_recurring_occurrences` (" +
                        "`occurrence_key` TEXT NOT NULL, " +
                        "`template_id` TEXT NOT NULL, " +
                        "`due_local_date_iso` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL, " +
                        "`posted_expense_id` TEXT, " +
                        "`processed_at_epoch_millis` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`occurrence_key`))",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_manual_recurring_occurrences_template_id_due_local_date_iso` " +
                        "ON `passbook_manual_recurring_occurrences` (`template_id`, `due_local_date_iso`)",
                )
            }
        }

    /**
     * v60 -> v61: Non-destructive additive migration adding nullable `delivery_stage` (`TEXT`) to
     * `reminders` so package delivery cards persist structured stage transitions (`SCHEDULED`,
     * `OUT_FOR_DELIVERY`, `DELIVERED`) separately from their base courier title.
     */
    val MIGRATION_60_61: Migration =
        object : Migration(60, 61) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`reminders`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("delivery_stage" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `reminders` ADD COLUMN `delivery_stage` TEXT",
                    )
                }
            }
        }

    /**
     * v61 -> v62: Non-destructive idempotent migration recreating `pinned_messages` with a
     * composite primary key `(thread_id, message_id)` and composite index
     * `(thread_id, pinned_at_epoch_millis)` so multiple messages can be pinned per conversation
     * while preserving every existing single-pin row intact.
     */
    val MIGRATION_61_62: Migration =
        object : Migration(61, 62) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `pinned_messages_v62_new`")
                db.execSQL(
                    """
                    CREATE TABLE `pinned_messages_v62_new` (
                        `thread_id` INTEGER NOT NULL,
                        `message_id` TEXT NOT NULL,
                        `preview_text` TEXT NOT NULL,
                        `message_timestamp_epoch_millis` INTEGER NOT NULL,
                        `pinned_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`thread_id`, `message_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO `pinned_messages_v62_new` (
                        `thread_id`,
                        `message_id`,
                        `preview_text`,
                        `message_timestamp_epoch_millis`,
                        `pinned_at_epoch_millis`
                    )
                    SELECT
                        `thread_id`,
                        `message_id`,
                        `preview_text`,
                        `message_timestamp_epoch_millis`,
                        `pinned_at_epoch_millis`
                    FROM `pinned_messages`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `pinned_messages`")
                db.execSQL("ALTER TABLE `pinned_messages_v62_new` RENAME TO `pinned_messages`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pinned_messages_thread_id_pinned_at_epoch_millis` " +
                        "ON `pinned_messages` (`thread_id`, `pinned_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pinned_messages_message_id` " +
                        "ON `pinned_messages` (`message_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_pinned_messages_pinned_at_epoch_millis` " +
                        "ON `pinned_messages` (`pinned_at_epoch_millis`)",
                )
            }
        }

    /**
     * v62 -> v63: Non-destructive idempotent additive migration adding nullable `split_group_id`
     * and `split_mode` (`TEXT`) columns plus `index_passbook_iou_entries_split_group_id` to
     * `passbook_iou_entries` so a single source transaction can link to multi-person split batches
     * while preserving all existing single-counterparty IOU rows and settlement links intact.
     */
    val MIGRATION_62_63: Migration =
        object : Migration(62, 63) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`passbook_iou_entries`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("split_group_id" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `passbook_iou_entries` ADD COLUMN `split_group_id` TEXT",
                    )
                }
                if ("split_mode" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `passbook_iou_entries` ADD COLUMN `split_mode` TEXT",
                    )
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_iou_entries_split_group_id` " +
                        "ON `passbook_iou_entries` (`split_group_id`)",
                )
            }
        }

    /**
     * v63 -> v64: Non-destructive idempotent additive migration creating the
     * `passbook_receipt_attachments` table and its `(transaction_id, created_at_epoch_millis)`
     * and `(sha256_hex)` indices to index AES-256-GCM encrypted Passbook receipt photos and PDFs
     * stored in app-private `filesDir/passbook_receipts/`, preserving all existing Passbook tables.
     */
    val MIGRATION_63_64: Migration =
        object : Migration(63, 64) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_receipt_attachments` (
                        `attachment_id` TEXT NOT NULL,
                        `transaction_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `mime_type` TEXT NOT NULL,
                        `relative_file_path` TEXT NOT NULL,
                        `plaintext_byte_size` INTEGER NOT NULL,
                        `encrypted_byte_size` INTEGER NOT NULL,
                        `sha256_hex` TEXT NOT NULL,
                        `image_width` INTEGER,
                        `image_height` INTEGER,
                        `page_count` INTEGER,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`attachment_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis` " +
                        "ON `passbook_receipt_attachments` (`transaction_id`, `created_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_receipt_attachments_sha256_hex` " +
                        "ON `passbook_receipt_attachments` (`sha256_hex`)",
                )
            }
        }

    /**
     * v64 -> v65: Non-destructive idempotent additive migration creating the `reminder_payments`
     * child ledger table with `ON DELETE CASCADE` to `reminders` and indices on
     * `(reminder_id, paid_at_epoch_millis)` and unique `(reminder_id, linked_transaction_id)`
     * to track manual and auto-reconciled partial bill payments per billing cycle.
     */
    val MIGRATION_64_65: Migration =
        object : Migration(64, 65) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reminder_payments` (
                        `payment_id` TEXT NOT NULL,
                        `reminder_id` TEXT NOT NULL,
                        `amount_paise` INTEGER NOT NULL,
                        `paid_at_epoch_millis` INTEGER NOT NULL,
                        `source_type` TEXT NOT NULL,
                        `note` TEXT,
                        `linked_transaction_id` TEXT,
                        `cycle_event_epoch_millis` INTEGER NOT NULL,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`payment_id`),
                        FOREIGN KEY(`reminder_id`) REFERENCES `reminders`(`reminder_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_pay_reminder_time` " +
                        "ON `reminder_payments` (`reminder_id`, `paid_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `idx_rem_pay_reminder_txn` " +
                        "ON `reminder_payments` (`reminder_id`, `linked_transaction_id`)",
                )
            }
        }

    /**
     * v65 -> v66: Non-destructive idempotent index migration replacing the 2-column
     * `(transaction_id, created_at_epoch_millis)` index on `passbook_receipt_attachments` with
     * `(transaction_id, created_at_epoch_millis, attachment_id)` and adding
     * `(created_at_epoch_millis, attachment_id)` so `observeAll`, `getAllSnapshot`,
     * `observeByTransactionId`, and `getByTransactionIdSnapshot` avoid temporary B-tree sorting
     * while preserving all existing receipt rows intact.
     */
    val MIGRATION_65_66: Migration =
        object : Migration(65, 66) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis_attachment_id` " +
                        "ON `passbook_receipt_attachments` " +
                        "(`transaction_id`, `created_at_epoch_millis`, `attachment_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_passbook_receipt_attachments_created_at_epoch_millis_attachment_id` " +
                        "ON `passbook_receipt_attachments` (`created_at_epoch_millis`, `attachment_id`)",
                )
            }
        }

    /**
     * Non-destructive migration from v66 to v67 adding the encrypted `custom_sms_parser_rules`
     * table for user-defined custom SMS financial parser rules (Wave N1054).
     */
    val MIGRATION_66_67: Migration =
        object : Migration(66, 67) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custom_sms_parser_rules` (
                        `rule_id` TEXT NOT NULL,
                        `sender_pattern` TEXT NOT NULL,
                        `sender_match_mode` TEXT NOT NULL,
                        `debit_keywords_json` TEXT NOT NULL,
                        `credit_keywords_json` TEXT NOT NULL,
                        `custom_currency_tokens_json` TEXT NOT NULL,
                        `amount_token_index` INTEGER,
                        `account_kind` TEXT,
                        `enabled` INTEGER NOT NULL DEFAULT 1,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`rule_id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_custom_sms_parser_rules_enabled_updated_at_epoch_millis` " +
                        "ON `custom_sms_parser_rules` (`enabled`, `updated_at_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_custom_sms_parser_rules_sender_match_mode_sender_pattern` " +
                        "ON `custom_sms_parser_rules` (`sender_match_mode`, `sender_pattern`)",
                )
            }
        }

    /**
     * v67 -> v68: Non-destructive idempotent additive migration creating the normalized
     * `passbook_savings_goal_links` table (with `ON DELETE CASCADE` to `passbook_savings_goals`)
     * for SMS account, manual account, and tag rule links, and adding nullable `apr_bps` and
     * `minimum_monthly_payment_paise` columns to `passbook_manual_accounts` for the Debt Payoff
     * Planner while preserving all existing Passbook rows intact.
     */
    val MIGRATION_67_68: Migration =
        object : Migration(67, 68) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `passbook_savings_goal_links` (
                        `link_id` TEXT NOT NULL,
                        `goal_id` TEXT NOT NULL,
                        `link_type` TEXT NOT NULL,
                        `target_id` TEXT NOT NULL,
                        `allocation_cap_paise` INTEGER,
                        `allocation_percent_bps` INTEGER,
                        `created_at_epoch_millis` INTEGER NOT NULL,
                        `updated_at_epoch_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`link_id`),
                        FOREIGN KEY(`goal_id`) REFERENCES `passbook_savings_goals`(`goal_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "`index_passbook_savings_goal_links_goal_id_link_type_target_id` " +
                        "ON `passbook_savings_goal_links` (`goal_id`, `link_type`, `target_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_savings_goal_links_link_type_target_id` " +
                        "ON `passbook_savings_goal_links` (`link_type`, `target_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_passbook_savings_goal_links_updated_at_epoch_millis` " +
                        "ON `passbook_savings_goal_links` (`updated_at_epoch_millis`)",
                )
                val existingManualAccountColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`passbook_manual_accounts`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingManualAccountColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("apr_bps" !in existingManualAccountColumns) {
                    db.execSQL("ALTER TABLE `passbook_manual_accounts` ADD COLUMN `apr_bps` INTEGER")
                }
                if ("minimum_monthly_payment_paise" !in existingManualAccountColumns) {
                    db.execSQL(
                        "ALTER TABLE `passbook_manual_accounts` ADD COLUMN `minimum_monthly_payment_paise` INTEGER",
                    )
                }
            }
        }

    /**
     * v68 -> v69 (Wave N1129): Add `backup_watermark_generations` table storing monotonic
     * per-category mutation counters, seed initial category rows, and install `AFTER INSERT`,
     * `AFTER UPDATE`, and `AFTER DELETE` triggers on every backed-up Room table hashed by
     * `StreamingBackupWatermarkHasher.hashRoomDatasets`.
     */
    val MIGRATION_68_69: Migration =
        object : Migration(68, 69) {
            override fun migrate(db: SupportSQLiteDatabase) {
                BackupWatermarkTriggerSchema.createTableSeedAndInstallTriggers(db)
            }
        }

    /**
     * v69 -> v70 (Wave N1164): Add standalone timestamp ordering indexes `idx_rem_event_time`
     * on `reminders(event_epoch_millis)` and `idx_sched_time` on
     * `scheduled_messages(scheduled_for_epoch_millis)` to eliminate temporary B-tree sorts.
     */
    val MIGRATION_69_70: Migration =
        object : Migration(69, 70) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_event_time` " +
                        "ON `reminders` (`event_epoch_millis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_sched_time` " +
                        "ON `scheduled_messages` (`scheduled_for_epoch_millis`)",
                )
            }
        }

    /**
     * v70 -> v71 (Wave N1176): Non-destructive idempotent index migration replacing the 3
     * single-column Passbook CSV import indexes with composite indexes
     * `imported_statement_batches(imported_at_epoch_millis, batch_id)`,
     * `imported_financial_transactions(batch_id, row_number)`, and
     * `imported_financial_transactions(occurred_at_epoch_millis, id)` so all Passbook CSV
     * query families execute in index order without temporary B-tree sorts while preserving
     * all imported rows intact.
     */
    val MIGRATION_70_71: Migration =
        object : Migration(70, 71) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_imported_statement_batches_imported_at_epoch_millis`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_imported_statement_batches_imported_at_epoch_millis_batch_id` " +
                        "ON `imported_statement_batches` (`imported_at_epoch_millis`, `batch_id`)",
                )
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_imported_financial_transactions_batch_id`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_imported_financial_transactions_batch_id_row_number` " +
                        "ON `imported_financial_transactions` (`batch_id`, `row_number`)",
                )
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_imported_financial_transactions_occurred_at_epoch_millis`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_imported_financial_transactions_occurred_at_epoch_millis_id` " +
                        "ON `imported_financial_transactions` (`occurred_at_epoch_millis`, `id`)",
                )
            }
        }

    /**
     * v71 -> v72 (Wave N1194): Non-destructive idempotent migration adding `has_unread`
     * (`INTEGER NOT NULL DEFAULT 0`, backfilled from `unread_count > 0`) to
     * `inbox_thread_summaries` and replacing `index_inbox_thread_summaries_thread_id` and
     * `index_inbox_thread_summaries_unread_count_timestamp_epoch_ms` with composite
     * sort-matching indexes `(thread_id ASC, timestamp_epoch_ms DESC)` and
     * `(has_unread ASC, timestamp_epoch_ms DESC, thread_key ASC)` so unread summary and
     * repeat-alert status queries execute without temporary B-tree sorts.
     */
    val MIGRATION_71_72: Migration =
        object : Migration(71, 72) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`inbox_thread_summaries`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("has_unread" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `inbox_thread_summaries` " +
                            "ADD COLUMN `has_unread` INTEGER NOT NULL DEFAULT 0",
                    )
                }
                db.execSQL(
                    "UPDATE `inbox_thread_summaries` " +
                        "SET `has_unread` = CASE WHEN `unread_count` > 0 THEN 1 ELSE 0 END",
                )
                db.execSQL("DROP INDEX IF EXISTS `index_inbox_thread_summaries_thread_id`")
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_inbox_thread_summaries_unread_count_timestamp_epoch_ms`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_inbox_thread_summaries_thread_id_timestamp_epoch_ms` " +
                        "ON `inbox_thread_summaries` (`thread_id` ASC, `timestamp_epoch_ms` DESC)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key` " +
                        "ON `inbox_thread_summaries` " +
                        "(`has_unread` ASC, `timestamp_epoch_ms` DESC, `thread_key` ASC)",
                )
            }
        }

    /**
     * v72 -> v73 (Wave N1236): Non-destructive idempotent migration installing backup watermark
     * generation triggers (`AFTER INSERT`, `AFTER UPDATE`, `AFTER DELETE`) on
     * `custom_sms_parser_rules` under `BackupWatermarkCategory.FINANCE` so scheduled backups
     * detect custom SMS parser rule edits without full table scans.
     */
    val MIGRATION_72_73: Migration =
        object : Migration(72, 73) {
            override fun migrate(db: SupportSQLiteDatabase) {
                BackupWatermarkTriggerSchema.seedAndInstallTriggers(db)
            }
        }

    /**
     * v73 -> v74 (Wave N1240): Non-destructive idempotent additive migration adding
     * `reminder_enabled` (`INTEGER NOT NULL DEFAULT 1`) and `reminder_lead_days` (`INTEGER`)
     * columns to `passbook_manual_recurring_templates` and `passbook_recurring_commitments` so
     * recurring renewal reminder opt-in/out and lead-time preferences persist inside SQLCipher.
     */
    val MIGRATION_73_74: Migration =
        object : Migration(73, 74) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addReminderColumnsIfMissing(db, "passbook_manual_recurring_templates")
                addReminderColumnsIfMissing(db, "passbook_recurring_commitments")
            }

            private fun addReminderColumnsIfMissing(
                db: SupportSQLiteDatabase,
                tableName: String,
            ) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("reminder_enabled" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `$tableName` " +
                            "ADD COLUMN `reminder_enabled` INTEGER NOT NULL DEFAULT 1",
                    )
                }
                if ("reminder_lead_days" !in existingColumns) {
                    db.execSQL(
                        "ALTER TABLE `$tableName` " +
                            "ADD COLUMN `reminder_lead_days` INTEGER",
                    )
                }
            }
        }

    /**
     * v74 -> v75 (Wave N1251): Non-destructive idempotent index migration adding covering index
     * `index_message_meta_thread_id_normalized_address` on
     * `message_meta(thread_id, normalized_address)` and replacing
     * `index_pinned_messages_thread_id_pinned_at_epoch_millis` with
     * `index_pinned_messages_thread_id_pinned_at_epoch_millis_message_id` on
     * `pinned_messages(thread_id ASC, pinned_at_epoch_millis DESC, message_id ASC)` so pinned
     * message queries avoid correlated `message_meta` table lookups and temporary B-tree sorts.
     */
    val MIGRATION_74_75: Migration =
        object : Migration(74, 75) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_thread_id_normalized_address` " +
                        "ON `message_meta` (`thread_id`, `normalized_address`)",
                )
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_pinned_messages_thread_id_pinned_at_epoch_millis`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_pinned_messages_thread_id_pinned_at_epoch_millis_message_id` " +
                        "ON `pinned_messages` " +
                        "(`thread_id` ASC, `pinned_at_epoch_millis` DESC, `message_id` ASC)",
                )
            }
        }

    /**
     * v75 -> v76 (Wave N1281): Non-destructive idempotent schema migration adding nullable
     * conversation-binding columns (`source_thread_id`, `normalized_sender_key`, and
     * `conversation_sender`) and supporting indexes (`idx_rem_source_thread`,
     * `idx_rem_norm_sender`) to `reminders` so notification-shade snoozed reminders support
     * query-time vault/block suppression, thread/sender purging, and privacy-aware conversation
     * deep-linking without affecting standalone manual custom reminders.
     */
    val MIGRATION_75_76: Migration =
        object : Migration(75, 76) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = mutableSetOf<String>()
                db.query("PRAGMA table_info(`reminders`)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIndex >= 0) {
                            existingColumns += cursor.getString(nameIndex)
                        }
                    }
                }
                if ("source_thread_id" !in existingColumns) {
                    db.execSQL("ALTER TABLE `reminders` ADD COLUMN `source_thread_id` INTEGER")
                }
                if ("normalized_sender_key" !in existingColumns) {
                    db.execSQL("ALTER TABLE `reminders` ADD COLUMN `normalized_sender_key` TEXT")
                }
                if ("conversation_sender" !in existingColumns) {
                    db.execSQL("ALTER TABLE `reminders` ADD COLUMN `conversation_sender` TEXT")
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_source_thread` ON `reminders` (`source_thread_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_rem_norm_sender` ON `reminders` (`normalized_sender_key`)",
                )
            }
        }

    /**
     * v76 -> v77 (Wave N1287): Non-destructive idempotent index migration adding
     * `idx_rem_matched_txn` on `reminders(matched_transaction_id)`,
     * `idx_rem_pay_linked_txn` on `reminder_payments(linked_transaction_id)`, and
     * `index_financial_transactions_direction_occurredAtEpochMillis` on
     * `financial_transactions(direction ASC, occurredAtEpochMillis DESC)` so
     * `PassbookDao.observeRecentUnlinkedDebitTransactions` executes via index lookups without
     * correlated table scans or temporary B-tree sorting.
     */
    val MIGRATION_76_77: Migration =
        object : Migration(76, 77) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`idx_rem_matched_txn` " +
                        "ON `reminders` (`matched_transaction_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`idx_rem_pay_linked_txn` " +
                        "ON `reminder_payments` (`linked_transaction_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_financial_transactions_direction_occurredAtEpochMillis` " +
                        "ON `financial_transactions` (`direction` ASC, `occurredAtEpochMillis` DESC)",
                )
            }
        }

    /**
     * v77 -> v78 (Wave N1319): Non-destructive idempotent schema migration adding nullable
     * `source_thread_id` and `normalized_sender_key` columns and supporting indexes to
     * `extracted_offers`, and backfilling `normalized_sender_key` for existing rows so
     * `OFFER_NOT_SUPPRESSED_SQL` enforces full parity with `REMINDER_NOT_SUPPRESSED_SQL`
     * across `block_rules`, `vaulted_thread_rule`, and `classification_audit_records`.
     */
    val MIGRATION_77_78: Migration =
        object : Migration(77, 78) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existingColumns = readTableColumns(db, "extracted_offers")
                if ("source_thread_id" !in existingColumns) {
                    db.execSQL("ALTER TABLE `extracted_offers` ADD COLUMN `source_thread_id` INTEGER")
                }
                if ("normalized_sender_key" !in existingColumns) {
                    db.execSQL("ALTER TABLE `extracted_offers` ADD COLUMN `normalized_sender_key` TEXT")
                }
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_source_thread_id` " +
                        "ON `extracted_offers` (`source_thread_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_extracted_offers_normalized_sender_key` " +
                        "ON `extracted_offers` (`normalized_sender_key`)",
                )
                backfillOfferNormalizedSenderKeys(db)
            }
        }

    /**
     * v78 -> v79 (Wave N1395): Non-destructive idempotent schema migration adding covering index
     * `index_message_meta_storage_state_is_read_protocol_provider_message_id` on
     * `message_meta(storage_state, is_read, protocol, provider_message_id)` so full telephony sync
     * unread read-state reconciliation (`VaultTrashDao.getProviderBackedUnreadProviderIds`)
     * satisfies SMS and MMS lookups via covering index seeks without scanning all provider-backed
     * rows or interfering with `(storage_state, protocol)` query plans that do not filter on
     * `is_read`.
     */
    val MIGRATION_78_79: Migration =
        object : Migration(78, 79) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_storage_state_is_read_protocol_provider_message_id` " +
                        "ON `message_meta` (`storage_state`, `is_read`, `protocol`, `provider_message_id`)",
                )
            }
        }

    /**
     * v79 -> v80 (Wave N1425): Non-destructive idempotent schema migration adding composite keyset
     * indexes `index_sms_message_meta_senderAddress_smsId` on `sms_message_meta(senderAddress, smsId)`
     * and `index_message_meta_storage_state_protocol_normalized_address_message_meta_id` on
     * `message_meta(storage_state, protocol, normalized_address, message_meta_id)` so per-key rule
     * rematerialization pagination performs index-ordered seeks without temporary B-tree sorting.
     */
    val MIGRATION_79_80: Migration =
        object : Migration(79, 80) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_sms_message_meta_senderAddress_smsId` " +
                        "ON `sms_message_meta` (`senderAddress`, `smsId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_message_meta_storage_state_protocol_normalized_address_message_meta_id` " +
                        "ON `message_meta` (`storage_state`, `protocol`, `normalized_address`, `message_meta_id`)",
                )
            }
        }

    /**
     * v80 -> v81 (Wave N1440): Non-destructive idempotent schema migration adding composite
     * ordering index `index_extracted_offers_status_expiry_epoch_millis_received_at_epoch_millis`
     * on `extracted_offers(status ASC, expiry_epoch_millis ASC, received_at_epoch_millis DESC)`
     * so all 5 `UNION ALL` branches of `RoomExtractedOfferDao.getVisibleOffersSnapshot` execute
     * index-ordered seeks with zero SQLite temporary B-tree sorts while keeping the legacy
     * `(status, expiry_epoch_millis)` index intact.
     */
    val MIGRATION_80_81: Migration =
        object : Migration(80, 81) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_extracted_offers_status_expiry_epoch_millis_received_at_epoch_millis` " +
                        "ON `extracted_offers` (`status` ASC, `expiry_epoch_millis` ASC, `received_at_epoch_millis` DESC)",
                )
            }
        }

    /**
     * v81 -> v82 (Wave N1459): Non-destructive idempotent schema migration adding
     * `ask_before_sending INTEGER NOT NULL DEFAULT 0` to `scheduled_messages` so users can
     * opt into holding due scheduled SMS/MMS in `AWAITING_CONFIRMATION` with confirmation
     * notification actions while preserving automatic dispatch for all existing rows.
     */
    val MIGRATION_81_82: Migration =
        object : Migration(81, 82) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val columns = readTableColumns(db, "scheduled_messages")
                if ("ask_before_sending" !in columns) {
                    db.execSQL(
                        "ALTER TABLE `scheduled_messages` ADD COLUMN `ask_before_sending` INTEGER NOT NULL DEFAULT 0",
                    )
                }
            }
        }

    private fun readTableColumns(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val columns = mutableSetOf<String>()
        db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext() && nameIndex >= 0) {
                columns += cursor.getString(nameIndex)
            }
        }
        return columns
    }

    private fun backfillOfferNormalizedSenderKeys(db: SupportSQLiteDatabase) {
        val backfillPairs = mutableListOf<Pair<String, String>>()
        db
            .query(
                "SELECT `offer_id`, `sender_address` FROM `extracted_offers` " +
                    "WHERE `normalized_sender_key` IS NULL AND `sender_address` IS NOT NULL",
            ).use { cursor ->
                val idIdx = cursor.getColumnIndex("offer_id")
                val senderIdx = cursor.getColumnIndex("sender_address")
                while (cursor.moveToNext() && idIdx >= 0 && senderIdx >= 0) {
                    val offerId = cursor.getString(idIdx)
                    val normalized = ExtractedOfferEntity.normalizeSenderKey(cursor.getString(senderIdx))
                    if (offerId != null && normalized != null) {
                        backfillPairs += offerId to normalized
                    }
                }
            }
        for ((offerId, normalizedSenderKey) in backfillPairs) {
            db.execSQL(
                "UPDATE `extracted_offers` SET `normalized_sender_key` = ? WHERE `offer_id` = ?",
                arrayOf<Any>(normalizedSenderKey, offerId),
            )
        }
    }

    val allMigrations: Array<Migration> =
        arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30,
            MIGRATION_30_31,
            MIGRATION_31_32,
            MIGRATION_32_33,
            MIGRATION_33_34,
            MIGRATION_34_35,
            MIGRATION_35_36,
            MIGRATION_36_37,
            MIGRATION_37_38,
            MIGRATION_38_39,
            MIGRATION_39_40,
            MIGRATION_40_41,
            MIGRATION_41_42,
            MIGRATION_42_43,
            MIGRATION_43_44,
            MIGRATION_44_45,
            MIGRATION_45_46,
            MIGRATION_46_47,
            MIGRATION_47_48,
            MIGRATION_48_49,
            MIGRATION_49_50,
            MIGRATION_50_51,
            MIGRATION_51_52,
            MIGRATION_52_53,
            MIGRATION_53_54,
            MIGRATION_54_55,
            MIGRATION_55_56,
            MIGRATION_56_57,
            MIGRATION_57_58,
            MIGRATION_58_59,
            MIGRATION_59_60,
            MIGRATION_60_61,
            MIGRATION_61_62,
            MIGRATION_62_63,
            MIGRATION_63_64,
            MIGRATION_64_65,
            MIGRATION_65_66,
            MIGRATION_66_67,
            MIGRATION_67_68,
            MIGRATION_68_69,
            MIGRATION_69_70,
            MIGRATION_70_71,
            MIGRATION_71_72,
            MIGRATION_72_73,
            MIGRATION_73_74,
            MIGRATION_74_75,
            MIGRATION_75_76,
            MIGRATION_76_77,
            MIGRATION_77_78,
            MIGRATION_78_79,
            MIGRATION_79_80,
            MIGRATION_80_81,
            MIGRATION_81_82,
        )
}

@Database(
    entities = [
        AppMetadataEntity::class,
        ScopedMoveRuleEntity::class,
        SingleMessageOverrideEntity::class,
        ClassificationAuditEntity::class,
        SmsMessageMetaEntity::class,
        FinancialAccountEntity::class,
        FinancialTransactionEntity::class,
        UserTransactionOverrideEntity::class,
        SmartReminderEntity::class,
        MessageMetaEntity::class,
        ArchivedSmsEnvelopeEntity::class,
        ArchivedMmsPduEntity::class,
        ArchivedMmsAddrEntity::class,
        ArchivedMmsPartEntity::class,
        SuppressionTombstoneEntity::class,
        VaultedThreadEntity::class,
        MessageSearchFtsEntity::class,
        ReminderEntity::class,
        ReminderScheduleEntity::class,
        ReminderPaymentEntity::class,
        ScheduledMessageEntity::class,
        ScheduledMessagePartEntity::class,
        ScheduledMessageAttachmentEntity::class,
        ScheduledMessageRecipientEntity::class,
        BlockRuleEntity::class,
        CustomFolderEntity::class,
        RecentSearchQueryEntity::class,
        StarredMessageEntity::class,
        ThreadTriageStateEntity::class,
        InboxThreadSummaryEntity::class,
        ExtractedOfferEntity::class,
        PassbookCategoryOverrideEntity::class,
        PassbookMonthlyBudgetEntity::class,
        PassbookRecurringCommitmentEntity::class,
        PassbookManualRecurringTemplateEntity::class,
        PassbookManualRecurringOccurrenceEntity::class,
        PassbookSavingsGoalEntity::class,
        PassbookSavingsGoalContributionEntity::class,
        PassbookSavingsGoalLinkEntity::class,
        PassbookIouEntryEntity::class,
        PassbookIouSettlementLinkEntity::class,
        PassbookManualAccountEntity::class,
        PassbookNetWorthSnapshotEntity::class,
        ImportedStatementBatchEntity::class,
        ImportedFinancialTransactionEntity::class,
        PassbookReceiptAttachmentEntity::class,
        KeywordSortingRuleEntity::class,
        TrustedSenderEntity::class,
        ConversationNotificationPreferenceEntity::class,
        PinnedMessageEntity::class,
        ThreadAutoDeleteEntity::class,
        Trai1909ReportEntity::class,
        CustomSmsParserRuleEntity::class,
        BackupWatermarkGenerationEntity::class,
    ],
    version = 82,
    exportSchema = true,
)
@TypeConverters(PassbookTypeConverters::class, DatabaseTypeConverters::class)
@Suppress("TooManyFunctions")
abstract class PrivateSmsDatabase : RoomDatabase() {
    internal abstract fun roomAppMetadataDao(): RoomAppMetadataDao

    private val wrappedAppMetadataDao: AppMetadataDao by lazy(LazyThreadSafetyMode.PUBLICATION) {
        DeduplicatingAppMetadataDao(roomAppMetadataDao())
    }

    open fun appMetadataDao(): AppMetadataDao = wrappedAppMetadataDao

    internal abstract fun roomScopedMoveRuleDao(): RoomScopedMoveRuleDao

    open fun scopedMoveRuleDao(): ScopedMoveRuleDao = roomScopedMoveRuleDao()

    abstract fun singleMessageOverrideDao(): SingleMessageOverrideDao

    abstract fun classificationAuditDao(): ClassificationAuditDao

    internal abstract fun roomPassbookDao(): RoomPassbookDao

    open fun passbookDao(): PassbookDao = roomPassbookDao()

    abstract fun vaultTrashDao(): VaultTrashDao

    abstract fun reminderDao(): ReminderDao

    abstract fun reminderScheduleDao(): ReminderScheduleDao

    abstract fun scheduledMessageLedgerDao(): ScheduledMessageLedgerDao

    internal abstract fun roomBlockRuleDao(): RoomBlockRuleDao

    open fun blockRuleDao(): BlockRuleDao = roomBlockRuleDao()

    abstract fun customFolderDao(): CustomFolderDao

    abstract fun recentSearchQueryDao(): RecentSearchQueryDao

    abstract fun starredMessageDao(): StarredMessageDao

    abstract fun threadTriageStateDao(): ThreadTriageStateDao

    internal abstract fun roomInboxThreadSummaryDao(): RoomInboxThreadSummaryDao

    open fun inboxThreadSummaryDao(): InboxThreadSummaryDao = roomInboxThreadSummaryDao()

    internal abstract fun roomExtractedOfferDao(): RoomExtractedOfferDao

    open fun extractedOfferDao(): ExtractedOfferDao = roomExtractedOfferDao()

    abstract fun boundedMessageQueryDao(): BoundedMessageQueryDao

    abstract fun passbookCategoryOverrideDao(): PassbookCategoryOverrideDao

    internal abstract fun roomPassbookMonthlyBudgetDao(): RoomPassbookMonthlyBudgetDao

    open fun passbookMonthlyBudgetDao(): PassbookMonthlyBudgetDao = roomPassbookMonthlyBudgetDao()

    internal abstract fun roomPassbookRecurringCommitmentDao(): RoomPassbookRecurringCommitmentDao

    open fun passbookRecurringCommitmentDao(): PassbookRecurringCommitmentDao = roomPassbookRecurringCommitmentDao()

    internal abstract fun roomPassbookManualRecurringTemplateDao(): RoomPassbookManualRecurringTemplateDao

    open fun passbookManualRecurringTemplateDao(): PassbookManualRecurringTemplateDao = roomPassbookManualRecurringTemplateDao()

    internal abstract fun roomPassbookSavingsGoalDao(): RoomPassbookSavingsGoalDao

    open fun passbookSavingsGoalDao(): PassbookSavingsGoalDao = roomPassbookSavingsGoalDao()

    internal abstract fun roomPassbookIouDao(): RoomPassbookIouDao

    open fun passbookIouDao(): PassbookIouDao = roomPassbookIouDao()

    internal abstract fun roomPassbookNetWorthDao(): RoomPassbookNetWorthDao

    open fun passbookNetWorthDao(): PassbookNetWorthDao = roomPassbookNetWorthDao()

    internal abstract fun roomPassbookCsvImportDao(): RoomPassbookCsvImportDao

    open fun passbookCsvImportDao(): PassbookCsvImportDao = roomPassbookCsvImportDao()

    internal abstract fun roomPassbookReceiptAttachmentDao(): RoomPassbookReceiptAttachmentDao

    open fun passbookReceiptAttachmentDao(): PassbookReceiptAttachmentDao = roomPassbookReceiptAttachmentDao()

    abstract fun keywordSortingRuleDao(): KeywordSortingRuleDao

    internal abstract fun roomTrustedSenderDao(): RoomTrustedSenderDao

    open fun trustedSenderDao(): TrustedSenderDao = roomTrustedSenderDao()

    abstract fun conversationNotificationPreferenceDao(): ConversationNotificationPreferenceDao

    abstract fun pinnedMessageDao(): PinnedMessageDao

    abstract fun threadAutoDeleteDao(): ThreadAutoDeleteDao

    internal abstract fun roomTrai1909ReportDao(): RoomTrai1909ReportDao

    open fun trai1909ReportDao(): Trai1909ReportDao = roomTrai1909ReportDao()

    abstract fun customSmsParserRuleDao(): CustomSmsParserRuleDao

    abstract fun backupWatermarkGenerationDao(): BackupWatermarkGenerationDao

    override fun init(configuration: DatabaseConfiguration) {
        val callbacks = configuration.callbacks
        if (callbacks is MutableList<*> && callbacks.none { it is BackupWatermarkTriggerCallback }) {
            @Suppress("UNCHECKED_CAST")
            (callbacks as MutableList<Callback>).add(BackupWatermarkTriggerCallback())
        }
        super.init(configuration)
    }

    companion object {
        const val DATABASE_NAME = DatabaseMigrations.DATABASE_NAME
        val MIGRATION_1_2: Migration = DatabaseMigrations.MIGRATION_1_2

        fun buildInMemoryForTest(context: Context): PrivateSmsDatabase =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(BackupWatermarkTriggerCallback())
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    private fun isRobolectricRuntime(): Boolean = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    @Provides
    @Singleton
    fun provideDatabaseRecoveryController(impl: DefaultDatabaseRecoveryController): DatabaseRecoveryController = impl

    @Provides
    @Singleton
    fun provideSqlCipherRekeyCoordinator(
        keyProvider: DatabaseKeyProvider,
        databaseProvider: Provider<PrivateSmsDatabase>,
        recoveryController: DatabaseRecoveryController,
    ): SqlCipherRekeyCoordinator =
        SqlCipherRekeyCoordinator(
            keyProvider = keyProvider,
            rekeyExecutor = RoomSqlCipherRekeyExecutor { databaseProvider.get() },
            recoveryController = recoveryController,
        )

    @Provides
    @Singleton
    fun providePrivateSmsDatabase(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
        recoveryController: DatabaseRecoveryController,
    ): PrivateSmsDatabase {
        check(!context.isDeviceProtectedStorage) {
            "privatesms_encrypted.db MUST reside strictly inside credential-encrypted storage."
        }
        val userManager = context.getSystemService(UserManager::class.java)
        check(userManager == null || userManager.isUserUnlocked) {
            "Refusing to open credential-encrypted SQLCipher database before user unlock (Direct Boot)."
        }
        require(!keyProvider.policy.userAuthenticationRequired) {
            "Refusing to open SQLCipher database with an authentication-bound master key."
        }
        if (isRobolectricRuntime()) {
            recoveryController.recordHealthyOpen()
            return Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(BackupWatermarkTriggerCallback())
                .build()
        }
        return openOrRecoverPrivateSmsDatabase(
            context = context,
            keyProvider = keyProvider,
            recoveryController = recoveryController,
            openHooks =
                DatabaseOpenHooks(
                    encryptedDatabaseBuilder = { rawKeyBytes ->
                        System.loadLibrary("sqlcipher")
                        val sqlCipherFactory = SupportOpenHelperFactory(rawKeyBytes)
                        Room
                            .databaseBuilder(
                                context,
                                PrivateSmsDatabase::class.java,
                                DatabaseMigrations.DATABASE_NAME,
                            ).openHelperFactory(sqlCipherFactory)
                            .addCallback(BackupWatermarkTriggerCallback())
                            .addMigrations(*DatabaseMigrations.allMigrations)
                            .build()
                    },
                    fallbackInMemoryBuilder = {
                        Room
                            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                            .addCallback(BackupWatermarkTriggerCallback())
                            .build()
                    },
                    canOpenDatabaseWithKey = { candidateKey ->
                        canOpenSqlCipherDatabaseWithKey(
                            dbFile = context.getDatabasePath(DatabaseMigrations.DATABASE_NAME),
                            candidateKey = candidateKey,
                        )
                    },
                ),
        )
    }

    internal data class DatabaseOpenHooks(
        val encryptedDatabaseBuilder: (ByteArray) -> PrivateSmsDatabase,
        val fallbackInMemoryBuilder: () -> PrivateSmsDatabase,
        val canOpenDatabaseWithKey: (ByteArray) -> Boolean = { false },
    )

    internal fun openOrRecoverPrivateSmsDatabase(
        context: Context,
        keyProvider: DatabaseKeyProvider,
        recoveryController: DatabaseRecoveryController,
        openHooks: DatabaseOpenHooks,
    ): PrivateSmsDatabase {
        if (keyProvider.hasStagedDatabaseKey()) {
            val dbFile: File = context.getDatabasePath(DatabaseMigrations.DATABASE_NAME)
            if (!dbFile.exists()) {
                keyProvider.discardStagedDatabaseKey()
            } else {
                val rekeyCoordinator =
                    SqlCipherRekeyCoordinator(
                        keyProvider = keyProvider,
                        rekeyExecutor = SqlCipherRekeyExecutor {},
                        recoveryController = recoveryController,
                    )
                val recoveryResult =
                    rekeyCoordinator.recoverOrphanedStagingEnvelopeIfNeeded(openHooks.canOpenDatabaseWithKey)
                if (recoveryResult is StagingRecoveryResult.Unrecoverable) {
                    val existingDbPreserved = dbFile.exists()
                    recoveryController.recordKeyUnwrapFailure(
                        reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
                        existingDatabasePreserved = existingDbPreserved,
                        preservedDatabasePath = dbFile.absolutePath.takeIf { existingDbPreserved },
                        message = recoveryResult.message,
                    )
                    return openHooks.fallbackInMemoryBuilder()
                }
            }
        }
        return when (val keyResult = keyProvider.tryGetOrCreateDatabaseKey()) {
            is DatabaseKeyResult.Success -> {
                recoveryController.recordHealthyOpen()
                openHooks.encryptedDatabaseBuilder(keyResult.keyBytes)
            }
            is DatabaseKeyResult.Failure -> {
                val dbFile: File = context.getDatabasePath(DatabaseMigrations.DATABASE_NAME)
                val existingDbPreserved = dbFile.exists()
                recoveryController.recordKeyUnwrapFailure(
                    reason = keyResult.reason,
                    existingDatabasePreserved = existingDbPreserved,
                    preservedDatabasePath = dbFile.absolutePath.takeIf { existingDbPreserved },
                    message = keyResult.message,
                )
                openHooks.fallbackInMemoryBuilder()
            }
        }
    }

    private fun canOpenSqlCipherDatabaseWithKey(
        dbFile: File,
        candidateKey: ByteArray,
    ): Boolean {
        if (!dbFile.exists()) return false
        val keyCopy = candidateKey.copyOf()
        return try {
            System.loadLibrary("sqlcipher")
            val db =
                SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    keyCopy,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                    null,
                    null,
                )
            try {
                db.query("SELECT count(*) FROM sqlite_master").use { cursor ->
                    cursor.moveToFirst()
                }
                true
            } finally {
                db.close()
            }
        } catch (_: Throwable) {
            false
        } finally {
            SecretMemory.zeroize(keyCopy)
        }
    }

    @Provides
    fun provideAppMetadataDao(database: PrivateSmsDatabase): AppMetadataDao = database.appMetadataDao()

    @Provides
    fun provideReminderDao(database: PrivateSmsDatabase): ReminderDao = database.reminderDao()

    @Provides
    fun provideReminderScheduleDao(database: PrivateSmsDatabase): ReminderScheduleDao = database.reminderScheduleDao()

    @Provides
    fun provideScheduledMessageLedgerDao(database: PrivateSmsDatabase): ScheduledMessageLedgerDao = database.scheduledMessageLedgerDao()

    @Provides
    fun provideScopedMoveRuleDao(database: PrivateSmsDatabase): ScopedMoveRuleDao = database.scopedMoveRuleDao()

    @Provides
    fun provideVaultTrashDao(database: PrivateSmsDatabase): VaultTrashDao = database.vaultTrashDao()

    @Provides
    fun provideSingleMessageOverrideDao(database: PrivateSmsDatabase): SingleMessageOverrideDao = database.singleMessageOverrideDao()

    @Provides
    fun provideClassificationAuditDao(database: PrivateSmsDatabase): ClassificationAuditDao = database.classificationAuditDao()

    @Provides
    fun providePassbookDao(database: PrivateSmsDatabase): PassbookDao = database.passbookDao()

    @Provides
    fun provideBlockRuleDao(database: PrivateSmsDatabase): BlockRuleDao = database.blockRuleDao()

    @Provides
    fun provideCustomFolderDao(database: PrivateSmsDatabase): CustomFolderDao = database.customFolderDao()

    @Provides
    fun provideRecentSearchQueryDao(database: PrivateSmsDatabase): RecentSearchQueryDao = database.recentSearchQueryDao()

    @Provides
    fun provideStarredMessageDao(database: PrivateSmsDatabase): StarredMessageDao = database.starredMessageDao()

    @Provides
    fun provideThreadTriageStateDao(database: PrivateSmsDatabase): ThreadTriageStateDao = database.threadTriageStateDao()

    @Provides
    fun provideInboxThreadSummaryDao(database: PrivateSmsDatabase): InboxThreadSummaryDao = database.inboxThreadSummaryDao()

    @Provides
    fun provideExtractedOfferDao(database: PrivateSmsDatabase): ExtractedOfferDao = database.extractedOfferDao()

    @Provides
    fun provideBoundedMessageQueryDao(database: PrivateSmsDatabase): BoundedMessageQueryDao = database.boundedMessageQueryDao()

    @Provides
    fun providePassbookCategoryOverrideDao(database: PrivateSmsDatabase): PassbookCategoryOverrideDao =
        database.passbookCategoryOverrideDao()

    @Provides
    fun providePassbookMonthlyBudgetDao(database: PrivateSmsDatabase): PassbookMonthlyBudgetDao = database.passbookMonthlyBudgetDao()

    @Provides
    fun providePassbookRecurringCommitmentDao(database: PrivateSmsDatabase): PassbookRecurringCommitmentDao =
        database.passbookRecurringCommitmentDao()

    @Provides
    fun providePassbookManualRecurringTemplateDao(database: PrivateSmsDatabase): PassbookManualRecurringTemplateDao =
        database.passbookManualRecurringTemplateDao()

    @Provides
    fun providePassbookSavingsGoalDao(database: PrivateSmsDatabase): PassbookSavingsGoalDao = database.passbookSavingsGoalDao()

    @Provides
    fun providePassbookIouDao(database: PrivateSmsDatabase): PassbookIouDao = database.passbookIouDao()

    @Provides
    fun providePassbookNetWorthDao(database: PrivateSmsDatabase): PassbookNetWorthDao = database.passbookNetWorthDao()

    @Provides
    fun providePassbookCsvImportDao(database: PrivateSmsDatabase): PassbookCsvImportDao = database.passbookCsvImportDao()

    @Provides
    fun providePassbookReceiptAttachmentDao(database: PrivateSmsDatabase): PassbookReceiptAttachmentDao =
        database.passbookReceiptAttachmentDao()

    @Provides
    fun provideKeywordSortingRuleDao(database: PrivateSmsDatabase): KeywordSortingRuleDao = database.keywordSortingRuleDao()

    @Provides
    fun provideTrustedSenderDao(database: PrivateSmsDatabase): TrustedSenderDao = database.trustedSenderDao()

    @Provides
    fun provideConversationNotificationPreferenceDao(database: PrivateSmsDatabase): ConversationNotificationPreferenceDao =
        database.conversationNotificationPreferenceDao()

    @Provides
    fun providePinnedMessageDao(database: PrivateSmsDatabase): PinnedMessageDao = database.pinnedMessageDao()

    @Provides
    fun provideThreadAutoDeleteDao(database: PrivateSmsDatabase): ThreadAutoDeleteDao = database.threadAutoDeleteDao()

    @Provides
    fun provideTrai1909ReportDao(database: PrivateSmsDatabase): Trai1909ReportDao = database.trai1909ReportDao()

    @Provides
    fun provideCustomSmsParserRuleDao(database: PrivateSmsDatabase): CustomSmsParserRuleDao = database.customSmsParserRuleDao()

    @Provides
    fun provideBackupWatermarkGenerationDao(database: PrivateSmsDatabase): BackupWatermarkGenerationDao =
        database.backupWatermarkGenerationDao()

    @Provides
    @Singleton
    fun provideMessageEnrichmentPipeline(
        classificationAuditDao: ClassificationAuditDao,
        extractedOfferDao: ExtractedOfferDao,
        passbookRepository: OfflinePassbookRepository,
        scamDetector: DeterministicScamDetector,
        otpExtractor: DeterministicOtpExtractor,
    ): MessageEnrichmentPipeline =
        MessageEnrichmentPipeline(
            classificationAuditDao = classificationAuditDao,
            extractedOfferDao = extractedOfferDao,
            passbookRepository = passbookRepository,
            scamDetector = scamDetector,
            otpExtractor = otpExtractor,
        )

    @Provides
    @Singleton
    @Suppress("LongParameterList")
    fun provideScopedInboxRepository(
        database: PrivateSmsDatabase,
        diagnosticLogger: DiagnosticLogger,
        passbookLedgerEngine: com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine,
        passbookRepository: OfflinePassbookRepository,
        enrichmentPipeline: MessageEnrichmentPipeline,
        reminderPurger: java.util.Optional<SourceMessageReminderPurger>,
    ): ScopedInboxRepository =
        ScopedInboxRepository(
            database = database,
            diagnosticLogger = diagnosticLogger,
            passbookLedgerEngine = passbookLedgerEngine,
            passbookRepository = passbookRepository,
            enrichmentPipeline = enrichmentPipeline,
            purgeRemindersForSourceMessageIds =
                reminderPurger.orElse(null)?.let { purger ->
                    { sourceMessageIds, nowEpochMillis ->
                        purger.purgeRemindersForSourceMessageIds(sourceMessageIds, nowEpochMillis)
                    }
                },
        )
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ScopedInboxOptionalBindingsModule {
    @dagger.BindsOptionalOf
    abstract fun bindOptionalSourceMessageReminderPurger(): SourceMessageReminderPurger
}
