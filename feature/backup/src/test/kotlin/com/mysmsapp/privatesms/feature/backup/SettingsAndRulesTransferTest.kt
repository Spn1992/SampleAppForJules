package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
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
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
class SettingsAndRulesTransferTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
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
            BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY to """[{"name":"Team","recipients":["+15550001111"]}]""",
            "search_saved_presets_v1" to """[{"label":"VIP","query":"from:+15550001111"}]""",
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
                    BlockRuleBackupRecord("br1", "SENDER", "+1 555-999-0000", "+15559990000", 100L, 100L, true),
                ),
            trustedSenders =
                listOf(
                    TrustedSenderBackupRecord("ts1", "+15551112222", "+15551112222", "Mom", 100L, 100L),
                ),
        )

    @Test
    fun codec_roundTrip_preservesAllowlistedSettingsAndStripsSecretsVaultAndCompositeContactKeys() {
        val encoded = SettingsAndRulesTransferCodec.encodeToJson(sampleBundleWithSensitiveKeys())
        assertFalse(encoded.contains("SECRET_HASH"))
        assertFalse(encoded.contains("SECRET_KEY"))
        assertFalse(encoded.contains("SECRET_TOKEN"))
        assertFalse(encoded.contains("vault_locked_threads"))
        assertFalse(encoded.contains("passbook_hidden_accounts"))
        assertFalse(encoded.contains("unknown_unlisted_key"))
        assertFalse(encoded.contains(BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY))
        assertFalse(encoded.contains("search_saved_presets_v1"))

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
                "unknown_key": "evil",
                "compose_saved_recipient_lists_v1": "[]",
                "search_saved_presets_v1": "[]"
              }
            }
            """.trimIndent()
        val parsed = SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(injectedJson.toByteArray()))
        assertTrue(parsed is StandaloneSettingsParseOutcome.Success)
        val success = parsed as StandaloneSettingsParseOutcome.Success
        assertEquals(mapOf("theme_preference" to "DARK"), success.bundle.settings)
        assertEquals(4, success.preview.skippedEntriesCount)

        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.EMPTY_FILE),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(ByteArray(0))),
        )
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.INVALID_JSON),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream("{not-json".toByteArray())),
        )
        val futureJson = """{"schemaVersion":99,"settings":{}}"""
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.UNSUPPORTED_SCHEMA_VERSION),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(futureJson.toByteArray())),
        )
        val huge = ByteArray(SettingsAndRulesTransferCodec.MAX_IMPORT_BYTES + 16) { ' '.code.toByte() }
        assertEquals(
            StandaloneSettingsParseOutcome.Failure(SettingsAndRulesTransferError.FILE_TOO_LARGE),
            SettingsAndRulesTransferCodec.parseStream(ByteArrayInputStream(huge)),
        )
    }

    @Test
    fun codec_rejectsInvalidAndUnsafeBlockRules_andCanonicalizesValidOnes() {
        val payloadJson =
            """
            {
              "schemaVersion": 1,
              "exportedAtEpochMillis": 1700000000000,
              "settings": {},
              "blockRules": [
                {"ruleId":"valid_sender","ruleType":"sender","pattern":"+1 (555) 777-8888","normalizedPattern":"TAMPERED","createdAtEpochMillis":100,"updatedAtEpochMillis":100,"isEnabled":true},
                {"ruleId":"valid_regex","ruleType":"REGEX","pattern":"\\blottery\\s+win\\b","normalizedPattern":"WRONG","createdAtEpochMillis":100,"updatedAtEpochMillis":100,"isEnabled":true},
                {"ruleId":"bad_kind","ruleType":"EXACT_SENDER","pattern":"+15551234567","normalizedPattern":"+15551234567","createdAtEpochMillis":100,"updatedAtEpochMillis":100,"isEnabled":true},
                {"ruleId":"bad_redos","ruleType":"REGEX","pattern":"(a+)+$","normalizedPattern":"(a+)+$","createdAtEpochMillis":100,"updatedAtEpochMillis":100,"isEnabled":true},
                {"ruleId":"bad_short_kw","ruleType":"KEYWORD","pattern":"x","normalizedPattern":"x","createdAtEpochMillis":100,"updatedAtEpochMillis":100,"isEnabled":true},
                {"ruleId":"bad_ctrl","ruleType":"KEYWORD","pattern":"spam\u0007alert","normalizedPattern":"spam","createdAtEpochMillis":100,"updatedAtEpochMillis":100,"isEnabled":true}
              ]
            }
            """.trimIndent()

        val parsed = SettingsAndRulesTransferCodec.parseText(payloadJson)
        assertTrue(parsed is StandaloneSettingsParseOutcome.Success)
        val success = parsed as StandaloneSettingsParseOutcome.Success
        assertEquals(2, success.preview.counts.blockRulesCount)
        assertEquals(4, success.preview.skippedEntriesCount)
        val parsedSender = success.bundle.blockRules.first { it.ruleId == "valid_sender" }
        assertEquals("SENDER", parsedSender.ruleType)
        assertEquals("+15557778888", parsedSender.normalizedPattern)
    }

    @Test
    fun merger_canonicalizesTamperedNormalizedPattern_andRejectsUnsafeRule() =
        runBlocking {
            val directApplied =
                SettingsAndRulesTransferMerger.mergeBlockRules(
                    db = database,
                    rules =
                        listOf(
                            BlockRuleBackupRecord("direct_tampered", "header", " vm-spam ", "EVIL_BYPASS", 200L, 200L, true),
                            BlockRuleBackupRecord("direct_redos", "REGEX", "(a+)+$", "(a+)+$", 200L, 200L, true),
                        ),
                )
            assertEquals(1, directApplied)
            val persisted = database.blockRuleDao().getAllRules().single()
            assertEquals("HEADER", persisted.ruleType)
            assertEquals("vm-spam", persisted.pattern)
            assertEquals("VM-SPAM", persisted.normalizedPattern)
        }

    @Test
    fun deviceGateway_applyPreparedImport_purgesMatchingOffersAndRemindersAfterCommit() =
        runBlocking {
            val now = System.currentTimeMillis()
            seedSmsOfferAndReminder(smsRowId = 301L, sender = "AD-BLOCKME-P", body = "Deal CODE50", now = now)
            seedSmsOfferAndReminder(smsRowId = 302L, sender = "AD-KEEPME-P", body = "Deal KEEP10", now = now)

            val coordinator = createScheduleCoordinator()
            val gateway =
                DeviceSettingsAndRulesTransferGateway(
                    databaseProvider = Provider { database },
                    dispatcherProvider = testDispatcherProvider,
                    externalPreferencesContributors = emptySet(),
                    logger = PrivacySafeLogger(),
                    scheduleCoordinatorProvider = Provider { coordinator },
                )

            val importJson =
                SettingsAndRulesTransferCodec.encodeToJson(
                    StandaloneSettingsAndRulesBundle(
                        blockRules =
                            listOf(
                                BlockRuleBackupRecord(
                                    ruleId = "blk_purge_1",
                                    ruleType = "SENDER",
                                    pattern = "AD-BLOCKME-P",
                                    normalizedPattern = "AD-BLOCKME-P",
                                    createdAtEpochMillis = now,
                                    updatedAtEpochMillis = now,
                                    isEnabled = true,
                                ),
                            ),
                    ),
                )
            val parsed = gateway.parseImportPreview(ByteArrayInputStream(importJson.toByteArray()))
            assertTrue(parsed is SettingsAndRulesParseResult.Success)
            val prepared = (parsed as SettingsAndRulesParseResult.Success).prepared

            val applyResult = gateway.applyPreparedImport(prepared)
            assertTrue(applyResult is SettingsAndRulesApplyResult.Success)
            assertEquals(1, (applyResult as SettingsAndRulesApplyResult.Success).appliedCounts.blockRulesCount)

            assertEquals(listOf("sms:302"), database.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })
            assertEquals(listOf(302L), database.reminderScheduleDao().getDistinctReminderSourceMessageIds())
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
                    ruleType = "SENDER",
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
                    ruleType = "SENDER",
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

    private fun createScheduleCoordinator(): DirectBootScheduleCoordinator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                },
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
            fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                },
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Not used") },
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private suspend fun seedSmsOfferAndReminder(
        smsRowId: Long,
        sender: String,
        body: String,
        now: Long,
    ) {
        val smsId = "sms:$smsRowId"
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = now,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
        database.extractedOfferDao().upsertAll(
            listOf(
                ExtractedOfferEntity(
                    offerId = "offer:$smsRowId",
                    sourceSmsId = smsId,
                    senderAddress = sender,
                    merchantNormalized = sender.lowercase(),
                    merchantDisplayName = sender,
                    couponCode = "SAVE$smsRowId",
                    discountSummary = "50% off",
                    expiryEpochMillis = now + 86_400_000L,
                    confidence = 0.9f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = body,
                    receivedAtEpochMillis = now,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
        database.reminderScheduleDao().upsertReminderWithSchedule(
            reminder =
                ReminderEntity(
                    reminderId = "rem:$smsRowId",
                    sourceMessageId = smsRowId,
                    reminderType = ReminderType.BILL.name,
                    title = "Offer $smsRowId",
                    eventEpochMillis = now + 86_400_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            schedule =
                ReminderScheduleEntity(
                    scheduleId = "sched:$smsRowId",
                    reminderId = "rem:$smsRowId",
                    triggerEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
        )
    }
}
