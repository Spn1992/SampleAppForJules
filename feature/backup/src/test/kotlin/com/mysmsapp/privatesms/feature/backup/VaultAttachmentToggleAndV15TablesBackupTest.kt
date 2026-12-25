package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import com.mysmsapp.privatesms.feature.backup.worker.writeVaultAndTrashRecords
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultAttachmentToggleAndV15TablesBackupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    @Test
    @Suppress("LongMethod")
    fun backup_withIncludeMmsAttachmentsFalse_omitsVaultTrashBinaryBlobsAndKeepsTextParts() =
        runBlocking {
            val now = 1_765_000_000_000L
            val passphrase = "vault-toggle-passphrase!".toCharArray()
            val backupId = UUID.randomUUID()
            val binaryBytes = ByteArray(512) { 0x42 }
            val binarySha = PartPayloadHasher.hashStream(ByteArrayInputStream(binaryBytes)).sha256Hex

            val dataSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = now

                    override fun smsMessages() = emptyFlow<com.mysmsapp.privatesms.core.model.SmsMessageRecord>()

                    override fun senderRules() = emptyFlow<com.mysmsapp.privatesms.core.model.SenderRuleRecord>()

                    override fun reminders() = emptyFlow<com.mysmsapp.privatesms.core.model.ReminderRecord>()

                    override fun financeTransactions() = emptyFlow<com.mysmsapp.privatesms.core.model.FinanceTransactionRecord>()

                    override fun vaultTrashMmsMessages() =
                        flowOf(
                            VaultTrashMmsBackupSource(
                                originalMessageMetaId = 77L,
                                threadId = 10L,
                                address = "+15551230000",
                                storageState = MessageStorageState.VAULT_OWNED.name,
                                timestampMillis = now,
                                createdAtMillis = now,
                                updatedAtMillis = now,
                                pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = now / 1000L),
                                addresses = emptyList(),
                                parts =
                                    listOf(
                                        VaultTrashMmsPartBackupSource(
                                            seqOrder = 0,
                                            contentType = "text/plain",
                                            textContent = "Vault caption",
                                        ),
                                        VaultTrashMmsPartBackupSource(
                                            seqOrder = 1,
                                            contentType = "image/jpeg",
                                            fileName = "secret.jpg",
                                            expectedPlaintextSha256 = binarySha,
                                            expectedPlaintextByteSize = binaryBytes.size.toLong(),
                                            openBinaryStream = { ByteArrayInputStream(binaryBytes) },
                                        ),
                                    ),
                            ),
                        )
                }

            val referencedBlobTable = LinkedHashMap<String, SidecarBlobReference>()
            val archiveFile = tempFolder.newFile("vault_toggle.psmsbak")
            val artifactStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }
            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = artifactStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = backupId.toString(),
                        createdAtEpochMs = now,
                    ),
                )
                val writtenBlobs = mutableListOf<String>()
                val fakeBlobIndex =
                    object : com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex {
                        override fun contains(sha256Hex: String): Boolean = false

                        override fun listBlobs(): Set<String> = emptySet()

                        override fun openInputStream(sha256Hex: String): InputStream = error("unexpected")

                        override fun writeBlobStream(
                            sha256Hex: String,
                            writer: (OutputStream) -> Unit,
                        ): Long {
                            writtenBlobs.add(sha256Hex)
                            return 0L
                        }

                        override fun deleteBlob(sha256Hex: String): Boolean = false
                    }
                val delta =
                    writeVaultAndTrashRecords(
                        dataSource = dataSource,
                        ndjsonWriter = writer,
                        blobIndex = fakeBlobIndex,
                        existingBlobRefs = emptyMap(),
                        referencedBlobTable = referencedBlobTable,
                        backupId = backupId,
                        includeMmsAttachments = false,
                    )
                assertTrue("Expected zero blobs written to SafBlobIndex", writtenBlobs.isEmpty())
                assertEquals(0, delta.newlyEncrypted)
                assertEquals(0, delta.existingSkipped)
                writer.flush()
            }

            assertTrue("Expected zero referenced sidecar blobs when includeMmsAttachments=false", referencedBlobTable.isEmpty())

            val store = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store, PrivacySafeLogger())
            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.summary.vaultItemsRestored)
            assertEquals(0, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            val restoredParts = store.restoredVaultTrashMms().single().parts
            assertEquals("Vault caption", restoredParts[0].textContent)
            assertNull("Binary part blobSha256 must be null when includeMmsAttachments=false", restoredParts[1].blobSha256)
        }

    @Test
    @Suppress("LongMethod")
    fun backupAndRestore_roundTripsV15ToV16Tables_trustedSendersBudgetsAndSavedOffersOnly() =
        runBlocking {
            val now = 1_765_000_000_000L
            sourceDb.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "trust-1",
                    displayAddress = "HDFCBK",
                    normalizedAddress = "hdfcbk",
                    note = "Primary bank",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            sourceDb.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = "OVERALL",
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 5_000_000L,
                    dismissedAlertLevel = "WARNING_80",
                    updatedAtEpochMillis = now,
                    dismissedYearMonth = "2026-12",
                ),
            )
            sourceDb.passbookDao().insertSmsMessagesIgnore(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms-offer-saved",
                        senderAddress = "AX-SWIGGY",
                        previewBody = "Use SAVE50",
                        timestampEpochMillis = now,
                        simSlot = 1,
                        category = "PROMOTIONS",
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms-offer-unsaved",
                        senderAddress = "AX-OTHER",
                        previewBody = "Use NOPE10",
                        timestampEpochMillis = now,
                        simSlot = 1,
                        category = "PROMOTIONS",
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )
            sourceDb.extractedOfferDao().upsertAll(
                listOf(
                    ExtractedOfferEntity(
                        offerId = "offer-saved-1",
                        sourceSmsId = "sms-offer-saved",
                        senderAddress = "AX-SWIGGY",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "SAVE50",
                        discountSummary = "50% off",
                        expiryEpochMillis = now + 86_400_000L,
                        confidence = 0.95f,
                        status = "ACTIVE",
                        sourceBodyPreview = "Use SAVE50",
                        receivedAtEpochMillis = now,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        category = "FOOD",
                        isSaved = true,
                        savedAtEpochMillis = now + 1000L,
                    ),
                    ExtractedOfferEntity(
                        offerId = "offer-unsaved-2",
                        sourceSmsId = "sms-offer-unsaved",
                        senderAddress = "AX-OTHER",
                        merchantNormalized = "other",
                        merchantDisplayName = "Other",
                        couponCode = "NOPE10",
                        discountSummary = "10% off",
                        expiryEpochMillis = null,
                        confidence = 0.8f,
                        status = "ACTIVE",
                        sourceBodyPreview = "Use NOPE10",
                        receivedAtEpochMillis = now,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        category = "SHOPPING",
                        isSaved = false,
                        savedAtEpochMillis = null,
                    ),
                ),
            )

            val passphrase = "v15-v16-roundtrip-pass!".toCharArray()
            val backupId = UUID.randomUUID()
            val archiveFile = tempFolder.newFile("v15_v16_tables.psmsbak")
            val artifactStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }
            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            dataSource.use { ds ->
                StreamingBackupEngine().createAndVerifyBackupSuspend(
                    destinationStore = artifactStore,
                    passphrase = passphrase.copyOf(),
                    recoveryKey = RecoveryKey.generate(),
                    argon2Config = fastArgon2,
                    backupId = backupId,
                    createdAtEpochMillis = now,
                ) { sink ->
                    val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                    writer.writeRecord(
                        NdjsonArchiveRecord.Header(
                            schemaVersion = 1,
                            backupId = backupId.toString(),
                            createdAtEpochMs = now,
                        ),
                    )
                    ds.trustedSenders().collect { sender ->
                        writer.writeRecord(NdjsonArchiveRecord.TrustedSender(sender))
                    }
                    ds.passbookMonthlyBudgets().collect { budget ->
                        writer.writeRecord(NdjsonArchiveRecord.PassbookMonthlyBudget(budget))
                    }
                    ds.savedOfferBookmarks().collect { offer ->
                        writer.writeRecord(NdjsonArchiveRecord.SavedOfferBookmark(offer))
                    }
                    writer.flush()
                }
            }

            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val restoreManager = BackupRestoreManager(restoreStore, PrivacySafeLogger(), dispatcherProvider = dispatcherProvider)
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.organizationCounts.trustedSendersRestored)
            assertEquals(1, outcome.organizationCounts.passbookMonthlyBudgetsRestored)
            assertEquals(1, outcome.organizationCounts.savedOfferBookmarksRestored)

            val restoredTrusted = targetDb.trustedSenderDao().getAll()
            assertEquals(1, restoredTrusted.size)
            assertEquals("HDFCBK", restoredTrusted.single().normalizedAddress)
            assertTrue(targetDb.trustedSenderDao().existsByNormalizedAddress("HDFCBK"))

            val restoredBudgets = targetDb.passbookMonthlyBudgetDao().getAllSnapshot()
            assertEquals(1, restoredBudgets.size)
            assertEquals(5_000_000L, restoredBudgets.single().limitPaise)
            assertEquals("WARNING_80", restoredBudgets.single().dismissedAlertLevel)
            assertEquals("2026-12", restoredBudgets.single().dismissedYearMonth)

            // Verify legacy backup JSON without dismissedYearMonth restores with null dismissedYearMonth
            val legacyJson =
                """{"type":"passbook_monthly_budget","record":""" +
                    """{"scopeKey":"CATEGORY:TRAVEL","yearMonth":"","limitPaise":300000,""" +
                    """"dismissedAlertLevel":"EXCEEDED_100","updatedAtEpochMillis":$now}}"""
            val decodedRecords = mutableListOf<NdjsonArchiveRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream("$legacyJson\n".toByteArray())) {
                decodedRecords.add(it)
            }
            val decoded = decodedRecords.single() as NdjsonArchiveRecord.PassbookMonthlyBudget
            assertNull(decoded.record.dismissedYearMonth)
            val restoredLegacyCount = restoreStore.restorePassbookMonthlyBudgetsBatch(listOf(decoded.record))
            assertEquals(1, restoredLegacyCount)
            val restoredLegacy =
                targetDb.passbookMonthlyBudgetDao().getAllSnapshot().first { it.scopeKey == "CATEGORY:TRAVEL" }
            assertEquals("EXCEEDED_100", restoredLegacy.dismissedAlertLevel)
            assertNull(restoredLegacy.dismissedYearMonth)

            val restoredOffers = targetDb.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(1, restoredOffers.size)
            assertEquals("offer-saved-1", restoredOffers.single().offerId)
            assertTrue(restoredOffers.single().isSaved)
        }
}
