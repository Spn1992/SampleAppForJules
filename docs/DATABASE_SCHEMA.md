# Database Schema & Timestamp Persistence (`docs/DATABASE_SCHEMA.md`)

## 1. Source-of-Truth, Encryption Boundary & Plaintext Body Minimization Audit (`SPEC.md` Sections 5.1 & 6)

1. **System SMS/MMS Store (Source of Truth for Active `PROVIDER_BACKED` Messages)**:
   - Android's `Telephony.Sms` / `Telephony.Mms` / `Telephony.MmsSms` `ContentProvider` (`content://sms` and `content://mms`) remains the canonical store for active inbox SMS and MMS messages so switching default SMS apps never strands or loses standard messages (`SPEC.md` Section 4.1 & Section 6).
2. **Single App-Managed Encrypted Database (`PrivateSmsDatabase` / `privatesms_encrypted.db` in `:core:database`, `version = 13`)**:
   - Powered by **Room `2.7.1` + SQLCipher (`net.zetetic:sqlcipher-android` `4.17.0`)** encrypted with a 256-bit `SecureRandom` key wrapped by Android Keystore AES-256-GCM via `KeystoreDatabaseKeyManager` (`userAuthenticationRequired = false` to prevent `KeyPermanentlyInvalidatedException` data loss).
   - Stored **strictly inside credential-encrypted storage** (`context.noBackupFilesDir/sqlcipher_master_key.enc` and `context.getDatabasePath("privatesms_encrypted.db")`), guarded against pre-unlock access via `UserManager.isUserUnlocked` and `!context.isDeviceProtectedStorage`.
   - For pre-unlock Direct Boot (`LOCKED_BOOT_COMPLETED`), a separate Tink `AES256_GCM`-encrypted trigger index (`direct_boot_trigger_index.tink` in `createDeviceProtectedStorageContext().noBackupFilesDir`) stores **only** canonical RFC 4122 schedule UUIDs, trigger timestamps, and `DirectBootItemType` enums — **never** message bodies, phone numbers, PNRs, amounts, or PII (`SECURITY.md:L64`).
   - Consolidates all 28 implemented entities into one Hilt-managed SQLCipher database:
     - **Bootstrap, Sync, Workflows, Triage & Thread Summaries**: `app_metadata`, `block_rules`, `custom_folders`, `recent_search_queries` (v5), `starred_messages` (v6), `thread_triage_state` (v7; `is_muted` added in v12), and `inbox_thread_summaries` (v8; `custom_folder_name` added in v12).
     - **Vault, Recycle Bin & Search**: `message_meta` (nullable `subscription_id` & `sim_slot` + composite `(storage_state, sim_slot)` index added in v9; composite `(storage_state, address)` index added in v12), `archived_sms_envelope`, `archived_mms_pdu`, `archived_mms_addr`, `archived_mms_part`, `suppression_tombstone`, `vaulted_thread_rule`, and FTS4 index `message_search_fts`.
     - **Scoped Move Rules & Audit**: `scoped_move_rules`, `single_message_overrides`, and `classification_audit_records`.
     - **Multi-State Passbook, Offers & Smart Reminders**: `sms_message_meta` (composite `(category, timestampEpochMillis)` index added in v12), `financial_accounts`, `financial_transactions`, `user_transaction_overrides`, `smart_reminders`, and `extracted_offers` (v11).
     - **Direct Boot Reminders & Scheduled SMS Radio Ledger**: `reminders`, `reminder_schedules`, `scheduled_messages`, and `scheduled_message_parts`.
3. **Strict `last4` Masking Invariant**:
   - `FinancialAccountEntity`, `FinancialTransactionEntity`, and `SmartReminderEntity` validate `last4` (`^\d{4}$` / `length <= 4`) on construction; full 12–16 digit PANs or bank account numbers are never stored.
4. **Plaintext Message Body Minimisation Audit (`SPEC.md` Section 6)**:
   - Standard `message_meta`, `scoped_move_rules`, and `classification_audit_records` rows reference Telephony provider/message IDs + canonical `SHA-256` `restore_fingerprint` / `normalizedTemplateHash` **without** duplicating raw message bodies across audit or analytics tables.
   - Plaintext message text exists inside the **SQLCipher-encrypted** database only where explicitly justified (`message_fts` `@Fts4` index for sub-50ms offline search, source-SMS preview reference in `sms_message_meta`, unsent `scheduled_messages.body_text` drafts, and Phase 6 `private_messages` vault).
