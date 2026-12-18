package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderScheduleRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentMmsAndVaultRestoreHelper
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatchedRestoreTransactionsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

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
    @Suppress("LongMethod")
    fun batchedRestore_persistsScopedRulesAndReminders_andReconcilesOutsideTransaction() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            var coordinatorQueried = false
            var wasInTransactionDuringReconcile = true
            var persistedCountBeforeReconcile = 0
            val scheduleProvider =
                Provider<DirectBootScheduleCoordinator> {
                    coordinatorQueried = true
                    wasInTransactionDuringReconcile = database.inTransaction()
                    persistedCountBeforeReconcile =
                        runBlocking {
                            database
                                .reminderScheduleDao()
                                .observeAllRemindersWithSchedules()
                                .first()
                                .size
                        }
                    throw UnsupportedOperationException("Sentinel stop before AlarmManager scheduling")
                }
            val store =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    scheduleCoordinatorProvider = scheduleProvider,
                )

            val rules =
                (1..60).map { i ->
                    ScopedSenderRuleBackupRecord(
                        ruleId = "batch-rule-$i",
                        normalizedSender = "sender-$i",
                        displaySender = "Sender $i",
                        scope = RuleScope.ALL_NON_OTP.name,
                        targetCategory = SmsCategory.TRANSACTIONS.name,
                        customFolderName = if (i % 2 == 0) "Bills" else null,
                        normalizedTemplateHash = "",
                        scopedCompositeKey = "sender-$i::ALL_NON_OTP::",
                        intentLabelsCsv = "BILL",
                        createdAtEpochMs = 1_767_000_000_000L + i,
                        updatedAtEpochMs = 1_767_000_100_000L + i,
                    )
                }
            store.replaceScopedSenderRules(rules)
            assertEquals(60, database.scopedMoveRuleDao().getAllRules().size)

            val reminders =
                (1..20).map { i ->
                    val due = 1_770_000_000_000L + i * 60_000L
                    ReminderRecord(
                        id = "rem-$i",
                        title = "Pay bill #$i",
                        dueEpochMs = due,
                        reminderType = ReminderType.BILL.name,
                        status = if (i % 4 == 0) ReminderStatus.COMPLETED.name else ReminderStatus.ACTIVE.name,
                        schedules =
                            listOf(
                                ReminderScheduleRecord(
                                    scheduleId = "sched-$i",
                                    triggerEpochMillis = due - 30 * 60_000L,
                                ),
                            ),
                    )
                }
            runCatching { store.replaceReminders(reminders) }

            assertTrue("Schedule coordinator must be invoked after batch upsert", coordinatorQueried)
            assertFalse("reconcileAll must run outside any active Room transaction", wasInTransactionDuringReconcile)
            assertEquals(20, persistedCountBeforeReconcile)
            val persisted = database.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(20, persisted.size)
            assertTrue(persisted.all { it.schedules.isNotEmpty() })
        }

    @Test
    fun batchedRestore_flushesVaultTrashBeforeTombstones_soEveryTombstoneLinksToRestoredMetaId() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val cryptoRoot = tempFolder.newFolder("tombstone_order_crypto")
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val passphrase = "batched-vault-tombstone-pass!".toCharArray()

            val archiveBytes = buildBatchedVaultAndTombstoneArchive(passphrase.copyOf(), smsCount = 120, tombstoneCount = 15)
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    attachmentCrypto = attachmentCrypto,
                )
            val restoreManager = BackupRestoreManager(restoreStore, logger, dispatcherProvider = dispatcherProvider)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(120, outcome.summary.vaultItemsRestored)
            assertEquals(10, outcome.summary.vaultedThreadsRestored)
            // Unmatched source-device tombstones (no corresponding target provider row) are safely skipped.
            assertEquals(0, outcome.summary.tombstonesRestored)

            val dao = database.vaultTrashDao()
            val restoredMetas = dao.getHiddenMessageMetasPage(afterMessageMetaId = 0L, limit = 200)
            assertEquals(120, restoredMetas.size)

            val tombstones = dao.getAllSuppressionTombstones()
            assertEquals(0, tombstones.size)
            val vaultedThreads = dao.getAllVaultedThreads()
            assertEquals(10, vaultedThreads.size)
            assertTrue(
                "Vaulted threads without active target provider threads must receive negative synthetic IDs",
                vaultedThreads.all { it.threadId < 0L },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun restoreVaultTrashMmsBatch_deletesAllWrittenTinkAttachmentsWhenDatabaseInsertFails() =
        runBlocking {
            val cryptoRoot = tempFolder.newFolder("tink_rollback_crypto")
            val attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper())
            val helper =
                PersistentMmsAndVaultRestoreHelper(
                    databaseProvider = Provider { database },
                    providerGateway = null,
                    attachmentCrypto = attachmentCrypto,
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                )
            val originBackupId = UUID.randomUUID()
            val plaintext1 = ByteArray(4096) { 0x11 }
            val plaintext2 = ByteArray(4096) { 0x22 }
            val sha1 = PartPayloadHasher.hashStream(ByteArrayInputStream(plaintext1)).sha256Hex
            val sha2 = PartPayloadHasher.hashStream(ByteArrayInputStream(plaintext2)).sha256Hex
            val encryptedBlobs = LinkedHashMap<String, ByteArray>()
            val blobTable = LinkedHashMap<String, SidecarBlobReference>()
            for ((sha, plain) in listOf(sha1 to plaintext1, sha2 to plaintext2)) {
                val encOut = ByteArrayOutputStream()
                val encrypted =
                    SidecarBlobCipher.encryptBlob(
                        plaintextInput = ByteArrayInputStream(plain),
                        ciphertextOutput = encOut,
                        expectedSha256Hex = sha,
                        backupId = originBackupId,
                    )
                encryptedBlobs[sha] = encOut.toByteArray()
                blobTable[sha] =
                    SidecarBlobReference(
                        sha256Hex = sha,
                        keyBase64 = encrypted.keyBase64,
                        originBackupId = originBackupId.toString(),
                        plaintextSizeBytes = encrypted.plaintextSizeBytes,
                        encryptedSizeBytes = encrypted.encryptedSizeBytes,
                        contentType = "image/jpeg",
                    )
            }
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = encryptedBlobs.containsKey(sha256Hex)

                    override fun openBlobInputStream(sha256Hex: String): InputStream =
                        ByteArrayInputStream(encryptedBlobs.getValue(sha256Hex))
                }
            val records =
                listOf(
                    buildVaultTrashMmsRecord(metaId = 501L, sha256Hex = sha1, timestamp = 1_768_000_001_000L),
                    buildVaultTrashMmsRecord(metaId = 502L, sha256Hex = sha2, timestamp = 1_768_000_002_000L),
                )

            // Warm up existing-key cache while DB is open, then close DB so batch insert fails after Tink files are written
            helper.beginSession()
            database.close()

            val threw =
                runCatching {
                    helper.restoreVaultTrashMmsBatch(
                        records = records,
                        blobTable = blobTable,
                        blobSource = blobSource,
                    )
                }.isFailure
            assertTrue("Expected batch DB insert to fail on closed database", threw)

            val remainingFiles =
                cryptoRoot
                    .walkTopDown()
                    .filter { it.isFile }
                    .toList()
            assertEquals(
                "All Tink attachment files written for the failed batch must be cleaned up",
                emptyList<File>(),
                remainingFiles,
            )
        }

    @Suppress("LongMethod")
    private fun buildBatchedVaultAndTombstoneArchive(
        passphrase: CharArray,
        smsCount: Int,
        tombstoneCount: Int,
    ): ByteArray {
        val archiveFile = File(tempFolder.root, "batched-vault-${UUID.randomUUID()}.psmsbak")
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase,
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = 1_767_500_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = 1,
                    backupId = UUID.randomUUID().toString(),
                    createdAtEpochMs = 1_767_500_000_000L,
                ),
            )
            for (i in 1..smsCount) {
                val originalMetaId = 10_000L + i
                val addr = "+91981111${i.toString().padStart(4, '0')}"
                val ts = 1_767_500_000_000L + i
                writer.writeRecord(
                    NdjsonArchiveRecord.VaultTrashSms(
                        VaultTrashSmsRecord(
                            originalMessageMetaId = originalMetaId,
                            threadId = i.toLong(),
                            address = addr,
                            storageState = MessageStorageState.VAULT_OWNED.name,
                            timestampMillis = ts,
                            isRead = true,
                            createdAtMillis = ts,
                            updatedAtMillis = ts,
                            originalProviderId = i.toLong(),
                            originalThreadId = i.toLong(),
                            body = "Vault secret #$i",
                            dateMillis = ts,
                            dateSentMillis = ts,
                            smsType = 1,
                        ),
                    ),
                )
                if (i <= tombstoneCount) {
                    writer.writeRecord(
                        NdjsonArchiveRecord.SuppressionTombstone(
                            SuppressionTombstoneRecord(
                                originalMessageMetaId = originalMetaId,
                                protocol = MessageProtocol.SMS.name,
                                suppressedProviderId = i.toLong(),
                                suppressedProviderUri = "content://sms/$i",
                                envelopeFingerprint = "fp-tombstone-$i",
                                ownershipState = MessageStorageState.VAULT_OWNED.name,
                                createdAtMillis = ts,
                            ),
                        ),
                    )
                }
            }
            for (t in 1..10) {
                writer.writeRecord(
                    NdjsonArchiveRecord.VaultedThread(
                        VaultedThreadRecord(
                            threadId = 200L + t,
                            normalizedAddressKey = "+91982222${t.toString().padStart(4, '0')}",
                            lockedAtMillis = 1_767_500_100_000L + t,
                        ),
                    ),
                )
            }
            writer.flush()
        }
        return archiveFile.readBytes()
    }

    private fun buildVaultTrashMmsRecord(
        metaId: Long,
        sha256Hex: String,
        timestamp: Long,
    ): VaultTrashMmsRecord =
        VaultTrashMmsRecord(
            originalMessageMetaId = metaId,
            threadId = 99L,
            address = "+919833330001",
            storageState = MessageStorageState.VAULT_OWNED.name,
            timestampMillis = timestamp,
            isRead = true,
            createdAtMillis = timestamp,
            updatedAtMillis = timestamp,
            pdu =
                ArchivedMmsPduRecord(
                    originalPduId = metaId,
                    originalThreadId = 99L,
                    msgBox = 1,
                    dateSeconds = timestamp / 1000L,
                    dateSentSeconds = timestamp / 1000L,
                    read = true,
                    seen = true,
                    messageIdHeader = "mms-batch-$metaId",
                    contentType = "application/vnd.wap.multipart.related",
                ),
            addresses =
                listOf(
                    ArchivedMmsAddrRecord(
                        seqOrder = 0,
                        address = "+919833330001",
                        addrType = 137,
                    ),
                ),
            parts =
                listOf(
                    ArchivedMmsPartRecord(
                        seqOrder = 0,
                        seq = 0,
                        contentType = "image/jpeg",
                        fileName = "photo-$metaId.jpg",
                        blobSha256 = sha256Hex,
                        plaintextByteSize = 4096L,
                    ),
                ),
        )
}
