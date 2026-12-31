package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.OnDeviceVaultScope
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

private const val N1307_PUBLIC_ADDR = "+15551000101"
private const val N1307_VAULT_THREAD_ADDR = "+15559000101"
private const val N1307_VAULT_PREREG_ADDR = "+15559000102"
private const val N1307_VAULT_SMS_ADDR = "+15559000103"
private const val N1307_SUPPRESSED_ADDR = "+15551000104"
private const val N1307_BASE_TS = 1_771_000_000_000L

private val N1307_FAST_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1307Pass1LockedVaultGateTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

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
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun lockedAndDecoyRestore_blocksVaultedSmsMmsPreRegAndLinkedAuxRecords_evenWhenMessagesPrecedeVaultedThread() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildOutOfOrderVaultAndAuxArchive(recoveryKey)

            val auth = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000)
            auth.configureVaultPin("123456".toCharArray())
            auth.configureDecoyVaultPin("654321".toCharArray())
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, auth.unlockVaultWithPinForMode("654321".toCharArray()))
            assertFalse(auth.isUnlocked.value)

            val store = InMemorySmsRestoreStore()
            val manager = createTestRestoreManager(store)
            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = auth.isUnlocked.value),
                ) as RestoreOutcome.Completed

            assertEquals(listOf(N1307_PUBLIC_ADDR), store.currentMessages().map { it.address })
            assertEquals(listOf("mms-public"), store.currentMmsMessages().map { it.messageId })
            assertEquals(listOf("rem-public"), store.currentReminders().map { it.id })
            assertEquals(listOf("fin-public"), store.currentFinanceTransactions().map { it.id })
            assertEquals(1, outcome.organizationCounts.starredMessagesRestored)
            assertEquals(1, outcome.organizationCounts.singleMessageOverridesRestored)
        }

    @Test
    fun pass1PreviewAndArchiveViewer_omitPreRegisteredVaultContacts_andFailClosedOnMalformedJson() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val validArchiveBytes = buildPreRegPreviewArchive(recoveryKey)
            val malformedArchiveBytes = buildMalformedPreRegPreviewArchive(recoveryKey)
            val manager = createTestRestoreManager(InMemorySmsRestoreStore())
            val viewerIndexer =
                BackupArchiveViewerIndexer(
                    factoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() },
                )

            assertPreviewShowsOnlyPublic(manager, validArchiveBytes, recoveryKey)
            assertViewerShowsOnlyPublic(
                viewerIndexer,
                application,
                tempFolder.newFolder("viewer_prereg_valid"),
                validArchiveBytes,
                recoveryKey,
            )
            assertMalformedPreviewFailsClosed(manager, malformedArchiveBytes, recoveryKey)
            assertMalformedViewerFailsClosed(
                viewerIndexer,
                application,
                tempFolder.newFolder("viewer_prereg_malformed"),
                malformedArchiveBytes,
                recoveryKey,
            )
        }

    @Test
    fun malformedHeaderPreRegJsonOrNullOnDeviceScope_failsClosedAndSkipsPublicWritesDuringLockedRestore() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val malformedHeaderArchive = buildFailClosedRestoreArchive(recoveryKey, malformedHeader = true)
            val storeA = InMemorySmsRestoreStore()
            val outcomeA =
                createTestRestoreManager(storeA).restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(malformedHeaderArchive) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = false),
                ) as RestoreOutcome.Completed

            assertTrue(storeA.currentMessages().isEmpty())
            assertTrue(storeA.currentReminders().isEmpty())
            assertTrue(storeA.currentFinanceTransactions().isEmpty())
            assertEquals(0, outcomeA.organizationCounts.starredMessagesRestored)
            assertEquals(0, outcomeA.organizationCounts.settingsRestored)

            val validArchive = buildFailClosedRestoreArchive(recoveryKey, malformedHeader = false)
            val delegateStoreB = InMemorySmsRestoreStore()
            val nullScopeStore =
                object : SmsRestoreStore by delegateStoreB {
                    override suspend fun currentOnDeviceVaultScope(): OnDeviceVaultScope? = null
                }
            createTestRestoreManager(nullScopeStore).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(validArchive) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                contentSelection = RestoreContentSelection(includeProtectedVault = false),
            ) as RestoreOutcome.Completed

            assertTrue(nullScopeStore.currentMessages().isEmpty())
            assertTrue(nullScopeStore.currentReminders().isEmpty())
            assertTrue(nullScopeStore.currentFinanceTransactions().isEmpty())
        }

    @Test
    fun backupCapture_omitsRetainedVaultedPreRegisteredAndSuppressedTelephonyRows() =
        runBlocking {
            seedCaptureVaultAndSuppressionState(database)
            ShadowContentResolver.registerProviderInternal(
                Telephony.Sms.CONTENT_URI.authority!!,
                TestCaptureSmsProvider(buildCaptureSmsRows()),
            )
            val mmsGateway = CaptureFilteringMmsGateway(buildCaptureMmsRecords())
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = mmsGateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = N1307_BASE_TS,
                )

            val capturedSms = dataSource.smsMessages().toList()
            assertEquals(listOf(1001L), capturedSms.map { it.providerMessageId })
            assertEquals(listOf(N1307_PUBLIC_ADDR), capturedSms.map { it.address })

            val capturedMms = dataSource.mmsMessages().toList()
            assertEquals(listOf(2001L), capturedMms.map { it.providerMessageId })
        }

    @Test
    fun unlockedRestore_stillRestoresVaultOwnedRecordsNormally() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildUnlockedVaultArchive(recoveryKey)
            val store = InMemorySmsRestoreStore()
            val outcome =
                createTestRestoreManager(store).restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeProtectedVault = true),
                ) as RestoreOutcome.Completed

            assertEquals(1, store.currentMessages().size)
            assertEquals(1, outcome.summary.vaultItemsRestored)
            assertEquals(1, outcome.summary.vaultedThreadsRestored)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun createTestRestoreManager(store: SmsRestoreStore): BackupRestoreManager =
    BackupRestoreManager(
        store = store,
        logger = PrivacySafeLogger(),
        dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
    )

