package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
class SettingsAndRulesTransferVaultIsolationTest {
    private lateinit var database: PrivateSmsDatabase

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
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

    @Test
    fun lockedAndDecoyExport_omitsVaultedContacts_realUnlockIncludesAll() =
        runBlocking {
            val vaultAuth = createConfiguredVaultAuth()
            seedVaultAndPublicExportData()
            val gateway = createGateway(vaultAuth, createVaultMembershipResolver())

            // 1. LOCKED mode
            assertEquals(VaultSessionMode.LOCKED, vaultAuth.vaultSessionMode.value)
            assertExportContainsOnlyPublicData(exportJsonOrFail(gateway))

            // 2. UNLOCKED_DECOY mode (plausible deniability: identical to LOCKED)
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, vaultAuth.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()))
            assertFalse(vaultAuth.isUnlocked.value)
            assertExportContainsOnlyPublicData(exportJsonOrFail(gateway))

            // 3. UNLOCKED_REAL mode (unrestricted, still excludes composite contact keys)
            assertEquals(VaultSessionMode.UNLOCKED_REAL, vaultAuth.unlockVaultWithPinForMode(REAL_PIN.toCharArray()))
            assertTrue(vaultAuth.isUnlocked.value)
            val realJson = exportJsonOrFail(gateway)
            assertTrue(realJson.contains(VAULT_THREAD_NUMBER))
            assertTrue(realJson.contains(VAULT_PREREG_NUMBER))
            assertTrue(realJson.contains(PUBLIC_NUMBER))
            assertFalse(realJson.contains(BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY))
            assertFalse(realJson.contains("search_saved_presets_v1"))
        }

    @Test
    fun decoyImport_skipsVaultedMutationsAndPreservesLocalVaultedExclusions() =
        runBlocking {
            val vaultAuth = createConfiguredVaultAuth()
            seedVaultAndPublicExportData()
            val gateway = createGateway(vaultAuth, createVaultMembershipResolver())

            assertEquals(VaultSessionMode.UNLOCKED_DECOY, vaultAuth.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()))
            val encoded = SettingsAndRulesTransferCodec.encodeToJson(buildDecoyImportBundle())
            val prepared =
                (gateway.parseImportPreview(ByteArrayInputStream(encoded.toByteArray())) as SettingsAndRulesParseResult.Success)
                    .prepared
            assertTrue(gateway.applyPreparedImport(prepared) is SettingsAndRulesApplyResult.Success)

            assertVaultedRowsUntouchedAfterImport()
            assertPublicRowsAppliedAfterImport()
        }

    @Test
    fun failClosedExport_onCorruptedPreRegisteredJsonAndMissingResolver_omitsAllContactBearingData() =
        runBlocking {
            val vaultAuth = createConfiguredVaultAuth()
            seedVaultAndPublicExportData()
            database.appMetadataDao().upsertValue(
                key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                value = "{corrupted-json",
                nowMillis = 9_999L,
            )

            val gateways =
                listOf(
                    createGateway(vaultAuth, createVaultMembershipResolver()),
                    createGateway(vaultAuth, resolver = null),
                )
            for (gateway in gateways) {
                val exportedJson = exportJsonOrFail(gateway)
                val parsed = SettingsAndRulesTransferCodec.parseText(exportedJson) as StandaloneSettingsParseOutcome.Success
                assertEquals("DARK", parsed.bundle.settings["theme_preference"])
                assertEquals(1, parsed.bundle.customFolders.size)
                assertEquals(1, parsed.bundle.keywordSortingRules.size)
                assertEquals(listOf("br_keyword_public"), parsed.bundle.blockRules.map { it.ruleId })
                assertTrue(parsed.bundle.senderRules.isEmpty())
                assertTrue(parsed.bundle.trustedSenders.isEmpty())
                assertNull(parsed.bundle.settings[AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS])
                assertTrue(
                    parsed.bundle.settings.keys
                        .none { it.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) },
                )
                assertFalse(exportedJson.contains(VAULT_THREAD_NUMBER))
                assertFalse(exportedJson.contains(VAULT_PREREG_NUMBER))
                assertFalse(exportedJson.contains(PUBLIC_NUMBER))
            }
        }

    @Test
    fun failClosedImport_blocksContactBearingMutations_allowsSafePreferencesAndKeywordRules() =
        runBlocking {
            val vaultAuth = createConfiguredVaultAuth()
            seedVaultAndPublicExportData()
            database.appMetadataDao().upsertValue(
                key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                value = "{corrupted-json",
                nowMillis = 9_999L,
            )
            val gateway = createGateway(vaultAuth, createVaultMembershipResolver())

            val encoded = SettingsAndRulesTransferCodec.encodeToJson(buildFailClosedImportBundle())
            val prepared =
                (gateway.parseImportPreview(ByteArrayInputStream(encoded.toByteArray())) as SettingsAndRulesParseResult.Success)
                    .prepared
            val applyResult = gateway.applyPreparedImport(prepared) as SettingsAndRulesApplyResult.Success
            assertEquals(1, applyResult.appliedCounts.settingsCount)
            assertEquals(1, applyResult.appliedCounts.customFoldersCount)
            assertEquals(0, applyResult.appliedCounts.senderRulesCount)
            assertEquals(1, applyResult.appliedCounts.keywordRulesCount)
            assertEquals(1, applyResult.appliedCounts.blockRulesCount)
            assertEquals(0, applyResult.appliedCounts.trustedSendersCount)

            assertEquals("AMOLED", database.appMetadataDao().getByKey("theme_preference")?.metadataValue)
            assertNull(database.scopedMoveRuleDao().getAllRules().firstOrNull { it.ruleId == "sr_blocked_fc" })
            assertNull(database.blockRuleDao().getAllRules().firstOrNull { it.ruleId == "br_fc_sender" })
            assertNotNull(database.blockRuleDao().getAllRules().firstOrNull { it.ruleId == "br_fc_kw" })
            assertNull(database.trustedSenderDao().getAll().firstOrNull { it.trustedId == "ts_fc" })
            assertNull(
                database.appMetadataDao().getByKey("${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$PUBLIC_IMPORTED_NUMBER"),
            )
            val exclusions =
                database
                    .appMetadataDao()
                    .getByKey(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS)
                    ?.metadataValue
                    .orEmpty()
            assertFalse(exclusions.contains(PUBLIC_IMPORTED_NUMBER))
            assertTrue(exclusions.contains(VAULT_THREAD_NUMBER))
        }

    @Test
    fun lockedExport_omitsEmptyExclusions_promoRawSenderMatch_andDisplayOrPatternFallbackMatches() =
        runBlocking {
            val now = 2_000L
            val vaultAuth = createConfiguredVaultAuth()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = VAULT_THREAD_NUMBER, lockedAtMillis = now),
            )
            database.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity(
                        AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                        VAULT_THREAD_NUMBER,
                        now,
                        now,
                    ),
                    AppMetadataEntity(
                        "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}alias_sender",
                        """{"rawSender":"$VAULT_THREAD_NUMBER","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":$now}""",
                        now,
                        now,
                    ),
                ),
            )
            database.scopedMoveRuleDao().upsertRulesInTransaction(
                listOf(
                    senderRuleEntity("sr_display_match", "alias_sender", VAULT_THREAD_NUMBER, now),
                ),
            )
            database.blockRuleDao().upsertRulesInTransaction(
                listOf(
                    BlockRuleEntity("br_pattern_match", "SENDER", VAULT_THREAD_NUMBER, "alias_pattern", now, now, true),
                ),
            )
            database.trustedSenderDao().upsertAll(
                listOf(
                    TrustedSenderEntity("ts_display_match", VAULT_THREAD_NUMBER, "alias_addr", "Hidden Note", now, now),
                ),
            )

            val gateway = createGateway(vaultAuth, createVaultMembershipResolver())
            val exportedJson = exportJsonOrFail(gateway)
            val parsed = SettingsAndRulesTransferCodec.parseText(exportedJson) as StandaloneSettingsParseOutcome.Success

            assertNull(parsed.bundle.settings[AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS])
            assertTrue(
                parsed.bundle.settings.keys
                    .none { it.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) },
            )
            assertTrue(parsed.bundle.senderRules.isEmpty())
            assertTrue(parsed.bundle.blockRules.isEmpty())
            assertTrue(parsed.bundle.trustedSenders.isEmpty())
            assertFalse(exportedJson.contains(VAULT_THREAD_NUMBER))
            assertFalse(exportedJson.contains("Hidden Note"))
        }

    private fun createGateway(
        vaultAuth: VaultAuthSessionManager,
        resolver: VaultMembershipResolver?,
    ): DeviceSettingsAndRulesTransferGateway =
        DeviceSettingsAndRulesTransferGateway(
            databaseProvider = Provider { database },
            dispatcherProvider = testDispatcherProvider,
            externalPreferencesContributors = emptySet(),
            logger = PrivacySafeLogger(),
            vaultAuthSessionManager = vaultAuth,
            vaultMembershipResolverProvider = resolver?.let { r -> Provider { r } },
        )

    private fun createConfiguredVaultAuth(): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            pbkdf2Iterations = 1_000,
        ).apply {
            configureVaultPin(REAL_PIN.toCharArray(), hasExistingProtectedVaultItems = false)
            unlockVaultWithPinForMode(REAL_PIN.toCharArray())
            configureDecoyVaultPin(DECOY_PIN.toCharArray())
            lockVaultSession()
        }

    private fun createVaultMembershipResolver(): VaultMembershipResolver =
        VaultMembershipResolver(
            vaultTrashDao = database.vaultTrashDao(),
            appMetadataDao = database.appMetadataDao(),
        )

    private suspend fun seedVaultAndPublicExportData() {
        val now = 1_000L
        seedVaultMembershipsAndMetadata(now)
        seedVaultAndPublicRules(now)
    }

    private suspend fun seedVaultMembershipsAndMetadata(now: Long) {
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(threadId = 42L, normalizedAddressKey = VAULT_THREAD_NUMBER, lockedAtMillis = now),
        )
        val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
        assertTrue(preRegStore.registerContact(VAULT_PREREG_NUMBER, displayName = "PreReg Secret", nowMillis = now).isSuccess)

        database.appMetadataDao().upsertAll(
            listOf(
                AppMetadataEntity("theme_preference", "DARK", now, now),
                AppMetadataEntity(
                    AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                    "$VAULT_THREAD_NUMBER\n$PUBLIC_NUMBER\n$VAULT_PREREG_NUMBER",
                    now,
                    now,
                ),
                AppMetadataEntity(
                    BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY,
                    """[{"name":"Private","recipients":["$VAULT_THREAD_NUMBER"]}]""",
                    now,
                    now,
                ),
                AppMetadataEntity(
                    "search_saved_presets_v1",
                    """[{"label":"Secret","query":"$VAULT_THREAD_NUMBER"}]""",
                    now,
                    now,
                ),
            ),
        )
        val promoStore = PromoOptOutStore(database.appMetadataDao())
        promoStore.recordOptOut(VAULT_THREAD_NUMBER, PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = now)
        promoStore.recordOptOut(VAULT_PREREG_NUMBER, PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = now)
        promoStore.recordOptOut(PUBLIC_NUMBER, PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = now)
    }

    private suspend fun seedVaultAndPublicRules(now: Long) {
        database.customFolderDao().upsertFoldersInTransaction(
            listOf(CustomFolderEntity("f_pub", "Bills", "bills", now, now, sortOrder = 0)),
        )
        database.keywordSortingRuleDao().upsertAll(
            listOf(KeywordSortingRuleEntity("kr_pub", "invoice", "TRANSACTIONS", null, "CONTAINS", true, 0, now, now)),
        )
        database.scopedMoveRuleDao().upsertRulesInTransaction(
            listOf(
                senderRuleEntity("sr_vault_thread", VAULT_THREAD_NUMBER, "Secret Thread Contact", now),
                senderRuleEntity("sr_vault_prereg", VAULT_PREREG_NUMBER, "Secret PreReg Contact", now),
                senderRuleEntity("sr_public", PUBLIC_NUMBER, "Public Sender", now),
            ),
        )
        database.blockRuleDao().upsertRulesInTransaction(
            listOf(
                BlockRuleEntity("br_vault_thread", "SENDER", VAULT_THREAD_NUMBER, VAULT_THREAD_NUMBER, now, now, true),
                BlockRuleEntity("br_vault_prereg", "SENDER", VAULT_PREREG_NUMBER, VAULT_PREREG_NUMBER, now, now, true),
                BlockRuleEntity("br_public_sender", "SENDER", PUBLIC_NUMBER, PUBLIC_NUMBER, now, now, true),
                BlockRuleEntity("br_keyword_public", "KEYWORD", "casino", "casino", now, now, true),
            ),
        )
        database.trustedSenderDao().upsertAll(
            listOf(
                TrustedSenderEntity("ts_vault_thread", VAULT_THREAD_NUMBER, VAULT_THREAD_NUMBER, "Secret Vault Note", now, now),
                TrustedSenderEntity("ts_vault_prereg", VAULT_PREREG_NUMBER, VAULT_PREREG_NUMBER, "Secret PreReg Note", now, now),
                TrustedSenderEntity("ts_public", PUBLIC_NUMBER, PUBLIC_NUMBER, "Public Note", now, now),
            ),
        )
    }

    private fun senderRuleEntity(
        ruleId: String,
        sender: String,
        display: String,
        now: Long,
    ): ScopedMoveRuleEntity =
        ScopedMoveRuleEntity(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = display,
            targetCategory = "PERSONAL",
            scope = "ALL_NON_OTP",
            customFolderName = null,
            normalizedTemplateHash = "",
            scopedCompositeKey = "$sender|ALL_NON_OTP",
            intentLabelsCsv = "",
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )

    private fun buildDecoyImportBundle(): StandaloneSettingsAndRulesBundle =
        StandaloneSettingsAndRulesBundle(
            settings =
                mapOf(
                    "theme_preference" to "LIGHT",
                    AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS to "$PUBLIC_IMPORTED_NUMBER\n$VAULT_THREAD_NUMBER",
                    "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$VAULT_THREAD_NUMBER" to
                        """{"rawSender":"$VAULT_THREAD_NUMBER","mode":"STOP_SMS_SENT","optedOutAtEpochMillis":9999}""",
                    "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$PUBLIC_IMPORTED_NUMBER" to
                        """{"rawSender":"$PUBLIC_IMPORTED_NUMBER","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":9999}""",
                ),
            senderRules =
                listOf(
                    senderRuleRecord("sr_vault_thread", VAULT_THREAD_NUMBER, "Overwritten Secret"),
                    senderRuleRecord("sr_public_new", PUBLIC_IMPORTED_NUMBER, "Public Imported"),
                ),
            blockRules =
                listOf(
                    BlockRuleBackupRecord("br_vault_prereg", "SENDER", VAULT_PREREG_NUMBER, VAULT_PREREG_NUMBER, 500L, 9_999L, false),
                    BlockRuleBackupRecord("br_public_new", "SENDER", PUBLIC_IMPORTED_NUMBER, PUBLIC_IMPORTED_NUMBER, 500L, 9_999L, true),
                ),
            trustedSenders =
                listOf(
                    TrustedSenderBackupRecord("ts_vault_thread", VAULT_THREAD_NUMBER, VAULT_THREAD_NUMBER, "Overwritten", 500L, 9_999L),
                    TrustedSenderBackupRecord("ts_public_new", PUBLIC_IMPORTED_NUMBER, PUBLIC_IMPORTED_NUMBER, "Public", 500L, 9_999L),
                ),
        )

    private fun buildFailClosedImportBundle(): StandaloneSettingsAndRulesBundle =
        StandaloneSettingsAndRulesBundle(
            settings =
                mapOf(
                    "theme_preference" to "AMOLED",
                    AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS to PUBLIC_IMPORTED_NUMBER,
                    "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$PUBLIC_IMPORTED_NUMBER" to
                        """{"rawSender":"$PUBLIC_IMPORTED_NUMBER","mode":"LOCAL_PROMO_MUTE","optedOutAtEpochMillis":9999}""",
                ),
            customFolders = listOf(CustomFolderBackupRecord("f_failclosed", "SafeFolder", "safefolder", 500L, 500L, null, null, 2)),
            senderRules = listOf(senderRuleRecord("sr_blocked_fc", PUBLIC_IMPORTED_NUMBER, "Blocked FC")),
            keywordSortingRules =
                listOf(KeywordSortingRuleBackupRecord("kr_fc", "receipt", "TRANSACTIONS", null, "CONTAINS", true, 0, 500L, 500L)),
            blockRules =
                listOf(
                    BlockRuleBackupRecord("br_fc_sender", "SENDER", PUBLIC_IMPORTED_NUMBER, PUBLIC_IMPORTED_NUMBER, 500L, 500L, true),
                    BlockRuleBackupRecord("br_fc_kw", "KEYWORD", "jackpot", "jackpot", 500L, 500L, true),
                ),
            trustedSenders =
                listOf(TrustedSenderBackupRecord("ts_fc", PUBLIC_IMPORTED_NUMBER, PUBLIC_IMPORTED_NUMBER, "FC", 500L, 500L)),
        )

    private fun senderRuleRecord(
        ruleId: String,
        sender: String,
        display: String,
    ): ScopedSenderRuleBackupRecord =
        ScopedSenderRuleBackupRecord(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = display,
            targetCategory = "TRANSACTIONS",
            scope = "ALL_NON_OTP",
            scopedCompositeKey = "$sender|ALL_NON_OTP",
            createdAtEpochMs = 500L,
            updatedAtEpochMs = 9_999L,
        )

    private suspend fun assertVaultedRowsUntouchedAfterImport() {
        val vaultedSenderRule = database.scopedMoveRuleDao().getAllRules().first { it.ruleId == "sr_vault_thread" }
        assertEquals("Secret Thread Contact", vaultedSenderRule.displaySender)
        val vaultedBlockRule = database.blockRuleDao().getAllRules().first { it.ruleId == "br_vault_prereg" }
        assertTrue(vaultedBlockRule.isEnabled)
        val vaultedTrusted = database.trustedSenderDao().getAll().first { it.trustedId == "ts_vault_thread" }
        assertEquals("Secret Vault Note", vaultedTrusted.note)
        val vaultedPromo =
            database.appMetadataDao().getByKey("${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$VAULT_THREAD_NUMBER")
        assertTrue(vaultedPromo?.metadataValue?.contains("LOCAL_PROMO_MUTE") == true)

        val exclusions =
            database
                .appMetadataDao()
                .getByKey(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS)
                ?.metadataValue
                .orEmpty()
        assertTrue(exclusions.contains(VAULT_THREAD_NUMBER))
        assertTrue(exclusions.contains(VAULT_PREREG_NUMBER))
        assertTrue(exclusions.contains(PUBLIC_IMPORTED_NUMBER))
    }

    private suspend fun assertPublicRowsAppliedAfterImport() {
        assertEquals("LIGHT", database.appMetadataDao().getByKey("theme_preference")?.metadataValue)
        assertNotNull(database.scopedMoveRuleDao().getAllRules().firstOrNull { it.ruleId == "sr_public_new" })
        assertNotNull(database.blockRuleDao().getAllRules().firstOrNull { it.ruleId == "br_public_new" })
        assertNotNull(database.trustedSenderDao().getAll().firstOrNull { it.trustedId == "ts_public_new" })
        assertNotNull(
            database.appMetadataDao().getByKey("${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$PUBLIC_IMPORTED_NUMBER"),
        )
    }

    private suspend fun exportJsonOrFail(gateway: DeviceSettingsAndRulesTransferGateway): String {
        val out = ByteArrayOutputStream()
        val result = gateway.exportToStream(out)
        assertTrue(result is SettingsAndRulesExportResult.Success)
        return out.toString(Charsets.UTF_8.name())
    }

    private fun assertExportContainsOnlyPublicData(json: String) {
        assertFalse(json.contains(VAULT_THREAD_NUMBER))
        assertFalse(json.contains(VAULT_PREREG_NUMBER))
        assertFalse(json.contains("Secret Thread Contact"))
        assertFalse(json.contains("Secret PreReg Contact"))
        assertFalse(json.contains("Secret Vault Note"))
        assertFalse(json.contains("Secret PreReg Note"))
        assertFalse(json.contains(BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY))
        assertFalse(json.contains("search_saved_presets_v1"))

        val parsed = SettingsAndRulesTransferCodec.parseText(json) as StandaloneSettingsParseOutcome.Success
        assertEquals("DARK", parsed.bundle.settings["theme_preference"])
        assertEquals(PUBLIC_NUMBER, parsed.bundle.settings[AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS])
        assertEquals(listOf("sr_public"), parsed.bundle.senderRules.map { it.ruleId })
        assertEquals(
            setOf("br_public_sender", "br_keyword_public"),
            parsed.bundle.blockRules
                .map { it.ruleId }
                .toSet(),
        )
        assertEquals(listOf("ts_public"), parsed.bundle.trustedSenders.map { it.trustedId })
        val promoKeys =
            parsed.bundle.settings.keys
                .filter { it.startsWith(BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX) }
        assertEquals(1, promoKeys.size)
        assertTrue(promoKeys.single().contains("5550003333"))
    }

    companion object {
        private const val REAL_PIN = "123456"
        private const val DECOY_PIN = "654321"
        private const val VAULT_THREAD_NUMBER = "+15550001111"
        private const val VAULT_PREREG_NUMBER = "+15550002222"
        private const val PUBLIC_NUMBER = "+15550003333"
        private const val PUBLIC_IMPORTED_NUMBER = "+15550004444"
    }
}