5. **Migration Safety Invariant & Idempotent Legacy Database Importer**:
   - `exportSchema = true` exports versioned JSON schemas into `core/database/schemas/com.mysmsapp.privatesms.core.database.PrivateSmsDatabase/` (`1.json` through `13.json`).
   - `fallbackToDestructiveMigration` is **strictly forbidden** (`DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION = false`). Explicit Room migrations (`MIGRATION_1_2` through `MIGRATION_12_13`) upgrade databases non-destructively (verified by `PrivateSmsDatabaseMigrationTest`, `LegacyDatabaseImporterTest`, `DatabaseMigrationTest`, `DatabaseBootstrapTest`, `InboxThreadSummaryMigrationTest`, `MessageMetaSimMetadataMigrationTest`, and `OfflinePassbookRepositoryTest`).
   - `MIGRATION_11_12` adds `thread_triage_state.is_muted` (`INTEGER NOT NULL DEFAULT 0` + index), `inbox_thread_summaries.custom_folder_name` (`TEXT` + index), and 100k-scale composite indexes `message_meta(storage_state, address)` and `sms_message_meta(category, timestampEpochMillis)` strictly via additive `ALTER TABLE` / `CREATE INDEX IF NOT EXISTS`.
   - `MIGRATION_12_13` adds five non-destructive Passbook & suppression indexes (`classification_audit_records(passbookEligible, phishingFlagged, messageId)`, `financial_transactions(pairedSourceSmsId)`, `financial_transactions(accountId)`, `smart_reminders(sourceSmsId)`, and `suppression_tombstone(ownership_state, protocol, suppressed_provider_id)`) via `CREATE INDEX IF NOT EXISTS`.
   - `MIGRATION_24_25` (v24 → v25) adds `financial_transactions.currencyCode` (`TEXT NOT NULL DEFAULT 'INR'`) non-destructively via additive `ALTER TABLE`, preserving all existing INR rows and enabling native multi-currency SMS transaction persistence (`25.json` exported under `core/database/schemas/`).
   - `MIGRATION_25_26` (v25 → v26) adds non-destructive covering sort indexes `index_financial_accounts_accountKind_displayName` on `financial_accounts(accountKind, displayName)` and `index_smart_reminders_dueAtEpochMillis` on `smart_reminders(dueAtEpochMillis)` via `CREATE INDEX IF NOT EXISTS` (`26.json` exported under `core/database/schemas/`), eliminating SQLite `USE TEMP B-TREE FOR ORDER BY` plans for Passbook account and reminder queries.
   - `MIGRATION_26_27` (v26 → v27) adds nullable `matched_transaction_id TEXT` to `reminders` non-destructively via idempotent `ALTER TABLE` (`27.json` exported under `core/database/schemas/`), persisting Passbook payment provenance for auto-reconciled bill reminders.
   - `MIGRATION_29_30` (v29 → v30) adds nullable `muted_until_epoch_millis INTEGER` and index `index_conversation_notification_preferences_muted_until_epoch_millis` to `conversation_notification_preferences` non-destructively via idempotent `ALTER TABLE` / `CREATE INDEX IF NOT EXISTS` (`30.json` exported under `core/database/schemas/`), preserves existing indefinite mutes (`muted_until_epoch_millis IS NULL`), and cleanly migrates legacy `chat_snooze:*` rows from `app_metadata` into `muted_until_epoch_millis` with zero message loss.
   - `MIGRATION_30_31` (v30 → v31) adds non-destructive composite index `index_inbox_thread_summaries_timestamp_epoch_ms_thread_key` on `inbox_thread_summaries(timestamp_epoch_ms DESC, thread_key ASC)` and extends `index_financial_transactions_state_mandateStatus` to `index_financial_transactions_state_mandateStatus_occurredAtEpochMillis` on `financial_transactions(state, mandateStatus, occurredAtEpochMillis)` via idempotent `DROP INDEX IF EXISTS` / `CREATE INDEX IF NOT EXISTS` (`31.json` exported under `core/database/schemas/`), eliminating SQLite `USE TEMP B-TREE` sorts across `BoundedMessageQueryDao`, `PassbookDao`, `ReminderScheduleDao`, and `VaultTrashDao`.
   - `MIGRATION_31_32` (v31 → v32) extends `financial_accounts` non-destructively via idempotent `ALTER TABLE` with `totalCreditLimitPaise INTEGER`, `cycleTotalSpendPaise INTEGER NOT NULL DEFAULT 0` (backfilled from `cycleUpiSpendPaise`), and `billingCycleDay INTEGER` (1..28) (`32.json` exported under `core/database/schemas/`).
   - `MIGRATION_32_33` (v32 → v33) adds `passbook_recurring_commitments` (`merchant_key TEXT PRIMARY KEY`, `lifecycle_state TEXT NOT NULL`, `remaining_installments INTEGER`, `cadence_override TEXT`, `commitment_kind_override TEXT`, `updated_at_epoch_millis INTEGER NOT NULL`) with indexes on `lifecycle_state` and `updated_at_epoch_millis` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`33.json` exported under `core/database/schemas/`).
   - `MIGRATION_35_36` (v35 → v36) adds nullable `has_outbound_message INTEGER` to `inbox_thread_summaries` non-destructively via idempotent `ALTER TABLE` (`36.json` exported under `core/database/schemas/`), tracking thread-level outbound SMS/MMS participation for unknown-sender quarantine while preserving legacy `NULL` rows via `latest_message_is_outbound` fallback.
   - `MIGRATION_36_37` (v36 → v37) rebuilds `classification_audit_records` non-destructively with `COLLATE NOCASE` on `customFolderName` and adds covering indexes `index_classification_audit_records_customFolderName_messageId` on `(customFolderName, messageId)` and `index_classification_audit_records_winningRuleId_messageId` on `(winningRuleId, messageId)` (`37.json` exported under `core/database/schemas/`), enabling indexed candidate targeting for custom-folder and rule-scoped rematerialization.
   - `MIGRATION_37_38` (v37 → v38) creates `pinned_messages` (`thread_id INTEGER PRIMARY KEY`, `message_id TEXT NOT NULL`, `preview_text TEXT NOT NULL`, `message_timestamp_epoch_millis INTEGER NOT NULL`, `pinned_at_epoch_millis INTEGER NOT NULL`) with indexes `index_pinned_messages_message_id` and `index_pinned_messages_pinned_at_epoch_millis` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`38.json` exported under `core/database/schemas/`), persisting one active sticky pinned message per conversation thread.
   - `MIGRATION_38_39` (v38 → v39) adds non-destructive composite transfer indexes `index_financial_transactions_state_accountKind_occurredAtEpochMillis` on `financial_transactions(state, accountKind, occurredAtEpochMillis)` and `index_financial_transactions_state_accountKind_counterpartyLast4` on `financial_transactions(state, accountKind, counterpartyLast4)` via `CREATE INDEX IF NOT EXISTS` (`39.json` exported under `core/database/schemas/`), enabling bounded index seeks without `USE TEMP B-TREE FOR ORDER BY` for incremental Passbook bank transfer reconciliation queries.
   - `MIGRATION_39_40` (v39 → v40) extends `scheduled_messages` non-destructively via idempotent `ALTER TABLE` with nullable `recurrence_end_epoch_millis INTEGER`, `recurrence_max_occurrences INTEGER`, and `recurrence_completed_count INTEGER` (`40.json` exported under `core/database/schemas/`), supporting optional recurrence end rules, occurrence progress tracking, and `PAUSED` schedule state without data loss.
   - `MIGRATION_40_41` (v40 → v41) extends `user_transaction_overrides` with nullable `overriddenAmountPaise INTEGER` and `financial_transactions` with nullable `parsedAmountPaise INTEGER` non-destructively via idempotent `ALTER TABLE` (`41.json` exported under `core/database/schemas/`), supporting reversible local SMS amount overrides while preserving original parsed amounts and raw SMS rows.
   - `MIGRATION_41_42` (v41 → v42) rebuilds `inbox_thread_summaries` non-destructively with `COLLATE NOCASE` on `sender_address` and adds three composite indexes (`index_inbox_thread_summaries_sender_address_timestamp_epoch_ms` on `(sender_address ASC, timestamp_epoch_ms DESC)`, `index_inbox_thread_summaries_has_outbound_message_sender_address` on `(has_outbound_message, sender_address)`, and `index_inbox_thread_summaries_latest_message_is_outbound_sender_address` on `(latest_message_is_outbound, sender_address)`) (`42.json` exported under `core/database/schemas/`), replacing full scans in unread, sender-lookup, and outbound-participation queries with indexed seeks.
   - `MIGRATION_42_43` (v42 → v43) adds non-destructive index `index_passbook_category_overrides_category_name` on `passbook_category_overrides(category_name)` via `CREATE INDEX IF NOT EXISTS` (`43.json` exported under `core/database/schemas/`), enabling indexed lookups for `deleteByCategoryName` when deleting custom Passbook categories.
   - `MIGRATION_43_44` (v43 → v44) creates `thread_auto_delete_timers` (`thread_key TEXT PRIMARY KEY`, `retention_days INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL DEFAULT 0`) with index `index_thread_auto_delete_timers_updated_at_epoch_millis` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`44.json` exported under `core/database/schemas/`), persisting opt-in per-conversation auto-delete timer settings keyed by canonical `thread_key`.
   - `MIGRATION_45_46` (v45 → v46) extends `reminders` non-destructively via idempotent `ALTER TABLE` with nullable `last_reconciled_payment_epoch_millis INTEGER` and `last_reconciled_transaction_id TEXT` (`46.json` exported under `core/database/schemas/`), persisting a reconciled payment watermark on recurring bill reminders so repeated full Passbook rebuilds do not double-reconcile previously consumed payments.
   - `MIGRATION_46_47` (v46 → v47) extends `message_meta` non-destructively via idempotent `ALTER TABLE` with nullable `is_outbound INTEGER` and composite index `index_message_meta_storage_state_is_outbound_timestamp_millis` on `message_meta(storage_state, is_outbound, timestamp_millis)` (`47.json` exported under `core/database/schemas/`), enabling indexed SQLite `Sent`/`Received` direction filtering in Global Search while preserving `PROVIDER_BACKED` isolation and keyset pagination.
   - `MIGRATION_50_51` (v50 → v51) creates `trai_1909_reports` (`report_id TEXT PRIMARY KEY`, `sender_address TEXT NOT NULL`, `normalized_sender TEXT NOT NULL`, `complaint_excerpt TEXT NOT NULL`, `dispatched_payload TEXT NOT NULL`, `status TEXT NOT NULL`, `failure_reason TEXT`, `carrier_reference_id TEXT`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`, `acknowledged_at_epoch_millis INTEGER`) with indexes on `created_at_epoch_millis`, `(normalized_sender, created_at_epoch_millis)`, and `(status, created_at_epoch_millis)` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`51.json` exported under `core/database/schemas/`), persisting an offline local ledger of TRAI 1909 spam reports and carrier acknowledgement reference IDs without modifying provider-backed SMS rows.
   - `MIGRATION_51_52` (v51 → v52) creates `passbook_savings_goals` (`goal_id TEXT PRIMARY KEY`, `name TEXT NOT NULL`, `target_amount_paise INTEGER NOT NULL`, `currency_code TEXT NOT NULL DEFAULT 'INR'`, `target_date_epoch_millis INTEGER`, `note TEXT`, `is_archived INTEGER NOT NULL DEFAULT 0`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) and `passbook_savings_goal_contributions` (`contribution_id TEXT PRIMARY KEY`, `goal_id TEXT NOT NULL REFERENCES passbook_savings_goals(goal_id) ON DELETE CASCADE`, `amount_paise INTEGER NOT NULL`, `note TEXT`, `occurred_at_epoch_millis INTEGER NOT NULL`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) with indexes on `(is_archived, updated_at_epoch_millis)`, `target_date_epoch_millis`, `(goal_id, occurred_at_epoch_millis)`, and `updated_at_epoch_millis` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`52.json` exported under `core/database/schemas/`).
   - `MIGRATION_52_53` (v52 → v53) creates `passbook_iou_entries` (`iou_id TEXT PRIMARY KEY`, `counterparty_name TEXT NOT NULL`, `normalized_counterparty_key TEXT NOT NULL`, `direction TEXT NOT NULL`, `principal_amount_paise INTEGER NOT NULL`, `currency_code TEXT NOT NULL DEFAULT 'INR'`, `source_transaction_id TEXT`, `due_date_epoch_millis INTEGER`, `note TEXT`, `settlement_status TEXT NOT NULL DEFAULT 'OPEN'`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) and `passbook_iou_settlement_links` (`settlement_id TEXT PRIMARY KEY`, `iou_id TEXT NOT NULL REFERENCES passbook_iou_entries(iou_id) ON DELETE CASCADE`, `repayment_transaction_id TEXT`, `amount_paise INTEGER NOT NULL`, `note TEXT`, `settled_at_epoch_millis INTEGER NOT NULL`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) with indexes on `(normalized_counterparty_key, updated_at_epoch_millis)`, `(settlement_status, updated_at_epoch_millis)`, `source_transaction_id`, `(iou_id, settled_at_epoch_millis)`, `repayment_transaction_id`, and `updated_at_epoch_millis` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`53.json` exported under `core/database/schemas/`).
   - `MIGRATION_53_54` (v53 → v54) extends `passbook_monthly_budgets` non-destructively via idempotent `ALTER TABLE` with `rollover_policy TEXT NOT NULL DEFAULT 'NONE'` and nullable `rollover_start_year_month TEXT` (`54.json` exported under `core/database/schemas/`), enabling opt-in per-budget monthly rollover policies (`NONE`, `SURPLUS_ONLY`, `SURPLUS_AND_DEFICIT`) while preserving existing budgets as `NONE`.
   - `MIGRATION_54_55` (v54 → v55) extends `inbox_thread_summaries` non-destructively via idempotent `ALTER TABLE` with `failed_message_count INTEGER NOT NULL DEFAULT 0` (`55.json` exported under `core/database/schemas/`), persisting per-thread failed outbound SMS/MMS counts so inbox rows surface failed-send badges immediately on cold start without modifying existing rows.
   - `MIGRATION_55_56` (v55 → v56) extends `conversation_notification_preferences` non-destructively via idempotent `ALTER TABLE` with nullable `vibration_pattern TEXT` (`56.json` exported under `core/database/schemas/`), persisting per-chat vibration patterns (`DEFAULT`, `SHORT`, `LONG`, `OFF`) while leaving existing rows as `NULL` (`DEFAULT`).
   - `MIGRATION_56_57` (v56 → v57) creates `passbook_manual_accounts` (`account_id TEXT PRIMARY KEY`, `name TEXT NOT NULL`, `side TEXT NOT NULL`, `category TEXT NOT NULL`, `current_balance_paise INTEGER NOT NULL`, `currency_code TEXT NOT NULL DEFAULT 'INR'`, `note TEXT`, `is_hidden INTEGER NOT NULL DEFAULT 0`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) and `passbook_net_worth_snapshots` (`snapshot_id TEXT PRIMARY KEY`, `month_key TEXT NOT NULL`, `liquid_assets_paise INTEGER NOT NULL`, `manual_assets_paise INTEGER NOT NULL`, `card_dues_paise INTEGER NOT NULL`, `manual_liabilities_paise INTEGER NOT NULL`, `net_worth_paise INTEGER NOT NULL`, `captured_at_epoch_millis INTEGER NOT NULL`) with indexes on `(is_hidden, side, updated_at_epoch_millis)`, `updated_at_epoch_millis`, `UNIQUE(month_key)`, and `captured_at_epoch_millis` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`57.json` exported under `core/database/schemas/`), isolating offline net worth tracking from SMS-derived `financial_accounts` and `financial_transactions`.
   - `MIGRATION_57_58` (v57 → v58) creates `imported_statement_batches` (`batch_id TEXT PRIMARY KEY`, `file_name TEXT NOT NULL`, `source_preset TEXT NOT NULL`, `total_rows INTEGER NOT NULL`, `imported_count INTEGER NOT NULL`, `duplicate_skipped_count INTEGER NOT NULL`, `error_count INTEGER NOT NULL`, `imported_at_epoch_millis INTEGER NOT NULL`) and `imported_financial_transactions` (`id TEXT PRIMARY KEY`, `batch_id TEXT NOT NULL REFERENCES imported_statement_batches(batch_id) ON DELETE CASCADE`, `row_number INTEGER NOT NULL`, `account_id TEXT NOT NULL`, `institution TEXT NOT NULL`, `account_kind TEXT NOT NULL`, `last4 TEXT NOT NULL`, `state TEXT NOT NULL`, `rrn TEXT`, `merchant_raw TEXT NOT NULL`, `merchant_normalized TEXT NOT NULL`, `merchant_display_name TEXT NOT NULL`, `amount_paise INTEGER NOT NULL`, `occurred_at_epoch_millis INTEGER NOT NULL`, `payment_rail TEXT NOT NULL`, `direction TEXT NOT NULL`, `currency_code TEXT NOT NULL DEFAULT 'INR'`, `category_name TEXT`, `tags_serialized TEXT`, `note TEXT`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) with indexes on `imported_at_epoch_millis`, `batch_id`, `occurred_at_epoch_millis`, `(account_id, occurred_at_epoch_millis)`, `(last4, merchant_normalized, amount_paise, occurred_at_epoch_millis)`, and `rrn` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`58.json` exported under `core/database/schemas/`), isolating offline CSV statement imports from SMS-derived `financial_transactions` and `sms_message_meta`.
   - `MIGRATION_58_59` (v58 → v59) adds non-destructive composite index `index_message_meta_storage_state_thread_id_timestamp_millis` on `message_meta(storage_state, thread_id, timestamp_millis)` via `CREATE INDEX IF NOT EXISTS` (`59.json` exported under `core/database/schemas/`), enabling indexed seeks without temporary B-trees for thread-scoped search and batched grouped search reconciliation while preserving all existing `message_meta` indexes.
   - `MIGRATION_59_60` (v59 → v60) creates `passbook_manual_recurring_templates` (`id TEXT PRIMARY KEY`, `direction TEXT NOT NULL`, `merchant_name TEXT NOT NULL`, `amount_paise INTEGER NOT NULL`, `category_key TEXT`, `cadence TEXT NOT NULL`, `start_date_iso TEXT NOT NULL`, `end_date_iso TEXT`, `remaining_count INTEGER`, `posting_mode TEXT NOT NULL`, `lifecycle_state TEXT NOT NULL`, `note TEXT NOT NULL`, `tags_json TEXT NOT NULL`, `last_processed_due_date_iso TEXT`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) and `passbook_manual_recurring_occurrences` (`occurrence_key TEXT PRIMARY KEY`, `template_id TEXT NOT NULL`, `due_local_date_iso TEXT NOT NULL`, `status TEXT NOT NULL`, `posted_expense_id TEXT`, `processed_at_epoch_millis INTEGER NOT NULL`) with indexes on `(lifecycle_state, direction)`, `updated_at_epoch_millis`, and `UNIQUE(template_id, due_local_date_iso)` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`60.json` exported under `core/database/schemas/`), persisting offline user-authored recurring expense and income templates and idempotent occurrence logs inside SQLCipher while preserving `passbook_recurring_commitments` and wiping cleanly on `database.clearAllTables()`.
  - `MIGRATION_60_61` (v60 → v61) extends `reminders` non-destructively via idempotent `ALTER TABLE` with nullable `delivery_stage TEXT` (`61.json` exported under `core/database/schemas/`), persisting structured package delivery stages (`SCHEDULED`, `OUT_FOR_DELIVERY`, `DELIVERED`) separately from stable courier base titles so delivery cards derive live status labels across midnight rollovers and completion.
  - `MIGRATION_61_62` (v61 → v62) recreates `pinned_messages` non-destructively with a composite primary key `(thread_id, message_id)` and composite index `index_pinned_messages_thread_id_pinned_at_epoch_millis` on `(thread_id, pinned_at_epoch_millis)` alongside `index_pinned_messages_message_id` and `index_pinned_messages_pinned_at_epoch_millis` (`62.json` exported under `core/database/schemas/`), copying all existing single-pin rows intact so conversations can pin multiple messages without overwriting earlier pins.
  - `MIGRATION_62_63` (v62 → v63) extends `passbook_iou_entries` non-destructively via idempotent `ALTER TABLE` with nullable `split_group_id TEXT` and `split_mode TEXT` columns plus `index_passbook_iou_entries_split_group_id` on `(split_group_id)` (`63.json` exported under `core/database/schemas/`), enabling multi-person split batches linked to a single source transaction while preserving all existing single-counterparty IOU rows and settlement links intact.
  - `MIGRATION_63_64` (v63 → v64) creates `passbook_receipt_attachments` (`attachment_id TEXT PRIMARY KEY`, `transaction_id TEXT NOT NULL`, `display_name TEXT NOT NULL`, `mime_type TEXT NOT NULL`, `relative_file_path TEXT NOT NULL`, `plaintext_byte_size INTEGER NOT NULL`, `encrypted_byte_size INTEGER NOT NULL`, `sha256_hex TEXT NOT NULL`, `image_width INTEGER`, `image_height INTEGER`, `page_count INTEGER`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) with indexes `index_passbook_receipt_attachments_transaction_id_created_at_epoch_millis` and `index_passbook_receipt_attachments_sha256_hex` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`64.json` exported under `core/database/schemas/`), indexing AES-256-GCM encrypted Passbook receipt photos and PDFs stored in app-private `filesDir/passbook_receipts/`.
  - `MIGRATION_66_67` (v66 → v67) creates `custom_sms_parser_rules` (`rule_id TEXT PRIMARY KEY`, `sender_pattern TEXT NOT NULL`, `sender_match_mode TEXT NOT NULL`, `debit_keywords_json TEXT NOT NULL`, `credit_keywords_json TEXT NOT NULL`, `custom_currency_tokens_json TEXT NOT NULL`, `amount_token_index INTEGER`, `account_kind TEXT`, `enabled INTEGER NOT NULL DEFAULT 1`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) with indexes `index_custom_sms_parser_rules_enabled_updated_at_epoch_millis` and `index_custom_sms_parser_rules_sender_match_mode_sender_pattern` non-destructively via `CREATE TABLE IF NOT EXISTS` / `CREATE INDEX IF NOT EXISTS` (`67.json` exported under `core/database/schemas/`), persisting user-defined linear-time custom SMS financial parser rules strictly inside SQLCipher Room.
  - `MIGRATION_67_68` (v67 → v68) creates `passbook_savings_goal_links` (`link_id TEXT PRIMARY KEY`, `goal_id TEXT NOT NULL REFERENCES passbook_savings_goals(goal_id) ON DELETE CASCADE`, `link_type TEXT NOT NULL`, `target_id TEXT NOT NULL`, `allocation_cap_paise INTEGER`, `allocation_percent_bps INTEGER`, `created_at_epoch_millis INTEGER NOT NULL`, `updated_at_epoch_millis INTEGER NOT NULL`) with unique index `index_passbook_savings_goal_links_goal_id_link_type_target_id` and indexes `index_passbook_savings_goal_links_link_type_target_id` and `index_passbook_savings_goal_links_updated_at_epoch_millis`, and extends `passbook_manual_accounts` non-destructively via idempotent `ALTER TABLE` with nullable `apr_bps INTEGER` and `minimum_monthly_payment_paise INTEGER` (`68.json` exported under `core/database/schemas/`).
  - `MIGRATION_68_69` (v68 → v69) creates `backup_watermark_generations` (`category TEXT PRIMARY KEY`, `generation INTEGER NOT NULL`), seeds initial `0` counters for all six backup watermark categories (`app_metadata`, `conversation_metadata`, `finance`, `reminders`, `rules`, `vault_trash`), and installs idempotent `AFTER INSERT`, `AFTER UPDATE`, and `AFTER DELETE` SQLite triggers on every backed-up Room table hashed by `StreamingBackupWatermarkHasher.hashRoomDatasets` so periodic scheduled backup skip checks read O(1) category generation counters instead of scanning Room tables (`69.json` exported under `core/database/schemas/`).
  - `MIGRATION_69_70` (v69 → v70) adds standalone timestamp ordering indexes `idx_rem_event_time` on `reminders(event_epoch_millis)` and `idx_sched_time` on `scheduled_messages(scheduled_for_epoch_millis)` non-destructively via `CREATE INDEX IF NOT EXISTS` (`70.json` exported under `core/database/schemas/`), eliminating SQLite `USE TEMP B-TREE FOR ORDER BY` plans on scheduler and reminder backup/restore queries.
  - `MIGRATION_70_71` (v70 → v71) replaces the 3 single-column Passbook CSV import indexes with composite indexes `index_imported_statement_batches_imported_at_epoch_millis_batch_id` on `imported_statement_batches(imported_at_epoch_millis, batch_id)`, `index_imported_financial_transactions_batch_id_row_number` on `imported_financial_transactions(batch_id, row_number)`, and `index_imported_financial_transactions_occurred_at_epoch_millis_id` on `imported_financial_transactions(occurred_at_epoch_millis, id)` non-destructively via `DROP INDEX IF EXISTS` / `CREATE INDEX IF NOT EXISTS` (`71.json` exported under `core/database/schemas/`), eliminating SQLite `USE TEMP B-TREE` sorts across all `PassbookCsvImportDao` query families.
  - `MIGRATION_71_72` (v71 → v72) extends `inbox_thread_summaries` non-destructively via idempotent `ALTER TABLE` with `has_unread INTEGER NOT NULL DEFAULT 0` (backfilled from `unread_count > 0`) and replaces `index_inbox_thread_summaries_thread_id` and `index_inbox_thread_summaries_unread_count_timestamp_epoch_ms` with composite sort-matching indexes `index_inbox_thread_summaries_thread_id_timestamp_epoch_ms` on `(thread_id ASC, timestamp_epoch_ms DESC)` and `index_inbox_thread_summaries_has_unread_timestamp_epoch_ms_thread_key` on `(has_unread ASC, timestamp_epoch_ms DESC, thread_key ASC)` (`72.json` exported under `core/database/schemas/`), eliminating SQLite `USE TEMP B-TREE FOR ORDER BY` plans across unread summary, keyset-paged widget, and repeat-alert status queries.
  - `MIGRATION_72_73` (v72 → v73) installs idempotent `AFTER INSERT`, `AFTER UPDATE`, and `AFTER DELETE` SQLite watermark generation triggers on `custom_sms_parser_rules` under `BackupWatermarkCategory.FINANCE` via `BackupWatermarkTriggerSchema.seedAndInstallTriggers(db)` (`73.json` exported under `core/database/schemas/`), so scheduled backup watermark checks detect custom SMS parser rule edits without full table scans while preserving existing rows and generation counters.
  - `MIGRATION_73_74` (v73 → v74) extends `passbook_manual_recurring_templates` and `passbook_recurring_commitments` non-destructively via idempotent `ALTER TABLE` with `reminder_enabled INTEGER NOT NULL DEFAULT 1` and nullable `reminder_lead_days INTEGER` (`74.json` exported under `core/database/schemas/`), persisting per-commitment recurring renewal reminder opt-in/out and lead-time preferences inside SQLCipher while preserving all existing rows.
  - `MIGRATION_74_75` (v74 → v75) adds non-destructive covering index `index_message_meta_thread_id_normalized_address` on `message_meta(thread_id, normalized_address)` and replaces `index_pinned_messages_thread_id_pinned_at_epoch_millis` with `index_pinned_messages_thread_id_pinned_at_epoch_millis_message_id` on `pinned_messages(thread_id ASC, pinned_at_epoch_millis DESC, message_id ASC)` via idempotent `DROP INDEX IF EXISTS` / `CREATE INDEX IF NOT EXISTS` (`75.json` exported under `core/database/schemas/`), eliminating correlated `message_meta` table lookups and temporary B-tree sorts on pinned-message visibility queries.
  - `MIGRATION_75_76` (v75 → v76) extends `reminders` non-destructively via idempotent `ALTER TABLE` with nullable `source_thread_id INTEGER`, `normalized_sender_key TEXT`, and `conversation_sender TEXT` columns plus indexes `idx_rem_source_thread` on `(source_thread_id)` and `idx_rem_norm_sender` on `(normalized_sender_key)` (`76.json` exported under `core/database/schemas/`), binding notification-shade snoozed reminders to conversation state for query-time vault/block suppression, thread/sender purging, and privacy-aware conversation deep-linking while preserving standalone manual `ReminderType.CUSTOM` reminders.
  - `MIGRATION_76_77` (v76 → v77) adds non-destructive indexes `idx_rem_matched_txn` on `reminders(matched_transaction_id)`, `idx_rem_pay_linked_txn` on `reminder_payments(linked_transaction_id)`, and `index_financial_transactions_direction_occurredAtEpochMillis` on `financial_transactions(direction ASC, occurredAtEpochMillis DESC)` via idempotent `CREATE INDEX IF NOT EXISTS` (`77.json` exported under `core/database/schemas/`), eliminating correlated table scans and temporary B-tree sorts on `PassbookDao.observeRecentUnlinkedDebitTransactions`.
  - `MIGRATION_77_78` (v77 → v78) extends `extracted_offers` non-destructively via idempotent `ALTER TABLE` with nullable `source_thread_id INTEGER` and `normalized_sender_key TEXT` columns plus indexes `index_extracted_offers_source_thread_id` on `(source_thread_id)` and `index_extracted_offers_normalized_sender_key` on `(normalized_sender_key)` (`78.json` exported under `core/database/schemas/`), backfilling `normalized_sender_key` from existing `sender` rows via `SenderAddressNormalizer` so `OFFER_NOT_SUPPRESSED_SQL` enforces query-time suppression parity with `REMINDER_NOT_SUPPRESSED_SQL` across spam audits, vaulted threads/senders, and enabled `SENDER`/`HEADER` block rules.
  - `MIGRATION_78_79` (v78 → v79) adds non-destructive covering index `index_message_meta_storage_state_is_read_protocol_provider_message_id` on `message_meta(storage_state, is_read, protocol, provider_message_id)` via idempotent `CREATE INDEX IF NOT EXISTS` (`79.json` exported under `core/database/schemas/`), enabling `VaultTrashDao.getProviderBackedUnreadProviderIds` during full telephony sync unread reconciliation to satisfy SMS and MMS lookups via covering index seeks without scanning all provider-backed rows.
  - `MIGRATION_79_80` (v79 → v80) adds non-destructive composite keyset indexes `index_sms_message_meta_senderAddress_smsId` on `sms_message_meta(senderAddress, smsId)` and `index_message_meta_storage_state_protocol_normalized_address_message_meta_id` on `message_meta(storage_state, protocol, normalized_address, message_meta_id)` via idempotent `CREATE INDEX IF NOT EXISTS` (`80.json` exported under `core/database/schemas/`), enabling per-key rule rematerialization pagination in `BoundedMessageQueryDao` to execute index-ordered scans without temporary B-tree sorting.
  - `MIGRATION_80_81` (v80 → v81) adds non-destructive composite ordering index `index_extracted_offers_status_expiry_epoch_millis_received_at_epoch_millis` on `extracted_offers(status ASC, expiry_epoch_millis ASC, received_at_epoch_millis DESC)` via idempotent `CREATE INDEX IF NOT EXISTS` (`81.json` exported under `core/database/schemas/`), eliminating all SQLite temporary B-tree sorts across the 5 `UNION ALL` branches of `RoomExtractedOfferDao.getVisibleOffersSnapshot` while keeping the legacy `index_extracted_offers_status_expiry_epoch_millis` index intact.
  - `MIGRATION_81_82` (v81 → v82) extends `scheduled_messages` non-destructively via idempotent `ALTER TABLE` with `ask_before_sending INTEGER NOT NULL DEFAULT 0` (`82.json` exported under `core/database/schemas/`), enabling per-message pre-send confirmation (`AWAITING_CONFIRMATION`) while keeping existing automatic scheduled dispatch behavior unchanged.
   - `LegacyDatabaseImporter` (`:core:database`) atomically copies existing dogfooding rows from retired `rupeevault_passbook_encrypted.db` and `private_sms_intelligence.db` into `privatesms_encrypted.db` inside a single Room transaction, verifies post-commit row counts and primary keys, records `legacy_db_import_v1_completed = "true"` in `app_metadata`, and deletes legacy DB files, WAL/SHM/journal sidecars, and Keystore alias only after verification passes.

---

## 2. Implemented & Target Schema Overview
- **Implemented in `:core:database`**:
  - `PrivateSmsDatabase` (`version = 13`, migrated explicitly via `DatabaseMigrations.MIGRATION_1_2` through `MIGRATION_12_13` without `fallbackToDestructiveMigration`): consolidates `app_metadata`, `block_rules`, `custom_folders`, `recent_search_queries`, `starred_messages`, `thread_triage_state` (`is_muted` added in v12), `inbox_thread_summaries` (`custom_folder_name` added in v12), `scoped_move_rules`, `single_message_overrides`, `classification_audit_records`, `sms_message_meta`, `financial_accounts`, `financial_transactions`, `user_transaction_overrides`, `smart_reminders`, `extracted_offers`, Vault/Trash archive/tombstone/FTS4 tables, `reminders` (`ReminderEntity`, accessed via `ReminderDao` and `ReminderScheduleDao`), `reminder_schedules`, `scheduled_messages`, and `scheduled_message_parts`.
- **Designed Schema for All 25 Domain Entities (`SPEC.md` Section 6)**: Defined below with primary keys, foreign keys, indexes, normalized `EpochMillis` timestamps, validation constraints, and retention policies.

### 2.1 Vault, Recycle Bin, Telephony Sync & FTS Tables (`PrivateSmsDatabase` `version = 2`)

```mermaid
erDiagram
    MESSAGE_META ||--o| ARCHIVED_SMS_ENVELOPE : "1:0..1 (VAULT_OWNED | TRASH_OWNED SMS)"
    MESSAGE_META ||--o| ARCHIVED_MMS_PDU : "1:0..1 (VAULT_OWNED | TRASH_OWNED MMS)"
    ARCHIVED_MMS_PDU ||--o{ ARCHIVED_MMS_ADDR : "1:N group MMS participants"
    ARCHIVED_MMS_PDU ||--o{ ARCHIVED_MMS_PART : "1:N SMIL + text + Tink media parts"
    MESSAGE_META ||--o| SUPPRESSION_TOMBSTONE : "prevents sync pruning after provider delete"
    MESSAGE_META ||--o| MESSAGE_SEARCH_FTS : "1:0..1 (PROVIDER_BACKED only)"
    VAULTED_THREAD_RULE ||--o{ MESSAGE_META : "thread_id auto-vaults incoming SMS/MMS"
    FINANCIAL_ACCOUNT_REF ||--o{ FINANCIAL_TRANSACTION : "records"
    MESSAGE_META ||--o| FINANCIAL_TRANSACTION : "extracts_txn"
    FINANCIAL_TRANSACTION ||--o| USER_TRANSACTION_OVERRIDE : "overridden_by"
    FINANCIAL_TRANSACTION ||--o| REMINDER : "autopay_synced"
    MESSAGE_META ||--o| OFFER : "extracts_offer"
    CONVERSATION ||--o{ SCHEDULED_MESSAGE : "queues"
    SCHEDULED_MESSAGE ||--|{ SCHEDULED_MESSAGE_PART : "tracks_segments"

    CONVERSATION {
        long conversation_id PK
        long system_thread_id UK
        long primary_sender_id FK
        long last_message_at "EpochMillis (INTEGER ms)"
        boolean is_pinned
        boolean is_archived
        boolean is_muted
        boolean is_private
        long created_at_epoch_millis "EpochMillis (INTEGER ms)"
        long updated_at_epoch_millis "EpochMillis (INTEGER ms)"
    }

    MESSAGE_META {
        long message_meta_id PK
        long thread_id
        string address
        string protocol "SMS | MMS"
        long provider_message_id "nullable when VAULT_OWNED or TRASH_OWNED"
        string storage_state "PROVIDER_BACKED | VAULT_OWNED | TRASH_OWNED"
        string origin_before_trash "nullable: PROVIDER_BACKED | VAULT_OWNED"
        long timestamp_millis "EpochMillis (INTEGER ms, normalized)"
        boolean is_read
        string display_title
        string preview_summary
        int attachment_count
        int mms_photo_count
        long trashed_at_millis "nullable"
        long purge_eligible_at_millis "nullable (trashed_at + 30d)"
        long created_at_millis
        long updated_at_millis
    }

    ARCHIVED_SMS_ENVELOPE {
        long message_meta_id PK, FK
        long original_provider_id
        long original_thread_id
        string address
        string body
        long date_millis
        long date_sent_millis
        int sms_type
        boolean read
        boolean seen
        int status
        string subject
        string service_center
        int protocol_id
        boolean reply_path_present
        boolean locked
        int sub_id
        int error_code
        string creator
        int person
    }

    ARCHIVED_MMS_PDU {
        long message_meta_id PK, FK
        long original_pdu_id
        long original_thread_id
        int msg_box
        long date_seconds
        long date_sent_seconds
        boolean read
        boolean seen
        string m_id
        string sub
        string ct_t
        int m_type
        int v
        int pri
        string tr_id
        boolean locked
        int sub_id
        boolean text_only
    }

    ARCHIVED_MMS_ADDR {
        long archived_addr_id PK
        long message_meta_id FK
        int seq_order
        string address
        int addr_type "137=FROM, 151=TO, 130=CC, 129=BCC"
        int charset
    }

    ARCHIVED_MMS_PART {
        long archived_part_id PK
        long message_meta_id FK
        int seq_order
        int seq
        string ct
        string text_content "SMIL or text/plain"
        string encrypted_file_relative_path "vault_attachments/<uuid>.tink"
        string plaintext_sha256
        string ciphertext_sha256
        long plaintext_byte_size
        string associated_data
    }

    SUPPRESSION_TOMBSTONE {
        long tombstone_id PK
        long message_meta_id FK
        string protocol "SMS | MMS"
        long suppressed_provider_id
        string suppressed_provider_uri
        string envelope_fingerprint
        string ownership_state "VAULT_OWNED | TRASH_OWNED"
        long created_at_millis
    }

    VAULTED_THREAD_RULE {
        long thread_id PK
        string normalized_address_key
        long locked_at_millis
    }

    MESSAGE_SEARCH_FTS {
        long rowid PK "matches message_meta_id"
        string sender_address
        string display_title
        string searchable_body
    }

    FINANCIAL_ACCOUNT_REF {
        string account_id PK
        string institution
        string display_name
        string account_kind "BANK_ACCOUNT | RUPAY_CREDIT_CARD | WALLET"
        string last4 "Strictly 4 digits"
        long reported_balance_paise
        long available_credit_limit_paise
        long cycle_upi_spend_paise
        long last_sms_timestamp_millis "EpochMillis (INTEGER ms)"
        string last_sms_id
    }

    FINANCIAL_TRANSACTION {
        string id PK
        string source_sms_id FK
        string paired_source_sms_id
        string account_id FK
        string last4 "Strictly 4 digits"
        string state "POSTED_EXPENSE | UPCOMING_MANDATE | MANDATE_REGISTRATION | CREDIT_CARD_UPI_SPEND | INTERNAL_TRANSFER"
        string mandate_status "NONE | OPEN | SUPERSEDED | EXPIRED"
        string superseded_by_transaction_id
        string matched_mandate_id
        string umn_or_mandate_ref
        string rrn "12-digit UPI RRN"
        string merchant_normalized
        long amount_paise
        string currency_code "ISO-4217 code, defaults to INR (v25)"
        long max_mandate_cap_paise
        long scheduled_debit_epoch_millis "EpochMillis (INTEGER ms)"
        long occurred_at_epoch_millis "EpochMillis (INTEGER ms)"
        boolean user_overridden
    }

    USER_TRANSACTION_OVERRIDE {
        string transaction_id PK, FK
        string overridden_state
        string overridden_merchant_name
        long updated_at_epoch_millis "EpochMillis (INTEGER ms)"
    }
```

### 2.2 Scoped Move Rules & Classification Audit Tables (`PrivateSmsDatabase` v2)

```mermaid
erDiagram
    SCOPED_MOVE_RULES {
        string ruleId PK
        string normalizedSender
        string displaySender
        string scope
        string targetCategory
        string customFolderName
        string normalizedTemplateHash
        string scopedCompositeKey UK
        string intentLabelsCsv
        long createdAtEpochMs
        long updatedAtEpochMs
    }

    SINGLE_MESSAGE_OVERRIDES {
        string messageId PK
        string targetCategory
        string customFolderName
        long updatedAtEpochMs
    }

    CLASSIFICATION_AUDIT_RECORDS {
        string messageId PK
        string category
        string customFolderName
        string labelsCsv
        double transactionScore
        double promotionScore
        double confidence
        string traiSuffix
        double traiPriorWeight
        string winningRuleId
        string rulePackVersion
        string normalizedTemplateHash
        boolean phishingFlagged
        boolean passbookEligible
        boolean visibleInAllMessages
        long evaluatedAtEpochMs
    }
```

### 2.3 Per-Segment Scheduled SMS Radio Ledger (`scheduled_message_parts` in `PrivateSmsDatabase` v3–v4)

```mermaid
erDiagram
    SCHEDULED_MESSAGES ||--|{ SCHEDULED_MESSAGE_PARTS : "splits_into"

    SCHEDULED_MESSAGES {
        string schedule_uuid PK
        long conversation_id
        string recipient_address
        string recipient_display_name
        string body_text
        int sub_id
        string sim_label
        long scheduled_for_epoch_millis
        boolean exact_alarm_granted
        string state "SCHEDULED | SENDING | SENT | FAILED | NEEDS_ATTENTION"
        int attempt_count
        string provider_message_uri "Nullable content://sms/<id> Outbox/Sent/Failed URI (v4)"
        long created_at_epoch_millis
        long updated_at_epoch_millis
    }

    SCHEDULED_MESSAGE_PARTS {
        string schedule_uuid PK,FK
        int part_index PK
        int total_parts
        int char_start_offset
        int char_end_offset
        string state "QUEUED | DISPATCHED_TO_RADIO | SENT | FAILED"
        int request_code "Deterministic SHA-256 31-bit PendingIntent code"
        int attempt_count
        long dispatched_at_epoch_millis
        long completed_at_epoch_millis
        int radio_result_code
        string failure_reason
        long created_at_epoch_millis
        long updated_at_epoch_millis
    }
```

### 2.4 Privacy & Safety Invariants (`PrivateSmsDatabase`)
1. **No Raw SMS Text in Audit or Rule Tables**: `scoped_move_rules` and `classification_audit_records` persist only rule IDs, numeric scores, intent label enums, and 64-character SHA-256 `normalizedTemplateHash` digests.
2. **No Whole-Sender Blanket Overrides**: `scoped_move_rules.scope` only accepts `SIMILAR_MESSAGES` or `ALL_NON_OTP`, both enforced with a non-overridable transactional safety guard in `:intelligence:rules`.
3. **Last-4 Account/Card Masking**: `financial_accounts.last4`, `financial_transactions.last4`, and `smart_reminders.accountLast4` strictly enforce `^\d{4}$` masking.
4. **All Messages Reachability**: `visibleInAllMessages` remains `true` across all category scoring and scoped `Move to` rules.

---

## 3. `EpochMillis` Timestamp Normalization Contract (`:core:telephony`)

Android's `SmsProvider` and `MmsProvider` use different units for `DATE` and `DATE_SENT`. All app-level timestamps (`timestamp_millis`, `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`, `updated_at_millis`) are typed via `@JvmInline value class EpochMillis(val value: Long)` and stored in SQLite/SQLCipher as `INTEGER NOT NULL` in **Unix epoch milliseconds**:

| Provider Source | Raw Column Units | Ingress Conversion Rule (`:core:telephony`) | Persisted `MessageMeta` Value |
|---|---|---|---|
| `content://sms` (`Sms.DATE`, `Sms.DATE_SENT`) | Milliseconds (`SmsProvider.java:L783`) | `EpochMillis.fromSmsProvider(raw)` (unmodified `Long`) | Exact epoch milliseconds |
| `content://mms` (`Mms.DATE`, `Mms.DATE_SENT`) with `1 <= raw < 10_000_000_000L` | Whole seconds (`MmsProvider.java:L479`) | `EpochMillis.fromMmsProvider(raw)` $\rightarrow$ `raw * 1000L` | Second-aligned epoch milliseconds |
| `content://mms` with `raw == 0L` (e.g., absent `DATE_SENT`) | Sentinel `0` | `EpochMillis.fromMmsProvider(0L)` $\rightarrow$ `EpochMillis.ZERO` (`0L`) | `0` |
| `content://mms` with `raw >= 10_000_000_000L` (legacy/OEM ms row) | Milliseconds | Guard skips `* 1000L` $\rightarrow$ `EpochMillis(raw)` | Exact epoch milliseconds (no overflow) |

### Egress Conversion (`MessageMeta` $\rightarrow$ `Telephony`)
When inserting or restoring messages into the system Telephony provider:
- **`content://sms`:** Persist `dateMillis` / `receivedAt.value` and `dateSentMillis` / `sentAt.value` directly in milliseconds (`ContentValues.putSmsTimestamps`).
- **`content://mms`:** Divide `EpochMillis` by `1000L` via `EpochMillis.toMmsProviderSeconds()` (`ContentValues.putMmsDate` / `putMmsDateSent`) so `Mms.DATE` and `Mms.DATE_SENT` are stored in whole epoch seconds matching `MmsProvider.java:L479` (`EpochMillis.ZERO` writes `0L`), preserving exact `archived_mms_pdu.date_seconds` on Vault/Trash re-materialization.

### 3.1 Required Indexes, Constraints, Sorting & Retention Queries on `MessageMeta`
1. **Unique provider mapping:**
   `UNIQUE INDEX index_message_meta_protocol_provider_id ON message_meta(protocol, provider_message_id)` ensures a 1-to-1 sync row per `("SMS", sms._id)` and `("MMS", mms._id)`.
2. **Unified chronological sorting (`SPEC.md` Section 4.2):**
   - `INDEX index_message_meta_conversation_received_at ON message_meta(conversation_id, received_at DESC)`
   - `INDEX index_message_meta_received_at ON message_meta(received_at DESC)`
   Because MMS dates are normalized to `EpochMillis` before insertion, `ORDER BY received_at DESC` interleaves SMS and MMS messages accurately without pushing MMS rows back to January 1970.
3. **Retention & Recycle Bin cleanup (`SPEC.md` Sections 4.1, 4.4, and 4.9):**
   - `INDEX index_message_meta_retention ON message_meta(is_starred, received_at)`
   - OTP auto-delete (`1 / 3 / 7 / 30` days) and Promotions/Blocked/Spam cleanup (`7 / 30 / 365` days) compute `cutoffMillis = RetentionPolicy.computeCutoff(now, windowMillis).value` and enforce `WHERE is_starred = 0 AND received_at > 0 AND received_at <= :cutoffMillis`.
   - When also deleting expired MMS rows from `content://mms`, selection arguments use `RetentionPolicy.computeMmsProviderCutoffSeconds(now, windowMillis)` (`cutoffMillis / 1000L`).
4. **Restore deduplication lookup (`SPEC.md` Section 4.11):**
   - `INDEX index_message_meta_restore_fingerprint ON message_meta(restore_fingerprint)` indexes cached canonical `RestoreFingerprint` values (`restore-fingerprint:v2:sms` and `restore-fingerprint:v2:mms`) to accelerate 100k-message restore merges.

---

## 4. Multi-State Passbook Ledger Persistence (`:core:database`)

- **`FinancialAccountEntity` (`financial_accounts`)**: Separates `BANK_ACCOUNT`, `CREDIT_CARD`, `RUPAY_CREDIT_CARD` (liability with `availableCreditLimitPaise`, `totalCreditLimitPaise`, `cycleTotalSpendPaise`, `cycleUpiSpendPaise`, and optional `billingCycleDay` 1..28 added in `MIGRATION_31_32`), and `WALLET`, storing strictly masked `last4` digits and `lastSmsTimestampMillis` for `"as per last SMS on <date>"` disclosures.
- **`FinancialTransactionEntity` (`financial_transactions`)**: Persists the 5-state `FinancialTransactionState` (`POSTED_EXPENSE`, `UPCOMING_MANDATE`, `MANDATE_REGISTRATION`, `CREDIT_CARD_UPI_SPEND`, `INTERNAL_TRANSFER`), `MandateLifecycleStatus` (`NONE`, `OPEN`, `SUPERSEDED`, `EXPIRED`), `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`, 12-digit `rrn`, `merchantNormalized`, `currencyCode` (ISO-4217 code defaulting to `'INR'`, added in `MIGRATION_24_25`), `pairedSourceSmsId`, and `sourceSmsId` foreign key to `sms_message_meta`.
- **`UserTransactionOverrideEntity` (`user_transaction_overrides`)**: Stores local state reclassifications and merchant display overrides without mutating the underlying extracted SMS record.
- **`SmartReminderEntity` (`smart_reminders`)**: Syncs open 24-hour RBI AutoPay `UPCOMING_MANDATE` alerts into `:feature:reminders` and transitions them to `COMPLETED` or `EXPIRED`.

---

## 5. Implemented Vault, Trash & Sync Indexes, Foreign Keys & Retention Policies (`version = 2`)

- **`app_metadata`**: Indexed on `updated_at_epoch_millis`.
- **`message_meta`**:
  - Indexes: `storage_state`, `(thread_id, storage_state)`, `(protocol, provider_message_id)`, `purge_eligible_at_millis`.
  - Retention: `PROVIDER_BACKED` and `VAULT_OWNED` kept indefinitely until user action; `TRASH_OWNED` purged automatically when `purge_eligible_at_millis <= nowMillis` (`trashed_at_millis + 30 days`) via `TrashPurgeWorker`. Retention cutoffs for OTP/Promotions/Spam cleanup follow `RetentionPolicy.computeCutoff(now, windowMillis)`.
- **`archived_sms_envelope`, `archived_mms_pdu`, `archived_mms_addr`, `archived_mms_part`**:
  - Foreign key `message_meta_id -> message_meta(message_meta_id)` (and `archived_mms_pdu`) with `ON DELETE CASCADE`.
  - Retention: Exists strictly while parent `message_meta.storage_state` is `VAULT_OWNED` or `TRASH_OWNED`.
- **`suppression_tombstone`**:
  - Unique index on `message_meta_id` plus indexes on `(protocol, suppressed_provider_id)`, `suppressed_provider_uri`, and `envelope_fingerprint`.
  - Retention: Created atomically before `TelephonyProvider` deletion; deleted when the message is re-materialized to `PROVIDER_BACKED` or permanently purged from Vault/Trash.
- **`vaulted_thread_rule`**:
  - Primary key `thread_id`. Marks threads whose newly arriving `SMS_DELIVER` / `WAP_PUSH_DELIVER` messages are automatically transitioned into `VAULT_OWNED`.

---

## 6. Entity Specifications (All 25 Section 6 Entities + Bootstrap Metadata)

| # | Table (`Entity`) | Primary Key | Key Columns & Foreign Keys | Indexes | Validation & Retention Policy |
|---|---|---|---|---|---|
| 0 | `app_metadata` (`AppMetadataEntity`) *(Implemented)* | `metadata_key TEXT` | `metadata_value TEXT` | `idx_app_metadata_updated` | Non-sensitive schema/sync watermarks; retained until app reset. |
| 1 | `conversations` (`Conversation`) | `conversation_id INTEGER` | `system_thread_id INTEGER`, `primary_sender_id FK`, `folder_id FK?`, `default_sub_id INTEGER?`, `last_message_at INTEGER`, `is_pinned`, `is_archived`, `is_muted`, `is_private`, `deleted_at_epoch_millis?` | `UNIQUE(system_thread_id)`, `idx_conv_archived_pinned`, `idx_conv_deleted` | Recycle Bin rows (`deleted_at != null`) purged after 30 days; starred threads exempt from auto-cleanup. |
| 2 | `senders` (`Sender`) | `sender_id INTEGER` | `normalized_address TEXT`, `trai_prefix TEXT?`, `trai_principal TEXT?`, `trai_suffix CHAR(1)?`, `contact_ref_id FK?`, `is_favorite` | `UNIQUE(normalized_address)`, `idx_sender_trai_principal` | Non-empty normalized ITU-T E.164 (`+91...`, including `1800`/`1860` toll-free), verbatim short code (`<= 6` digits or `7`–`8`-digit Indian `5`-series), or uppercase alphanumeric TRAI sender ID; retained while referenced. |
| 3 | `contact_refs` (`ContactRef`) | `contact_ref_id INTEGER` | `system_lookup_key TEXT`, `display_name TEXT`, `photo_uri TEXT?` | `UNIQUE(system_lookup_key)` | Cached only when `READ_CONTACTS` granted; wiped immediately if permission revoked or user clears cache. |
| 4 | `message_meta` (`MessageMetaEntity`) *(Implemented)* | `message_meta_id INTEGER` | `protocol TEXT` (`SMS`/`MMS`), `provider_message_id INTEGER?`, `thread_id`, `storage_state` (`PROVIDER_BACKED`/`VAULT_OWNED`/`TRASH_OWNED`), `origin_before_trash`, `timestamp_millis`, `trashed_at_millis`, `purge_eligible_at_millis` | `storage_state`, `(thread_id, storage_state)`, `(protocol, provider_message_id)`, `purge_eligible_at_millis` | Normalized millisecond `EpochMillis`; `TRASH_OWNED` 30-day retention (`TrashPurgeWorker`); `archived_sms_envelope`, `archived_mms_pdu/addr/part`, & `suppression_tombstone` cascade with Vault/Trash items. |
| 5 | `attachment_meta` / `archived_mms_part` *(Implemented)* | `archived_part_id INTEGER` | `message_meta_id FK` (`ON DELETE CASCADE`), `seq_order INTEGER`, `ct TEXT`, `encrypted_file_relative_path`, `plaintext_sha256 TEXT`, `plaintext_byte_size INTEGER` | `idx_att_message` | Streamed Tink `AES256_GCM_HKDF_1MB` ciphertext with `fd.sync()` & SHA-256 read-back verification before provider delete. |
| 6 | `categories` (`Category`) | `category_code TEXT` | `PERSONAL`, `TRANSACTIONS`, `PROMOTIONS`, `SPAM`, `GENERAL`, `sort_order INTEGER` | PK | Seeded immutable enum lookup table. |
| 7 | `labels` (`Label`) | `label_code TEXT` | `Banking`, `Financial Transaction`, `OTP`, `Bill`, `Travel`, `Shopping`, `Delivery`, `Appointment`, `Government`, `Education`, `Healthcare`, `Utility`, `Telecom`, `Insurance`, `Loan`, `Marketing`, `Offer` | PK | Seeded multi-valued label taxonomy (`SPEC.md` Section 4.3). |
| 8 | `message_labels` (`MessageLabel`) | `(message_id, label_code)` | `message_id FK` (`CASCADE`), `label_code FK`, `confidence REAL` | `idx_msg_label_code` | `confidence` in `0.0..1.0`; cascades with `message_meta`. |
| 9 | `classification_results` / `classification_audit_records` *(Implemented)* | `messageId TEXT` | `category`, `labelsCsv`, `transactionScore`, `promotionScore`, `confidence`, `winningRuleId`, `normalizedTemplateHash` | `idx_cls_category` | Below confidence threshold maps to `GENERAL`, **never** `SPAM`; zero raw SMS text persisted. |
| 10 | `user_corrections` / `single_message_overrides` *(Implemented)* | `messageId TEXT` | `targetCategory TEXT`, `customFolderName TEXT?`, `updatedAtEpochMs` | PK | Retained until deleted by user; exported in E2E backups. |
| 11 | `sender_rules` / `scoped_move_rules` *(Implemented)* | `ruleId TEXT` (UUID) | `normalizedSender`, `scope` (`SIMILAR_MESSAGES`/`ALL_NON_OTP`), `targetCategory`, `normalizedTemplateHash`, `scopedCompositeKey` | `UNIQUE(scopedCompositeKey)` | Scoped user rules always preserve transactional OTP/debit safety guard. |
| 12 | `folders` (`Folder`) | `folder_id TEXT` (UUID) | `display_name TEXT`, `icon_key TEXT`, `show_chip INTEGER` | `UNIQUE(display_name)` | Custom user folders; deleting a folder unassigns threads without deleting messages. |
| 13 | `favorites` (`Favorite`) | `favorite_id INTEGER` | `target_type TEXT` (`CONVERSATION`/`SENDER`/`MESSAGE`), `target_ref_id INTEGER` | `UNIQUE(target_type, target_ref_id)` | Exempts target messages from OTP/Promotions/Blocked auto-cleanup. |
| 14 | `blocked_senders` (`BlockedSender`) | `block_id TEXT` (UUID) | `block_type TEXT` (`NUMBER`, `HEADER`, `KEYWORD`, `PREFIX`), `pattern TEXT` | `UNIQUE(block_type, pattern)` | Segregates incoming messages silently; never auto-deletes unless cleanup rule enabled. |
| 15 | `spam_records` (`SpamRecord`) | `message_id FK` | `scam_flags_mask INTEGER`, `reason_codes_json TEXT`, `user_verdict TEXT?` (`SPAM`/`NOT_SPAM`) | `idx_spam_verdict` | Optional cleanup after off / 7d / 30d / 365d (starred exempt). |
| 16 | `otp_records` (`OtpRecord`) | `message_id FK` | `otp_ciphertext BLOB` (or masked after expiry), `service_name TEXT`, `expires_at_epoch_millis`, `copied_at_epoch_millis?` | `idx_otp_expires` | Redacted as `••••••` in unencrypted exports; optional auto-delete off / 1 / 3 / 7 / 30 days (starred exempt). |
| 17 | `reminders` / `smart_reminders` (`ReminderEntity` / `SmartReminderEntity`) *(Implemented)* | `reminder_id TEXT` (UUID) | `source_message_id` / `source_sms_id FK?`, `linked_transaction_id FK?`, `matched_transaction_id TEXT?` (v27), `reminder_type TEXT`, `title TEXT`, `provider_name TEXT?`, `event_epoch_millis` / `due_at_epoch_millis`, `amount_paise INTEGER?`, `reference_code` / `umn_or_mandate_ref TEXT?`, `account_last4 TEXT?`, `status` / `state TEXT` (`SUGGESTED`/`ACTIVE`/`COMPLETED`/`EXPIRED`/`DISMISSED`), `recurrence_rule TEXT?`, `user_modified_at_epoch_millis INTEGER?` | `idx_rem_status_time`, `idx_rem_source_msg` | Uncertain extractions stay `SUGGESTED` until confirmed; AutoPay `UPCOMING_MANDATE` alerts sync automatically (`ACTIVE` -> `COMPLETED` or `EXPIRED`); settled Passbook payments auto-reconcile matching open bill reminders and record `matched_transaction_id`; stored strictly in credential-encrypted SQLCipher DB and hydrated on `ACTION_USER_UNLOCKED`. |
| 18 | `reminder_schedules` (`ReminderScheduleEntity`) *(Implemented)* | `schedule_id TEXT` (UUID) | `reminder_id FK` (`CASCADE`), `trigger_epoch_millis`, `exact_alarm_granted INTEGER`, `fired_at_epoch_millis?`, `fired_in_direct_boot INTEGER`, `snoozed_until_millis?` | `idx_rem_sched_reminder`, `idx_rem_sched_trigger` | Reconciled on app startup, foreground resume, `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, `ACTION_USER_UNLOCKED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED`, and `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`. |
| 19 | `financial_accounts` (`FinancialAccountEntity`) *(Implemented)* | `account_id TEXT` | `institution TEXT`, `account_kind TEXT` (`BANK_ACCOUNT`/`CREDIT_CARD`/`RUPAY_CREDIT_CARD`/`WALLET`), `last4 TEXT`, `reported_balance_paise INTEGER?`, `available_credit_limit_paise INTEGER?`, `cycle_upi_spend_paise INTEGER`, `totalCreditLimitPaise INTEGER?` *(v32)*, `cycleTotalSpendPaise INTEGER NOT NULL DEFAULT 0` *(v32)*, `billingCycleDay INTEGER?` *(v32, 1..28)*, `last_sms_timestamp_millis` | `UNIQUE(institution, account_kind, last4)` | **Strict rule**: `last4` strictly 4 digits (`^\d{4}$`); full card/account numbers NEVER stored. |
| 20 | `financial_transactions` (`FinancialTransactionEntity`) *(Implemented)* | `id TEXT` | `source_sms_id FK`, `paired_source_sms_id?`, `account_id FK`, `state TEXT` (`POSTED_EXPENSE`/`UPCOMING_MANDATE`/`MANDATE_REGISTRATION`/`CREDIT_CARD_UPI_SPEND`/`INTERNAL_TRANSFER`), `mandate_status TEXT` (`NONE`/`OPEN`/`SUPERSEDED`/`EXPIRED`), `rrn TEXT?`, `umn_or_mandate_ref TEXT?`, `merchant_normalized TEXT`, `amount_paise INTEGER`, `currencyCode TEXT NOT NULL DEFAULT 'INR'` *(v25)* | `idx_txn_account_time`, `idx_txn_status` | 48h 12-digit `RRN` mandate matching & opt-out expiry; paired internal transfers; `user_transaction_overrides` stores local overrides; non-INR rows default/persist exact ISO-4217 currency code. |
| 21 | `offers` (`Offer`) | `offer_id TEXT` (UUID) | `source_message_id FK` (`CASCADE`), `merchant_name TEXT`, `coupon_code TEXT?`, `discount_summary TEXT`, `expires_at_epoch_millis?` | `idx_offer_expires` | Auto-hidden in UI once expired; cascades when promotional SMS is cleaned up. |
| 22 | `scheduled_messages` (`ScheduledMessageEntity`) *(Implemented)* | `schedule_uuid TEXT` (UUID) | `conversation_id INTEGER`, `recipient_address TEXT`, `recipient_display_name TEXT`, `body_text TEXT`, `sub_id INTEGER?`, `sim_label TEXT?`, `scheduled_for_epoch_millis`, `exact_alarm_granted INTEGER`, `state TEXT` (`SCHEDULED`/`PAUSED`/`AWAITING_CONFIRMATION`/`SENDING`/`SENT`/`FAILED`/`NEEDS_ATTENTION`), `attempt_count INTEGER`, `provider_message_uri TEXT?`, `recurrence_rule TEXT?` (added in v28), `recurrence_end_epoch_millis INTEGER?` (v39), `recurrence_max_occurrences INTEGER?` (v39), `recurrence_completed_count INTEGER?` (v39), `is_mms INTEGER` (v29), `mms_subject TEXT?` (v29), `group_recipients_json TEXT?` (v29), `attachment_count INTEGER` (v29), `mms_transfer_id TEXT?` (v29), `provider_mms_id INTEGER?` (v29), `ask_before_sending INTEGER NOT NULL DEFAULT 0` (v82) | `idx_sched_state_time`, `idx_sched_state_conv_time`, `idx_sched_provider_mms_id` | **Idempotency & custody rule**: state transitions to `SENDING` on disk **before** calling `SmsManager` or `MmsTransportCoordinator`, with `provider_message_uri` / `provider_mms_id` tracking delivery outcomes; stuck `SENDING` after reboot or partial segment failure transitions to `NEEDS_ATTENTION` so completed parts are **never sent twice**. When `ask_before_sending` is `1`, due triggers transition `SCHEDULED` rows to `AWAITING_CONFIRMATION` instead of `SENDING` and post a confirmation alert until the user confirms, snoozes, or cancels. Recurring messages store a canonical RFC 5545 `recurrence_rule`, optional `recurrence_end_epoch_millis` / `recurrence_max_occurrences`, and `recurrence_completed_count`, stopping automatic rescheduling once completed sends reach the cap or the next occurrence exceeds the end timestamp. `PAUSED` schedules suspend Direct Boot triggers and never fire until resumed. |
| 22b | `scheduled_message_parts` (`ScheduledMessagePartEntity`) *(Implemented)* | `(schedule_uuid TEXT, part_index INTEGER)` | `schedule_uuid FK` (`ON DELETE CASCADE`), `total_parts INTEGER`, `char_start_offset INTEGER`, `char_end_offset INTEGER`, `state TEXT` (`QUEUED`/`DISPATCHED_TO_RADIO`/`SENT`/`FAILED`), `request_code INTEGER`, `attempt_count INTEGER`, `dispatched_at_epoch_millis?`, `completed_at_epoch_millis?`, `radio_result_code?`, `failure_reason?` | `idx_sched_parts_uuid`, `idx_sched_parts_state`, `idx_sched_parts_req_code` | Tracks every SMS segment (or single MMS dispatch attempt) independently across `QUEUED` -> `DISPATCHED_TO_RADIO` -> `SENT`/`FAILED`. Deterministic `request_code` per `(schedule_uuid, part_index)` survives process death; `Retry Failed Parts` transmits **only** `FAILED` segments without resending `SENT` parts. |
| 22c | `scheduled_message_attachments` (`ScheduledMessageAttachmentEntity`) *(Implemented, v29)* | `attachment_uuid TEXT` (UUID) | `schedule_uuid FK` (`ON DELETE CASCADE`), `sort_order INTEGER`, `content_type TEXT`, `display_name TEXT`, `relative_file_path TEXT`, `plaintext_sha256 TEXT`, `ciphertext_sha256 TEXT`, `plaintext_byte_size INTEGER`, `associated_data TEXT`, `created_at_epoch_millis INTEGER` | `idx_sched_att_uuid` | Stores metadata and integrity checksums for encrypted `.tink` attachments staged in app-private `filesDir/scheduled_mms_attachments/` via `TinkStreamingAttachmentCrypto`. Files are deleted on send completion, cancellation, or full database erasure, and preserved on edit/reschedule/retry. |
| 22d | `scheduled_message_recipients` (`ScheduledMessageRecipientEntity`) *(Implemented, v34)* | `(schedule_uuid TEXT, normalized_address_key TEXT)` | `schedule_uuid FK` (`ON DELETE CASCADE`), `normalized_address_key TEXT` | `idx_sched_recip_addr_uuid` (`normalized_address_key`, `schedule_uuid`) | Added non-destructively in `MIGRATION_33_34` with safe backfill across `recipient_address` and decoded `group_recipients_json` using `SenderAddressNormalizer.DEFAULT`. Synchronized transactionally on every scheduled SMS/MMS insert and update so all `ScheduledMessageLedgerDao` SQL `NOT EXISTS` vault isolation queries filter formatted recipient numbers and Group MMS members via indexed lookups. |
| 23 | `backup_records` (`BackupRecord`) | `backup_id TEXT` (UUID) | `destination TEXT` (`LOCAL_SAF`/`GOOGLE_DRIVE`), `archive_uri_or_file_id TEXT`, `byte_size INTEGER`, `sha256_checksum TEXT`, `kdf_algorithm TEXT`, `verified INTEGER`, `status TEXT` | `idx_backup_created` | Stores verification audit trail; never stores backup passphrase or recovery key. |
| 24 | `search_history` / `recent_search_queries` (`RecentSearchQueryEntity`) *(Implemented v5)* | `normalized_query TEXT` | `query_text TEXT`, `last_used_epoch_millis INTEGER` | `index_recent_search_queries_last_used_epoch_millis` | Stored strictly inside encrypted SQLCipher DB (`MIGRATION_4_5`); user can delete individual entries or clear all; never written to logs. |
| 25 | `user_settings` (`UserSetting`) | `setting_key TEXT` | `setting_value_json TEXT`, `sensitivity_tier TEXT` | PK | Complements Proto DataStore for transactional settings included in E2E backups. |
| 26 | `block_rules` (`BlockRuleEntity`) *(Implemented v5; `is_enabled` added v49)* | `rule_id TEXT` | `rule_type TEXT` (`SENDER`/`HEADER`/`PREFIX`/`KEYWORD`), `pattern TEXT`, `normalized_pattern TEXT`, `created_at_epoch_millis`, `updated_at_epoch_millis`, `is_enabled INTEGER NOT NULL DEFAULT 1` *(v49)* | `UNIQUE(rule_type, normalized_pattern)`, `index_block_rules_created_at_epoch_millis` | Added non-destructively in `MIGRATION_4_5` (`is_enabled` added in `MIGRATION_48_49`); backs `:feature:blocking` without auto-deleting carrier SMS. |
| 27 | `custom_folders` (`CustomFolderEntity`) *(Implemented v5; icons, colors & order added v50)* | `folder_id TEXT` | `display_name TEXT`, `normalized_name TEXT`, `created_at_epoch_millis`, `updated_at_epoch_millis`, `icon_key TEXT?` *(v50)*, `accent_color_key TEXT?` *(v50)*, `sort_order INTEGER NOT NULL DEFAULT 0` *(v50)* | `UNIQUE(normalized_name)`, `index_custom_folders_updated_at_epoch_millis` | Added non-destructively in `MIGRATION_4_5` (`icon_key`, `accent_color_key`, and alphabetically backfilled `sort_order` added in `MIGRATION_49_50`); backs user-named custom folders with optional icons, accent colors, and custom tab order. |
| 28 | `starred_messages` (`StarredMessageEntity`) *(Implemented v6)* | `message_id TEXT` | `starred_at_epoch_millis INTEGER` | `index_starred_messages_starred_at_epoch_millis` | Added non-destructively in `MIGRATION_5_6`; persists starred message IDs across sessions. |
| 29 | `passbook_recurring_commitments` (`PassbookRecurringCommitmentEntity`) *(Implemented v33; reminder columns added v74)* | `merchant_key TEXT` | `lifecycle_state TEXT` (`ACTIVE`/`PAUSED`/`CANCELLED`), `remaining_installments INTEGER?`, `cadence_override TEXT?`, `commitment_kind_override TEXT?`, `updated_at_epoch_millis INTEGER`, `reminder_enabled INTEGER NOT NULL DEFAULT 1` *(v74)*, `reminder_lead_days INTEGER?` *(v74)* | `index_passbook_recurring_commitments_lifecycle_state`, `index_passbook_recurring_commitments_updated_at_epoch_millis` | Added non-destructively in `MIGRATION_32_33` (reminder columns added in `MIGRATION_73_74`); persists local recurring commitment lifecycle state, EMI remaining installments, reminder lead-time/toggle settings, and user overrides inside SQLCipher; cleared automatically on full database erasure (`clearAllTables()`). |