private suspend fun assertPreviewShowsOnlyPublic(
    manager: BackupRestoreManager,
    archiveBytes: ByteArray,
    recoveryKey: RecoveryKey,
) {
    val previewOutcome =
        manager.restoreFromArchiveStream(
            openArchiveStream = { ByteArrayInputStream(archiveBytes) },
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
            conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
            requirePreview = true,
            includeProtectedVaultInPreview = false,
        ) as RestoreOutcome.PreviewReady
    try {
        assertEquals(1, previewOutcome.preview.smsCount)
        assertEquals(listOf(N1307_PUBLIC_ADDR), previewOutcome.preview.conversations.map { it.conversationKey })
        assertEquals(1, previewOutcome.preview.protectedVaultCount)
    } finally {
        previewOutcome.pendingSession?.close()
    }
}

private suspend fun assertViewerShowsOnlyPublic(
    viewerIndexer: BackupArchiveViewerIndexer,
    application: Application,
    cacheRoot: java.io.File,
    archiveBytes: ByteArray,
    recoveryKey: RecoveryKey,
) {
    viewerIndexer
        .indexPsmsbakArchive(
            context = application,
            cacheRoot = cacheRoot,
            openArchiveStream = { ByteArrayInputStream(archiveBytes) },
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
            includeProtectedVaultInPreview = false,
        ).use { indexed ->
            assertEquals(1, indexed.preview.smsCount)
            assertEquals(listOf(N1307_PUBLIC_ADDR), indexed.preview.conversations.map { it.conversationKey })
            val visible = indexed.store.getConversationsPage(includeProtected = false, offset = 0, limit = 20).items
            assertEquals(listOf(N1307_PUBLIC_ADDR), visible.map { it.conversationKey })
        }
}

private suspend fun assertMalformedPreviewFailsClosed(
    manager: BackupRestoreManager,
    archiveBytes: ByteArray,
    recoveryKey: RecoveryKey,
) {
    val previewOutcome =
        manager.restoreFromArchiveStream(
            openArchiveStream = { ByteArrayInputStream(archiveBytes) },
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
            conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
            requirePreview = true,
            includeProtectedVaultInPreview = false,
        ) as RestoreOutcome.PreviewReady
    try {
        assertEquals(0, previewOutcome.preview.smsCount)
        assertTrue(previewOutcome.preview.conversations.isEmpty())
    } finally {
        previewOutcome.pendingSession?.close()
    }
}

