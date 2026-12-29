package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.export.OtpRedactionFilter
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.export.SmsBackupRestoreXmlImporter
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.ui.DriveSingleDeleteResult
import com.mysmsapp.privatesms.feature.backup.ui.deleteSingleDriveArchiveWithSafeBlobPruning
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupWaveU2Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `otp redaction filter replaces detected OTPs with bullet mask and preserves normal text`() {
        val raw = "Your HDFC verification code is 482913. Do not share OTP 9012 with anyone."
        val redacted = OtpRedactionFilter.redactOtps(raw)
        assertFalse(redacted.contains("482913"))
        assertFalse(redacted.contains("9012"))
        assertTrue(redacted.contains("••••••"))

        val normal = "Dinner at 8pm at Cafe Coffee Day, total Rs 450"
        assertEquals(normal, OtpRedactionFilter.redactOtps(normal))
    }

    @Test
    @Suppress("LongMethod")
    fun `plaintext exporter redacts OTPs across TXT, CSV, JSON, and PDF and excludes vault by default`() =
        runTest {
            val smsList =
                listOf(
                    SmsMessageRecord(
                        address = "VM-HDFCBK",
                        timestampEpochMs = 1_710_000_000_000L,
                        body = "Use OTP 739201 to verify your card transaction.",
                        isIncoming = true,
                        category = "Transactions",
                        smsType = 1,
                    ),
                )
            val vaultSms =
                listOf(
                    VaultTrashSmsRecord(
                        originalMessageMetaId = 10L,
                        threadId = 20L,
                        address = "+919999000011",
                        storageState = "VAULT",
                        timestampMillis = 1_710_000_100_000L,
                        createdAtMillis = 1_710_000_100_000L,
                        updatedAtMillis = 1_710_000_100_000L,
                        body = "Secret vault note with OTP 554433",
                    ),
                )
            val dataSource =
                InMemoryStreamingBackupDataSource(
                    sms = smsList,
                    vaultTrashSms = vaultSms,
                )
            val exporter = PlaintextMessageExporter()

            // Default: exclude Vault/Recycle Bin
            for (format in listOf(PlaintextExportFormat.TXT, PlaintextExportFormat.CSV, PlaintextExportFormat.JSON)) {
                val out = ByteArrayOutputStream()
                val result =
                    exporter.exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        includeVaultAndTrash = false,
                    )
                assertEquals(1, result.exportedCount)
                val content = out.toString(StandardCharsets.UTF_8.name())
                assertTrue("Expected bullet OTP mask in $format", content.contains("••••••"))
                assertFalse("Raw OTP must not appear in $format", content.contains("739201"))
                assertFalse("Vault message must be excluded by default in $format", content.contains("Secret vault note"))
            }

            // Explicit opt-in includes Vault/Recycle Bin (still OTP-redacted)
            val optInOut = ByteArrayOutputStream()
            val optInResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.TXT,
                    outputStream = optInOut,
                    includeVaultAndTrash = true,
                )
            assertEquals(2, optInResult.exportedCount)
            val optInText = optInOut.toString(StandardCharsets.UTF_8.name())
            assertTrue(optInText.contains("Secret vault note"))
            assertFalse(optInText.contains("554433"))

            // PDF export (verifies OTP redaction + pagination handoff to PlaintextPdfWriter)
            val pdfOut = ByteArrayOutputStream()
            val pdfExporter =
                PlaintextMessageExporter(
                    pdfWriter =
                        object : com.mysmsapp.privatesms.feature.backup.export.PlaintextPdfWriter {
                            override fun writePaginatedLines(
                                title: String,
                                entries: Sequence<Pair<String, List<String>>>,
                                outputStream: java.io.OutputStream,
                                onEntryWritten: (Int) -> Unit,
                            ): Int {
                                val sb = StringBuilder("%PDF-1.4\n").append(title).append('\n')
                                var c = 0
                                for ((header, lines) in entries) {
                                    sb.append(header).append('\n')
                                    lines.forEach { sb.append(it).append('\n') }
                                    c++
                                    onEntryWritten(c)
                                }
                                outputStream.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                                return c
                            }
                        },
                )
            val pdfResult =
                pdfExporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.PDF,
                    outputStream = pdfOut,
                    includeVaultAndTrash = false,
                )
            assertEquals(1, pdfResult.exportedCount)
            assertTrue(pdfOut.size() > 0)
            val pdfText = pdfOut.toString(StandardCharsets.UTF_8.name())
            assertTrue(pdfText.contains("••••••"))
            assertFalse(pdfText.contains("739201"))
        }

    @Test
    fun `xml importer streams sms and mms with deduplication and preserves existing messages`() =
        runTest {
            val existingSms =
                SmsMessageRecord(
                    address = "+14155550101",
                    timestampEpochMs = 1_710_000_000_000L,
                    body = "Already on device",
                    isIncoming = true,
                    smsType = 1,
                )
            val store = InMemorySmsRestoreStore(initialMessages = listOf(existingSms))

            val xml =
                """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <smses count="3">
                  <sms address="+14155550101" date="1710000000000" type="1" body="Already on device" />
                  <sms address="+14155550102" date="1710000050000" type="2" body="Hello from XML export" />
                  <mms date="1710000090000" msg_box="1" m_id="mms-123" sub="Receipt">
                    <parts>
                      <part seq="0" ct="text/plain" text="Attached receipt text" />
                    </parts>
                    <addrs>
                      <addr address="+14155550102" type="137" />
                    </addrs>
                  </mms>
                </smses>
                """.trimIndent()

            val importer = SmsBackupRestoreXmlImporter()
            val firstReport =
                importer.importStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    restoreStore = store,
                    overwriteExisting = false,
                )

            assertEquals(1, firstReport.importedSms)
            assertEquals(1, firstReport.importedMms)
            assertEquals(1, firstReport.skippedDuplicates)
            assertEquals(2, store.currentMessages().size)
            assertEquals(1, store.currentMmsMessages().size)

            // Re-importing the exact same XML must skip everything as duplicates
            val secondReport =
                importer.importStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    restoreStore = store,
                    overwriteExisting = false,
                )
            assertEquals(0, secondReport.importedSms)
            assertEquals(0, secondReport.importedMms)
            assertEquals(3, secondReport.skippedDuplicates)
        }

    @Test
    @Suppress("LongMethod")
    fun `xml export round-trips sms and mms through SmsBackupRestoreXmlImporter with otp redaction and vault exclusion`() =
        runTest {
            val smsList =
                listOf(
                    SmsMessageRecord(
                        address = "+14155550101",
                        timestampEpochMs = 1_710_000_000_000L,
                        body = "Use OTP 739201 & <verify> \"now\" 'please'\u0000\u000B \uD83D\uDE00",
                        isIncoming = true,
                        simSlot = 2,
                        smsType = 1,
                    ),
                    SmsMessageRecord(
                        address = "+14155550102",
                        timestampEpochMs = 1_710_000_050_000L,
                        body = "Sent reply without OTP",
                        isIncoming = false,
                        simSlot = 1,
                        smsType = 2,
                    ),
                )
            val mmsList =
                listOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = 1_710_000_090_000L,
                        messageBox = 1,
                        messageId = "mms-rt-001",
                        subject = "Receipt OTP 882211",
                        simSlot = 2,
                        addresses =
                            listOf(
                                MmsAddressRecord(type = 137, address = "+14155550102"),
                                MmsAddressRecord(type = 151, address = "+14155550199"),
                            ),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "application/smil",
                                    inlineText = "<smil />",
                                ),
                                MmsPartBackupSource(
                                    seq = 1,
                                    contentType = "text/plain",
                                    fileName = "body.txt",
                                    inlineText = "MMS code is 654321 & <attached>",
                                ),
                                MmsPartBackupSource(
                                    seq = 2,
                                    contentType = "image/jpeg",
                                    fileName = "photo.jpg",
                                    inlineText = null,
                                ),
                            ),
                    ),
                )
            val vaultSms =
                listOf(
                    VaultTrashSmsRecord(
                        originalMessageMetaId = 10L,
                        threadId = 20L,
                        address = "+919999000011",
                        storageState = "VAULT",
                        timestampMillis = 1_710_000_100_000L,
                        createdAtMillis = 1_710_000_100_000L,
                        updatedAtMillis = 1_710_000_100_000L,
                        body = "Secret vault sms with OTP 554433",
                        smsType = 1,
                    ),
                )
            val vaultMms =
                listOf(
                    VaultTrashMmsBackupSource(
                        originalMessageMetaId = 11L,
                        threadId = 21L,
                        address = "+919999000022",
                        storageState = "VAULT",
                        timestampMillis = 1_710_000_150_000L,
                        createdAtMillis = 1_710_000_150_000L,
                        updatedAtMillis = 1_710_000_150_000L,
                        simSlot = 1,
                        pdu =
                            ArchivedMmsPduRecord(
                                msgBox = 1,
                                dateSeconds = 1_710_000_150L,
                                messageIdHeader = "vault-mms-001",
                                subject = "Private Vault MMS",
                            ),
                        addresses =
                            listOf(
                                ArchivedMmsAddrRecord(seqOrder = 0, address = "+919999000022", addrType = 137),
                            ),
                        parts =
                            listOf(
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 0,
                                    seq = 0,
                                    contentType = "text/plain",
                                    name = "vault.txt",
                                    textContent = "Vault MMS secret OTP 991122",
                                ),
                            ),
                    ),
                )

            val dataSource =
                InMemoryStreamingBackupDataSource(
                    sms = smsList,
                    mms = mmsList,
                    vaultTrashSms = vaultSms,
                    vaultTrashMms = vaultMms,
                )
            val exporter = PlaintextMessageExporter()

            // 1. Default export excludes Vault/Trash SMS and MMS
            val defaultOut = ByteArrayOutputStream()
            val defaultResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    outputStream = defaultOut,
                    includeVaultAndTrash = false,
                )
            assertEquals(3, defaultResult.exportedCount)
            assertEquals(PlaintextExportFormat.XML, defaultResult.format)
            assertFalse(defaultResult.includedVaultAndTrash)

            val xmlText = defaultOut.toString(StandardCharsets.UTF_8.name())
            assertFalse("Raw SMS OTP leaked", xmlText.contains("739201"))
            assertFalse("Raw MMS part OTP leaked", xmlText.contains("654321"))
            assertFalse("Raw MMS subject OTP leaked", xmlText.contains("882211"))
            assertFalse("Vault SMS must be excluded by default", xmlText.contains("Secret vault sms"))
            assertFalse("Vault MMS must be excluded by default", xmlText.contains("Vault MMS secret"))
            assertFalse("Control characters must be stripped", xmlText.contains('\u0000'))

            // Round-trip import via SmsBackupRestoreXmlImporter
            val restoreStore = InMemorySmsRestoreStore()
            val report =
                SmsBackupRestoreXmlImporter().importStream(
                    inputStream = ByteArrayInputStream(defaultOut.toByteArray()),
                    restoreStore = restoreStore,
                )
            assertEquals(2, report.importedSms)
            assertEquals(1, report.importedMms)
            assertEquals(0, report.skippedMalformed)

            val importedSms = restoreStore.currentMessages()
            assertEquals(2, importedSms.size)
            assertEquals("+14155550101", importedSms[0].address)
            assertEquals(2, importedSms[0].simSlot)
            assertTrue(importedSms[0].body.contains("••••••"))
            assertTrue(importedSms[0].body.contains("& <verify> \"now\" 'please'"))
            assertTrue("Emoji must survive XML round-trip", importedSms[0].body.contains("\uD83D\uDE00"))
            assertEquals("+14155550102", importedSms[1].address)
            assertEquals(2, importedSms[1].smsType)

            val importedMms = restoreStore.currentMmsMessages().single()
            assertEquals("mms-rt-001", importedMms.messageId)
            assertEquals(1_710_000_090_000L, importedMms.timestampEpochMs)
            assertEquals(2, importedMms.addresses.size)
            assertEquals(1, importedMms.parts.size)
            assertTrue(
                importedMms.parts
                    .single()
                    .inlineText!!
                    .contains("••••••"),
            )
            assertTrue(
                importedMms.parts
                    .single()
                    .inlineText!!
                    .contains("& <attached>"),
            )

            // 2. Opt-in export includes Vault/Trash SMS and MMS (still OTP-redacted)
            val optInOut = ByteArrayOutputStream()
            val optInResult =
                exporter.exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    outputStream = optInOut,
                    includeVaultAndTrash = true,
                )
            assertEquals(5, optInResult.exportedCount)
            val optInXml = optInOut.toString(StandardCharsets.UTF_8.name())
            assertTrue(optInXml.contains("Secret vault sms"))
            assertTrue(optInXml.contains("Vault MMS secret"))
            assertFalse("Vault SMS OTP leaked", optInXml.contains("554433"))
            assertFalse("Vault MMS OTP leaked", optInXml.contains("991122"))

            val optInStore = InMemorySmsRestoreStore()
            val optInReport =
                SmsBackupRestoreXmlImporter().importStream(
                    inputStream = ByteArrayInputStream(optInOut.toByteArray()),
                    restoreStore = optInStore,
                )
            assertEquals(3, optInReport.importedSms)
            assertEquals(2, optInReport.importedMms)
            assertEquals(0, optInReport.skippedMalformed)
        }

    @Test
    @Suppress("LongMethod")
    fun `backup orchestrator honors BackupContentSelection and always includes SMS`() =
        runTest {
            val safDir = tempFolder.newFolder("saf_u2_content")
            val gateway =
                com.mysmsapp.privatesms.feature.backup.saf
                    .DirectoryBackedSafTreeGateway(safDir)
                    .apply { grantPersistablePermission("content://test/tree") }
            val safStorage =
                com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage(
                    gateway = gateway,
                    logger = PrivacySafeLogger(),
                )
            val configRepo =
                FakeWaveU2BackupConfigRepository(
                    initialPayload =
                        BackupPayload(
                            createdAtEpochMs = 1_710_000_000_000L,
                            appVersion = "1.0-test",
                            messages =
                                listOf(
                                    SmsMessageRecord(
                                        address = "+14155550199",
                                        timestampEpochMs = 1_710_000_000_000L,
                                        body = "Always included SMS",
                                    ),
                                ),
                            senderRules =
                                listOf(
                                    SenderRuleRecord("HDFC", "Transactions", 1_710_000_000_000L),
                                ),
                            reminders =
                                listOf(
                                    ReminderRecord("rem-1", "Pay bill", 1_710_500_000_000L),
                                ),
                            financeTransactions =
                                listOf(
                                    FinanceTransactionRecord(
                                        id = "txn-1",
                                        institution = "HDFC",
                                        isCredit = false,
                                        amountMinorUnits = 50000L,
                                        maskedAccountLast4 = "1234",
                                        timestampEpochMs = 1_710_000_000_000L,
                                        sourceMessageFingerprint = "fp-1",
                                    ),
                                ),
                            mmsMessages =
                                listOf(
                                    MmsMessageRecord(
                                        timestampEpochMs = 1_710_000_010_000L,
                                        messageBox = 1,
                                        addresses = listOf(MmsAddressRecord(137, "+14155550199")),
                                        parts = listOf(MmsPartRecord(0, "text/plain", "", "MMS text")),
                                    ),
                                ),
                        ),
                )
            configRepo.updateSafFolderConfig(
                com.mysmsapp.privatesms.core.model.SafFolderConfig(
                    treeUri = "content://test/tree",
                    displayPath = "Backups",
                    providerType = com.mysmsapp.privatesms.core.model.SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
            )
            configRepo.updateContentSelection(
                BackupContentSelection(
                    includeMmsAttachments = false,
                    includeRules = false,
                    includeReminders = false,
                    includeFinance = false,
                    includeSettings = false,
                ),
            )

            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = safStorage,
                    driveSyncClient =
                        object : DriveSyncClient {
                            override val isSupportedInFlavor: Boolean = false

                            override suspend fun uploadEncryptedArchiveStream(
                                accessToken: String,
                                scopeMode: DriveSyncScopeMode,
                                fileName: String,
                                archiveSizeBytes: Long,
                                openArchiveStream: () -> InputStream,
                                keepLastN: Int,
                            ): DriveUploadOutcome =
                                DriveUploadOutcome.Failure(
                                    com.mysmsapp.privatesms.core.model.DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                                    "offline",
                                )
                        },
                    logger = PrivacySafeLogger(),
                    argon2Config =
                        Argon2idConfig(
                            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                            iterations = Argon2idConfig.MIN_ITERATIONS,
                            parallelism = 1,
                        ),
                )

            val report = orchestrator.runBackupNow(1_710_000_000_000L)
            assertEquals(2, report.messageCount)
            assertEquals(0, report.newBlobsEncrypted)
            assertEquals(0, report.senderRuleCount)
            assertEquals(0, report.financeRecordCount)
            assertTrue(report.safResult.verifiedPayloadSha256.isNotBlank())
        }

    @Test
    fun `safe post-delete remote blob pruning skips pruning if any remaining archive cannot verify`() =
        runTest {
            val configRepo = FakeWaveU2BackupConfigRepository()
            configRepo.updateDriveSyncStatus(
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                ),
            )
            configRepo.updateDriveOAuthTokens(
                accessToken = "valid-token",
                refreshToken = "refresh-token",
                expiresAtEpochMs = 2_000_000_000_000L,
            )

            var pruneCalled = false
            val targetArchive =
                DriveRemoteArchive(
                    fileId = "archive-1",
                    name = "backup-1.psmsbak",
                    sizeBytes = 128L,
                    createdTimeEpochMs = 1_710_000_000_000L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            val corruptRemaining =
                DriveRemoteArchive(
                    fileId = "archive-2",
                    name = "backup-2.psmsbak",
                    sizeBytes = 128L,
                    createdTimeEpochMs = 1_710_000_010_000L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )

            val fakeDriveClient =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome = DriveUploadOutcome.Success("id", null, 0)

                    override suspend fun deleteRemoteArchive(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileId: String,
                    ): DriveDeleteOutcome = DriveDeleteOutcome.Success(fileId)

                    override suspend fun listRemoteArchives(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): DriveArchiveListOutcome = DriveArchiveListOutcome.Success(listOf(corruptRemaining))

                    override suspend fun listRemoteBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): Set<String> = setOf("a".repeat(64))

                    override suspend fun openRemoteArchiveInputStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileId: String,
                    ): InputStream = ByteArrayInputStream("corrupt-not-psmsbak".toByteArray())

                    override suspend fun pruneUnreferencedBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        referencedSha256Hexes: Set<String>,
                    ): Int {
                        pruneCalled = true
                        return 1
                    }
                }

            val result =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = targetArchive,
                    configRepository = configRepo,
                    driveOAuthClient = com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient,
                    driveSyncClient = fakeDriveClient,
                    nowEpochMs = 1_710_000_000_000L,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertTrue(result is DriveSingleDeleteResult.Success)
            val success = result as DriveSingleDeleteResult.Success
            assertFalse("Remote blobs must NOT be pruned when a remaining archive cannot be verified", pruneCalled)
            assertEquals(0, success.prunedBlobCount)
            assertNotNull(success.skippedBlobPruningReason)
        }

    @Test
    fun `safe post-delete remote blob pruning exits early when no candidate remote blobs exist`() =
        runTest {
            val configRepo = FakeWaveU2BackupConfigRepository()
            configRepo.updateDriveSyncStatus(
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                ),
            )
            configRepo.updateDriveOAuthTokens(
                accessToken = "valid-token",
                refreshToken = "refresh-token",
                expiresAtEpochMs = 2_000_000_000_000L,
            )

            var openArchiveCalled = false
            var pruneCalled = false
            val targetArchive =
                DriveRemoteArchive(
                    fileId = "archive-1",
                    name = "backup-1.psmsbak",
                    sizeBytes = 128L,
                    createdTimeEpochMs = 1_710_000_000_000L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            val remainingArchive =
                DriveRemoteArchive(
                    fileId = "archive-2",
                    name = "backup-2.psmsbak",
                    sizeBytes = 128L,
                    createdTimeEpochMs = 1_710_000_010_000L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )

            val fakeDriveClient =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome = DriveUploadOutcome.Success("id", null, 0)

                    override suspend fun deleteRemoteArchive(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileId: String,
                    ): DriveDeleteOutcome = DriveDeleteOutcome.Success(fileId)

                    override suspend fun listRemoteArchives(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): DriveArchiveListOutcome = DriveArchiveListOutcome.Success(listOf(remainingArchive))

                    override suspend fun listRemoteBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): Set<String> = emptySet()

                    override suspend fun openRemoteArchiveInputStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileId: String,
                    ): InputStream {
                        openArchiveCalled = true
                        return ByteArrayInputStream("corrupt-not-psmsbak".toByteArray())
                    }

                    override suspend fun pruneUnreferencedBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        referencedSha256Hexes: Set<String>,
                    ): Int {
                        pruneCalled = true
                        return 1
                    }
                }

            val result =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = targetArchive,
                    configRepository = configRepo,
                    driveOAuthClient = com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient,
                    driveSyncClient = fakeDriveClient,
                    nowEpochMs = 1_710_000_000_000L,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertTrue(result is DriveSingleDeleteResult.Success)
            val success = result as DriveSingleDeleteResult.Success
            assertFalse("Archive verification must be skipped when no candidate remote blobs exist", openArchiveCalled)
            assertFalse("Remote blob pruning must not run when no candidate remote blobs exist", pruneCalled)
            assertEquals(0, success.prunedBlobCount)
            assertNull(success.skippedBlobPruningReason)
        }

    @Test
    fun `schedule config chargingOnly persists in repository`() {
        val repo = FakeWaveU2BackupConfigRepository()
        val updated =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.DAILY,
                hourOfDay = 2,
                minute = 30,
                wifiOnlyForDriveMirror = true,
                chargingOnly = true,
                keepLastN = 10,
            )
        repo.updateScheduleConfig(updated)
        assertTrue(repo.getScheduleConfig().chargingOnly)
    }
}

