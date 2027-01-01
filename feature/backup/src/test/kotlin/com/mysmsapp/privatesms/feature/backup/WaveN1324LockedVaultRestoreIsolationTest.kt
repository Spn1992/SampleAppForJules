package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.OnDeviceVaultScope
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import io.mockk.every
import io.mockk.mockk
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
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider

private const val N1324_VAULT_ADDR = "+15550100999"
private const val N1324_LOCAL_VAULT_ADDR = "+15550100888"
private const val N1324_PUBLIC_ADDR = "+15550100111"
private const val N1324_BASE_TS = 1_772_000_000_000L

private val N1324_FAST_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1324LockedVaultRestoreIsolationTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) database.close()
    }

    @Test
    fun lockedAndFailClosedRestore_blocksVaultedRulesReportsAndSettingsIncludingMultiBatchBlockRules() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildFullIsolationArchive(recoveryKey, extraPublicBlockRules = 205)

            val lockedStore = RecordingRestoreStore()
            val lockedOutcome =
                createRestoreManager(lockedStore).restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = false),
                ) as RestoreOutcome.Completed

            assertTrue(lockedStore.recordedBlockRules.any { it.pattern == N1324_PUBLIC_ADDR })
            assertTrue(lockedStore.recordedBlockRules.any { it.ruleType == "KEYWORD" && it.pattern == "lottery" })
            assertTrue(lockedStore.recordedBlockRules.any { it.ruleType == "NON_NUMERIC" })
            assertTrue(lockedStore.recordedBlockRules.none { it.pattern == N1324_VAULT_ADDR })
            assertEquals(listOf(N1324_PUBLIC_ADDR), lockedStore.recordedTrustedSenders.map { it.normalizedAddress })
            assertEquals(listOf(N1324_PUBLIC_ADDR), lockedStore.recordedTrai1909Reports.map { it.senderAddress })
            assertEquals(listOf(N1324_PUBLIC_ADDR), lockedStore.recordedScopedRules.map { it.normalizedSender })
            assertEquals(listOf(N1324_PUBLIC_ADDR), lockedStore.recordedLegacyRules.map { it.senderPattern })
            assertFalse(lockedStore.recordedSettings.keys.any { it.contains(N1324_VAULT_ADDR) })
            assertEquals(N1324_PUBLIC_ADDR, lockedStore.recordedSettings[AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS])
            val savedListsJson = lockedStore.recordedSettings[BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY].orEmpty()
            assertTrue(savedListsJson.contains(N1324_PUBLIC_ADDR))
            assertFalse(savedListsJson.contains(N1324_VAULT_ADDR))
            assertFalse(savedListsJson.contains("Secret Vault Contact"))
            assertTrue(lockedOutcome.organizationCounts.blockRulesRestored >= 208)

            val failClosedStore = RecordingRestoreStore(onDeviceVaultScope = null)
            createRestoreManager(failClosedStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed

            assertTrue(failClosedStore.recordedBlockRules.isEmpty())
            assertTrue(failClosedStore.recordedTrustedSenders.isEmpty())
            assertTrue(failClosedStore.recordedTrai1909Reports.isEmpty())
            assertTrue(failClosedStore.recordedScopedRules.isEmpty())
            assertTrue(failClosedStore.recordedLegacyRules.isEmpty())
            assertTrue(failClosedStore.recordedSettings.isEmpty())
        }

    @Test
    fun persistentStoreLockedRestore_preservesLocalVaultedExclusionsSavedListsAndSenderRules() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            seedLocalVaultedState(database)

            val archiveBytes = buildFullIsolationArchive(recoveryKey, extraPublicBlockRules = 0)
            val persistentStore = buildPersistentRestoreStore(application, database, immediateDispatchers)
            createRestoreManager(persistentStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed

            val mergedExclusions =
                database
                    .appMetadataDao()
                    .getByKey(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS)
                    ?.metadataValue
                    .orEmpty()
            assertTrue(mergedExclusions.contains(N1324_LOCAL_VAULT_ADDR))
            assertTrue(mergedExclusions.contains(N1324_PUBLIC_ADDR))
            assertFalse(mergedExclusions.contains(N1324_VAULT_ADDR))

            val mergedLists =
                database
                    .appMetadataDao()
                    .getByKey(BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY)
                    ?.metadataValue
                    .orEmpty()
            assertTrue(mergedLists.contains(N1324_LOCAL_VAULT_ADDR))
            assertTrue(mergedLists.contains(N1324_PUBLIC_ADDR))
            assertFalse(mergedLists.contains(N1324_VAULT_ADDR))

            val allSenderRules = database.scopedMoveRuleDao().getAllRules()
            assertTrue(allSenderRules.any { it.ruleId == "local-vault-rule" && it.normalizedSender == N1324_LOCAL_VAULT_ADDR })
            assertTrue(allSenderRules.any { it.normalizedSender == N1324_PUBLIC_ADDR })
            assertTrue(allSenderRules.none { it.normalizedSender == N1324_VAULT_ADDR })
        }

    @Test
    fun legacyPayloadRestore_enforcesLockedVaultAndFailClosedGates() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val payload =
                BackupPayload(
                    schemaVersion = 1,
                    createdAtEpochMs = N1324_BASE_TS,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                providerMessageId = 1L,
                                address = N1324_VAULT_ADDR,
                                body = "Vault legacy sms",
                                timestampEpochMs = N1324_BASE_TS,
                                isIncoming = true,
                                isRead = true,
                            ),
                            SmsMessageRecord(
                                providerMessageId = 2L,
                                address = N1324_PUBLIC_ADDR,
                                body = "Public legacy sms",
                                timestampEpochMs = N1324_BASE_TS + 1_000L,
                                isIncoming = true,
                                isRead = true,
                            ),
                        ),
                    senderRules =
                        listOf(
                            SenderRuleRecord(N1324_VAULT_ADDR, "PERSONAL", N1324_BASE_TS),
                            SenderRuleRecord(N1324_PUBLIC_ADDR, "PROMOTIONS", N1324_BASE_TS),
                        ),
                )
            val legacyPassphrase = "legacy-passphrase".toCharArray()
            val legacyBytes = buildLegacyPsmsbak1ArchiveBytes(payload, legacyPassphrase)

            val lockedStore =
                RecordingRestoreStore(
                    onDeviceVaultScope = OnDeviceVaultScope(conversationKeys = setOf(N1324_VAULT_ADDR)),
                )
            createRestoreManager(lockedStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(legacyBytes) },
                credential = BackupUnlockCredential.Passphrase(legacyPassphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed
            assertEquals(listOf(N1324_PUBLIC_ADDR), lockedStore.currentMessages().map { it.address })
            assertEquals(listOf(N1324_PUBLIC_ADDR), lockedStore.recordedLegacyRules.map { it.senderPattern })

            val failClosedStore = RecordingRestoreStore(onDeviceVaultScope = null)
            createRestoreManager(failClosedStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(legacyBytes) },
                credential = BackupUnlockCredential.Passphrase(legacyPassphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed
            assertTrue(failClosedStore.currentMessages().isEmpty())
            assertTrue(failClosedStore.recordedLegacyRules.isEmpty())
        }

    @Test
    fun contactScopedPrefixedKeysAndMalformedJson_failClosedUnderSharedVaultPolicy() {
        val isVaulted: (String) -> Boolean = { it.contains(N1324_VAULT_ADDR) }
        val prefixedKeys =
            listOf(
                "${BackupSettingsAllowlist.GROUP_CUSTOM_NAME_KEY_PREFIX}$N1324_VAULT_ADDR,$N1324_PUBLIC_ADDR",
                "${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}$N1324_VAULT_ADDR",
                "${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}$N1324_VAULT_ADDR",
                "${BackupSettingsAllowlist.CHAT_REPEAT_INTERVAL_KEY_PREFIX}$N1324_VAULT_ADDR",
                "${BackupSettingsAllowlist.THREAD_SIM_KEY_PREFIX}$N1324_VAULT_ADDR",
                "${BackupSettingsAllowlist.THREAD_SIGNATURE_KEY_PREFIX}$N1324_VAULT_ADDR",
            )
        for (key in prefixedKeys) {
            assertNull(
                "Vaulted contact-scoped key $key must be dropped",
                BackupVaultIsolationPolicy.resolveMetadataEntryForVault(key, "val", null, false, isVaulted),
            )
        }
        assertNotNull(
            BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                "${BackupSettingsAllowlist.CHAT_THEME_COLOR_KEY_PREFIX}$N1324_PUBLIC_ADDR",
                "blue",
                null,
                false,
                isVaulted,
            ),
        )
        assertNull(
            "Malformed promo_opt_out JSON must fail closed",
            BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$N1324_PUBLIC_ADDR",
                "{bad-json",
                null,
                false,
                isVaulted,
            ),
        )
        assertNull(
            "Malformed compose_saved_recipient_lists_v1 JSON must fail closed",
            BackupVaultIsolationPolicy.resolveMetadataEntryForVault(
                BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY,
                "{bad-json",
                null,
                false,
                isVaulted,
            ),
        )
    }

    @Test
    fun persistentStoreLockedRestore_guardsVaultedBlockRulesOnRuleIdCollisionAndPostNormalizationMatch() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            N1381CollisionFixtures.seedVaultedBlockRules(database)
            val archiveBytes = N1381CollisionFixtures.buildBlockRuleCollisionArchive(recoveryKey)

            val persistentStore = buildPersistentRestoreStore(application, database, immediateDispatchers)
            createRestoreManager(persistentStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed

            val rulesById = database.blockRuleDao().getAllRules().associateBy { it.ruleId }
            val senderCollision = rulesById["n1381-vault-br-sender"]
            assertNotNull(senderCollision)
            assertEquals("SENDER", senderCollision?.ruleType)
            assertEquals(N1324_LOCAL_VAULT_ADDR, senderCollision?.normalizedPattern)

            val keywordCollision = rulesById["n1381-vault-br-keyword"]
            assertNotNull(keywordCollision)
            assertEquals("SENDER", keywordCollision?.ruleType)
            assertEquals("+15550100777", keywordCollision?.normalizedPattern)

            assertNull(rulesById["n1381-parenthesized-vault-br"])
            assertEquals(N1324_PUBLIC_ADDR, rulesById["n1381-public-br-ok"]?.normalizedPattern)
        }

    @Test
    fun persistentStoreLockedRestore_guardsVaultedTrustedSendersAndTrai1909ReportsOnPrimaryKeyCollision() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            N1381CollisionFixtures.seedVaultedTrustedSenderAndTraiReport(database)
            val archiveBytes = N1381CollisionFixtures.buildTrustedAndTraiCollisionArchive(recoveryKey)

            val persistentStore = buildPersistentRestoreStore(application, database, immediateDispatchers)
            createRestoreManager(persistentStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed

            val trustedById = database.trustedSenderDao().getAll().associateBy { it.trustedId }
            val preservedTrusted = trustedById["n1381-vault-ts-collision"]
            assertNotNull(preservedTrusted)
            assertEquals(N1324_LOCAL_VAULT_ADDR, preservedTrusted?.normalizedAddress)
            assertEquals("local-vault-note", preservedTrusted?.note)
            assertEquals("+15550100222", trustedById["n1381-public-ts-ok"]?.normalizedAddress)

            val traiById = database.trai1909ReportDao().getAll().associateBy { it.reportId }
            val preservedTrai = traiById["n1381-vault-trai-collision"]
            assertNotNull(preservedTrai)
            assertEquals(N1324_LOCAL_VAULT_ADDR, preservedTrai?.senderAddress)
            assertEquals("DRAFT", preservedTrai?.status)
            assertEquals(N1324_BASE_TS, preservedTrai?.updatedAtEpochMillis)
            assertEquals(N1324_PUBLIC_ADDR, traiById["n1381-public-trai-ok"]?.senderAddress)
        }
}