private suspend fun assertMalformedViewerFailsClosed(
    viewerIndexer: BackupArchiveViewerIndexer,
    application: Application,
    cacheRoot: java.io.File,
    archiveBytes: ByteArray,
    recoveryKey: RecoveryKey,
) {
    viewerIndexer
        .indexPsmsbakArchive(
            context = application,
            cacheRoot = cacheRoot,
            openArchiveStream = { ByteArrayInputStream(archiveBytes) },
            credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
            includeProtectedVaultInPreview = false,
        ).use { indexed ->
            assertEquals(0, indexed.preview.smsCount)
            assertTrue(indexed.preview.conversations.isEmpty())
            val visible = indexed.store.getConversationsPage(includeProtected = false, offset = 0, limit = 20).items
            assertTrue(visible.isEmpty())
        }
}

private fun buildOutOfOrderVaultAndAuxArchive(recoveryKey: RecoveryKey): ByteArray {
    val publicSms = sampleSms(N1307_PUBLIC_ADDR, "Public message body", N1307_BASE_TS, 101L)
    val vaultedThreadSms = sampleSms(N1307_VAULT_THREAD_ADDR, "Secret vaulted thread SMS", N1307_BASE_TS + 1_000L, 201L)
    val preRegSms = sampleSms(N1307_VAULT_PREREG_ADDR, "Secret pre-registered Vault SMS", N1307_BASE_TS + 2_000L, 202L)
    val publicFp = MessageDeduplicator.messageFingerprint(publicSms)
    val vaultedFp = MessageDeduplicator.messageFingerprint(vaultedThreadSms)
    val preRegFp = MessageDeduplicator.messageFingerprint(preRegSms)
    val preRegJson =
        """[{"normalizedAddress":"$N1307_VAULT_PREREG_ADDR","displayAddress":"$N1307_VAULT_PREREG_ADDR","createdAtMillis":$N1307_BASE_TS}]"""

    return buildEncryptedArchiveBytes(
        recoveryKey = recoveryKey,
        headerSettings = mapOf(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to preRegJson),
    ) { write ->
        write(NdjsonArchiveRecord.Sms(publicSms))
        write(NdjsonArchiveRecord.Sms(vaultedThreadSms))
        write(NdjsonArchiveRecord.Sms(preRegSms))
        write(NdjsonArchiveRecord.Mms(sampleMms("mms-public", listOf(MmsAddressRecord(MmsAddressRole.TYPE_FROM, N1307_PUBLIC_ADDR)), 301L)))
        write(
            NdjsonArchiveRecord.Mms(
                sampleMms("mms-vaulted", listOf(MmsAddressRecord(MmsAddressRole.TYPE_FROM, N1307_VAULT_THREAD_ADDR)), 302L),
            ),
        )
        write(
            NdjsonArchiveRecord.Mms(
                sampleMms(
                    "mms-prereg-group",
                    listOf(
                        MmsAddressRecord(MmsAddressRole.TYPE_FROM, N1307_PUBLIC_ADDR),
                        MmsAddressRecord(MmsAddressRole.TYPE_TO, N1307_VAULT_PREREG_ADDR),
                    ),
                    303L,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.VaultedThread(
                VaultedThreadRecord(
                    threadId = 55L,
                    normalizedAddressKey = N1307_VAULT_THREAD_ADDR,
                    lockedAtMillis = N1307_BASE_TS,
                ),
            ),
        )
        writeLinkedAuxRecords(write, publicFp, vaultedFp, preRegFp)
    }
}

private fun writeLinkedAuxRecords(
    write: (NdjsonArchiveRecord) -> Unit,
    publicFp: String,
    vaultedFp: String,
    preRegFp: String,
) {
    write(sampleReminderRecord("rem-public", 101L, publicFp))
    write(sampleReminderRecord("rem-vault-thread", 201L, vaultedFp))
    write(sampleReminderRecord("rem-vault-prereg", 202L, preRegFp))
    write(sampleFinanceRecord("fin-public", publicFp, 50_000L))
    write(sampleFinanceRecord("fin-vault", vaultedFp, 99_900L))
    write(
        NdjsonArchiveRecord.StarredMessage(
            StarredMessageBackupRecord(
                messageId = "sms:101",
                starredAtEpochMillis = N1307_BASE_TS,
                messageFingerprint = publicFp,
                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.StarredMessage(
            StarredMessageBackupRecord(
                messageId = "sms:201",
                starredAtEpochMillis = N1307_BASE_TS + 1_000L,
                messageFingerprint = vaultedFp,
                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.SingleMessageOverride(
            SingleMessageOverrideBackupRecord(
                messageId = "sms:101",
                targetCategory = "Personal",
                updatedAtEpochMs = N1307_BASE_TS,
                messageFingerprint = publicFp,
                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.SingleMessageOverride(
            SingleMessageOverrideBackupRecord(
                messageId = "sms:202",
                targetCategory = "Finance",
                updatedAtEpochMs = N1307_BASE_TS + 2_000L,
                messageFingerprint = preRegFp,
                protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
            ),
        ),
    )
}

private fun buildPreRegPreviewArchive(recoveryKey: RecoveryKey): ByteArray {
    val preRegJson =
        """[{"normalizedAddress":"$N1307_VAULT_PREREG_ADDR","displayAddress":"Secret PreReg","createdAtMillis":$N1307_BASE_TS}]"""
    return buildEncryptedArchiveBytes(
        recoveryKey = recoveryKey,
        headerSettings = mapOf(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to preRegJson),
    ) { write ->
        write(NdjsonArchiveRecord.Sms(sampleSms(N1307_PUBLIC_ADDR, "Public preview message", N1307_BASE_TS)))
        write(NdjsonArchiveRecord.Sms(sampleSms(N1307_VAULT_PREREG_ADDR, "Secret pre-registered message", N1307_BASE_TS + 1_000L)))
    }
}

private fun buildMalformedPreRegPreviewArchive(recoveryKey: RecoveryKey): ByteArray =
    buildEncryptedArchiveBytes(
        recoveryKey = recoveryKey,
        headerSettings = mapOf(BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to "{not-json"),
    ) { write ->
        write(NdjsonArchiveRecord.Sms(sampleSms(N1307_PUBLIC_ADDR, "Public message behind malformed header", N1307_BASE_TS)))
    }

private fun buildFailClosedRestoreArchive(
    recoveryKey: RecoveryKey,
    malformedHeader: Boolean,
): ByteArray {
    val publicSms = sampleSms(N1307_PUBLIC_ADDR, "Public SMS", N1307_BASE_TS)
    val publicFp = MessageDeduplicator.messageFingerprint(publicSms)
    val settings =
        if (malformedHeader) {
            mapOf(
                BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to "{malformed",
                "app_theme" to "DARK",
            )
        } else {
            emptyMap()
        }
    return buildEncryptedArchiveBytes(recoveryKey = recoveryKey, headerSettings = settings) { write ->
        write(NdjsonArchiveRecord.Sms(publicSms))
        write(sampleReminderRecord("rem-fail-closed", 1L, publicFp))
        write(sampleFinanceRecord("fin-fail-closed", publicFp, 10_000L))
        write(
            NdjsonArchiveRecord.StarredMessage(
                StarredMessageBackupRecord(
                    messageId = "sms:1",
                    starredAtEpochMillis = N1307_BASE_TS,
                    messageFingerprint = publicFp,
                ),
            ),
        )
    }
}

private fun buildUnlockedVaultArchive(recoveryKey: RecoveryKey): ByteArray =
    buildEncryptedArchiveBytes(recoveryKey = recoveryKey) { write ->
        write(NdjsonArchiveRecord.Sms(sampleSms(N1307_PUBLIC_ADDR, "Public SMS", N1307_BASE_TS)))
        write(
            NdjsonArchiveRecord.VaultedThread(
                VaultedThreadRecord(
                    threadId = 88L,
                    normalizedAddressKey = N1307_VAULT_SMS_ADDR,
                    lockedAtMillis = N1307_BASE_TS,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.VaultTrashSms(
                VaultTrashSmsRecord(
                    originalMessageMetaId = 500L,
                    threadId = 88L,
                    address = N1307_VAULT_SMS_ADDR,
                    storageState = MessageStorageState.VAULT_OWNED.name,
                    timestampMillis = N1307_BASE_TS + 1_000L,
                    createdAtMillis = N1307_BASE_TS + 1_000L,
                    updatedAtMillis = N1307_BASE_TS + 1_000L,
                    body = "Vault owned SMS",
                ),
            ),
        )
    }

private suspend fun seedCaptureVaultAndSuppressionState(database: PrivateSmsDatabase) {
    database.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(threadId = 700L, normalizedAddressKey = N1307_VAULT_THREAD_ADDR, lockedAtMillis = N1307_BASE_TS),
    )
    VaultPreRegisteredContactsStore(database.appMetadataDao()).registerContact(
        rawAddress = N1307_VAULT_PREREG_ADDR,
        displayName = "PreReg Capture",
        nowMillis = N1307_BASE_TS,
    )
    seedSuppressedMessageWithTombstone(
        database = database,
        protocol = MessageProtocol.SMS,
        providerId = 1004L,
        providerUri = "content://sms/1004",
        fingerprint = "fp-suppressed-sms",
        ownershipState = MessageStorageState.VAULT_OWNED,
    )
    seedSuppressedMessageWithTombstone(
        database = database,
        protocol = MessageProtocol.MMS,
        providerId = 2004L,
        providerUri = "content://mms/2004",
        fingerprint = "fp-suppressed-mms",
        ownershipState = MessageStorageState.TRASH_OWNED,
    )
}

@Suppress("LongParameterList")
private suspend fun seedSuppressedMessageWithTombstone(
    database: PrivateSmsDatabase,
    protocol: MessageProtocol,
    providerId: Long,
    providerUri: String,
    fingerprint: String,
    ownershipState: MessageStorageState,
) {
    val metaId =
        database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = 104L,
                address = N1307_SUPPRESSED_ADDR,
                protocol = protocol,
                providerMessageId = providerId,
                storageState = ownershipState,
                timestampMillis = N1307_BASE_TS + 3_000L,
                isRead = true,
                displayTitle = N1307_SUPPRESSED_ADDR,
                previewSummary = "Retained suppressed",
                createdAtMillis = N1307_BASE_TS,
                updatedAtMillis = N1307_BASE_TS,
            ),
        )
    database.vaultTrashDao().upsertSuppressionTombstone(
        SuppressionTombstoneEntity(
            messageMetaId = metaId,
            protocol = protocol,
            suppressedProviderId = providerId,
            suppressedProviderUri = providerUri,
            envelopeFingerprint = fingerprint,
            ownershipState = ownershipState,
            createdAtMillis = N1307_BASE_TS,
        ),
    )
}

private fun buildCaptureSmsRows(): List<N1307TestSmsRow> =
    listOf(
        N1307TestSmsRow(1001L, 100L, N1307_PUBLIC_ADDR, "Public SMS", N1307_BASE_TS),
        N1307TestSmsRow(1002L, 700L, N1307_VAULT_THREAD_ADDR, "Retained vaulted thread SMS", N1307_BASE_TS + 1_000L),
        N1307TestSmsRow(1003L, 701L, N1307_VAULT_PREREG_ADDR, "Retained pre-reg SMS", N1307_BASE_TS + 2_000L),
        N1307TestSmsRow(1004L, 104L, N1307_SUPPRESSED_ADDR, "Retained suppressed SMS", N1307_BASE_TS + 3_000L),
    )

private fun buildCaptureMmsRecords(): List<ProviderMmsRecord> =
    listOf(
        testProviderMms(pduId = 2001L, threadId = 100L, address = N1307_PUBLIC_ADDR),
        testProviderMms(pduId = 2002L, threadId = 700L, address = N1307_VAULT_THREAD_ADDR),
        testProviderMms(pduId = 2003L, threadId = 701L, address = N1307_VAULT_PREREG_ADDR),
        testProviderMms(pduId = 2004L, threadId = 104L, address = N1307_SUPPRESSED_ADDR),
    )

private fun sampleSms(
    address: String,
    body: String,
    timestampEpochMs: Long,
    providerMessageId: Long? = null,
): SmsMessageRecord =
    SmsMessageRecord(
        address = address,
        body = body,
        timestampEpochMs = timestampEpochMs,
        isIncoming = true,
        providerMessageId = providerMessageId,
    )

private fun sampleMms(
    messageId: String,
    addresses: List<MmsAddressRecord>,
    providerMessageId: Long,
): MmsMessageRecord =
    MmsMessageRecord(
        timestampEpochMs = N1307_BASE_TS + 3_000L,
        messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
        messageId = messageId,
        subject = "Subject $messageId",
        addresses = addresses,
        parts = listOf(MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = "Body $messageId")),
        providerMessageId = providerMessageId,
    )

private fun sampleReminderRecord(
    id: String,
    sourceMessageId: Long,
    sourceFingerprint: String,
): NdjsonArchiveRecord.Reminder =
    NdjsonArchiveRecord.Reminder(
        record =
            ReminderRecord(
                id = id,
                title = "Bill $id",
                dueEpochMs = N1307_BASE_TS + 86_400_000L,
                sourceMessageFingerprint = sourceFingerprint,
            ),
        sourceMessageId = sourceMessageId,
        sourceMessageFingerprint = sourceFingerprint,
        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
    )

private fun sampleFinanceRecord(
    id: String,
    sourceFingerprint: String,
    amountMinorUnits: Long,
): NdjsonArchiveRecord.Finance =
    NdjsonArchiveRecord.Finance(
        record =
            FinanceTransactionRecord(
                id = id,
                institution = "HDFC",
                isCredit = false,
                amountMinorUnits = amountMinorUnits,
                maskedAccountLast4 = "1234",
                timestampEpochMs = N1307_BASE_TS,
                sourceMessageFingerprint = sourceFingerprint,
            ),
        sourceMessageFingerprint = sourceFingerprint,
        protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
    )

private fun testProviderMms(
    pduId: Long,
    threadId: Long,
    address: String,
): ProviderMmsRecord =
    ProviderMmsRecord(
        pdu =
            MmsPduHeader(
                originalPduId = pduId,
                originalThreadId = threadId,
                msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                dateSeconds = N1307_BASE_TS / 1_000L,
                dateSentSeconds = N1307_BASE_TS / 1_000L,
                read = true,
                seen = true,
                messageIdHeader = "mms-$pduId",
                subject = "Subject $pduId",
            ),
        addresses = listOf(MmsAddressEntry(seqOrder = 0, address = address, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
        parts = emptyList(),
    )

private fun buildEncryptedArchiveBytes(
    recoveryKey: RecoveryKey,
    headerSettings: Map<String, String> = emptyMap(),
    emit: ((NdjsonArchiveRecord) -> Unit) -> Unit,
): ByteArray {
    val output = ByteArrayOutputStream()
    val store =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = output

            override fun openInputStream(): InputStream = ByteArrayInputStream(output.toByteArray())
        }
    StreamingBackupEngine().createAndVerifyBackup(
        destinationStore = store,
        passphrase = "N1307TestPassphrase!9".toCharArray(),
        recoveryKey = recoveryKey,
        argon2Config = N1307_FAST_ARGON2,
        backupId = UUID.randomUUID(),
        createdAtEpochMillis = N1307_BASE_TS,
    ) { sink ->
        val writer = BackupArchiveNdjsonCodec.openWriter(sink)
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                backupId = UUID.randomUUID().toString(),
                createdAtEpochMs = N1307_BASE_TS,
                settings = headerSettings,
            ),
        )
        emit { rec -> writer.writeRecord(rec) }
        writer.flush()
    }
    return output.toByteArray()
}

private data class N1307TestSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val date: Long,
)

private class TestCaptureSmsProvider(
    private val rows: List<N1307TestSmsRow>,
) : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(columns)
        for (row in rows) {
            cursor.addRow(
                arrayOf<Any>(
                    row.id,
                    row.threadId,
                    row.address,
                    row.body,
                    row.date,
                    Telephony.Sms.MESSAGE_TYPE_INBOX,
                    1,
                    1,
                ),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

private class CaptureFilteringMmsGateway(
    private val records: List<ProviderMmsRecord>,
) : FakeTelephonyProviderGateway() {
    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(records)
}
