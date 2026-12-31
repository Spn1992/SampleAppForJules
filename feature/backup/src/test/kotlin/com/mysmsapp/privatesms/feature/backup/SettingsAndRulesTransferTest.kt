package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
class SettingsAndRulesTransferTest {
    private lateinit var database: PrivateSmsDatabase

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun sampleSensitiveSettingsMap(): Map<String, String> =
        mapOf(
            "theme_preference" to "AMOLED",
            "default_inbox_tab" to "PERSONAL",
            "vault_pin_hash" to "SECRET_HASH",
            "sqlcipher_key" to "SECRET_KEY",
            "drive_oauth_token" to "SECRET_TOKEN",
            "vault_locked_threads" to "1,2,3",
            "passbook_hidden_accounts" to "acct_1",
            "unknown_unlisted_key" to "should_not_export",
        )

    private fun sampleBundleWithSensitiveKeys(): StandaloneSettingsAndRulesBundle =
        StandaloneSettingsAndRulesBundle(
            exportedAtEpochMillis = 1_700_000_000_000L,
            settings = sampleSensitiveSettingsMap(),
            customFolders =
                listOf(
                    CustomFolderBackupRecord("f1", "Work", "work", 100L, 100L, "briefcase", "blue", 1),
                ),
            senderRules =
                listOf(
                    ScopedSenderRuleBackupRecord(
                        ruleId = "sr1",
                        normalizedSender = "alerts@bank.example",
                        displaySender = "Bank Alerts",
                        targetCategory = "TRANSACTIONS",
                        scope = "FUTURE_MESSAGES",
                        customFolderName = "Work",
                        scopedCompositeKey = "alerts@bank.example|FUTURE_MESSAGES",
                        createdAtEpochMs = 100L,
                        updatedAtEpochMs = 100L,
                    ),
                ),
            keywordSortingRules =
                listOf(
                    KeywordSortingRuleBackupRecord("kr1", "invoice", "TRANSACTIONS", "Work", "CONTAINS", true, 0, 100L, 100L),
                ),
            blockRules =
                listOf(
                    BlockRuleBackupRecord("br1", "EXACT_SENDER", "+1 555-999-0000", "+15559990000", 100L, 100L, true),
                ),
            trustedSenders =
                listOf(
                    TrustedSenderBackupRecord("ts1", "+15551112222", "+15551112222", "Mom", 100L, 100L),
                ),
        )

