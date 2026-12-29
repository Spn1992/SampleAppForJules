package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.JsonMessageBackupImporter
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.XmlImportOutcome
import com.mysmsapp.privatesms.feature.backup.restore.XmlPreviewOutcome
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.io.OutputStream
import java.util.Base64
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN830JsonBackupImportTest {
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
    fun fossifyJson_previewAndImport_restoresSmsAndMmsAndDeduplicates() =
        runBlocking {
            val imageBytes = ByteArray(1024) { idx -> ((idx * 29 + 5) and 0xFF).toByte() }
            val jsonPayload = buildFossifySampleJson(imageBytes)
            val store = InMemorySmsRestoreStore()
            val manager = createRestoreManager(store)

            val previewOutcome =
                manager.previewMessageBackupStream(
                    ByteArrayInputStream(jsonPayload.toByteArray(Charsets.UTF_8)),
                )
            assertTrue(previewOutcome is XmlPreviewOutcome.Ready)
            val preview = (previewOutcome as XmlPreviewOutcome.Ready).preview
            assertEquals(2, preview.smsCount)
            assertEquals(1, preview.mmsCount)
            assertEquals(1, preview.attachmentCount)
            assertEquals(2, preview.conversations.size)
            assertEquals(1_765_000_100_000L, preview.earliestTimestampEpochMs)
            assertEquals(1_765_000_300_000L, preview.latestTimestampEpochMs)
            assertTrue("Preview must perform zero writes", store.currentMessages().isEmpty() && store.currentMmsMessages().isEmpty())

            val stagingDir = tempFolder.newFolder("fossify-staging")
            val firstReport =
                (
                    manager.importMessageBackupStream(
                        inputStream = ByteArrayInputStream(jsonPayload.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = stagingDir,
                    ) as XmlImportOutcome.Completed
                ).report
            assertEquals(2, firstReport.importedSms)
            assertEquals(1, firstReport.importedMms)
            assertEquals(0, firstReport.skippedDuplicates)
            assertEquals(0, firstReport.skippedMalformed)
            assertEquals(2, store.currentMessages().size)
            assertEquals(1, store.currentMmsMessages().size)
            assertEquals(0, stagingDir.listFiles().orEmpty().size)

            val secondReport =
                (
                    manager.importMessageBackupStream(
                        inputStream = ByteArrayInputStream(jsonPayload.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = stagingDir,
                    ) as XmlImportOutcome.Completed
                ).report
            assertEquals(0, secondReport.importedSms)
            assertEquals(0, secondReport.importedMms)
            assertEquals(3, secondReport.skippedDuplicates)
        }

    @Test
    fun fossifyMms_streamingPersistence_restoresExactAttachmentBytesAndDeduplicates() =
        runBlocking {
            val imageBytes = ByteArray(1024) { idx -> ((idx * 31 + 3) and 0xFF).toByte() }
            val jsonPayload = buildFossifySampleJson(imageBytes)
            val gateway = FakeTelephonyProviderGateway()
            val store = createPersistentStore(gateway, roleHeld = true)
            val manager = createRestoreManager(store)
            val stagingDir = tempFolder.newFolder("fossify-mms-streaming")

            val firstReport =
                (
                    manager.importMessageBackupStream(
                        inputStream = ByteArrayInputStream(jsonPayload.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = stagingDir,
                    ) as XmlImportOutcome.Completed
                ).report
            assertEquals(1, firstReport.importedMms)
            assertEquals(1, firstReport.attachmentsRestored)
            assertArrayEquals(imageBytes, gateway.writtenBinaryParts.values.single())
            assertEquals(0, stagingDir.listFiles().orEmpty().size)

            val secondReport =
                (
                    manager.importMessageBackupStream(
                        inputStream = ByteArrayInputStream(jsonPayload.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = stagingDir,
                    ) as XmlImportOutcome.Completed
                ).report
            assertEquals(0, secondReport.importedMms)
            assertEquals(1, gateway.insertedMms.size)
        }

    @Test
    fun plaintextV1Json_roundTripExportPreviewAndImport_preservesDirectionsAndDeduplicates() =
        runBlocking {
            val out = ByteArrayOutputStream()
            val exportResult =
                PlaintextMessageExporter().exportStream(
                    dataSource = smsOnlyDataSource(samplePlaintextExportRecords()),
                    format = PlaintextExportFormat.JSON,
                    outputStream = out,
                )
            assertEquals(3, exportResult.exportedCount)
            val jsonBytes = out.toByteArray()

            val store = InMemorySmsRestoreStore()
            val manager = createRestoreManager(store)
            val preview =
                (manager.previewMessageBackupStream(ByteArrayInputStream(jsonBytes)) as XmlPreviewOutcome.Ready).preview
            assertEquals(3, preview.smsCount)
            assertEquals(0, preview.mmsCount)
            assertEquals(2, preview.conversations.size)
            assertEquals(1_765_100_000_000L, preview.earliestTimestampEpochMs)
            assertEquals(1_765_100_120_000L, preview.latestTimestampEpochMs)

            val firstReport =
                (manager.importMessageBackupStream(ByteArrayInputStream(jsonBytes)) as XmlImportOutcome.Completed).report
            assertEquals(3, firstReport.importedSms)
            assertEquals(0, firstReport.skippedDuplicates)
            assertEquals(0, firstReport.skippedMalformed)
            val restored = store.currentMessages().sortedBy { it.timestampEpochMs }
            assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, restored[0].smsType)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, restored[1].smsType)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_DRAFT, restored[2].smsType)
            assertEquals("FINANCE", restored[2].category)

            val secondReport =
                (manager.importMessageBackupStream(ByteArrayInputStream(jsonBytes)) as XmlImportOutcome.Completed).report
            assertEquals(0, secondReport.importedSms)
            assertEquals(3, secondReport.skippedDuplicates)
        }

    @Test
    fun malformedEntriesAndBadBase64_recordWarningsWithoutAbortingValidMessages() =
        runBlocking {
            val validPng = byteArrayOf(0x10, 0x20, 0x30, 0x40)
            val json =
                """
                [
                  "not-an-object",
                  { "address": "", "body": "Missing address", "date": 1765200001000, "type": 1 },
                  { "address": "+15550001111", "body": "Bad date", "date": "invalid", "type": 1 },
                  {
                    "backup_type": "MMS",
                    "date": 1765200002,
                    "msg_box": 1,
                    "addresses": [
                      { "address": "+15550001111", "type": 137 },
                      { "address": "insert-address-token", "type": 151 }
                    ],
                    "parts": [
                      { "ct": "image/jpeg", "name": "broken.jpg", "data": "not@@@valid===base64" },
                      { "ct": "image/png", "name": "good.png", "data": "${Base64.getEncoder().encodeToString(validPng)}" }
                    ]
                  },
                  { "address": "+15550001111", "body": "Valid trailing SMS", "date": 1765200005000, "type": 1 }
                ]
                """.trimIndent()

            val gateway = FakeTelephonyProviderGateway()
            val persistentReport =
                (
                    createRestoreManager(createPersistentStore(gateway, roleHeld = true)).importMessageBackupStream(
                        inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = tempFolder.newFolder("malformed-staging"),
                    ) as XmlImportOutcome.Completed
                ).report
            assertEquals(1, persistentReport.importedMms)
            assertEquals(1, persistentReport.attachmentsRestored)
            assertEquals(1, persistentReport.missingAttachments)
            assertEquals(3, persistentReport.skippedMalformed)
            assertTrue(persistentReport.warnings.isNotEmpty())
            assertArrayEquals(validPng, gateway.writtenBinaryParts.values.single())

            val memStore = InMemorySmsRestoreStore()
            val memReport =
                (
                    createRestoreManager(memStore).importMessageBackupStream(
                        inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = tempFolder.newFolder("malformed-mem-staging"),
                    ) as XmlImportOutcome.Completed
                ).report
            assertEquals(1, memReport.importedSms)
            assertEquals(1, memReport.importedMms)
            assertEquals(3, memReport.skippedMalformed)
            assertEquals("Valid trailing SMS", memStore.currentMessages().single().body)
        }

    @Test
    fun conversationAndDateFilters_andAttachmentToggle_filterJsonRecordsAccurately() =
        runBlocking {
            val imageBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04)
            val json = buildFossifySampleJson(imageBytes)
            val gateway = FakeTelephonyProviderGateway()
            val manager = createRestoreManager(createPersistentStore(gateway, roleHeld = true))
            val preview =
                (
                    manager.previewMessageBackupStream(
                        ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                    ) as XmlPreviewOutcome.Ready
                ).preview
            val aliceKey = preview.conversations.first { it.displayLabel.contains("15551234567") }.conversationKey

            val filteredReport =
                (
                    manager.importMessageBackupStream(
                        inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                        stagingDirectory = tempFolder.newFolder("filtered-staging"),
                        contentSelection =
                            RestoreContentSelection(
                                includeSms = true,
                                includeMmsAttachments = false,
                                selectedConversationKeys = setOf(aliceKey),
                                dateRangeStartEpochMs = 1_765_000_150_000L,
                                dateRangeEndEpochMs = 1_765_000_350_000L,
                            ),
                    ) as XmlImportOutcome.Completed
                ).report

            assertEquals(0, filteredReport.importedSms)
            assertEquals(1, filteredReport.importedMms)
            assertEquals(0, filteredReport.attachmentsRestored)
            assertTrue(gateway.writtenBinaryParts.isEmpty())
            val insertedPart =
                gateway.insertedMms
                    .single()
                    .parts
                    .single()
            assertEquals("text/plain", insertedPart.contentType)
            assertEquals("Check this photo", insertedPart.textContent)
        }

    @Test
    fun excludedMmsAttachments_omitsBinaryPartsPreservesTextAndAttachmentOnlyAndDeduplicates() =
        runBlocking {
            val b64 = Base64.getEncoder().encodeToString(byteArrayOf(0x01, 0x02, 0x03, 0x04))
            val json =
                """
                [
                  {"sub_id":1,"date":1765000300,"msg_box":1,"m_id":"mms-mixed","backup_type":"MMS",
                   "addresses":[{"address":"+15551234567","type":137}],
                   "parts":[{"ct":"text/plain","text":"Caption only","data":null},{"ct":"image/jpeg","name":"pic.jpg","data":"$b64"}]},
                  {"sub_id":1,"date":1765000400,"msg_box":1,"m_id":"mms-media-only","backup_type":"MMS",
                   "addresses":[{"address":"+15551234567","type":137}],
                   "parts":[{"ct":"image/jpeg","name":"solo.jpg","data":"$b64"}]}
                ]
                """.trimIndent().toByteArray(Charsets.UTF_8)
            val gateway = FakeTelephonyProviderGateway()
            val manager = createRestoreManager(createPersistentStore(gateway, roleHeld = true))
            val selection = RestoreContentSelection(includeSms = true, includeMmsAttachments = false)
            val stagingDir = tempFolder.newFolder("excluded-attachments-staging")

            val first =
                (
                    manager.importMessageBackupStream(
                        ByteArrayInputStream(json),
                        stagingDirectory = stagingDir,
                        contentSelection = selection,
                    )
                        as XmlImportOutcome.Completed
                ).report
            assertEquals(2, first.importedMms)
            assertEquals(0, first.skippedMalformed)
            assertEquals(0, first.attachmentsRestored)
            assertTrue(gateway.writtenBinaryParts.isEmpty())
            assertEquals(2, gateway.insertedMms.size)
            val mixedPart = gateway.insertedMms[0].parts.single()
            assertEquals("text/plain", mixedPart.contentType)
            assertEquals("Caption only", mixedPart.textContent)
            assertTrue(gateway.insertedMms[1].parts.isEmpty())

            val second =
                (
                    manager.importMessageBackupStream(
                        ByteArrayInputStream(json),
                        stagingDirectory = stagingDir,
                        contentSelection = selection,
                    )
                        as XmlImportOutcome.Completed
                ).report
            assertEquals(0, second.importedMms)
            assertEquals(2, second.skippedDuplicates)
            assertEquals(2, gateway.insertedMms.size)
        }

    @Test
    fun largeBase64Attachment_spillsToTempFileAndDeletesInFinallyOnSuccessAndFailure() =
        runBlocking {
            val largePayload = ByteArray(40 * 1024) { idx -> ((idx * 13 + 7) and 0xFF).toByte() }
            val json = buildFossifySampleJson(largePayload)

            val successStagingDir = tempFolder.newFolder("json-spill-success")
            var observedTempFiles = 0
            val observingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun insertMms(
                        envelope: MmsEnvelope,
                        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                    ): InsertedProviderMessage {
                        observedTempFiles = successStagingDir.listFiles().orEmpty().size
                        return super.insertMms(envelope, writeBinaryPart)
                    }
                }
            val successStore = createPersistentStore(observingGateway, roleHeld = true)
            val importer =
                JsonMessageBackupImporter(
                    stagingDirectory = successStagingDir,
                    spillThresholdBytes = 8 * 1024,
                )
            val report =
                importer.importStream(
                    inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                    restoreStore = successStore,
                )
            assertEquals(1, report.importedMms)
            assertEquals(1, report.attachmentsRestored)
            assertTrue("Expected payload > spillThresholdBytes to spill to temp file", observedTempFiles >= 1)
            assertEquals(0, successStagingDir.listFiles().orEmpty().size)
            assertArrayEquals(largePayload, observingGateway.writtenBinaryParts.values.single())

            val failStagingDir = tempFolder.newFolder("json-spill-fail")
            val failingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun insertMms(
                        envelope: MmsEnvelope,
                        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
                    ): InsertedProviderMessage {
                        assertTrue(failStagingDir.listFiles().orEmpty().isNotEmpty())
                        throw IOException("Simulated insert failure")
                    }
                }
            val failingStore = createPersistentStore(failingGateway, roleHeld = true)
            val failingImporter =
                JsonMessageBackupImporter(
                    stagingDirectory = failStagingDir,
                    spillThresholdBytes = 8 * 1024,
                )
            var caught: IOException? = null
            try {
                failingImporter.importStream(
                    inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                    restoreStore = failingStore,
                )
            } catch (e: IOException) {
                caught = e
            }
            assertNotNull(caught)
            assertEquals(0, failStagingDir.listFiles().orEmpty().size)
        }

    @Test
    fun nonDefaultSmsRole_blocksJsonPreviewAndImportWithZeroWritesInManagerAndViewModel() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val jsonBytes = buildFossifySampleJson(byteArrayOf(1, 2, 3)).toByteArray(Charsets.UTF_8)

            val gateway = FakeTelephonyProviderGateway()
            val store = createPersistentStore(gateway, roleHeld = false)
            val manager =
                BackupRestoreManager(
                    store = store,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(dispatcher),
                )

            assertTrue(manager.previewMessageBackupStream(ByteArrayInputStream(jsonBytes)) is XmlPreviewOutcome.RoleRequired)
            assertTrue(manager.importMessageBackupStream(ByteArrayInputStream(jsonBytes)) is XmlImportOutcome.RoleRequired)
            assertTrue(store.currentMessages().isEmpty())
            assertTrue(gateway.insertedMms.isEmpty())

            val vm = createViewModel(store, dispatcher)
            vm.onPreviewXmlStream(openInputStream = { ByteArrayInputStream(jsonBytes) }, displayName = "fossify.json")
            advanceUntilIdle()
            assertEquals(BackupStatusKind.ERROR, vm.uiState.value.statusKind)
            assertEquals(BackupRetryOperation.RequestDefaultSmsRole, vm.uiState.value.failedOperation)
            assertTrue(store.currentMessages().isEmpty())
            assertTrue(gateway.insertedMms.isEmpty())
        }

    @Test
    fun viewModel_autoDetectsUtf8BomJsonAndXmlAndDeduplicatesAcrossFormats() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
            val jsonWithBom =
                bom + "  \n".toByteArray(Charsets.UTF_8) + buildFossifySampleJson(byteArrayOf(9, 8, 7)).toByteArray(Charsets.UTF_8)
            val xmlPayload =
                """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <smses count="2">
                  <sms address="+15551234567" date="1765000100000" type="1" body="Hello from Fossify SMS" />
                  <sms address="+15559990000" date="1765300000000" type="1" body="XML-only message" />
                </smses>
                """.trimIndent().toByteArray(Charsets.UTF_8)

            val store = InMemorySmsRestoreStore()
            val vm = createViewModel(store, dispatcher)

            vm.onPreviewXmlStream(openInputStream = { ByteArrayInputStream(jsonWithBom) }, displayName = "fossify.json")
            advanceUntilIdle()
            val pendingJson = vm.uiState.value.pendingRestorePreview
            assertNotNull(pendingJson)
            assertEquals(2, pendingJson?.preview?.smsCount)
            assertEquals(1, pendingJson?.preview?.mmsCount)

            vm.onConfirmRestorePreview()
            advanceUntilIdle()
            assertEquals(BackupStatusKind.SUCCESS, vm.uiState.value.statusKind)
            assertEquals(2, store.currentMessages().size)
            assertEquals(1, store.currentMmsMessages().size)

            vm.onPreviewXmlStream(openInputStream = { ByteArrayInputStream(xmlPayload) }, displayName = "sms.xml")
            advanceUntilIdle()
            assertEquals(
                2,
                vm.uiState.value.pendingRestorePreview
                    ?.preview
                    ?.smsCount,
            )
            vm.onConfirmRestorePreview()
            advanceUntilIdle()
            assertEquals(3, store.currentMessages().size)
        }

    @Test
    fun malformedPlaintextEnvelopes_throwExactIoExceptionMessagesInPreviewAndImport() =
        runBlocking {
            val importer = JsonMessageBackupImporter()
            val cases =
                listOf(
                    """{"format":"legacy_v0","messages":[]}""" to "Unsupported JSON backup format: legacy_v0",
                    """{"format":"mysmsapp_plaintext_v1","messages":{"bad":true}}""" to
                        "JSON backup 'messages' field must be an array.",
                    """{"format":"mysmsapp_plaintext_v1","version":1}""" to
                        "JSON backup is missing 'messages' array.",
                )

            for ((json, expectedMessage) in cases) {
                val previewError =
                    try {
                        importer.scanPreview(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)))
                        null
                    } catch (e: IOException) {
                        e
                    }
                assertNotNull("Expected IOException for preview of $json", previewError)
                assertEquals(expectedMessage, previewError?.message)

                val importError =
                    try {
                        importer.importStream(
                            inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                            restoreStore = InMemorySmsRestoreStore(),
                        )
                        null
                    } catch (e: IOException) {
                        e
                    }
                assertNotNull("Expected IOException for import of $json", importError)
                assertEquals(expectedMessage, importError?.message)
            }
        }

    @Test
    fun previewScanner_filtersFossifyAddressesAndSkipsNonObjectEntries() =
        runBlocking {
            val json =
                """
                [
                  {
                    "backup_type": "MMS",
                    "date": 1765000400,
                    "msg_box": 1,
                    "addresses": [
                      "not-an-object",
                      { "address": "   ", "type": 137 },
                      { "address": "INSERT-ADDRESS-TOKEN", "type": 151 },
                      { "address": "+15559990000" }
                    ],
                    "parts": [
                      42,
                      { "ct": "text/plain", "text": "Filtered preview snippet" },
                      { "ct": "image/png", "data": "aGVsbG8=" }
                    ]
                  },
                  {
                    "backup_type": "MMS",
                    "date": 1765000500,
                    "msg_box": 1,
                    "addresses": "not-an-array",
                    "parts": "not-an-array"
                  }
                ]
                """.trimIndent()

            val preview = JsonMessageBackupImporter().scanPreview(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)))
            assertEquals(0, preview.smsCount)
            assertEquals(1, preview.mmsCount)
            assertEquals(1, preview.attachmentCount)
            assertEquals(1, preview.conversations.size)
            assertEquals("+15559990000", preview.conversations.single().displayLabel)
            assertEquals("Filtered preview snippet", preview.conversations.single().latestSnippet)
        }

    private fun buildFossifySampleJson(imageBytes: ByteArray): String =
        """
        [
          {
            "subscription_id": 1,
            "address": "+15551234567",
            "body": "Hello from Fossify SMS",
            "date": 1765000100000,
            "type": 1,
            "backup_type": "SMS"
          },
          {
            "subscription_id": 1,
            "address": "+15557654321",
            "body": "Second conversation SMS",
            "date": 1765000200000,
            "type": 2,
            "backup_type": "SMS"
          },
          {
            "sub_id": 1,
            "date": 1765000300,
            "msg_box": 1,
            "m_id": "fossify-mms-1",
            "sub": "Photo",
            "backup_type": "MMS",
            "addresses": [
              { "address": "+15551234567", "type": 137, "charset": 106 },
              { "address": "insert-address-token", "type": 151, "charset": 106 }
            ],
            "parts": [
              { "ct": "application/smil", "text": "<smil/>", "data": null },
              { "ct": "text/plain", "text": "Check this photo", "data": null },
              { "ct": "image/jpeg", "name": "pic.jpg", "data": "${Base64.getEncoder().encodeToString(imageBytes)}" }
            ]
          }
        ]
        """.trimIndent()

    private fun samplePlaintextExportRecords(): List<SmsMessageRecord> =
        listOf(
            SmsMessageRecord(
                address = "+15551112222",
                body = "Incoming personal message",
                timestampEpochMs = 1_765_100_000_000L,
                isIncoming = true,
                category = "PERSONAL",
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            ),
            SmsMessageRecord(
                address = "+15551112222",
                body = "Outgoing reply",
                timestampEpochMs = 1_765_100_060_000L,
                isIncoming = false,
                category = "PERSONAL",
                smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
            ),
            SmsMessageRecord(
                address = "+15553334444",
                body = "Draft reminder",
                timestampEpochMs = 1_765_100_120_000L,
                isIncoming = false,
                category = "FINANCE",
                smsType = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            ),
        )

    private fun smsOnlyDataSource(records: List<SmsMessageRecord>): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = 1_765_100_000_000L

            override fun smsMessages(): Flow<SmsMessageRecord> = records.asFlow()

            override fun close() = Unit
        }

    private fun createPersistentStore(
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

    private fun createRestoreManager(store: SmsRestoreStore): BackupRestoreManager =
        BackupRestoreManager(
            store = store,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
        )

    private fun createViewModel(
        store: SmsRestoreStore,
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
}
