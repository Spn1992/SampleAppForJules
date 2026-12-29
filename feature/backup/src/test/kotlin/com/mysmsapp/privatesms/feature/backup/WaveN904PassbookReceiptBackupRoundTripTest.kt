package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentDao
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.inject.Provider
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LongMethod", "LargeClass")
class WaveN904PassbookReceiptBackupRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase
    private lateinit var sourceVaultDir: File
    private lateinit var targetVaultDir: File
    private lateinit var sourceVaultCrypto: PassbookReceiptVaultCrypto
    private lateinit var targetVaultCrypto: PassbookReceiptVaultCrypto

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val passphrase = "wave-n904-receipt-vault-pass!".toCharArray()
    private val baseNowMs = 1_798_200_000_000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
        sourceVaultDir = tempFolder.newFolder("source_receipt_vault")
        targetVaultDir = tempFolder.newFolder("target_receipt_vault")
        val sourceKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val targetKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        sourceVaultCrypto = PassbookReceiptVaultCrypto.createForTest(sourceVaultDir, sourceKey)
        targetVaultCrypto = PassbookReceiptVaultCrypto.createForTest(targetVaultDir, targetKey)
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

    private fun createRestoreStore(
        db: PrivateSmsDatabase,
        vaultCrypto: PassbookReceiptVaultCrypto,
    ): PersistentSmsRestoreStore {
        val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { db },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = null,
            dispatcherProvider = dispatcherProvider,
            providerGateway = null,
            attachmentCrypto = null,
            externalPreferencesContributors = emptySet(),
            receiptVaultCryptoProvider = { vaultCrypto },
        )
    }

    private suspend fun seedParentSmsTransaction(
        db: PrivateSmsDatabase,
        transactionId: String,
        sourceSmsId: String,
    ) {
        db.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = sourceSmsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "Spent INR 320.00 at Coffee Shop",
                    timestampEpochMillis = baseNowMs,
                    simSlot = 0,
                    category = "TRANSACTIONS",
                    createdAt = baseNowMs,
                    updatedAt = baseNowMs,
                ),
            ),
        )
        db.passbookDao().upsertTransactions(
            listOf(
                FinancialTransactionEntity(
                    id = transactionId,
                    sourceSmsId = sourceSmsId,
                    pairedSourceSmsId = null,
                    accountId = "acct_hdfc_4321",
                    counterpartyAccountId = null,
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = "COFFEE SHOP",
                    merchantNormalized = "coffee shop",
                    merchantDisplayName = "Coffee Shop",
                    amountPaise = 320_00L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = baseNowMs,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = baseNowMs,
                    updatedAt = baseNowMs,
                    currencyCode = "INR",
                    parsedAmountPaise = 320_00L,
                ),
            ),
        )
    }

    @Test
    fun `encrypted backup and restore round-trips photo and PDF receipt attachments across distinct local vault keys`() =
        runBlocking {
            val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
            val pdfBytes = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".encodeToByteArray()

            // Seed real parent SMS transaction and manual cash expense so backup export retains both receipts
            seedParentSmsTransaction(sourceDb, transactionId = "txn_sms:9041", sourceSmsId = "sms:9041")
            val manualCashJson =
                PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(
                    listOf(
                        PassbookManualCashExpenseWireRecord(
                            id = "manual_cash_9042",
                            merchantName = "Hardware Store",
                            amountPaise = 1_250_00L,
                            category = null,
                            occurredAtEpochMillis = baseNowMs + 1000L,
                            note = "",
                            tags = emptyList(),
                            updatedAtEpochMillis = baseNowMs + 1000L,
                        ),
                    ),
                )
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = manualCashJson,
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )

            val encryptedPng =
                sourceVaultCrypto.encryptAndStore(
                    attachmentId = "rcpt_photo_1",
                    mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                    plaintextBytes = pngBytes,
                )
            val encryptedPdf =
                sourceVaultCrypto.encryptAndStore(
                    attachmentId = "rcpt_pdf_2",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    plaintextBytes = pdfBytes,
                )

            sourceDb.passbookReceiptAttachmentDao().upsert(
                PassbookReceiptAttachmentEntity(
                    attachmentId = "rcpt_photo_1",
                    transactionId = "txn_sms:9041",
                    displayName = "coffee_bill.png",
                    mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                    relativeFilePath = encryptedPng.relativeFilePath,
                    plaintextByteSize = encryptedPng.plaintextByteSize,
                    encryptedByteSize = encryptedPng.encryptedByteSize,
                    sha256Hex = encryptedPng.sha256Hex,
                    imageWidth = 640,
                    imageHeight = 480,
                    pageCount = null,
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )
            sourceDb.passbookReceiptAttachmentDao().upsert(
                PassbookReceiptAttachmentEntity(
                    attachmentId = "rcpt_pdf_2",
                    transactionId = "manual_cash_9042",
                    displayName = "warranty.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    relativeFilePath = encryptedPdf.relativeFilePath,
                    plaintextByteSize = encryptedPdf.plaintextByteSize,
                    encryptedByteSize = encryptedPdf.encryptedByteSize,
                    sha256Hex = encryptedPdf.sha256Hex,
                    imageWidth = null,
                    imageHeight = null,
                    pageCount = 2,
                    createdAtEpochMillis = baseNowMs + 1000L,
                    updatedAtEpochMillis = baseNowMs + 1000L,
                ),
            )

            val safDir = tempFolder.newFolder("saf_n904_${System.nanoTime()}")
            val treeUri = "content://test/wave_n904"
            val gateway =
                DirectoryBackedSafTreeGateway(safDir).apply {
                    grantPersistablePermission(treeUri)
                }
            val safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val credentialStore =
                KeystoreBackupCredentialStore(
                    noBackupDir = tempFolder.newFolder("creds_n904_${UUID.randomUUID()}"),
                    wrappingKeyProvider = { wrappingKey },
                )
            val payloadProvider =
                object : BackupPayloadProvider, StreamingBackupSourceProvider {
                    override suspend fun collectPayload(nowEpochMs: Long): BackupPayload =
                        BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

                    override suspend fun openStreamingSource(nowEpochMs: Long): StreamingBackupDataSource =
                        StreamingDeviceBackupDataSource(
                            context = application,
                            database = sourceDb,
                            providerGateway = null,
                            attachmentCrypto = null,
                            createdAtEpochMs = nowEpochMs,
                            receiptVaultCrypto = sourceVaultCrypto,
                        )
                }
            val configRepo =
                SharedPrefsBackupConfigRepository(
                    context = application,
                    credentialStore = credentialStore,
                    payloadProvider = payloadProvider,
                    registerErasureHook = false,
                )
            configRepo.updatePassphraseChars(passphrase.copyOf())
            configRepo.updateSafFolderConfig(
                SafFolderConfig(
                    treeUri = treeUri,
                    displayPath = "Documents/WaveN904",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )
            configRepo.updateContentSelection(BackupContentSelection(includeFinance = true))
            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config = fastArgon2,
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )
            orchestrator.runBackupNow(baseNowMs)

            val entry = safStorage.listBackups(treeUri).first()
            val archiveFile = tempFolder.newFile("wave_n904_roundtrip.psmsbak")
            safStorage.openBackupStream(treeUri, entry.uriString).use { input ->
                archiveFile.outputStream().use { output -> input.copyTo(output) }
            }

            // Verify raw archive file does not leak plaintext PDF header
            assertFalse(String(archiveFile.readBytes(), Charsets.ISO_8859_1).contains("%PDF-1.4"))

            val restoreStore = createRestoreStore(targetDb, targetVaultCrypto)
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = CoreBackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection = RestoreContentSelection(includeFinance = true),
                )
            assertTrue("Expected RestoreOutcome.Completed but got $outcome", outcome is RestoreOutcome.Completed)
            val completed = outcome as RestoreOutcome.Completed
            assertEquals(2, completed.organizationCounts.passbookReceiptAttachmentsRestored)

            val status = formatRestoreCompletedStatus(completed.summary, completed.organizationCounts, application.resources)
            assertTrue("Expected status to mention 2 receipts, was: $status", status.contains("2 receipts"))

            val restoredPngRow = targetDb.passbookReceiptAttachmentDao().getById("rcpt_photo_1")
            val restoredPdfRow = targetDb.passbookReceiptAttachmentDao().getById("rcpt_pdf_2")
            assertNotNull(restoredPngRow)
            assertNotNull(restoredPdfRow)
            assertEquals("txn_sms:9041", restoredPngRow!!.transactionId)
            assertEquals("manual_cash_9042", restoredPdfRow!!.transactionId)
            assertEquals(640, restoredPngRow.imageWidth)
            assertEquals(480, restoredPngRow.imageHeight)
            assertEquals(2, restoredPdfRow.pageCount)

            val decryptedPng =
                targetVaultCrypto.decryptReceipt(
                    relativeFilePath = restoredPngRow.relativeFilePath,
                    attachmentId = restoredPngRow.attachmentId,
                    mimeType = restoredPngRow.mimeType,
                    expectedSha256Hex = restoredPngRow.sha256Hex,
                )
            val decryptedPdf =
                targetVaultCrypto.decryptReceipt(
                    relativeFilePath = restoredPdfRow.relativeFilePath,
                    attachmentId = restoredPdfRow.attachmentId,
                    mimeType = restoredPdfRow.mimeType,
                    expectedSha256Hex = restoredPdfRow.sha256Hex,
                )
            assertArrayEquals(pngBytes, decryptedPng)
            assertArrayEquals(pdfBytes, decryptedPdf)
        }

    @Test
    fun `restore rejects tampered sha256 or unsupported mime without leaving orphan files or DB rows`() =
        runBlocking {
            val restoreStore = createRestoreStore(targetDb, targetVaultCrypto)
            val validPayload = "%PDF-1.4\nhello\n%%EOF".encodeToByteArray()
            val encoded = Base64.getEncoder().encodeToString(validPayload)

            val restoredCount =
                restoreStore.restorePassbookReceiptAttachmentsBatch(
                    listOf(
                        PassbookReceiptAttachmentBackupRecord(
                            attachmentId = "rcpt_bad_hash",
                            transactionId = "manual_1",
                            displayName = "tampered.pdf",
                            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                            plaintextByteSize = validPayload.size.toLong(),
                            sha256Hex = "0000000000000000000000000000000000000000000000000000000000000000",
                            createdAtEpochMillis = baseNowMs,
                            updatedAtEpochMillis = baseNowMs,
                            payloadBase64 = encoded,
                        ),
                        PassbookReceiptAttachmentBackupRecord(
                            attachmentId = "rcpt_bad_mime",
                            transactionId = "manual_1",
                            displayName = "payload.exe",
                            mimeType = "application/x-msdownload",
                            plaintextByteSize = validPayload.size.toLong(),
                            sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(validPayload),
                            createdAtEpochMillis = baseNowMs,
                            updatedAtEpochMillis = baseNowMs,
                            payloadBase64 = encoded,
                        ),
                    ),
                )

            assertEquals(0, restoredCount)
            assertTrue(targetDb.passbookReceiptAttachmentDao().getAllSnapshot().isEmpty())
            val vaultDir = File(targetVaultDir, PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME)
            assertTrue(!vaultDir.exists() || vaultDir.listFiles().isNullOrEmpty())
        }

    @Test
    fun `backup data source skips orphaned sms, cash, and csv receipt attachments while exporting active receipts`() =
        runBlocking {
            val activeCashBytes = "%PDF-1.4\nactive-cash\n%%EOF".encodeToByteArray()
            val orphanCashBytes = "%PDF-1.4\norphan-cash\n%%EOF".encodeToByteArray()
            val activeCsvBytes = "%PDF-1.4\nactive-csv\n%%EOF".encodeToByteArray()
            val orphanCsvBytes = "%PDF-1.4\norphan-csv\n%%EOF".encodeToByteArray()
            val smsBytes = "%PDF-1.4\nactive-sms\n%%EOF".encodeToByteArray()
            val orphanSmsBytes = "%PDF-1.4\norphan-sms\n%%EOF".encodeToByteArray()

            // Seed one active SMS-derived Passbook transaction
            seedParentSmsTransaction(sourceDb, transactionId = "txn_sms:5001", sourceSmsId = "sms:5001")

            // Seed one active manual cash expense
            val activeCashJson =
                PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(
                    listOf(
                        PassbookManualCashExpenseWireRecord(
                            id = "cash_active_1",
                            merchantName = "Local Cafe",
                            amountPaise = 250_00L,
                            category = null,
                            occurredAtEpochMillis = baseNowMs,
                            note = "",
                            tags = emptyList(),
                            updatedAtEpochMillis = baseNowMs,
                        ),
                    ),
                )
            sourceDb.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES,
                    metadataValue = activeCashJson,
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )

            // Seed one active CSV import batch + transaction
            sourceDb.passbookCsvImportDao().commitBatch(
                batch =
                    ImportedStatementBatchEntity(
                        batchId = "batch_active",
                        fileName = "statement.csv",
                        sourcePreset = "GENERIC",
                        totalRows = 1,
                        importedCount = 1,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = baseNowMs,
                    ),
                transactions =
                    listOf(
                        ImportedFinancialTransactionEntity(
                            id = "csv_import:batch_active:1",
                            batchId = "batch_active",
                            rowNumber = 1,
                            accountId = "acct_hdfc_4321",
                            institution = "HDFC Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "4321",
                            state = FinancialTransactionState.POSTED_EXPENSE,
                            rrn = null,
                            merchantRaw = "BLUE TOKAI",
                            merchantNormalized = "blue tokai",
                            merchantDisplayName = "Blue Tokai",
                            amountPaise = 450_00L,
                            occurredAtEpochMillis = baseNowMs,
                            paymentRail = PaymentRail.UPI,
                            direction = TransactionDirection.DEBIT,
                            currencyCode = "INR",
                            categoryName = null,
                            tagsSerialized = "",
                            note = null,
                            createdAtEpochMillis = baseNowMs,
                            updatedAtEpochMillis = baseNowMs,
                        ),
                    ),
            )

            suspend fun seedReceipt(
                attachmentId: String,
                transactionId: String,
                bytes: ByteArray,
            ) {
                val stored =
                    sourceVaultCrypto.encryptAndStore(
                        attachmentId = attachmentId,
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        plaintextBytes = bytes,
                    )
                sourceDb.passbookReceiptAttachmentDao().upsert(
                    PassbookReceiptAttachmentEntity(
                        attachmentId = attachmentId,
                        transactionId = transactionId,
                        displayName = "$attachmentId.pdf",
                        mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                        relativeFilePath = stored.relativeFilePath,
                        plaintextByteSize = stored.plaintextByteSize,
                        encryptedByteSize = stored.encryptedByteSize,
                        sha256Hex = stored.sha256Hex,
                        createdAtEpochMillis = baseNowMs,
                        updatedAtEpochMillis = baseNowMs,
                    ),
                )
            }

            seedReceipt("rcpt_active_cash", "cash_active_1", activeCashBytes)
            seedReceipt("rcpt_orphan_cash", "cash_deleted_99", orphanCashBytes)
            seedReceipt("rcpt_active_csv", "csv_import:batch_active:1", activeCsvBytes)
            seedReceipt("rcpt_orphan_csv", "csv_import:batch_undone:2", orphanCsvBytes)
            seedReceipt("rcpt_active_sms", "txn_sms:5001", smsBytes)
            seedReceipt("rcpt_orphan_sms", "txn_sms:deleted_999", orphanSmsBytes)

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = baseNowMs,
                    receiptVaultCrypto = sourceVaultCrypto,
                )

            val exported = dataSource.passbookReceiptAttachments().toList()
            val exportedIds = exported.map { it.attachmentId }.toSet()

            assertEquals(
                setOf("rcpt_active_cash", "rcpt_active_csv", "rcpt_active_sms"),
                exportedIds,
            )
            assertFalse("rcpt_orphan_cash" in exportedIds)
            assertFalse("rcpt_orphan_csv" in exportedIds)
            assertFalse("rcpt_orphan_sms" in exportedIds)

            // Verify decryption & SHA-256 integrity remain preserved for all exported active receipts
            val byId = exported.associateBy { it.attachmentId }
            assertArrayEquals(
                activeCashBytes,
                Base64.getDecoder().decode(byId.getValue("rcpt_active_cash").payloadBase64),
            )
            assertEquals(
                PassbookReceiptVaultCrypto.computeSha256Hex(activeCashBytes),
                byId.getValue("rcpt_active_cash").sha256Hex,
            )
            assertArrayEquals(
                activeCsvBytes,
                Base64.getDecoder().decode(byId.getValue("rcpt_active_csv").payloadBase64),
            )
            assertEquals(
                PassbookReceiptVaultCrypto.computeSha256Hex(activeCsvBytes),
                byId.getValue("rcpt_active_csv").sha256Hex,
            )
            assertArrayEquals(
                smsBytes,
                Base64.getDecoder().decode(byId.getValue("rcpt_active_sms").payloadBase64),
            )
            assertEquals(
                PassbookReceiptVaultCrypto.computeSha256Hex(smsBytes),
                byId.getValue("rcpt_active_sms").sha256Hex,
            )
        }

    @Test
    fun `restore batches DAO reads and writes and reuses one vault crypto instance across chunks`() =
        runBlocking {
            val spyDao = SpyPassbookReceiptAttachmentDao(targetDb.passbookReceiptAttachmentDao())
            val spiedDb = spyk(targetDb)
            every { spiedDb.passbookReceiptAttachmentDao() } returns spyDao

            val providerInvocations = AtomicInteger(0)
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { spiedDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    scheduleCoordinatorProvider = null,
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                    providerGateway = null,
                    attachmentCrypto = null,
                    externalPreferencesContributors = emptySet(),
                    receiptVaultCryptoProvider = {
                        providerInvocations.incrementAndGet()
                        targetVaultCrypto
                    },
                )

            fun makeRecord(
                id: String,
                txnId: String,
                updatedAt: Long,
            ): PassbookReceiptAttachmentBackupRecord {
                val payload = "%PDF-1.4\n$id\n%%EOF".encodeToByteArray()
                return PassbookReceiptAttachmentBackupRecord(
                    attachmentId = id,
                    transactionId = txnId,
                    displayName = "$id.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    plaintextByteSize = payload.size.toLong(),
                    sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(payload),
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = updatedAt,
                    payloadBase64 = Base64.getEncoder().encodeToString(payload),
                )
            }

            val firstChunk = (1..4).map { idx -> makeRecord("rcpt_batch_$idx", "manual_$idx", baseNowMs + idx) }
            val secondChunk = (5..8).map { idx -> makeRecord("rcpt_batch_$idx", "manual_$idx", baseNowMs + idx) }

            assertEquals(4, restoreStore.restorePassbookReceiptAttachmentsBatch(firstChunk))
            assertEquals(4, restoreStore.restorePassbookReceiptAttachmentsBatch(secondChunk))

            // Single vault crypto instance lazily reused across multiple restore chunks
            assertEquals(1, providerInvocations.get())

            // Zero per-item getById or upsert calls during normal batched restore
            assertEquals(0, spyDao.getByIdCalls.get())
            assertEquals(0, spyDao.upsertCalls.get())
            assertEquals(2, spyDao.getByIdsCalls.get())
            assertEquals(2, spyDao.upsertAllCalls.get())
            assertEquals(8, targetDb.passbookReceiptAttachmentDao().getAllSnapshot().size)
        }

    @Test
    fun `restore resolves duplicate attachmentIds in one batch by updatedAtEpochMillis`() =
        runBlocking {
            val restoreStore = createRestoreStore(targetDb, targetVaultCrypto)
            val v1Bytes = "%PDF-1.4\nversion-1\n%%EOF".encodeToByteArray()
            val v2Bytes = "%PDF-1.4\nversion-2\n%%EOF".encodeToByteArray()
            val staleBytes = "%PDF-1.4\nstale-0\n%%EOF".encodeToByteArray()

            fun record(
                id: String,
                displayName: String,
                updatedAt: Long,
                bytes: ByteArray,
            ) = PassbookReceiptAttachmentBackupRecord(
                attachmentId = id,
                transactionId = "manual_dup_1",
                displayName = displayName,
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                plaintextByteSize = bytes.size.toLong(),
                sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(bytes),
                createdAtEpochMillis = baseNowMs,
                updatedAtEpochMillis = updatedAt,
                payloadBase64 = Base64.getEncoder().encodeToString(bytes),
            )

            // v1 (t+100) accepted, v2 (t+200) overwrites v1, stale (t+50) rejected in-loop
            val restored =
                restoreStore.restorePassbookReceiptAttachmentsBatch(
                    listOf(
                        record("rcpt_dup", "v1.pdf", baseNowMs + 100L, v1Bytes),
                        record("rcpt_dup", "v2.pdf", baseNowMs + 200L, v2Bytes),
                        record("rcpt_dup", "stale.pdf", baseNowMs + 50L, staleBytes),
                    ),
                )

            assertEquals(2, restored)
            val row = targetDb.passbookReceiptAttachmentDao().getById("rcpt_dup")
            assertNotNull(row)
            assertEquals("v2.pdf", row!!.displayName)
            assertEquals(baseNowMs + 200L, row.updatedAtEpochMillis)
            val decrypted =
                targetVaultCrypto.decryptReceipt(
                    relativeFilePath = row.relativeFilePath,
                    attachmentId = row.attachmentId,
                    mimeType = row.mimeType,
                    expectedSha256Hex = row.sha256Hex,
                )
            assertArrayEquals(v2Bytes, decrypted)
        }

    @Test
    fun `restore falls back to per-entity upsert on batch failure and cleans up only newly created failed files`() =
        runBlocking {
            // Seed a pre-existing receipt row and file
            val existingBytes = "%PDF-1.4\nexisting\n%%EOF".encodeToByteArray()
            val existingStored =
                targetVaultCrypto.encryptAndStore(
                    attachmentId = "rcpt_existing",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    plaintextBytes = existingBytes,
                )
            targetDb.passbookReceiptAttachmentDao().upsert(
                PassbookReceiptAttachmentEntity(
                    attachmentId = "rcpt_existing",
                    transactionId = "manual_existing",
                    displayName = "existing.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    relativeFilePath = existingStored.relativeFilePath,
                    plaintextByteSize = existingStored.plaintextByteSize,
                    encryptedByteSize = existingStored.encryptedByteSize,
                    sha256Hex = existingStored.sha256Hex,
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = baseNowMs,
                ),
            )

            val spyDao =
                SpyPassbookReceiptAttachmentDao(
                    delegate = targetDb.passbookReceiptAttachmentDao(),
                    failUpsertAll = true,
                    failingUpsertIds = setOf("rcpt_new_fail", "rcpt_existing"),
                )
            val spiedDb = spyk(targetDb)
            every { spiedDb.passbookReceiptAttachmentDao() } returns spyDao

            val restoreStore = createRestoreStore(spiedDb, targetVaultCrypto)

            fun record(
                id: String,
                updatedAt: Long,
            ): PassbookReceiptAttachmentBackupRecord {
                val payload = "%PDF-1.4\n$id-$updatedAt\n%%EOF".encodeToByteArray()
                return PassbookReceiptAttachmentBackupRecord(
                    attachmentId = id,
                    transactionId = "manual_fallback",
                    displayName = "$id.pdf",
                    mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    plaintextByteSize = payload.size.toLong(),
                    sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(payload),
                    createdAtEpochMillis = baseNowMs,
                    updatedAtEpochMillis = updatedAt,
                    payloadBase64 = Base64.getEncoder().encodeToString(payload),
                )
            }

            val restored =
                restoreStore.restorePassbookReceiptAttachmentsBatch(
                    listOf(
                        record("rcpt_new_ok", baseNowMs + 100L),
                        record("rcpt_new_fail", baseNowMs + 100L),
                        record("rcpt_existing", baseNowMs + 200L),
                    ),
                )

            assertEquals(1, restored)
            assertEquals(1, spyDao.upsertAllCalls.get())
            assertEquals(3, spyDao.upsertCalls.get())

            // Valid new row persisted with its encrypted file
            val okRow = targetDb.passbookReceiptAttachmentDao().getById("rcpt_new_ok")
            assertNotNull(okRow)
            assertTrue(targetVaultCrypto.resolveSafeReceiptFile(okRow!!.relativeFilePath).exists())

            // Failed newly created row was NOT persisted and its newly written file was deleted
            assertEquals(null, targetDb.passbookReceiptAttachmentDao().getById("rcpt_new_fail"))
            assertFalse(
                targetVaultCrypto
                    .resolveSafeReceiptFile("passbook_receipts/rcpt_new_fail.enc")
                    .exists(),
            )

            // Failed update to pre-existing row did NOT delete its pre-existing file
            assertTrue(targetVaultCrypto.resolveSafeReceiptFile(existingStored.relativeFilePath).exists())
        }

    @Test
    fun `restore decodes payloadBase64 with embedded ASCII whitespace and rejects invalid base64`() =
        runBlocking {
            val restoreStore = createRestoreStore(targetDb, targetVaultCrypto)
            val validPayload = "%PDF-1.4\nwhitespace-tolerant-receipt\n%%EOF".encodeToByteArray()
            val rawBase64 = Base64.getEncoder().encodeToString(validPayload)
            val whitespaceWrapped =
                "  \t${rawBase64.substring(0, 12)}\r\n${rawBase64.substring(12, 24)}\u000C${rawBase64.substring(24)} \n"

            val restoredCount =
                restoreStore.restorePassbookReceiptAttachmentsBatch(
                    listOf(
                        PassbookReceiptAttachmentBackupRecord(
                            attachmentId = "rcpt_ws_valid",
                            transactionId = "manual_ws_1",
                            displayName = "ws-valid.pdf",
                            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                            plaintextByteSize = validPayload.size.toLong(),
                            sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(validPayload),
                            createdAtEpochMillis = baseNowMs,
                            updatedAtEpochMillis = baseNowMs,
                            payloadBase64 = whitespaceWrapped,
                        ),
                        PassbookReceiptAttachmentBackupRecord(
                            attachmentId = "rcpt_invalid_b64",
                            transactionId = "manual_ws_2",
                            displayName = "bad.pdf",
                            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                            plaintextByteSize = validPayload.size.toLong(),
                            sha256Hex = PassbookReceiptVaultCrypto.computeSha256Hex(validPayload),
                            createdAtEpochMillis = baseNowMs,
                            updatedAtEpochMillis = baseNowMs,
                            payloadBase64 = "%%%not-valid-base64!!!",
                        ),
                    ),
                )

            assertEquals(1, restoredCount)
            val validRow = targetDb.passbookReceiptAttachmentDao().getById("rcpt_ws_valid")
            assertNotNull(validRow)
            val decrypted =
                targetVaultCrypto.decryptReceipt(
                    relativeFilePath = validRow!!.relativeFilePath,
                    attachmentId = validRow.attachmentId,
                    mimeType = validRow.mimeType,
                    expectedSha256Hex = validRow.sha256Hex,
                )
            assertArrayEquals(validPayload, decrypted)
            assertEquals(null, targetDb.passbookReceiptAttachmentDao().getById("rcpt_invalid_b64"))
        }
}

