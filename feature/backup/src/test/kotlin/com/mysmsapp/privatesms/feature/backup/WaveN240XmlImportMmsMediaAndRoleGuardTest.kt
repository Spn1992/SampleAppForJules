package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.SmsBackupRestoreXmlImporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.XmlImportOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.RestoreStagingDirectoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN240XmlImportMmsMediaAndRoleGuardTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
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
        try {
            viewModelStore.clear()
        } finally {
            if (database.isOpen) {
                database.close()
            }
        }
    }

    @Test
    @Suppress("LongMethod")
    fun xmlImport_restoresJpegMp4AndMpegBinaryParts_withExactByteEquality_andDeduplicatesOnReimport() =
        runBlocking {
            val jpegBytes = ByteArray(1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
            val mp4Bytes = ByteArray(2048) { idx -> ((idx * 17 + 13) and 0xFF).toByte() }
            val mpegBytes = ByteArray(1536) { idx -> ((idx * 23 + 3) and 0xFF).toByte() }

            val xml =
                buildMediaMmsXml(
                    dateMs = 1_765_000_100_000L,
                    messageId = "xml-mms-media-1",
                    partsXml =
                        """
                        <part seq="0" ct="application/smil" text="&lt;smil/&gt;" />
                        <part seq="1" ct="text/plain" text="Trip media bundle" />
                        <part seq="2" ct="image/jpeg" name="photo.jpg" data="${encodeBase64WithLineBreaks(jpegBytes)}" />
                        <part seq="3" ct="video/mp4" name="clip.mp4" data="${encodeBase64WithLineBreaks(mp4Bytes)}" />
                        <part seq="4" ct="audio/mpeg" cl="voice.mp3" data="${encodeBase64WithLineBreaks(mpegBytes)}" />
                        """.trimIndent(),
                )

            val gateway = FakeTelephonyProviderGateway()
            val store = createRestoreStore(providerGateway = gateway, roleHeld = true)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val firstOutcome =
                manager.importMessageBackupStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    stagingDirectory = tempFolder.newFolder("staging-first"),
                )
            assertTrue(firstOutcome is XmlImportOutcome.Completed)
            val firstReport = (firstOutcome as XmlImportOutcome.Completed).report
            assertEquals(1, firstReport.importedMms)
            assertEquals(3, firstReport.attachmentsRestored)
            assertEquals(0, firstReport.missingAttachments)
            assertEquals(0, firstReport.skippedDuplicates)
            assertEquals(1, gateway.insertedMms.size)

            val insertedEnvelope = gateway.insertedMms.single()
            assertFalse(insertedEnvelope.pdu.textOnly)
            val binaryEntries = insertedEnvelope.parts.filter { it.isBinaryMediaPart }
            assertEquals(3, binaryEntries.size)
            assertArrayEquals(jpegBytes, gateway.writtenBinaryParts[binaryEntries[0].seqOrder])
            assertArrayEquals(mp4Bytes, gateway.writtenBinaryParts[binaryEntries[1].seqOrder])
            assertArrayEquals(mpegBytes, gateway.writtenBinaryParts[binaryEntries[2].seqOrder])
            assertEquals(PartPayloadHasher.sha256Hex(jpegBytes), binaryEntries[0].encryptedAttachment?.plaintextSha256)
            assertEquals(PartPayloadHasher.sha256Hex(mp4Bytes), binaryEntries[1].encryptedAttachment?.plaintextSha256)
            assertEquals(PartPayloadHasher.sha256Hex(mpegBytes), binaryEntries[2].encryptedAttachment?.plaintextSha256)

            // Re-importing the same XML must skip the duplicate MMS and insert zero duplicate attachments.
            val secondOutcome =
                manager.importMessageBackupStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    stagingDirectory = tempFolder.newFolder("staging-second"),
                )
            assertTrue(secondOutcome is XmlImportOutcome.Completed)
            val secondReport = (secondOutcome as XmlImportOutcome.Completed).report
            assertEquals(0, secondReport.importedMms)
            assertEquals(1, secondReport.skippedDuplicates)
            assertEquals(0, secondReport.attachmentsRestored)
            assertEquals(1, gateway.insertedMms.size)

            // An MMS with the same timestamp/sender/filename but DIFFERENT media bytes must NOT be deduplicated.
            val mutatedJpegBytes = jpegBytes.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
            val differentPayloadXml =
                buildMediaMmsXml(
                    dateMs = 1_765_000_100_000L,
                    messageId = "xml-mms-media-1",
                    partsXml =
                        """
                        <part seq="1" ct="text/plain" text="Trip media bundle" />
                        <part seq="2" ct="image/jpeg" name="photo.jpg" data="${encodeBase64WithLineBreaks(mutatedJpegBytes)}" />
                        <part seq="3" ct="video/mp4" name="clip.mp4" data="${encodeBase64WithLineBreaks(mp4Bytes)}" />
                        <part seq="4" ct="audio/mpeg" cl="voice.mp3" data="${encodeBase64WithLineBreaks(mpegBytes)}" />
                        """.trimIndent(),
                )
            val thirdOutcome =
                manager.importMessageBackupStream(
                    inputStream = ByteArrayInputStream(differentPayloadXml.toByteArray(StandardCharsets.UTF_8)),
                    stagingDirectory = tempFolder.newFolder("staging-third"),
                )
            assertTrue(thirdOutcome is XmlImportOutcome.Completed)
            val thirdReport = (thirdOutcome as XmlImportOutcome.Completed).report
            assertEquals(1, thirdReport.importedMms)
            assertEquals(3, thirdReport.attachmentsRestored)
            assertEquals(2, gateway.insertedMms.size)
        }

    @Test
    fun importSmsBackupRestoreXml_withoutDefaultSmsRole_returnsRoleRequired_withZeroWrites() =
        runBlocking {
            val jpegBytes = byteArrayOf(1, 2, 3, 4, 5, 6)
            val xml =
                buildMediaMmsXml(
                    dateMs = 1_765_000_200_000L,
                    messageId = "xml-mms-no-role",
                    partsXml = """<part seq="0" ct="image/jpeg" name="blocked.jpg" data="${Base64.getEncoder().encodeToString(
                        jpegBytes,
                    )}" />""",
                )
            val gateway = FakeTelephonyProviderGateway()
            val store = createRestoreStore(providerGateway = gateway, roleHeld = false)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

            val outcome =
                manager.importMessageBackupStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                )

            assertTrue(outcome is XmlImportOutcome.RoleRequired)
            assertTrue(gateway.insertedMms.isEmpty())
            assertTrue(gateway.writtenBinaryParts.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun viewModel_mapsRoleRequiredToErrorAndXmlImportRetry_andMissingAttachmentsToWarning() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                // 1) Missing Default SMS role: both onRequestXmlImport and onImportXmlStream map to ERROR + RequestDefaultSmsRole
                val blockedGateway = FakeTelephonyProviderGateway()
                val blockedStore = createRestoreStore(providerGateway = blockedGateway, roleHeld = false)
                val blockedVm = createViewModel(store = blockedStore, dispatcher = dispatcher)
                advanceUntilIdle()

                blockedVm.onRequestXmlImport()
                advanceUntilIdle()
                assertFalse(blockedVm.uiState.value.pendingXmlImportPickerLaunch)
                assertEquals(BackupStatusKind.ERROR, blockedVm.uiState.value.statusKind)
                assertEquals(BackupRetryOperation.RequestDefaultSmsRole, blockedVm.uiState.value.failedOperation)
                val requestRoleStatus =
                    blockedVm.uiState.value.statusMessage
                        .orEmpty()
                assertFalse("Must not contain ROLE_SMS: $requestRoleStatus", requestRoleStatus.contains("ROLE_SMS"))
                assertFalse("Must not contain hardcoded MySMSApp: $requestRoleStatus", requestRoleStatus.contains("MySMSApp"))
                assertNull(blockedVm.uiState.value.xmlImportProgressLabel)

                var openedStream = false
                blockedVm.onImportXmlStream(
                    openInputStream = {
                        openedStream = true
                        ByteArrayInputStream("<smses/>".toByteArray(StandardCharsets.UTF_8))
                    },
                )
                advanceUntilIdle()
                assertFalse("Role-blocked XML import must not even open or write messages", openedStream)
                assertEquals(BackupStatusKind.ERROR, blockedVm.uiState.value.statusKind)
                assertEquals(BackupRetryOperation.RequestDefaultSmsRole, blockedVm.uiState.value.failedOperation)
                assertNull(blockedVm.uiState.value.xmlImportProgressLabel)
                assertTrue(blockedGateway.insertedMms.isEmpty())

                // 2) Valid media import with role held: SUCCESS with restored attachment count
                val allowedGateway = FakeTelephonyProviderGateway()
                val allowedStore = createRestoreStore(providerGateway = allowedGateway, roleHeld = true)
                val allowedVm = createViewModel(store = allowedStore, dispatcher = dispatcher)
                advanceUntilIdle()
                allowedVm.onRequestXmlImport()
                advanceUntilIdle()
                assertTrue(allowedVm.uiState.value.pendingXmlImportPickerLaunch)
                allowedVm.onXmlImportPickerLaunched()

                val goodBytes = byteArrayOf(9, 8, 7, 6)
                val validXml =
                    buildMediaMmsXml(
                        dateMs = 1_765_000_300_000L,
                        messageId = "xml-vm-ok",
                        partsXml = """<part seq="0" ct="image/jpeg" name="ok.jpg" data="${Base64.getEncoder().encodeToString(
                            goodBytes,
                        )}" />""",
                    )
                allowedVm.onImportXmlStream(
                    openInputStream = { ByteArrayInputStream(validXml.toByteArray(StandardCharsets.UTF_8)) },
                )
                advanceUntilIdle()
                assertEquals(BackupStatusKind.SUCCESS, allowedVm.uiState.value.statusKind)
                assertNull(allowedVm.uiState.value.failedOperation)
                val okMsg =
                    allowedVm.uiState.value.statusMessage
                        .orEmpty()
                assertTrue("Expected restored attachment count in status: $okMsg", okMsg.contains("1 attachment"))

                // 3) Malformed base64 part: WARNING status (not unqualified SUCCESS)
                val badXml =
                    buildMediaMmsXml(
                        dateMs = 1_765_000_400_000L,
                        messageId = "xml-vm-bad",
                        partsXml = """<part seq="0" ct="image/jpeg" name="corrupt.jpg" data="!!!invalid-base64!!!" />""",
                    )
                allowedVm.onImportXmlStream(
                    openInputStream = { ByteArrayInputStream(badXml.toByteArray(StandardCharsets.UTF_8)) },
                )
                advanceUntilIdle()
                assertEquals(BackupStatusKind.WARNING, allowedVm.uiState.value.statusKind)
                assertNull(allowedVm.uiState.value.failedOperation)
                val warnMsg =
                    allowedVm.uiState.value.statusMessage
                        .orEmpty()
                assertTrue("Expected warning text in status: $warnMsg", warnMsg.contains("warning", ignoreCase = true))
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun largeBase64Attachment_spillsToTempFile_andCleansUpAfterBothSuccessAndFailure() =
        runBlocking {
            val largePayload = ByteArray(300 * 1024) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
            val xml =
                buildMediaMmsXml(
                    dateMs = 1_765_000_500_000L,
                    messageId = "xml-mms-large-1",
                    partsXml = """<part seq="0" ct="video/mp4" name="large.mp4" data="${Base64.getEncoder().encodeToString(
                        largePayload,
                    )}" />""",
                )

            // 1) Successful insert: spills to stagingDir during insert and deletes immediately after.
            val successStagingDir = tempFolder.newFolder("staging-large-ok")
            var observedTempFilesDuringInsert = 0
            val observingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun insertMms(
                        envelope: MmsEnvelope,
                        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                    ): InsertedProviderMessage {
                        observedTempFilesDuringInsert = successStagingDir.listFiles().orEmpty().size
                        return super.insertMms(envelope, writeBinaryPart)
                    }
                }
            val successStore = createRestoreStore(providerGateway = observingGateway, roleHeld = true)
            val importer = SmsBackupRestoreXmlImporter(stagingDirectory = successStagingDir)
            val report =
                importer.importStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    restoreStore = successStore,
                )
            assertEquals(1, report.importedMms)
            assertEquals(1, report.attachmentsRestored)
            assertTrue("Expected payload >256 KiB to spill to a temp file", observedTempFilesDuringInsert >= 1)
            assertEquals(
                "Expected all temp files to be deleted right after successful insert",
                0,
                successStagingDir.listFiles().orEmpty().size,
            )
            assertArrayEquals(largePayload, observingGateway.writtenBinaryParts.values.single())

            // 2) Failed insert (gateway throws IOException): temp file must still be deleted in finally.
            val failedStagingDir = tempFolder.newFolder("staging-large-fail")
            val failingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun insertMms(
                        envelope: MmsEnvelope,
                        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                    ): InsertedProviderMessage {
                        assertTrue(failedStagingDir.listFiles().orEmpty().isNotEmpty())
                        throw IOException("Simulated TelephonyProvider insert failure")
                    }
                }
            val failingStore = createRestoreStore(providerGateway = failingGateway, roleHeld = true)
            val failingImporter = SmsBackupRestoreXmlImporter(stagingDirectory = failedStagingDir)
            var caughtFailure: IOException? = null
            try {
                failingImporter.importStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    restoreStore = failingStore,
                )
            } catch (e: IOException) {
                caughtFailure = e
            }
            assertNotNull(caughtFailure)
            assertEquals(
                "Expected all temp files to be deleted even when insertMms throws",
                0,
                failedStagingDir.listFiles().orEmpty().size,
            )
        }

    @Test
    fun invalidBase64Part_doesNotCrashImport_recordsWarning_andContinuesRemainingPartsAndMessages() =
        runBlocking {
            val validImageBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44)
            val xml =
                """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <smses count="2">
                  <mms date="1765000600000" msg_box="1" m_id="xml-mms-mixed">
                    <parts>
                      <part seq="0" ct="image/jpeg" name="broken.jpg" data="not@@@valid===base64" />
                      <part seq="1" ct="image/png" name="good.png" data="${Base64.getEncoder().encodeToString(validImageBytes)}" />
                    </parts>
                    <addrs>
                      <addr address="+15550001234" type="137" />
                    </addrs>
                  </mms>
                  <sms address="+15550001234" date="1765000610000" type="1" body="Still imported after bad part" />
                </smses>
                """.trimIndent()

            val gateway = FakeTelephonyProviderGateway()
            val store = createRestoreStore(providerGateway = gateway, roleHeld = true)
            val report =
                SmsBackupRestoreXmlImporter(stagingDirectory = tempFolder.newFolder("staging-malformed")).importStream(
                    inputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                    restoreStore = store,
                )

            assertEquals(1, report.importedMms)
            assertEquals(1, report.attachmentsRestored)
            assertEquals(1, report.missingAttachments)
            assertTrue(report.warnings.isNotEmpty())
            assertEquals(1, gateway.insertedMms.size)
            assertArrayEquals(validImageBytes, gateway.writtenBinaryParts.values.single())
        }

    @Test
    fun encryptedSidecarBlobRestorePath_remainsIntact_withSidecarBlobCipherDecryptionAndShaVerification() =
        runBlocking {
            val plaintext = ByteArray(512) { idx -> ((idx * 19 + 11) and 0xFF).toByte() }
            val expectedSha = PartPayloadHasher.sha256Hex(plaintext)
            val originBackupId = UUID.randomUUID()
            val encryptedOut = ByteArrayOutputStream()
            val encryptedMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(plaintext),
                    ciphertextOutput = encryptedOut,
                    expectedSha256Hex = expectedSha,
                    backupId = originBackupId,
                )
            val ciphertextBytes = encryptedOut.toByteArray()
            val sha = encryptedMeta.sha256Hex
            val blobTable =
                mapOf(
                    sha to
                        SidecarBlobReference(
                            sha256Hex = sha,
                            keyBase64 = encryptedMeta.keyBase64,
                            originBackupId = originBackupId.toString(),
                            plaintextSizeBytes = plaintext.size.toLong(),
                        ),
                )
            val blobSource =
                object : SidecarBlobSource {
                    override fun blobExists(sha256Hex: String): Boolean = sha256Hex == sha

                    override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(ciphertextBytes)
                }

            val gateway = FakeTelephonyProviderGateway()
            val store = createRestoreStore(providerGateway = gateway, roleHeld = true)
            val record =
                MmsMessageRecord(
                    timestampEpochMs = 1_765_000_700_000L,
                    messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    messageId = "psmsbak-sidecar-1",
                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15550009999")),
                    parts =
                        listOf(
                            MmsPartRecord(
                                seq = 0,
                                contentType = "image/jpeg",
                                fileName = "sidecar.jpg",
                                blobSha256 = sha,
                                byteSize = plaintext.size.toLong(),
                            ),
                        ),
                )

            val result = store.insertRestoredMms(record = record, blobTable = blobTable, blobSource = blobSource)
            assertTrue(result.inserted)
            assertEquals(1, result.attachmentsRestored)
            assertEquals(0, result.missingAttachments)
            assertArrayEquals(plaintext, gateway.writtenBinaryParts.values.single())
        }

    private fun createRestoreStore(
        providerGateway: FakeTelephonyProviderGateway,
        roleHeld: Boolean,
    ): PersistentSmsRestoreStore {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = roleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = roleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = providerGateway,
        )
    }

    private fun createViewModel(
        store: PersistentSmsRestoreStore,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): BackupSettingsViewModel {
        val dispatcherProvider = RoundTripTestDispatcherProvider(dispatcher)
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        val configRepo = FakeBackupConfigRepository()
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        val restoreManager =
            BackupRestoreManager(
                store = store,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                restoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { tempFolder.newFolder() },
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = application.resources,
            ),
        )
    }

    private fun buildMediaMmsXml(
        dateMs: Long,
        messageId: String,
        partsXml: String,
    ): String =
        buildString {
            append("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n")
            append("<smses count=\"1\">\n")
            append("  <mms date=\"$dateMs\" msg_box=\"1\" m_id=\"$messageId\" sub=\"Media\">\n")
            append("    <parts>\n")
            append(partsXml)
            append("\n    </parts>\n")
            append("    <addrs>\n")
            append("      <addr address=\"+15551234567\" type=\"137\" />\n")
            append("    </addrs>\n")
            append("  </mms>\n")
            append("</smses>\n")
        }

    private fun encodeBase64WithLineBreaks(bytes: ByteArray): String =
        Base64
            .getMimeEncoder(76, "\n".toByteArray(StandardCharsets.US_ASCII))
            .encodeToString(bytes)
}