private fun createRestoreManager(store: SmsRestoreStore): BackupRestoreManager =
    BackupRestoreManager(
        store = store,
        logger = PrivacySafeLogger(),
    )

private fun buildPersistentRestoreStore(
    application: Application,
    database: PrivateSmsDatabase,
    dispatchers: DispatcherProvider,
): PersistentSmsRestoreStore {
    val roleController = mockk<SmsRoleController>(relaxed = true)
    every { roleController.isSmsRoleHeld() } returns true
    return PersistentSmsRestoreStore(
        context = application,
        databaseProvider = Provider { database },
        smsRoleController = roleController,
        logger = PrivacySafeLogger(),
        scheduleCoordinatorProvider = null,
        dispatcherProvider = dispatchers,
        providerGateway = null,
        attachmentCrypto = null,
        externalPreferencesContributors = emptySet(),
    )
}

private fun buildFullIsolationArchive(
    recoveryKey: RecoveryKey,
    extraPublicBlockRules: Int,
): ByteArray {
    val baos = ByteArrayOutputStream()
    val sink =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = baos

            override fun openInputStream(): InputStream = ByteArrayInputStream(baos.toByteArray())
        }
    val headerSettings =
        mapOf(
            "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$N1324_VAULT_ADDR" to
                """{"rawSender":"$N1324_VAULT_ADDR","mode":"LOCAL_MUTE","optedOutAtEpochMillis":$N1324_BASE_TS}""",
            AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS to "$N1324_VAULT_ADDR\n$N1324_PUBLIC_ADDR",
            BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY to
                """{"v":1,"lists":[{"id":"list-1","name":"Mixed","mode":"GROUP_MMS","updatedAt":1,"members":[{"p":"$N1324_VAULT_ADDR","n":"Secret Vault Contact"},{"p":"$N1324_PUBLIC_ADDR","n":"Public Contact"}]}]}""",
        )
    StreamingBackupEngine().createAndVerifyBackup(
        destinationStore = sink,
        passphrase = "wave-n1324-passphrase".toCharArray(),
        recoveryKey = recoveryKey,
        argon2Config = N1324_FAST_ARGON2,
        backupId = UUID.randomUUID(),
        createdAtEpochMillis = N1324_BASE_TS,
    ) { output ->
        val writer = BackupArchiveNdjsonCodec.openWriter(output)
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                backupId = UUID.randomUUID().toString(),
                createdAtEpochMs = N1324_BASE_TS,
                settings = headerSettings,
            ),
        )
        writer.writeRecord(
            NdjsonArchiveRecord.VaultedThread(
                VaultedThreadRecord(
                    threadId = 501L,
                    normalizedAddressKey = N1324_VAULT_ADDR,
                    lockedAtMillis = N1324_BASE_TS,
                ),
            ),
        )
        writeIsolationBlockRules(writer::writeRecord, extraPublicBlockRules)
        writeIsolationLedgerAndRules(writer::writeRecord)
        writer.flush()
    }
    return baos.toByteArray()
}