private class SpyPassbookReceiptAttachmentDao(
    private val delegate: PassbookReceiptAttachmentDao,
    private val failUpsertAll: Boolean = false,
    private val failingUpsertIds: Set<String> = emptySet(),
) : PassbookReceiptAttachmentDao by delegate {
    val getByIdCalls = AtomicInteger(0)
    val getByIdsCalls = AtomicInteger(0)
    val upsertCalls = AtomicInteger(0)
    val upsertAllCalls = AtomicInteger(0)

    override suspend fun getById(attachmentId: String): PassbookReceiptAttachmentEntity? {
        getByIdCalls.incrementAndGet()
        return delegate.getById(attachmentId)
    }

    override suspend fun getByIds(attachmentIds: List<String>): List<PassbookReceiptAttachmentEntity> {
        getByIdsCalls.incrementAndGet()
        return delegate.getByIds(attachmentIds)
    }

    override suspend fun upsert(entity: PassbookReceiptAttachmentEntity) {
        upsertCalls.incrementAndGet()
        if (entity.attachmentId in failingUpsertIds) {
            throw IllegalStateException("Simulated single upsert failure for ${entity.attachmentId}")
        }
        delegate.upsert(entity)
    }

    override suspend fun upsertAll(entities: List<PassbookReceiptAttachmentEntity>) {
        upsertAllCalls.incrementAndGet()
        if (failUpsertAll) {
            throw IllegalStateException("Simulated batch upsertAll failure")
        }
        delegate.upsertAll(entities)
    }
}