private class FakeWaveU2BackupConfigRepository(
    private val initialPayload: BackupPayload =
        BackupPayload(
            createdAtEpochMs = 1_710_000_000_000L,
            appVersion = "1.0-test",
            messages = emptyList(),
        ),
) : com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository {
    private var safConfig: com.mysmsapp.privatesms.core.model.SafFolderConfig? = null
    private var driveStatus: DriveSyncStatus = DriveSyncStatus()
    private var scheduleConfig: BackupScheduleConfig = BackupScheduleConfig()
    private var contentSelection: BackupContentSelection = BackupContentSelection()
    private var passphrase: CharArray = "WaveU2Passphrase!".toCharArray()
    private val recoveryKey: String =
        com.mysmsapp.privatesms.core.security.RecoveryKey
            .generate()
            .printableCode
    private var accessToken: String? = null
    private var refreshToken: String? = null
    private var expiresAtEpochMs: Long? = null

    override fun getSafFolderConfig(): com.mysmsapp.privatesms.core.model.SafFolderConfig? = safConfig

    override fun updateSafFolderConfig(config: com.mysmsapp.privatesms.core.model.SafFolderConfig?) {
        safConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        scheduleConfig = config
    }

    override fun getContentSelection(): BackupContentSelection = contentSelection

    override fun updateContentSelection(selection: BackupContentSelection) {
        contentSelection = selection
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun updatePassphraseChars(passphrase: CharArray) {
        this.passphrase = passphrase.copyOf()
    }

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = accessToken

    override fun updateDriveAccessToken(token: String?) {
        accessToken = token
    }

    override fun getDriveRefreshToken(): String? = refreshToken

    override fun getDriveAccessTokenExpiresAtEpochMs(): Long? = expiresAtEpochMs

    override fun updateDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        this.accessToken = accessToken
        this.refreshToken = refreshToken
        this.expiresAtEpochMs = expiresAtEpochMs
    }

    override fun isUnmeteredWifiConnected(): Boolean = true

    override fun isNetworkAvailable(): Boolean = true

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload = initialPayload
}

private class InMemoryStreamingBackupDataSource(
    private val sms: List<SmsMessageRecord>,
    private val vaultTrashSms: List<VaultTrashSmsRecord>,
    private val mms: List<MmsMessageBackupSource> = emptyList(),
    private val vaultTrashMms: List<VaultTrashMmsBackupSource> = emptyList(),
) : StreamingBackupDataSource {
    override val createdAtEpochMs: Long = 1_710_000_000_000L

    override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()

    override fun mmsMessages(): Flow<MmsMessageBackupSource> = mms.asFlow()

    override fun senderRules(): Flow<SenderRuleRecord> = emptyFlow()

    override fun reminders(): Flow<ReminderRecord> = emptyFlow()

    override fun financeTransactions(): Flow<FinanceTransactionRecord> = emptyFlow()

    override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = vaultTrashSms.asFlow()

    override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = vaultTrashMms.asFlow()

    override fun close() = Unit
}