private fun writeIsolationBlockRules(
    write: (NdjsonArchiveRecord) -> Unit,
    extraPublicBlockRules: Int,
) {
    write(
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord("br-vault", "SENDER", N1324_VAULT_ADDR, N1324_VAULT_ADDR, N1324_BASE_TS, N1324_BASE_TS, true),
        ),
    )
    write(
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord("br-pub", "SENDER", N1324_PUBLIC_ADDR, N1324_PUBLIC_ADDR, N1324_BASE_TS, N1324_BASE_TS, true),
        ),
    )
    write(
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord("br-kw", "KEYWORD", "lottery", "lottery", N1324_BASE_TS, N1324_BASE_TS, true),
        ),
    )
    write(
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord("br-nonnum", "NON_NUMERIC", "*", "*", N1324_BASE_TS, N1324_BASE_TS, true),
        ),
    )
    repeat(extraPublicBlockRules) { index ->
        val addr = "+1555020${index.toString().padStart(4, '0')}"
        write(
            NdjsonArchiveRecord.BlockRule(
                BlockRuleBackupRecord("br-extra-$index", "SENDER", addr, addr, N1324_BASE_TS, N1324_BASE_TS, true),
            ),
        )
    }
}

private suspend fun seedLocalVaultedState(database: PrivateSmsDatabase) {
    database.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(
            threadId = 77L,
            normalizedAddressKey = N1324_LOCAL_VAULT_ADDR,
            lockedAtMillis = N1324_BASE_TS,
        ),
    )
    database.appMetadataDao().upsert(
        AppMetadataEntity(
            metadataKey = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
            metadataValue = N1324_LOCAL_VAULT_ADDR,
            createdAtEpochMillis = N1324_BASE_TS,
            updatedAtEpochMillis = N1324_BASE_TS,
        ),
    )
    database.appMetadataDao().upsert(
        AppMetadataEntity(
            metadataKey = BackupSettingsAllowlist.COMPOSE_SAVED_RECIPIENT_LISTS_KEY,
            metadataValue =
                """{"v":1,"lists":[{"id":"local-vault-list","name":"Local Secret","mode":"GROUP_MMS","updatedAt":1,"members":[{"p":"$N1324_LOCAL_VAULT_ADDR","n":"Local Vault"}]}]}""",
            createdAtEpochMillis = N1324_BASE_TS,
            updatedAtEpochMillis = N1324_BASE_TS,
        ),
    )
    database.scopedMoveRuleDao().upsertRule(
        ScopedMoveRuleEntity(
            ruleId = "local-vault-rule",
            normalizedSender = N1324_LOCAL_VAULT_ADDR,
            displaySender = N1324_LOCAL_VAULT_ADDR,
            scope = "ALL_NON_OTP",
            targetCategory = "PERSONAL",
            customFolderName = null,
            normalizedTemplateHash = "",
            scopedCompositeKey = "ALL_NON_OTP:$N1324_LOCAL_VAULT_ADDR",
            intentLabelsCsv = "",
            createdAtEpochMs = N1324_BASE_TS,
            updatedAtEpochMs = N1324_BASE_TS,
        ),
    )
}

