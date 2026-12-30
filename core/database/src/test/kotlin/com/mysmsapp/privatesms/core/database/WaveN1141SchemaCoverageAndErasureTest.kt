package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.reflect.KClass

class WaveN1141SchemaCoverageAndErasureTest {
    private sealed interface EntityBackupClassification {
        data class BackedUp(
            val backupRecordDescription: String,
        ) : EntityBackupClassification

        data class ExplicitlyExcluded(
            val rationale: String,
        ) : EntityBackupClassification
    }

    @Test
    fun allPrivateSmsDatabaseEntities_areExplicitlyClassifiedForBackupCoverage() {
        val declaredEntities = loadDeclaredDatabaseEntitiesFromSource()
        assertTrue(
            "Expected at least 53 Room entities in PrivateSmsDatabase, found ${declaredEntities.size}",
            declaredEntities.size >= 53,
        )

        val missingFromRegistry = declaredEntities - ENTITY_BACKUP_CLASSIFICATION_REGISTRY.keys
        val staleInRegistry = ENTITY_BACKUP_CLASSIFICATION_REGISTRY.keys - declaredEntities

        assertEquals(
            "New Room @Entity classes must be classified in ENTITY_BACKUP_CLASSIFICATION_REGISTRY " +
                "(wire backup support or document explicit exclusion rationale): $missingFromRegistry",
            emptySet<KClass<*>>(),
            missingFromRegistry,
        )
        assertEquals(
            "Stale @Entity classes removed from PrivateSmsDatabase must be cleaned up from registry: $staleInRegistry",
            emptySet<KClass<*>>(),
            staleInRegistry,
        )

        val exportedSchemaTableCount = loadLatestExportedSchemaTableCount()
        assertEquals(
            "Exported Room schema JSON entity count must match @Database(entities = [...]) count",
            declaredEntities.size,
            exportedSchemaTableCount,
        )

        for ((entityClass, classification) in ENTITY_BACKUP_CLASSIFICATION_REGISTRY) {
            when (classification) {
                is EntityBackupClassification.BackedUp ->
                    assertTrue(
                        "BackedUp entry for ${entityClass.simpleName} must describe its backup record",
                        classification.backupRecordDescription.isNotBlank(),
                    )
                is EntityBackupClassification.ExplicitlyExcluded ->
                    assertTrue(
                        "ExplicitlyExcluded entry for ${entityClass.simpleName} must provide a rationale",
                        classification.rationale.isNotBlank(),
                    )
            }
        }

        assertTrue(
            "CustomSmsParserRuleEntity must be classified as BackedUp",
            ENTITY_BACKUP_CLASSIFICATION_REGISTRY[CustomSmsParserRuleEntity::class] is EntityBackupClassification.BackedUp,
        )
    }