    @Test
    fun codec_roundTrip_preservesAllowlistedSettingsAndStripsSecretsAndVaultMetadata() {
        val encoded = SettingsAndRulesTransferCodec.encodeToJson(sampleBundleWithSensitiveKeys())
        assertFalse(encoded.contains("SECRET_HASH"))
        assertFalse(encoded.contains("SECRET_KEY"))
        assertFalse(encoded.contains("SECRET_TOKEN"))
        assertFalse(encoded.contains("vault_locked_threads"))
        assertFalse(encoded.contains("passbook_hidden_accounts"))
        assertFalse(encoded.contains("unknown_unlisted_key"))

        val parsed = SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(encoded.toByteArray()))
        assertTrue(parsed is StandaloneSettingsParseOutcome.Success)
        val success = parsed as StandaloneSettingsParseOutcome.Success
        assertEquals(2, success.preview.counts.settingsCount)
        assertEquals(1, success.preview.counts.customFoldersCount)
        assertEquals(1, success.preview.counts.senderRulesCount)
        assertEquals(1, success.preview.counts.keywordRulesCount)
        assertEquals(1, success.preview.counts.blockRulesCount)
        assertEquals(1, success.preview.counts.trustedSendersCount)
        assertEquals("AMOLED", success.bundle.settings["theme_preference"])
    }

    @Test
    fun codec_import_stripsInjectedSensitiveKeysAndRejectsMalformedOrOversizedPayloads() {
        val injectedJson =
            """
            {
              "schemaVersion": 1,
              "exportedAtEpochMillis": 1700000000000,
              "settings": {
                "theme_preference": "DARK",
                "vault_pin_hash": "evil",
                "unknown_key": "evil"
              }
            }
            """.trimIndent()
        val parsed = SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(injectedJson.toByteArray()))
        assertTrue(parsed is StandaloneSettingsParseOutcome.Success)
        val success = parsed as StandaloneSettingsParseOutcome.Success
        assertEquals(mapOf("theme_preference" to "DARK"), success.bundle.settings)
        assertEquals(2, success.preview.skippedEntriesCount)

        // Empty file
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.EMPTY_FILE),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(ByteArray(0))),
        )

        // Invalid JSON
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.INVALID_JSON),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream("{not-json".toByteArray())),
        )

        // Unsupported schema version
        val futureJson = """{"schemaVersion":99,"settings":{}}"""
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.UNSUPPORTED_SCHEMA_VERSION),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(futureJson.toByteArray())),
        )

        // Oversized file (> 2 MiB)
        val huge = ByteArray(SettingsAndRulesTransferCodec.MAX_IMPORT_BYTES + 16) { ' '.code.toByte() }
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.FILE_TOO_LARGE),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(huge)),
        )
    }

    private suspend fun seedExportSourceDatabase() {
        database.customFolderDao().upsertFoldersInTransaction(
            listOf(
                CustomFolderEntity(
                    folderId = "folder_1",
                    displayName = "Receipts",
                    normalizedName = "receipts",
                    createdAtEpochMillis = 100L,
                    updatedAtEpochMillis = 100L,
                    sortOrder = 1,
                ),
            ),
        )
        database.scopedMoveRuleDao().upsertRulesInTransaction(
            listOf(
                ScopedMoveRuleEntity(
                    ruleId = "rule_1",
                    normalizedSender = "shop@example.com",
                    displaySender = "Shop",
                    targetCategory = "TRANSACTIONS",
                    scope = "FUTURE_MESSAGES",
                    customFolderName = "Receipts",
                    normalizedTemplateHash = "",
                    scopedCompositeKey = "shop@example.com|FUTURE_MESSAGES",
                    intentLabelsCsv = "",
                    createdAtEpochMs = 100L,
                    updatedAtEpochMs = 100L,
                ),
            ),
        )
        database.blockRuleDao().upsertRulesInTransaction(
            listOf(
                BlockRuleEntity(
                    ruleId = "blk_1",
                    ruleType = "EXACT_SENDER",
                    pattern = "+15550009999",
                    normalizedPattern = "+15550009999",
                    createdAtEpochMillis = 100L,
                    updatedAtEpochMillis = 100L,
                    isEnabled = true,
                ),
            ),
        )
        database.trustedSenderDao().upsert(
            TrustedSenderEntity(
                trustedId = "ts_1",
                displayAddress = "+15550001111",
                normalizedAddress = "+15550001111",
                note = "Trusted Contact",
                createdAtEpochMillis = 100L,
                updatedAtEpochMillis = 100L,
            ),
        )
    }

    private suspend fun seedPreExistingLocalDatabase() {
        database.customFolderDao().upsertFoldersInTransaction(
            listOf(
                CustomFolderEntity(
                    folderId = "local_folder",
                    displayName = "LocalOnly",
                    normalizedName = "localonly",
                    createdAtEpochMillis = 50L,
                    updatedAtEpochMillis = 50L,
                    sortOrder = 0,
                ),
            ),
        )
        database.blockRuleDao().upsertRulesInTransaction(
            listOf(
                BlockRuleEntity(
                    ruleId = "local_blk",
                    ruleType = "EXACT_SENDER",
                    pattern = "+15558887777",
                    normalizedPattern = "+15558887777",
                    createdAtEpochMillis = 50L,
                    updatedAtEpochMillis = 50L,
                    isEnabled = true,
                ),
            ),
        )
    }

    @Test
    fun deviceGateway_exportAndIdempotentMergeImport_preservesLocalRules() =
        runBlocking {
            val prefsStore = linkedMapOf("theme_preference" to "DARK")
            val contributor =
                object : BackupExternalPreferencesContributor {
                    override val managedKeys: Set<String> = setOf("theme_preference")

                    override suspend fun exportPreferences(): Map<String, String> = prefsStore.toMap()

                    override suspend fun restorePreferences(preferences: Map<String, String>): Int {
                        prefsStore.putAll(preferences)
                        return preferences.size
                    }
                }
            val gateway =
                DeviceSettingsAndRulesTransferGateway(
                    databaseProvider = Provider { database },
                    dispatcherProvider = testDispatcherProvider,
                    externalPreferencesContributors = setOf(contributor),
                    logger = PrivacySafeLogger(),
                )
            seedExportSourceDatabase()

            val exportedBytes = ByteArrayOutputStream()
            assertTrue(gateway.exportToStream(exportedBytes) is SettingsAndRulesExportResult.Success)

            database.clearAllTables()
            prefsStore.clear()
            seedPreExistingLocalDatabase()

            val parseResult = gateway.parseImportPreview(ByteArrayInputStream(exportedBytes.toByteArray()))
            assertTrue(parseResult is SettingsAndRulesParseResult.Success)
            val prepared = (parseResult as SettingsAndRulesParseResult.Success).prepared
            assertEquals(1, prepared.preview.counts.settingsCount)
            assertEquals(1, prepared.preview.counts.customFoldersCount)
            assertEquals(1, prepared.preview.counts.senderRulesCount)
            assertEquals(1, prepared.preview.counts.blockRulesCount)
            assertEquals(1, prepared.preview.counts.trustedSendersCount)

            assertTrue(gateway.applyPreparedImport(prepared) is SettingsAndRulesApplyResult.Success)
            assertEquals("DARK", prefsStore["theme_preference"])
            assertEquals(2, database.customFolderDao().getAllFolders().size)
            assertEquals(2, database.blockRuleDao().getAllRules().size)
            assertEquals(1, database.scopedMoveRuleDao().getAllRules().size)
            assertEquals(1, database.trustedSenderDao().getAll().size)

            assertTrue(gateway.applyPreparedImport(prepared) is SettingsAndRulesApplyResult.Success)
            assertEquals(2, database.customFolderDao().getAllFolders().size)
            assertEquals(2, database.blockRuleDao().getAllRules().size)
        }
}
