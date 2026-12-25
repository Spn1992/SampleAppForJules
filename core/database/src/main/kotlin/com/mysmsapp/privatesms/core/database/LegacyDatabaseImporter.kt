package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.Cursor
import androidx.core.content.edit
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of executing [LegacyDatabaseImporter.importIfNeeded].
 */
sealed interface LegacyImportResult {
    data object AlreadyCompleted : LegacyImportResult

    data object NoLegacyDatabasesFound : LegacyImportResult

    data class Migrated(
        val smsMessageCount: Int,
        val financialAccountCount: Int,
        val financialTransactionCount: Int,
        val userOverrideCount: Int,
        val smartReminderCount: Int,
        val scopedMoveRuleCount: Int,
        val singleMessageOverrideCount: Int,
        val classificationAuditCount: Int,
        val deletedLegacyFiles: List<String>,
    ) : LegacyImportResult
}

/**
 * Abstraction for opening a legacy SQLCipher/SQLite database file read-only during migration.
 * Production uses [SqlCipherLegacyDatabaseOpener]; Robolectric tests can supply a host SQLite opener.
 */
fun interface LegacyDatabaseOpener {
    fun openReadOnly(
        databaseFile: File,
        databaseName: String,
    ): SupportSQLiteOpenHelper?
}

/**
 * Abstraction for cleaning up legacy Keystore aliases and wrapped key SharedPreferences
 * strictly after row commit and count verification succeed.
 */
fun interface LegacyKeyCleanup {
    fun cleanupLegacyKeys()
}

/**
 * Production opener that unlocks `rupeevault_passbook_encrypted.db` with its legacy
 * `rupeevault_sqlcipher_master_v1` Keystore-wrapped key and `private_sms_intelligence.db`
 * with the canonical [DatabaseKeyProvider].
 */
class SqlCipherLegacyDatabaseOpener(
    private val context: Context,
    private val keyProvider: DatabaseKeyProvider,
) : LegacyDatabaseOpener {
    override fun openReadOnly(
        databaseFile: File,
        databaseName: String,
    ): SupportSQLiteOpenHelper? {
        if (!databaseFile.exists() || databaseFile.length() == 0L) return null
        val passphrase =
            when (databaseName) {
                LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME -> unwrapRupeeVaultLegacyKey() ?: return null
                LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME -> keyProvider.getOrCreateDatabaseKey()
                else -> return null
            }
        System.loadLibrary("sqlcipher")
        val factory = SupportOpenHelperFactory(passphrase)
        val config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(databaseFile.absolutePath)
                .callback(ReadOnlyPassthroughCallback())
                .build()
        return factory.create(config)
    }

    internal fun unwrapRupeeVaultLegacyKey(secretKeyProvider: () -> SecretKey? = ::loadLegacySecretKey): ByteArray? {
        val prefs = context.getSharedPreferences(LEGACY_RUPEEVAULT_PREFS, Context.MODE_PRIVATE)
        val ciphertextB64 = prefs.getString(LEGACY_WRAPPED_SECRET_KEY, null) ?: return null
        val ivB64 = prefs.getString(LEGACY_WRAPPED_IV_KEY, null) ?: return null
        val secretKey = secretKeyProvider() ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey,
            GCMParameterSpec(128, decodeLegacyBase64(ivB64)),
        )
        return cipher.doFinal(decodeLegacyBase64(ciphertextB64))
    }

    private fun loadLegacySecretKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(LEGACY_RUPEEVAULT_KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.secretKey
            ?: (keyStore.getKey(LEGACY_RUPEEVAULT_KEYSTORE_ALIAS, null) as? SecretKey)
    }

    private class ReadOnlyPassthroughCallback : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) = Unit

        override fun onUpgrade(
            db: SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int,
        ) = Unit

        override fun onDowngrade(
            db: SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int,
        ) = Unit
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val LEGACY_RUPEEVAULT_KEYSTORE_ALIAS = "rupeevault_sqlcipher_master_v1"
        const val LEGACY_RUPEEVAULT_PREFS = "rupeevault_key_envelope"
        const val LEGACY_WRAPPED_SECRET_KEY = "wrapped_db_secret"
        const val LEGACY_WRAPPED_IV_KEY = "wrapped_db_iv"
        private const val BASE64_WHITESPACE = " \n\r\t"

        internal fun decodeLegacyBase64(encoded: String): ByteArray =
            Base64.getDecoder().decode(encoded.filterNot { it in BASE64_WHITESPACE })
    }
}