private fun writeIsolationLedgerAndRules(write: (NdjsonArchiveRecord) -> Unit) {
    writeIsolationTrustedAndTrai(write)
    writeIsolationSenderRules(write)
}

private fun writeIsolationTrustedAndTrai(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.TrustedSender(
            TrustedSenderBackupRecord("ts-vault", N1324_VAULT_ADDR, N1324_VAULT_ADDR, null, N1324_BASE_TS, N1324_BASE_TS),
        ),
    )
    write(
        NdjsonArchiveRecord.TrustedSender(
            TrustedSenderBackupRecord("ts-pub", N1324_PUBLIC_ADDR, N1324_PUBLIC_ADDR, null, N1324_BASE_TS, N1324_BASE_TS),
        ),
    )
    write(
        NdjsonArchiveRecord.Trai1909Report(
            Trai1909ReportBackupRecord(
                reportId = "trai-vault",
                senderAddress = N1324_VAULT_ADDR,
                normalizedSender = N1324_VAULT_ADDR,
                complaintExcerpt = "Vault excerpt",
                dispatchedPayload = "Vault payload",
                status = "DRAFT",
                createdAtEpochMillis = N1324_BASE_TS,
                updatedAtEpochMillis = N1324_BASE_TS,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.Trai1909Report(
            Trai1909ReportBackupRecord(
                reportId = "trai-pub",
                senderAddress = N1324_PUBLIC_ADDR,
                normalizedSender = N1324_PUBLIC_ADDR,
                complaintExcerpt = "Public excerpt",
                dispatchedPayload = "Public payload",
                status = "DRAFT",
                createdAtEpochMillis = N1324_BASE_TS,
                updatedAtEpochMillis = N1324_BASE_TS,
            ),
        ),
    )
}

private fun writeIsolationSenderRules(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.Rule(
            record = SenderRuleRecord(N1324_VAULT_ADDR, "PERSONAL", N1324_BASE_TS),
            ruleId = "sr-vault",
            displaySender = N1324_VAULT_ADDR,
            scope = "ALL_NON_OTP",
            scopedCompositeKey = "ALL_NON_OTP:$N1324_VAULT_ADDR",
        ),
    )
    write(
        NdjsonArchiveRecord.Rule(
            record = SenderRuleRecord(N1324_PUBLIC_ADDR, "PROMOTIONS", N1324_BASE_TS),
            ruleId = "sr-pub",
            displaySender = N1324_PUBLIC_ADDR,
            scope = "ALL_NON_OTP",
            scopedCompositeKey = "ALL_NON_OTP:$N1324_PUBLIC_ADDR",
        ),
    )
    write(NdjsonArchiveRecord.Rule(SenderRuleRecord(N1324_VAULT_ADDR, "PERSONAL", N1324_BASE_TS)))
    write(NdjsonArchiveRecord.Rule(SenderRuleRecord(N1324_PUBLIC_ADDR, "UPDATES", N1324_BASE_TS)))
}