    private fun loadDeclaredDatabaseEntitiesFromSource(): Set<KClass<*>> {
        val dbSource =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/core/database/PrivateSmsDatabase.kt"),
                File("core/database/src/main/kotlin/com/mysmsapp/privatesms/core/database/PrivateSmsDatabase.kt"),
            ).firstOrNull { it.isFile }
                ?: error("Could not locate PrivateSmsDatabase.kt from working directory ${File(".").absolutePath}")
        val content = dbSource.readText()
        val entitiesBlock =
            Regex("""@Database\s*\(\s*entities\s*=\s*\[(.*?)]""", setOf(RegexOption.DOT_MATCHES_ALL))
                .find(content)
                ?.groupValues
                ?.get(1)
                ?: error("Could not parse @Database(entities = [...]) block in ${dbSource.path}")
        val classNames =
            Regex("""([A-Za-z0-9_]+)::class""")
                .findAll(entitiesBlock)
                .map { it.groupValues[1] }
                .toList()
        assertTrue("Expected non-empty @Database entities list", classNames.isNotEmpty())
        return classNames
            .map { simpleName ->
                Class.forName("com.mysmsapp.privatesms.core.database.$simpleName").kotlin
            }.toSet()
    }

    private fun loadLatestExportedSchemaTableCount(): Int {
        val schemasDir =
            listOf(
                File("schemas/com.mysmsapp.privatesms.core.database.PrivateSmsDatabase"),
                File("core/database/schemas/com.mysmsapp.privatesms.core.database.PrivateSmsDatabase"),
            ).firstOrNull { it.isDirectory }
                ?: error("Could not locate Room schemas directory from ${File(".").absolutePath}")
        val latestSchemaFile =
            schemasDir
                .listFiles()
                ?.filter { it.isFile && it.extension == "json" }
                ?.maxByOrNull { it.nameWithoutExtension.toIntOrNull() ?: -1 }
                ?: error("No exported Room schema JSON found in ${schemasDir.path}")
        val schemaJson = latestSchemaFile.readText()
        return Regex(""""tableName"\s*:\s*"[^"]+"""").findAll(schemaJson).count()
    }

    @Test
    fun notifyAllAppDataErased_clearsPassbookLedgerEngineRegisteredViaCustomSmsParserRuleRepository() {
        val engine = PassbookLedgerEngine()
        val repository =
            CustomSmsParserRuleRepository(
                dao = NoOpCustomSmsParserRuleDao(),
                ledgerEngine = engine,
                scopedInboxRepository = null,
            )
        // Keep repository strongly referenced for the duration of the test.
        assertFalse(repository.toString().isBlank())

        engine.setCustomSmsRules(
            listOf(
                CustomSmsParserRule(
                    ruleId = "rule-erase-1",
                    senderPattern = "COOPBK",
                    senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                    debitKeywords = listOf("withdrawn"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                    createdAtEpochMillis = 1_770_000_000_000L,
                    updatedAtEpochMillis = 1_770_000_000_000L,
                ),
            ),
        )
        val sms =
            PassbookSmsRecord(
                smsId = "sms:901",
                senderAddress = "AX-COOPBK-S",
                body = "Your Co-op A/c XX4321 had INR 1,250.00 withdrawn at Local Store.",
                timestampEpochMillis = 1_770_000_000_000L,
            )
        val beforeErase =
            engine.processCorpus(
                messages = listOf(sms),
                referenceTimeEpochMillis = sms.timestampEpochMillis,
            )
        assertEquals(1, beforeErase.allTransactions.size)
        assertTrue(engine.hasActiveCustomSmsRules())
        assertTrue(extractionCacheSize(engine) > 0)

        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        assertFalse(engine.hasActiveCustomSmsRules())
        assertEquals(0, extractionCacheSize(engine))
    }

    private fun extractionCacheSize(engine: PassbookLedgerEngine): Int {
        val field = PassbookLedgerEngine::class.java.getDeclaredField("extractionCache")
        field.isAccessible = true
        val cache = field.get(engine) as Map<*, *>
        return cache.size
    }

    private class NoOpCustomSmsParserRuleDao : CustomSmsParserRuleDao {
        override fun observeAll(): Flow<List<CustomSmsParserRuleEntity>> = flowOf(emptyList())

        override suspend fun getAllSnapshot(): List<CustomSmsParserRuleEntity> = emptyList()

        override suspend fun getEnabledSnapshot(): List<CustomSmsParserRuleEntity> = emptyList()

        override suspend fun getById(ruleId: String): CustomSmsParserRuleEntity? = null

        override suspend fun getByIds(ruleIds: List<String>): List<CustomSmsParserRuleEntity> = emptyList()

        override suspend fun upsert(entity: CustomSmsParserRuleEntity) = Unit

        override suspend fun upsertAll(entities: List<CustomSmsParserRuleEntity>) = Unit

        override suspend fun setEnabled(
            ruleId: String,
            enabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int = 0

        override suspend fun deleteById(ruleId: String): Int = 0
    }

    private companion object {
        val ENTITY_BACKUP_CLASSIFICATION_REGISTRY: Map<KClass<*>, EntityBackupClassification> =
            linkedMapOf(
                AppMetadataEntity::class to
                    EntityBackupClassification.BackedUp("header settings, Passbook metadata, and thread customizations"),
                ScopedMoveRuleEntity::class to
                    EntityBackupClassification.BackedUp("rule / scoped_sender_rule"),
                SingleMessageOverrideEntity::class to
                    EntityBackupClassification.BackedUp("single_message_override"),
                ClassificationAuditEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Derived classification audit log regenerated locally from messages and rules",
                    ),
                SmsMessageMetaEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Derived local TelephonyProvider SMS cache; SMS content is backed up directly from TelephonyProvider",
                    ),
                FinancialAccountEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Derived Passbook account balances rebuilt from SMS corpus; nicknames and hidden flags are backed up separately",
                    ),
                FinancialTransactionEntity::class to
                    EntityBackupClassification.BackedUp("finance"),
                UserTransactionOverrideEntity::class to
                    EntityBackupClassification.BackedUp("passbook_transaction_override"),
                SmartReminderEntity::class to
                    EntityBackupClassification.BackedUp("passbook_smart_reminder"),
                MessageMetaEntity::class to
                    EntityBackupClassification.BackedUp("vault_trash_sms / vault_trash_mms metadata"),
                ArchivedSmsEnvelopeEntity::class to
                    EntityBackupClassification.BackedUp("vault_trash_sms"),
                ArchivedMmsPduEntity::class to
                    EntityBackupClassification.BackedUp("vault_trash_mms"),
                ArchivedMmsAddrEntity::class to
                    EntityBackupClassification.BackedUp("vault_trash_mms addresses"),
                ArchivedMmsPartEntity::class to
                    EntityBackupClassification.BackedUp("vault_trash_mms parts and sidecar blobs"),
                SuppressionTombstoneEntity::class to
                    EntityBackupClassification.BackedUp("suppression_tombstone"),
                VaultedThreadEntity::class to
                    EntityBackupClassification.BackedUp("vaulted_thread"),
                MessageSearchFtsEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Derived FTS4 full-text search index rebuilt locally from visible inbox messages",
                    ),
                ReminderEntity::class to
                    EntityBackupClassification.BackedUp("reminder"),
                ReminderScheduleEntity::class to
                    EntityBackupClassification.BackedUp("reminder schedule metadata"),
                ReminderPaymentEntity::class to
                    EntityBackupClassification.BackedUp("reminder payment history"),
                ScheduledMessageEntity::class to
                    EntityBackupClassification.BackedUp("pending_scheduled_sms"),
                ScheduledMessagePartEntity::class to
                    EntityBackupClassification.BackedUp("pending_scheduled_sms parts"),
                ScheduledMessageAttachmentEntity::class to
                    EntityBackupClassification.BackedUp("pending_scheduled_sms attachments"),
                ScheduledMessageRecipientEntity::class to
                    EntityBackupClassification.BackedUp("pending_scheduled_sms recipients"),
                BlockRuleEntity::class to
                    EntityBackupClassification.BackedUp("block_rule"),
                CustomFolderEntity::class to
                    EntityBackupClassification.BackedUp("custom_folder"),
                RecentSearchQueryEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Ephemeral local search query history intentionally excluded from backups for privacy",
                    ),
                StarredMessageEntity::class to
                    EntityBackupClassification.BackedUp("starred_message"),
                ThreadTriageStateEntity::class to
                    EntityBackupClassification.BackedUp("thread_triage_state"),
                InboxThreadSummaryEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Derived inbox thread summary projection rebuilt locally from TelephonyProvider and metadata",
                    ),
                ExtractedOfferEntity::class to
                    EntityBackupClassification.BackedUp("saved_offer_bookmark for bookmarked offers; unbookmarked rows are derived"),
                PassbookCategoryOverrideEntity::class to
                    EntityBackupClassification.BackedUp("passbook_category_override"),
                PassbookMonthlyBudgetEntity::class to
                    EntityBackupClassification.BackedUp("passbook_monthly_budget"),
                PassbookRecurringCommitmentEntity::class to
                    EntityBackupClassification.BackedUp("passbook_recurring_commitment"),
                PassbookManualRecurringTemplateEntity::class to
                    EntityBackupClassification.BackedUp("passbook_manual_recurring_template"),
                PassbookManualRecurringOccurrenceEntity::class to
                    EntityBackupClassification.BackedUp("passbook_manual_recurring_occurrence"),
                PassbookSavingsGoalEntity::class to
                    EntityBackupClassification.BackedUp("passbook_savings_goal"),
                PassbookSavingsGoalContributionEntity::class to
                    EntityBackupClassification.BackedUp("passbook_savings_goal_contribution"),
                PassbookSavingsGoalLinkEntity::class to
                    EntityBackupClassification.BackedUp("passbook_savings_goal links"),
                PassbookIouEntryEntity::class to
                    EntityBackupClassification.BackedUp("passbook_iou_entry"),
                PassbookIouSettlementLinkEntity::class to
                    EntityBackupClassification.BackedUp("passbook_iou_settlement_link"),
                PassbookManualAccountEntity::class to
                    EntityBackupClassification.BackedUp("passbook_manual_account"),
                PassbookNetWorthSnapshotEntity::class to
                    EntityBackupClassification.BackedUp("passbook_net_worth_snapshot"),
                ImportedStatementBatchEntity::class to
                    EntityBackupClassification.BackedUp("passbook_csv_import_batch"),
                ImportedFinancialTransactionEntity::class to
                    EntityBackupClassification.BackedUp("passbook_csv_imported_transaction"),
                PassbookReceiptAttachmentEntity::class to
                    EntityBackupClassification.BackedUp("passbook_receipt_attachment"),
                KeywordSortingRuleEntity::class to
                    EntityBackupClassification.BackedUp("keyword_sorting_rule"),
                TrustedSenderEntity::class to
                    EntityBackupClassification.BackedUp("trusted_sender"),
                ConversationNotificationPreferenceEntity::class to
                    EntityBackupClassification.BackedUp("conversation_notification_preference"),
                PinnedMessageEntity::class to
                    EntityBackupClassification.BackedUp("pinned_message"),
                ThreadAutoDeleteEntity::class to
                    EntityBackupClassification.BackedUp("thread_auto_delete_timer"),
                Trai1909ReportEntity::class to
                    EntityBackupClassification.BackedUp("trai_1909_report"),
                CustomSmsParserRuleEntity::class to
                    EntityBackupClassification.BackedUp("custom_sms_parser_rule"),
                BackupWatermarkGenerationEntity::class to
                    EntityBackupClassification.ExplicitlyExcluded(
                        "Device-local SQLite trigger generation counters for O(1) backup change detection",
                    ),
            )
    }
}