class AndroidLegacyKeyCleanup(
    private val context: Context,
) : LegacyKeyCleanup {
    override fun cleanupLegacyKeys() {
        runCatching {
            context
                .getSharedPreferences(
                    SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_PREFS,
                    Context.MODE_PRIVATE,
                ).edit {
                    clear()
                }
        }
        runCatching {
            val keyStore =
                KeyStore
                    .getInstance(SqlCipherLegacyDatabaseOpener.ANDROID_KEYSTORE)
                    .apply { load(null) }
            if (keyStore.containsAlias(SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_KEYSTORE_ALIAS)) {
                keyStore.deleteEntry(SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_KEYSTORE_ALIAS)
            }
        }
    }
}

/**
 * Idempotent, offline-only legacy database importer bridging dogfooding data from
 * `rupeevault_passbook_encrypted.db` and `private_sms_intelligence.db` into the single
 * canonical `privatesms_encrypted.db`.
 *
 * Guardrails:
 * - Never deletes legacy database files or Keystore aliases until all rows commit to
 *   `privatesms_encrypted.db` AND row-count + primary-key verification checks pass.
 * - Records completion flag in `app_metadata` so subsequent launches are fast no-ops.
 */
@Singleton
class LegacyDatabaseImporter(
    private val context: Context,
    private val targetDatabase: PrivateSmsDatabase,
    private val opener: LegacyDatabaseOpener,
    private val keyCleanup: LegacyKeyCleanup,
    private val logger: AppLogger = PrivacySafeLogger(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val verifyAfterCommit: suspend (LegacyImportSnapshot) -> Boolean = { true },
) {
    internal var passbookDaoProvider: () -> PassbookDao = { targetDatabase.passbookDao() }

    @Inject
    constructor(
        @ApplicationContext context: Context,
        targetDatabase: PrivateSmsDatabase,
        keyProvider: DatabaseKeyProvider,
        logger: AppLogger,
    ) : this(
        context = context,
        targetDatabase = targetDatabase,
        opener = SqlCipherLegacyDatabaseOpener(context, keyProvider),
        keyCleanup = AndroidLegacyKeyCleanup(context),
        logger = logger,
    )

    suspend fun importIfNeeded(): LegacyImportResult =
        withContext(Dispatchers.IO) {
            val existingFlag = targetDatabase.appMetadataDao().getByKey(METADATA_KEY_IMPORT_COMPLETED)
            if (existingFlag?.metadataValue == "true") {
                return@withContext LegacyImportResult.AlreadyCompleted
            }

            val rupeeVaultFile = context.getDatabasePath(LEGACY_RUPEEVAULT_DB_NAME)
            val intelligenceFile = context.getDatabasePath(LEGACY_INTELLIGENCE_DB_NAME)
            val hasRupeeVault = rupeeVaultFile.exists() && rupeeVaultFile.length() > 0L
            val hasIntelligence = intelligenceFile.exists() && intelligenceFile.length() > 0L

            if (!hasRupeeVault && !hasIntelligence) {
                markImportCompleted(now = clockMillis())
                return@withContext LegacyImportResult.NoLegacyDatabasesFound
            }

            val snapshot =
                readLegacySnapshots(
                    rupeeVaultFile = rupeeVaultFile.takeIf { hasRupeeVault },
                    intelligenceFile = intelligenceFile.takeIf { hasIntelligence },
                )

            // Commit all imported rows atomically inside a single transaction on privatesms_encrypted.db
            targetDatabase.withTransaction {
                val ledgerDao = targetDatabase.passbookDao()
                if (snapshot.smsMessages.isNotEmpty()) {
                    ledgerDao.insertSmsMessagesIgnore(snapshot.smsMessages)
                }
                if (snapshot.accounts.isNotEmpty()) {
                    ledgerDao.insertAccountsIgnore(snapshot.accounts)
                }
                if (snapshot.transactions.isNotEmpty()) {
                    ledgerDao.insertTransactionsIgnore(snapshot.transactions)
                }
                if (snapshot.userOverrides.isNotEmpty()) {
                    ledgerDao.insertUserOverridesIgnore(snapshot.userOverrides)
                }
                if (snapshot.reminders.isNotEmpty()) {
                    ledgerDao.insertRemindersIgnore(snapshot.reminders)
                }
                if (snapshot.moveRules.isNotEmpty()) {
                    targetDatabase.scopedMoveRuleDao().insertAllIgnore(snapshot.moveRules)
                }
                if (snapshot.singleMessageOverrides.isNotEmpty()) {
                    targetDatabase.singleMessageOverrideDao().insertAllIgnore(snapshot.singleMessageOverrides)
                }
                if (snapshot.auditRecords.isNotEmpty()) {
                    targetDatabase.classificationAuditDao().insertAllIgnore(snapshot.auditRecords)
                }
            }

            // Strict post-commit count & primary-key verification BEFORE deleting legacy files or keys
            val countsVerified = verifyCommittedCountsAndKeys(snapshot)
            val customVerified = verifyAfterCommit(snapshot)
            check(countsVerified && customVerified) {
                "Legacy database import verification failed; preserving legacy database files."
            }

            markImportCompleted(now = clockMillis())

            val deletedFiles = mutableListOf<String>()
            if (hasRupeeVault) {
                deletedFiles += deleteDatabaseAndSidecars(rupeeVaultFile)
                keyCleanup.cleanupLegacyKeys()
            }
            if (hasIntelligence) {
                deletedFiles += deleteDatabaseAndSidecars(intelligenceFile)
            }

            logger.info(
                TAG,
                "legacy_db_import_completed txns=${snapshot.transactions.size} overrides=${snapshot.userOverrides.size} rules=${snapshot.moveRules.size}",
            )

            LegacyImportResult.Migrated(
                smsMessageCount = snapshot.smsMessages.size,
                financialAccountCount = snapshot.accounts.size,
                financialTransactionCount = snapshot.transactions.size,
                userOverrideCount = snapshot.userOverrides.size,
                smartReminderCount = snapshot.reminders.size,
                scopedMoveRuleCount = snapshot.moveRules.size,
                singleMessageOverrideCount = snapshot.singleMessageOverrides.size,
                classificationAuditCount = snapshot.auditRecords.size,
                deletedLegacyFiles = deletedFiles,
            )
        }

    private suspend fun markImportCompleted(now: Long) {
        targetDatabase.appMetadataDao().upsertValue(
            key = METADATA_KEY_IMPORT_COMPLETED,
            value = "true",
            nowMillis = now,
        )
    }

    private suspend fun verifyCommittedCountsAndKeys(snapshot: LegacyImportSnapshot): Boolean {
        val ledgerDao = passbookDaoProvider()
        if (ledgerDao.countMessages() < snapshot.smsMessages.size) return false
        if (ledgerDao.countAccounts() < snapshot.accounts.size) return false
        if (ledgerDao.countTransactions() < snapshot.transactions.size) return false
        if (ledgerDao.countOverrides() < snapshot.userOverrides.size) return false
        if (ledgerDao.countReminders() < snapshot.reminders.size) return false
        if (targetDatabase.scopedMoveRuleDao().countAll() < snapshot.moveRules.size) return false
        if (targetDatabase.singleMessageOverrideDao().countAll() < snapshot.singleMessageOverrides.size) return false
        if (targetDatabase.classificationAuditDao().countAll() < snapshot.auditRecords.size) return false

        val committedTxnIds = ledgerDao.getTransactionIdsSnapshot().toHashSet()
        if (!snapshot.transactions.all { it.id in committedTxnIds }) return false

        val committedOverrideIds = ledgerDao.getOverridesSnapshot().mapTo(HashSet()) { it.transactionId }
        if (!snapshot.userOverrides.all { it.transactionId in committedOverrideIds }) return false

        val committedRuleIds = targetDatabase.scopedMoveRuleDao().getAllRules().mapTo(HashSet()) { it.ruleId }
        if (!snapshot.moveRules.all { it.ruleId in committedRuleIds }) return false

        return true
    }

    private fun readLegacySnapshots(
        rupeeVaultFile: File?,
        intelligenceFile: File?,
    ): LegacyImportSnapshot {
        val smsMessages = mutableListOf<SmsMessageMetaEntity>()
        val accounts = mutableListOf<FinancialAccountEntity>()
        val transactions = mutableListOf<FinancialTransactionEntity>()
        val userOverrides = mutableListOf<UserTransactionOverrideEntity>()
        val reminders = mutableListOf<SmartReminderEntity>()
        val moveRules = mutableListOf<ScopedMoveRuleEntity>()
        val singleOverrides = mutableListOf<SingleMessageOverrideEntity>()
        val auditRecords = mutableListOf<ClassificationAuditEntity>()

        if (rupeeVaultFile != null) {
            val helper =
                opener.openReadOnly(rupeeVaultFile, LEGACY_RUPEEVAULT_DB_NAME)
                    ?: error("Unable to open legacy database $LEGACY_RUPEEVAULT_DB_NAME")
            helper.use { openHelper ->
                val db = openHelper.readableDatabase
                if (tableExists(db, "sms_message_meta")) {
                    smsMessages += readSmsMessages(db)
                }
                if (tableExists(db, "financial_accounts")) {
                    accounts += readFinancialAccounts(db)
                }
                if (tableExists(db, "financial_transactions")) {
                    transactions += readFinancialTransactions(db)
                }
                if (tableExists(db, "user_transaction_overrides")) {
                    userOverrides += readUserOverrides(db)
                }
                if (tableExists(db, "smart_reminders")) {
                    reminders += readSmartReminders(db)
                }
            }
        }

        if (intelligenceFile != null) {
            val helper =
                opener.openReadOnly(intelligenceFile, LEGACY_INTELLIGENCE_DB_NAME)
                    ?: error("Unable to open legacy database $LEGACY_INTELLIGENCE_DB_NAME")
            helper.use { openHelper ->
                val db = openHelper.readableDatabase
                if (tableExists(db, "scoped_move_rules")) {
                    moveRules += readScopedMoveRules(db)
                }
                if (tableExists(db, "single_message_overrides")) {
                    singleOverrides += readSingleMessageOverrides(db)
                }
                if (tableExists(db, "classification_audit_records")) {
                    auditRecords += readClassificationAudits(db)
                }
            }
        }

        return LegacyImportSnapshot(
            smsMessages = smsMessages,
            accounts = accounts,
            transactions = transactions,
            userOverrides = userOverrides,
            reminders = reminders,
            moveRules = moveRules,
            singleMessageOverrides = singleOverrides,
            auditRecords = auditRecords,
        )
    }

    private fun tableExists(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Boolean {
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(tableName)).use { cursor ->
            return cursor.moveToFirst()
        }
    }

    private fun readSmsMessages(db: SupportSQLiteDatabase): List<SmsMessageMetaEntity> {
        val rows = mutableListOf<SmsMessageMetaEntity>()
        db.query("SELECT * FROM sms_message_meta").use { c ->
            while (c.moveToNext()) {
                rows +=
                    SmsMessageMetaEntity(
                        smsId = c.str("smsId"),
                        senderAddress = c.str("senderAddress"),
                        previewBody = c.str("previewBody"),
                        timestampEpochMillis = c.lng("timestampEpochMillis"),
                        simSlot = c.int("simSlot"),
                        category = c.str("category"),
                        createdAt = c.lng("createdAt"),
                        updatedAt = c.lng("updatedAt"),
                    )
            }
        }
        return rows
    }

    private fun readFinancialAccounts(db: SupportSQLiteDatabase): List<FinancialAccountEntity> {
        val rows = mutableListOf<FinancialAccountEntity>()
        db.query("SELECT * FROM financial_accounts").use { c ->
            while (c.moveToNext()) {
                val cycleUpiSpendPaise = c.lng("cycleUpiSpendPaise")
                rows +=
                    FinancialAccountEntity(
                        accountId = c.str("accountId"),
                        institution = c.str("institution"),
                        displayName = c.str("displayName"),
                        accountKind = AccountKind.valueOf(c.str("accountKind")),
                        last4 = c.str("last4"),
                        reportedBalancePaise = c.lngOrNull("reportedBalancePaise"),
                        availableCreditLimitPaise = c.lngOrNull("availableCreditLimitPaise"),
                        totalCreditLimitPaise = c.lngOrNull("totalCreditLimitPaise")?.takeIf { it > 0L },
                        cycleUpiSpendPaise = cycleUpiSpendPaise,
                        cycleTotalSpendPaise = c.lngOrNull("cycleTotalSpendPaise") ?: cycleUpiSpendPaise,
                        billingCycleDay = c.intOrNull("billingCycleDay")?.takeIf { it in 1..28 },
                        lastSmsTimestampMillis = c.lng("lastSmsTimestampMillis"),
                        lastSmsId = c.str("lastSmsId"),
                        createdAt = c.lng("createdAt"),
                        updatedAt = c.lng("updatedAt"),
                    )
            }
        }
        return rows
    }

    private fun readFinancialTransactions(db: SupportSQLiteDatabase): List<FinancialTransactionEntity> {
        val rows = mutableListOf<FinancialTransactionEntity>()
        db.query("SELECT * FROM financial_transactions").use { c ->
            while (c.moveToNext()) {
                rows +=
                    FinancialTransactionEntity(
                        id = c.str("id"),
                        sourceSmsId = c.str("sourceSmsId"),
                        pairedSourceSmsId = c.strOrNull("pairedSourceSmsId"),
                        accountId = c.str("accountId"),
                        counterpartyAccountId = c.strOrNull("counterpartyAccountId"),
                        institution = c.str("institution"),
                        accountKind = AccountKind.valueOf(c.str("accountKind")),
                        last4 = c.str("last4"),
                        counterpartyLast4 = c.strOrNull("counterpartyLast4"),
                        state = FinancialTransactionState.valueOf(c.str("state")),
                        mandateStatus = MandateLifecycleStatus.valueOf(c.str("mandateStatus")),
                        supersededByTransactionId = c.strOrNull("supersededByTransactionId"),
                        matchedMandateId = c.strOrNull("matchedMandateId"),
                        umnOrMandateRef = c.strOrNull("umnOrMandateRef"),
                        rrn = c.strOrNull("rrn"),
                        merchantRaw = c.str("merchantRaw"),
                        merchantNormalized = c.str("merchantNormalized"),
                        merchantDisplayName = c.str("merchantDisplayName"),
                        amountPaise = c.lng("amountPaise"),
                        maxMandateCapPaise = c.lngOrNull("maxMandateCapPaise"),
                        scheduledDebitEpochMillis = c.lngOrNull("scheduledDebitEpochMillis"),
                        occurredAtEpochMillis = c.lng("occurredAtEpochMillis"),
                        paymentRail = PaymentRail.valueOf(c.str("paymentRail")),
                        direction = TransactionDirection.valueOf(c.str("direction")),
                        reportedBalanceAfterPaise = c.lngOrNull("reportedBalanceAfterPaise"),
                        availableLimitAfterPaise = c.lngOrNull("availableLimitAfterPaise"),
                        confidence = c.flt("confidence"),
                        userOverridden = c.int("userOverridden") != 0,
                        createdAt = c.lng("createdAt"),
                        updatedAt = c.lng("updatedAt"),
                        currencyCode =
                            c
                                .getColumnIndex("currencyCode")
                                .takeIf { it >= 0 && !c.isNull(it) }
                                ?.let { c.getString(it) }
                                ?.takeIf { it.isNotBlank() }
                                ?: com.mysmsapp.privatesms.core.model.FinancialTransaction.DEFAULT_CURRENCY_CODE,
                    )
            }
        }
        return rows
    }

    private fun readUserOverrides(db: SupportSQLiteDatabase): List<UserTransactionOverrideEntity> {
        val rows = mutableListOf<UserTransactionOverrideEntity>()
        db.query("SELECT * FROM user_transaction_overrides").use { c ->
            while (c.moveToNext()) {
                rows +=
                    UserTransactionOverrideEntity(
                        transactionId = c.str("transactionId"),
                        overriddenState = c.strOrNull("overriddenState")?.let(FinancialTransactionState::valueOf),
                        overriddenMerchantName = c.strOrNull("overriddenMerchantName"),
                        updatedAtEpochMillis = c.lng("updatedAtEpochMillis"),
                    )
            }
        }
        return rows
    }

    private fun readSmartReminders(db: SupportSQLiteDatabase): List<SmartReminderEntity> {
        val rows = mutableListOf<SmartReminderEntity>()
        db.query("SELECT * FROM smart_reminders").use { c ->
            while (c.moveToNext()) {
                rows +=
                    SmartReminderEntity(
                        reminderId = c.str("reminderId"),
                        sourceSmsId = c.str("sourceSmsId"),
                        linkedTransactionId = c.str("linkedTransactionId"),
                        title = c.str("title"),
                        provider = c.str("provider"),
                        amountPaise = c.lng("amountPaise"),
                        dueAtEpochMillis = c.lng("dueAtEpochMillis"),
                        umnOrMandateRef = c.strOrNull("umnOrMandateRef"),
                        accountLast4 = c.str("accountLast4"),
                        state = ReminderLifecycleState.valueOf(c.str("state")),
                        createdAt = c.lng("createdAt"),
                        updatedAt = c.lng("updatedAt"),
                    )
            }
        }
        return rows
    }

    private fun readScopedMoveRules(db: SupportSQLiteDatabase): List<ScopedMoveRuleEntity> {
        val rows = mutableListOf<ScopedMoveRuleEntity>()
        db.query("SELECT * FROM scoped_move_rules").use { c ->
            while (c.moveToNext()) {
                rows +=
                    ScopedMoveRuleEntity(
                        ruleId = c.str("ruleId"),
                        normalizedSender = c.str("normalizedSender"),
                        displaySender = c.str("displaySender"),
                        scope = c.str("scope"),
                        targetCategory = c.str("targetCategory"),
                        customFolderName = c.strOrNull("customFolderName"),
                        normalizedTemplateHash = c.str("normalizedTemplateHash"),
                        scopedCompositeKey = c.str("scopedCompositeKey"),
                        intentLabelsCsv = c.str("intentLabelsCsv"),
                        createdAtEpochMs = c.lng("createdAtEpochMs"),
                        updatedAtEpochMs = c.lng("updatedAtEpochMs"),
                    )
            }
        }
        return rows
    }

    private fun readSingleMessageOverrides(db: SupportSQLiteDatabase): List<SingleMessageOverrideEntity> {
        val rows = mutableListOf<SingleMessageOverrideEntity>()
        db.query("SELECT * FROM single_message_overrides").use { c ->
            while (c.moveToNext()) {
                rows +=
                    SingleMessageOverrideEntity(
                        messageId = c.str("messageId"),
                        targetCategory = c.str("targetCategory").trim().uppercase(Locale.ROOT),
                        customFolderName = c.strOrNull("customFolderName"),
                        updatedAtEpochMs = c.lng("updatedAtEpochMs"),
                    )
            }
        }
        return rows
    }

    private fun readClassificationAudits(db: SupportSQLiteDatabase): List<ClassificationAuditEntity> {
        val rows = mutableListOf<ClassificationAuditEntity>()
        db.query("SELECT * FROM classification_audit_records").use { c ->
            while (c.moveToNext()) {
                rows +=
                    ClassificationAuditEntity(
                        messageId = c.str("messageId"),
                        category = c.str("category"),
                        customFolderName = c.strOrNull("customFolderName"),
                        labelsCsv = c.str("labelsCsv"),
                        transactionScore = c.dbl("transactionScore"),
                        promotionScore = c.dbl("promotionScore"),
                        confidence = c.dbl("confidence"),
                        traiSuffix = c.str("traiSuffix"),
                        traiPriorWeight = c.dbl("traiPriorWeight"),
                        winningRuleId = c.str("winningRuleId"),
                        rulePackVersion = c.str("rulePackVersion"),
                        normalizedTemplateHash = c.str("normalizedTemplateHash"),
                        phishingFlagged = c.int("phishingFlagged") != 0,
                        passbookEligible = c.int("passbookEligible") != 0,
                        visibleInAllMessages = c.int("visibleInAllMessages") != 0,
                        evaluatedAtEpochMs = c.lng("evaluatedAtEpochMs"),
                    )
            }
        }
        return rows
    }

    private fun deleteDatabaseAndSidecars(dbFile: File): List<String> {
        val deleted = mutableListOf<String>()
        val candidates =
            listOf(
                dbFile,
                File("${dbFile.absolutePath}-wal"),
                File("${dbFile.absolutePath}-shm"),
                File("${dbFile.absolutePath}-journal"),
            )
        for (file in candidates) {
            if (file.exists() && file.delete()) {
                deleted += file.name
            }
        }
        return deleted
    }

    private fun Cursor.str(col: String): String = getString(getColumnIndexOrThrow(col))

    private fun Cursor.strOrNull(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx < 0 || isNull(idx)) null else getString(idx)
    }

    private fun Cursor.lng(col: String): Long = getLong(getColumnIndexOrThrow(col))

    private fun Cursor.lngOrNull(col: String): Long? {
        val idx = getColumnIndex(col)
        return if (idx < 0 || isNull(idx)) null else getLong(idx)
    }

    private fun Cursor.int(col: String): Int = getInt(getColumnIndexOrThrow(col))

    private fun Cursor.intOrNull(col: String): Int? {
        val idx = getColumnIndex(col)
        return if (idx < 0 || isNull(idx)) null else getInt(idx)
    }

    private fun Cursor.flt(col: String): Float = getFloat(getColumnIndexOrThrow(col))

    private fun Cursor.dbl(col: String): Double = getDouble(getColumnIndexOrThrow(col))

    companion object {
        private const val TAG = "LegacyDatabaseImporter"
        const val LEGACY_RUPEEVAULT_DB_NAME = "rupeevault_passbook_encrypted.db"
        const val LEGACY_INTELLIGENCE_DB_NAME = "private_sms_intelligence.db"
        const val METADATA_KEY_IMPORT_COMPLETED = "legacy_db_import_v1_completed"
    }
}

data class LegacyImportSnapshot(
    val smsMessages: List<SmsMessageMetaEntity>,
    val accounts: List<FinancialAccountEntity>,
    val transactions: List<FinancialTransactionEntity>,
    val userOverrides: List<UserTransactionOverrideEntity>,
    val reminders: List<SmartReminderEntity>,
    val moveRules: List<ScopedMoveRuleEntity>,
    val singleMessageOverrides: List<SingleMessageOverrideEntity>,
    val auditRecords: List<ClassificationAuditEntity>,
)