private class RecordingRestoreStore(
    private val delegate: InMemorySmsRestoreStore = InMemorySmsRestoreStore(),
    private val onDeviceVaultScope: OnDeviceVaultScope? = OnDeviceVaultScope(),
) : SmsRestoreStore by delegate {
    val recordedBlockRules = mutableListOf<BlockRuleBackupRecord>()
    val recordedTrustedSenders = mutableListOf<TrustedSenderBackupRecord>()
    val recordedTrai1909Reports = mutableListOf<Trai1909ReportBackupRecord>()
    val recordedScopedRules = mutableListOf<ScopedSenderRuleBackupRecord>()
    val recordedLegacyRules = mutableListOf<SenderRuleRecord>()
    val recordedSettings = LinkedHashMap<String, String>()

    override suspend fun currentOnDeviceVaultScope(): OnDeviceVaultScope? = onDeviceVaultScope

    override suspend fun restoreBlockRulesBatch(
        rules: List<BlockRuleBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        recordedBlockRules.addAll(rules)
        return rules.size
    }

    override suspend fun restoreTrustedSendersBatch(
        senders: List<TrustedSenderBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        recordedTrustedSenders.addAll(senders)
        return senders.size
    }

    override suspend fun restoreTrai1909ReportsBatch(
        reports: List<Trai1909ReportBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        recordedTrai1909Reports.addAll(reports)
        return reports.size
    }

    override suspend fun replaceScopedSenderRules(
        rules: List<ScopedSenderRuleBackupRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ) {
        recordedScopedRules.addAll(rules)
        delegate.replaceScopedSenderRules(rules, isAddressVaulted)
    }

    override suspend fun replaceSenderRules(
        rules: List<SenderRuleRecord>,
        isAddressVaulted: ((String) -> Boolean)?,
    ) {
        recordedLegacyRules.addAll(rules)
        delegate.replaceSenderRules(rules, isAddressVaulted)
    }

    override suspend fun restoreAppSettings(
        settings: Map<String, String>,
        isAddressVaulted: ((String) -> Boolean)?,
    ): Int {
        recordedSettings.putAll(settings)
        return settings.size
    }
}

private object N1381CollisionFixtures {
    suspend fun seedVaultedBlockRules(database: PrivateSmsDatabase) {
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 88L,
                normalizedAddressKey = N1324_LOCAL_VAULT_ADDR,
                lockedAtMillis = N1324_BASE_TS,
            ),
        )
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 90L,
                normalizedAddressKey = "+15550100777",
                lockedAtMillis = N1324_BASE_TS,
            ),
        )
        database.blockRuleDao().upsertRulesInTransaction(
            listOf(
                BlockRuleEntity(
                    ruleId = "n1381-vault-br-sender",
                    ruleType = "SENDER",
                    pattern = N1324_LOCAL_VAULT_ADDR,
                    normalizedPattern = N1324_LOCAL_VAULT_ADDR,
                    createdAtEpochMillis = N1324_BASE_TS,
                    updatedAtEpochMillis = N1324_BASE_TS,
                    isEnabled = true,
                ),
                BlockRuleEntity(
                    ruleId = "n1381-vault-br-keyword",
                    ruleType = "SENDER",
                    pattern = "+15550100777",
                    normalizedPattern = "+15550100777",
                    createdAtEpochMillis = N1324_BASE_TS,
                    updatedAtEpochMillis = N1324_BASE_TS,
                    isEnabled = true,
                ),
            ),
        )
    }

    suspend fun seedVaultedTrustedSenderAndTraiReport(database: PrivateSmsDatabase) {
        database.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 89L,
                normalizedAddressKey = N1324_LOCAL_VAULT_ADDR,
                lockedAtMillis = N1324_BASE_TS,
            ),
        )
        database.trustedSenderDao().upsert(
            TrustedSenderEntity(
                trustedId = "n1381-vault-ts-collision",
                displayAddress = N1324_LOCAL_VAULT_ADDR,
                normalizedAddress = N1324_LOCAL_VAULT_ADDR,
                note = "local-vault-note",
                createdAtEpochMillis = N1324_BASE_TS,
                updatedAtEpochMillis = N1324_BASE_TS,
            ),
        )
        database.trai1909ReportDao().upsert(
            Trai1909ReportEntity(
                reportId = "n1381-vault-trai-collision",
                senderAddress = N1324_LOCAL_VAULT_ADDR,
                normalizedSender = N1324_LOCAL_VAULT_ADDR,
                complaintExcerpt = "Vault local complaint",
                dispatchedPayload = "Vault local payload",
                status = "DRAFT",
                createdAtEpochMillis = N1324_BASE_TS,
                updatedAtEpochMillis = N1324_BASE_TS,
            ),
        )
    }

    fun buildBlockRuleCollisionArchive(recoveryKey: RecoveryKey): ByteArray =
        writeArchive(recoveryKey) { write ->
            write(
                NdjsonArchiveRecord.BlockRule(
                    BlockRuleBackupRecord(
                        ruleId = "n1381-vault-br-sender",
                        ruleType = "SENDER",
                        pattern = N1324_PUBLIC_ADDR,
                        normalizedPattern = N1324_PUBLIC_ADDR,
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS + 10_000L,
                        isEnabled = true,
                    ),
                ),
            )
            write(
                NdjsonArchiveRecord.BlockRule(
                    BlockRuleBackupRecord(
                        ruleId = "n1381-vault-br-keyword",
                        ruleType = "KEYWORD",
                        pattern = "lottery",
                        normalizedPattern = "lottery",
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS + 10_000L,
                        isEnabled = true,
                    ),
                ),
            )
            write(
                NdjsonArchiveRecord.BlockRule(
                    BlockRuleBackupRecord(
                        ruleId = "n1381-parenthesized-vault-br",
                        ruleType = "SENDER",
                        pattern = "(+1) 555-010-0888",
                        normalizedPattern = "(+1) 555-010-0888",
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS + 10_000L,
                        isEnabled = true,
                    ),
                ),
            )
            write(
                NdjsonArchiveRecord.BlockRule(
                    BlockRuleBackupRecord(
                        ruleId = "n1381-public-br-ok",
                        ruleType = "SENDER",
                        pattern = N1324_PUBLIC_ADDR,
                        normalizedPattern = N1324_PUBLIC_ADDR,
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS,
                        isEnabled = true,
                    ),
                ),
            )
        }

    fun buildTrustedAndTraiCollisionArchive(recoveryKey: RecoveryKey): ByteArray =
        writeArchive(recoveryKey) { write ->
            write(
                NdjsonArchiveRecord.TrustedSender(
                    TrustedSenderBackupRecord(
                        trustedId = "n1381-vault-ts-collision",
                        displayAddress = N1324_PUBLIC_ADDR,
                        normalizedAddress = N1324_PUBLIC_ADDR,
                        note = "overwritten-public-note",
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS + 10_000L,
                    ),
                ),
            )
            write(
                NdjsonArchiveRecord.TrustedSender(
                    TrustedSenderBackupRecord(
                        trustedId = "n1381-public-ts-ok",
                        displayAddress = "+15550100222",
                        normalizedAddress = "+15550100222",
                        note = "public-note",
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS,
                    ),
                ),
            )
            write(
                NdjsonArchiveRecord.Trai1909Report(
                    Trai1909ReportBackupRecord(
                        reportId = "n1381-vault-trai-collision",
                        senderAddress = N1324_PUBLIC_ADDR,
                        normalizedSender = N1324_PUBLIC_ADDR,
                        complaintExcerpt = "Overwritten public complaint",
                        dispatchedPayload = "Overwritten public payload",
                        status = "ACKNOWLEDGED",
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS + 10_000L,
                        acknowledgedAtEpochMillis = N1324_BASE_TS + 10_000L,
                    ),
                ),
            )
            write(
                NdjsonArchiveRecord.Trai1909Report(
                    Trai1909ReportBackupRecord(
                        reportId = "n1381-public-trai-ok",
                        senderAddress = N1324_PUBLIC_ADDR,
                        normalizedSender = N1324_PUBLIC_ADDR,
                        complaintExcerpt = "Public complaint",
                        dispatchedPayload = "Public payload",
                        status = "DRAFT",
                        createdAtEpochMillis = N1324_BASE_TS,
                        updatedAtEpochMillis = N1324_BASE_TS,
                    ),
                ),
            )
        }

    private fun writeArchive(
        recoveryKey: RecoveryKey,
        writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val sink =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = baos

                override fun openInputStream(): InputStream = ByteArrayInputStream(baos.toByteArray())
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = sink,
            passphrase = "wave-n1381-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = N1324_FAST_ARGON2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = N1324_BASE_TS,
        ) { output ->
            val writer = BackupArchiveNdjsonCodec.openWriter(output)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    backupId = UUID.randomUUID().toString(),
                    createdAtEpochMs = N1324_BASE_TS,
                ),
            )
            writeRecords(writer::writeRecord)
            writer.flush()
        }
        return baos.toByteArray()
    }
}
