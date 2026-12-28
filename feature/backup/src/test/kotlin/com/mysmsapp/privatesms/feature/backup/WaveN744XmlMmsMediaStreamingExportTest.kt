package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.export.SmsBackupRestoreXmlImporter
import com.mysmsapp.privatesms.feature.backup.export.XmlMmsPartStreamWriter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.MmsRestoreRecordResult
import com.mysmsapp.privatesms.feature.backup.restore.PlaintextAttachmentSource
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN744XmlMmsMediaStreamingExportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTrip_regularAndVaultMmsMedia_restoresIdenticalSha256AndRedactsOtps() =
        runTest {
            val jpegBytes = deterministicBytes(4_099, seed = 11)
            val mp4Bytes = deterministicBytes(120_005, seed = 29)
            val vcardBytes = "BEGIN:VCARD\nVERSION:3.0\nFN:Ada Lovelace\nEND:VCARD\n".toByteArray(StandardCharsets.UTF_8)
            val vaultImgBytes = deterministicBytes(8_195, seed = 47)

            val dataSource =
                buildRoundTripDataSource(
                    jpegBytes = jpegBytes,
                    mp4Bytes = mp4Bytes,
                    vcardBytes = vcardBytes,
                    vaultImgBytes = vaultImgBytes,
                )
            val xmlOut = ByteArrayOutputStream()
            val result =
                PlaintextMessageExporter().exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    outputStream = xmlOut,
                    includeVaultAndTrash = true,
                    includeMmsMedia = true,
                )

            assertEquals(3, result.exportedCount)
            assertEquals(4, result.exportedMediaCount)
            assertEquals(0, result.omittedMediaCount)
            assertTrue(result.includedVaultAndTrash)

            val xmlText = xmlOut.toString(StandardCharsets.UTF_8.name())
            assertFalse("SMIL part must be skipped", xmlText.contains("application/smil"))
            assertFalse("SMS OTP leaked", xmlText.contains("482910"))
            assertFalse("MMS subject OTP leaked", xmlText.contains("918273"))
            assertFalse("MMS text OTP leaked", xmlText.contains("665544"))

            val capturingStore = CapturingStreamingRestoreStore()
            val report =
                SmsBackupRestoreXmlImporter(stagingDirectory = tempFolder.newFolder("staging-rt"))
                    .importStream(
                        inputStream = ByteArrayInputStream(xmlOut.toByteArray()),
                        restoreStore = capturingStore,
                    )

            assertEquals(1, report.importedSms)
            assertEquals(2, report.importedMms)
            assertEquals(4, report.attachmentsRestored)
            assertEquals(0, report.missingAttachments)
            assertEquals(0, report.skippedMalformed)

            val expectedDigests =
                mapOf(
                    "photo.jpg" to PartPayloadHasher.sha256Hex(jpegBytes),
                    "clip.mp4" to PartPayloadHasher.sha256Hex(mp4Bytes),
                    "contact.vcf" to PartPayloadHasher.sha256Hex(vcardBytes),
                    "vault_pic.png" to PartPayloadHasher.sha256Hex(vaultImgBytes),
                )
            assertEquals(expectedDigests, capturingStore.restoredSha256ByFileName)
        }

    @Test
    fun largeBinaryStream_streamsIncrementallyWithOddReadsAndExactSha256() =
        runTest {
            val totalBytes = 2 * 1024 * 1024 + 13_579 // >2 MiB, non-multiple of 3
            val expectedSha = computeSyntheticSha256(totalBytes)
            val bytesWrittenMidpoint = AtomicLong(0L)
            val bytesWrittenTotal = AtomicLong(0L)
            val xmlFile = tempFolder.newFile("large-mms-export.xml")

            val countingFileOut =
                object : OutputStream() {
                    private val delegate = xmlFile.outputStream()

                    override fun write(b: Int) {
                        delegate.write(b)
                        bytesWrittenTotal.incrementAndGet()
                    }

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        delegate.write(b, off, len)
                        bytesWrittenTotal.addAndGet(len.toLong())
                    }

                    override fun flush() = delegate.flush()

                    override fun close() = delegate.close()
                }

            val mms =
                sampleMms(
                    id = "large-mms-1",
                    parts =
                        listOf(
                            MmsPartBackupSource(
                                seq = 0,
                                contentType = "video/mp4",
                                fileName = "big_video.mp4",
                                openBinaryStream = {
                                    SyntheticChunkedInputStream(
                                        totalBytes = totalBytes,
                                        maxReadChunk = 1_337,
                                        onProgress = { readSoFar ->
                                            if (readSoFar >= totalBytes / 2 && bytesWrittenMidpoint.get() == 0L) {
                                                bytesWrittenMidpoint.set(bytesWrittenTotal.get())
                                            }
                                        },
                                    )
                                },
                            ),
                        ),
                )

            val result =
                countingFileOut.use { out ->
                    PlaintextMessageExporter().exportStream(
                        dataSource = simpleDataSource(mms = listOf(mms)),
                        format = PlaintextExportFormat.XML,
                        outputStream = out,
                        includeMmsMedia = true,
                    )
                }

            assertEquals(1, result.exportedCount)
            assertEquals(1, result.exportedMediaCount)
            assertEquals(0, result.omittedMediaCount)
            assertTrue("Expected incremental flush mid-stream", bytesWrittenMidpoint.get() > 0L)
            assertTrue("Expected total > midpoint", bytesWrittenTotal.get() > bytesWrittenMidpoint.get())

            val capturingStore = CapturingStreamingRestoreStore()
            val report =
                xmlFile.inputStream().use { input ->
                    SmsBackupRestoreXmlImporter(
                        stagingDirectory = tempFolder.newFolder("staging-large"),
                        spillThresholdBytes = 64 * 1024,
                    ).importStream(inputStream = input, restoreStore = capturingStore)
                }
            assertEquals(1, report.importedMms)
            assertEquals(1, report.attachmentsRestored)
            assertEquals(expectedSha, capturingStore.restoredSha256ByFileName["big_video.mp4"])
        }

    @Test
    fun midStreamCancellation_stopsPromptlyAndClosesOpenedInputStream() {
        val closed = AtomicBoolean(false)
        val totalReadBytes = AtomicLong(0L)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val mms =
            sampleMms(
                id = "cancel-mms",
                parts =
                    listOf(
                        MmsPartBackupSource(
                            seq = 0,
                            contentType = "video/mp4",
                            fileName = "huge.mp4",
                            openBinaryStream = {
                                object : InputStream() {
                                    override fun read(): Int = 0x5A

                                    override fun read(
                                        b: ByteArray,
                                        off: Int,
                                        len: Int,
                                    ): Int {
                                        val readNow = minOf(len, 16 * 1024)
                                        val soFar = totalReadBytes.addAndGet(readNow.toLong())
                                        if (soFar >= 200 * 1024L) {
                                            scope.cancel("User cancelled large video export")
                                        }
                                        return readNow
                                    }

                                    override fun close() {
                                        closed.set(true)
                                    }
                                }
                            },
                        ),
                    ),
            )

        try {
            runBlocking(scope.coroutineContext) {
                PlaintextMessageExporter().exportStream(
                    dataSource = simpleDataSource(mms = listOf(mms)),
                    format = PlaintextExportFormat.XML,
                    outputStream = ByteArrayOutputStream(),
                    includeMmsMedia = true,
                )
            }
            fail("Expected CancellationException mid-stream")
        } catch (_: CancellationException) {
            assertTrue("Opened binary InputStream must be closed on cancel", closed.get())
            assertTrue("Expected prompt stop, read=${totalReadBytes.get()}", totalReadBytes.get() < 512 * 1024L)
        }
    }

    @Test
    fun includeMmsMediaFalse_emitsNoDataAttributesAndNeverOpensBinaryStreams() =
        runTest {
            val streamOpens = AtomicInteger(0)
            val mms =
                sampleMms(
                    id = "opt-out-mms",
                    parts =
                        listOf(
                            MmsPartBackupSource(seq = 0, contentType = "text/plain", inlineText = "Caption text"),
                            MmsPartBackupSource(
                                seq = 1,
                                contentType = "image/jpeg",
                                fileName = "skipped.jpg",
                                openBinaryStream = {
                                    streamOpens.incrementAndGet()
                                    ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
                                },
                            ),
                        ),
                )
            val out = ByteArrayOutputStream()
            val result =
                PlaintextMessageExporter().exportStream(
                    dataSource = simpleDataSource(mms = listOf(mms)),
                    format = PlaintextExportFormat.XML,
                    outputStream = out,
                    includeMmsMedia = false,
                )

            assertEquals(1, result.exportedCount)
            assertEquals(0, result.exportedMediaCount)
            assertEquals(0, result.omittedMediaCount)
            assertEquals(0, streamOpens.get())
            val xml = out.toString(StandardCharsets.UTF_8.name())
            assertTrue(xml.contains("Caption text"))
            assertFalse("No base64 data attribute may be emitted", xml.contains("data=\""))
        }

    @Test
    fun vaultAuthorizationGating_neverOpensVaultBinaryStreamWhenUnauthorizedOrRevoked() =
        runTest {
            val vaultStreamOpens = AtomicInteger(0)
            val vaultMms =
                sampleVaultMms(
                    id = "vault-gated-1",
                    parts =
                        listOf(
                            VaultTrashMmsPartBackupSource(
                                seqOrder = 0,
                                seq = 0,
                                contentType = "image/jpeg",
                                name = "secret.jpg",
                                openBinaryStream = {
                                    vaultStreamOpens.incrementAndGet()
                                    ByteArrayInputStream(byteArrayOf(9, 8, 7, 6))
                                },
                            ),
                        ),
                )
            val dataSource = simpleDataSource(sms = listOf(sampleSms("Public hi")), vaultMms = listOf(vaultMms))

            // 1. Unauthorized predicate
            val unauthOut = ByteArrayOutputStream()
            val unauthResult =
                PlaintextMessageExporter().exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    outputStream = unauthOut,
                    includeVaultAndTrash = true,
                    isRealVaultExportAuthorized = { false },
                    includeMmsMedia = true,
                )
            assertEquals(1, unauthResult.exportedCount)
            assertEquals(0, unauthResult.exportedMediaCount)
            assertFalse(unauthResult.includedVaultAndTrash)
            assertEquals(0, vaultStreamOpens.get())

            // 2. Revoked mid-export right before binary part stream open
            val authChecks = AtomicInteger(0)
            val revokedOut = ByteArrayOutputStream()
            PlaintextMessageExporter().exportStream(
                dataSource = dataSource,
                format = PlaintextExportFormat.XML,
                outputStream = revokedOut,
                includeVaultAndTrash = true,
                isRealVaultExportAuthorized = { authChecks.incrementAndGet() <= 3 },
                includeMmsMedia = true,
            )
            assertEquals(0, vaultStreamOpens.get())
        }

    @Test
    fun unreadableAndFailingStreams_keepValidXmlAndSurfaceViewModelWarning() =
        runTest {
            val goodBytes = deterministicBytes(512, seed = 77)
            val dataSource = simpleDataSource(mms = listOf(buildResilienceTestMms(goodBytes)))
            val xmlOut = ByteArrayOutputStream()
            val result =
                PlaintextMessageExporter().exportStream(
                    dataSource = dataSource,
                    format = PlaintextExportFormat.XML,
                    outputStream = xmlOut,
                    includeMmsMedia = true,
                )

            assertEquals(1, result.exportedCount)
            assertEquals(1, result.exportedMediaCount)
            assertEquals(3, result.omittedMediaCount)

            val capturingStore = CapturingStreamingRestoreStore()
            val report =
                SmsBackupRestoreXmlImporter(stagingDirectory = tempFolder.newFolder("staging-resilience"))
                    .importStream(inputStream = ByteArrayInputStream(xmlOut.toByteArray()), restoreStore = capturingStore)
            assertEquals(1, report.importedMms)
            assertEquals(0, report.skippedMalformed)
            assertEquals(PartPayloadHasher.sha256Hex(goodBytes), capturingStore.restoredSha256ByFileName["good.jpg"])

            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val vm = createViewModel(tempFolder, dataSource, dispatcher)
                advanceUntilIdle()
                vm.onPlaintextExportAuthenticated(financeVerified = true)
                vm.onExportPlaintextToStream(
                    format = PlaintextExportFormat.XML,
                    includeVaultAndTrash = false,
                    openOutputStream = { ByteArrayOutputStream() },
                    includeMmsMedia = true,
                )
                advanceUntilIdle()
                assertEquals(BackupStatusKind.WARNING, vm.uiState.value.statusKind)
                val status =
                    vm.uiState.value.statusMessage
                        .orEmpty()
                assertTrue("Expected exported media count in status: $status", status.contains("1 media attachment"))
                assertTrue("Expected omitted warning in status: $status", status.contains("3 unreadable attachments omitted"))
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun postEmitReadAndDestinationWriteFailures_propagateAndCloseInputStreamWithoutSealingTruncatedXml() =
        runTest {
            val readClosed = AtomicBoolean(false)
            val midFailMms =
                singleBinaryPartMms(
                    id = "mid-chunk-fail-mms",
                    contentType = "video/mp4",
                    fileName = "truncated.mp4",
                ) {
                    FailingAfterThresholdInputStream(
                        failAfterBytes = XmlMmsPartStreamWriter.CHUNK_SIZE_BYTES + 1_024,
                        closedFlag = readClosed,
                        failureMessage = "Storage read failed mid-stream",
                    )
                }
            val partialOut = ByteArrayOutputStream()
            try {
                PlaintextMessageExporter().exportStream(
                    dataSource = simpleDataSource(mms = listOf(midFailMms)),
                    format = PlaintextExportFormat.XML,
                    outputStream = partialOut,
                    includeMmsMedia = true,
                )
                fail("Expected IOException when multi-chunk MMS read fails after emitting first chunk")
            } catch (e: IOException) {
                assertTrue("Expected root read failure message, got: ${e.message}", e.message.orEmpty().contains("mid-stream"))
                assertTrue("Opened binary InputStream must be closed on post-emit read failure", readClosed.get())
                val partialXml = partialOut.toString(StandardCharsets.UTF_8.name())
                assertTrue("Expected <part> data attribute to have started emitting", partialXml.contains("data=\""))
                assertFalse("Truncated <part> must not be sealed with closing tag", partialXml.contains("\" />\n"))
                assertFalse("Aborted export must not emit closing </smses> root tag", partialXml.contains("</smses>"))
            }

            val writeClosed = AtomicBoolean(false)
            val payload = deterministicBytes(XmlMmsPartStreamWriter.CHUNK_SIZE_BYTES * 2, seed = 91)
            val writeFailMms =
                singleBinaryPartMms(id = "dest-write-fail-mms", contentType = "image/jpeg", fileName = "large.jpg") {
                    object : ByteArrayInputStream(payload) {
                        override fun close() {
                            writeClosed.set(true)
                            super.close()
                        }
                    }
                }
            try {
                PlaintextMessageExporter().exportStream(
                    dataSource = simpleDataSource(mms = listOf(writeFailMms)),
                    format = PlaintextExportFormat.XML,
                    outputStream = FailingAfterBytesOutputStream(failAfterBytes = 1024),
                    includeMmsMedia = true,
                )
                fail("Expected IOException when destination OutputStream fails during binary part write")
            } catch (e: IOException) {
                assertTrue("Expected destination write failure message, got: ${e.message}", e.message.orEmpty().contains("Disk full"))
                assertTrue("Opened binary InputStream must be closed on destination write failure", writeClosed.get())
            }
        }

    @Test
    fun preEmitInitialReadFailureWithBrokenClose_stillRecordsOmissionCleanly() =
        runTest {
            val closeAttempted = AtomicBoolean(false)
            val goodBytes = deterministicBytes(256, seed = 33)
            val mms =
                sampleMms(
                    id = "broken-close-mms",
                    parts =
                        listOf(
                            MmsPartBackupSource(
                                seq = 0,
                                contentType = "image/png",
                                fileName = "broken_close.png",
                                openBinaryStream = {
                                    object : InputStream() {
                                        override fun read(): Int = throw IOException("Initial read failure")

                                        override fun read(
                                            b: ByteArray,
                                            off: Int,
                                            len: Int,
                                        ): Int = throw IOException("Initial read failure")

                                        override fun close() {
                                            closeAttempted.set(true)
                                            throw IOException("Close also failed")
                                        }
                                    }
                                },
                            ),
                            MmsPartBackupSource(
                                seq = 1,
                                contentType = "image/jpeg",
                                fileName = "healthy.jpg",
                                openBinaryStream = { ByteArrayInputStream(goodBytes) },
                            ),
                        ),
                )
            val xmlOut = ByteArrayOutputStream()
            val result =
                PlaintextMessageExporter().exportStream(
                    dataSource = simpleDataSource(mms = listOf(mms)),
                    format = PlaintextExportFormat.XML,
                    outputStream = xmlOut,
                    includeMmsMedia = true,
                )

            assertTrue("Input stream close must be attempted after pre-emit read failure", closeAttempted.get())
            assertEquals(1, result.exportedCount)
            assertEquals(1, result.exportedMediaCount)
            assertEquals(1, result.omittedMediaCount)

            val capturingStore = CapturingStreamingRestoreStore()
            val report =
                SmsBackupRestoreXmlImporter(stagingDirectory = tempFolder.newFolder("staging-broken-close"))
                    .importStream(inputStream = ByteArrayInputStream(xmlOut.toByteArray()), restoreStore = capturingStore)
            assertEquals(1, report.importedMms)
            assertEquals(0, report.skippedMalformed)
            assertEquals(PartPayloadHasher.sha256Hex(goodBytes), capturingStore.restoredSha256ByFileName["healthy.jpg"])
        }

    @Test
    fun viewModelSurfacesErrorState_whenXmlMmsExportFailsMidStreamOrOnOutputWrite() =
        runTest {
            val midStreamDataSource =
                simpleDataSource(
                    mms =
                        listOf(
                            singleBinaryPartMms(id = "vm-mid-fail", contentType = "video/mp4", fileName = "clip.mp4") {
                                FailingAfterThresholdInputStream(
                                    failAfterBytes = XmlMmsPartStreamWriter.CHUNK_SIZE_BYTES + 512,
                                    closedFlag = AtomicBoolean(false),
                                    failureMessage = "Mid-stream read aborted",
                                )
                            },
                        ),
                )
            val writeFailDataSource =
                simpleDataSource(
                    mms =
                        listOf(
                            singleBinaryPartMms(id = "vm-write-fail", contentType = "image/jpeg", fileName = "photo.jpg") {
                                ByteArrayInputStream(deterministicBytes(XmlMmsPartStreamWriter.CHUNK_SIZE_BYTES, seed = 5))
                            },
                        ),
                )
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                for ((dataSource, openOut) in listOf<Pair<StreamingBackupDataSource, () -> OutputStream>>(
                    midStreamDataSource to { ByteArrayOutputStream() },
                    writeFailDataSource to { FailingAfterBytesOutputStream(failAfterBytes = 1024) },
                )) {
                    val vm = createViewModel(tempFolder, dataSource, dispatcher)
                    advanceUntilIdle()
                    vm.onPlaintextExportAuthenticated(financeVerified = true)
                    vm.onExportPlaintextToStream(
                        format = PlaintextExportFormat.XML,
                        includeVaultAndTrash = false,
                        openOutputStream = openOut,
                        includeMmsMedia = true,
                    )
                    advanceUntilIdle()
                    assertEquals(BackupStatusKind.ERROR, vm.uiState.value.statusKind)
                    assertFalse(vm.uiState.value.isExportingPlaintext)
                    assertEquals(BackupRetryOperation.PlaintextExport, vm.uiState.value.failedOperation)
                    assertTrue(
                        vm.uiState.value.statusMessage
                            .orEmpty()
                            .isNotBlank(),
                    )
                }
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun nonXmlFormats_remainUnchangedAndNeverOpenMmsBinaryStreams() =
        runTest {
            val binaryOpens = AtomicInteger(0)
            val dataSource =
                simpleDataSource(
                    sms = listOf(sampleSms("Hello world")),
                    mms =
                        listOf(
                            sampleMms(
                                id = "mms-ignored-non-xml",
                                parts =
                                    listOf(
                                        MmsPartBackupSource(
                                            seq = 0,
                                            contentType = "image/jpeg",
                                            fileName = "pic.jpg",
                                            openBinaryStream = {
                                                binaryOpens.incrementAndGet()
                                                ByteArrayInputStream(byteArrayOf(1, 2, 3))
                                            },
                                        ),
                                    ),
                            ),
                        ),
                )
            val nonXmlFormats = PlaintextExportFormat.entries.filter { it != PlaintextExportFormat.XML }
            for (format in nonXmlFormats) {
                val out = ByteArrayOutputStream()
                val res =
                    PlaintextMessageExporter().exportStream(
                        dataSource = dataSource,
                        format = format,
                        outputStream = out,
                        includeMmsMedia = true,
                    )
                assertEquals("Unexpected count for $format", 1, res.exportedCount)
                assertEquals(0, res.exportedMediaCount)
                assertEquals(0, res.omittedMediaCount)
            }
            assertEquals(0, binaryOpens.get())
        }
}

private fun buildResilienceTestMms(goodBytes: ByteArray): MmsMessageBackupSource =
    sampleMms(
        id = "resilience-mms",
        parts =
            listOf(
                MmsPartBackupSource(seq = 0, contentType = "image/jpeg", fileName = "missing.jpg", openBinaryStream = null),
                MmsPartBackupSource(
                    seq = 1,
                    contentType = "image/jpeg",
                    fileName = "open_fail.jpg",
                    openBinaryStream = { throw IOException("File deleted") },
                ),
                MmsPartBackupSource(
                    seq = 2,
                    contentType = "image/png",
                    fileName = "mid_fail.png",
                    openBinaryStream = {
                        var delivered = false
                        object : InputStream() {
                            override fun read(): Int = throw IOException("Disk error")

                            override fun read(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Int {
                                if (!delivered) {
                                    delivered = true
                                    b[off] = 1
                                    b[off + 1] = 2
                                    b[off + 2] = 3
                                    return 3
                                }
                                throw IOException("Mid-stream I/O error")
                            }
                        }
                    },
                ),
                MmsPartBackupSource(
                    seq = 3,
                    contentType = "image/jpeg",
                    fileName = "good.jpg",
                    openBinaryStream = { ByteArrayInputStream(goodBytes) },
                ),
            ),
    )

private fun createViewModel(
    tempFolder: TemporaryFolder,
    dataSource: StreamingBackupDataSource,
    dispatcher: CoroutineDispatcher,
): BackupSettingsViewModel {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val safDir = tempFolder.newFolder("saf-n744-${System.nanoTime()}")
    val logger = PrivacySafeLogger()
    val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger)
    val repo =
        object : FakeBackupConfigRepository() {
            override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
        }
    val orchestrator =
        BackupOrchestrator(
            configRepository = repo,
            safStorage = safStorage,
            driveSyncClient = NoOpDriveSyncClient,
            logger = logger,
            argon2Config =
                Argon2idConfig(
                    memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                    iterations = Argon2idConfig.MIN_ITERATIONS,
                    parallelism = 1,
                ),
        )
    val dispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
        }
    return BackupSettingsViewModel(
        configRepository = repo,
        orchestrator = orchestrator,
        restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
        dispatcherProvider = dispatcherProvider,
        options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
        safStorage = safStorage,
        resources = context.resources,
    )
}

private class FailingAfterThresholdInputStream(
    private val failAfterBytes: Int,
    private val closedFlag: AtomicBoolean,
    private val failureMessage: String,
) : InputStream() {
    private var bytesDelivered = 0

    override fun read(): Int {
        if (bytesDelivered >= failAfterBytes) {
            throw IOException(failureMessage)
        }
        bytesDelivered++
        return 0x42
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (bytesDelivered >= failAfterBytes) {
            throw IOException(failureMessage)
        }
        val toRead = minOf(len, failAfterBytes - bytesDelivered)
        for (i in 0 until toRead) {
            b[off + i] = ((bytesDelivered + i) and 0xFF).toByte()
        }
        bytesDelivered += toRead
        return toRead
    }

    override fun close() {
        closedFlag.set(true)
    }
}

private class FailingAfterBytesOutputStream(
    private val failAfterBytes: Int,
) : OutputStream() {
    private var written = 0

    override fun write(b: Int) {
        if (written >= failAfterBytes) {
            throw IOException("Disk full while writing XML")
        }
        written++
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        if (written + len > failAfterBytes) {
            throw IOException("Disk full while writing XML")
        }
        written += len
    }
}

private class CapturingStreamingRestoreStore(
    private val delegate: InMemorySmsRestoreStore = InMemorySmsRestoreStore(),
) : SmsRestoreStore by delegate {
    val restoredSha256ByFileName = LinkedHashMap<String, String>()

    override fun supportsStreamingMmsPersistence(): Boolean = true

    override suspend fun insertRestoredMms(
        record: MmsMessageRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
        plaintextAttachmentSource: PlaintextAttachmentSource?,
    ): MmsRestoreRecordResult {
        var restored = 0
        for (part in record.parts) {
            val sha = part.blobSha256 ?: continue
            val source = plaintextAttachmentSource ?: continue
            val actualSha = source.openAttachmentInputStream(sha).use { PartPayloadHasher.hashStream(it).sha256Hex }
            restoredSha256ByFileName[part.fileName] = actualSha
            restored++
        }
        return MmsRestoreRecordResult(inserted = true, attachmentsRestored = restored)
    }
}

private class SyntheticChunkedInputStream(
    private val totalBytes: Int,
    private val maxReadChunk: Int,
    private val onProgress: (Int) -> Unit,
) : InputStream() {
    private var offset = 0

    override fun read(): Int {
        if (offset >= totalBytes) return -1
        val value = ((offset * 31 + 17) and 0xFF)
        offset++
        onProgress(offset)
        return value
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (offset >= totalBytes) return -1
        val toRead = minOf(len, maxReadChunk, totalBytes - offset)
        for (i in 0 until toRead) {
            b[off + i] = (((offset + i) * 31 + 17) and 0xFF).toByte()
        }
        offset += toRead
        onProgress(offset)
        return toRead
    }
}

private fun deterministicBytes(
    size: Int,
    seed: Int,
): ByteArray = ByteArray(size) { idx -> ((idx * 37 + seed) and 0xFF).toByte() }

private fun computeSyntheticSha256(totalBytes: Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val chunk = ByteArray(8192)
    var offset = 0
    while (offset < totalBytes) {
        val len = minOf(chunk.size, totalBytes - offset)
        for (i in 0 until len) {
            chunk[i] = (((offset + i) * 31 + 17) and 0xFF).toByte()
        }
        digest.update(chunk, 0, len)
        offset += len
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun sampleSms(body: String): SmsMessageRecord =
    SmsMessageRecord(
        providerMessageId = 1L,
        address = "+14155550101",
        timestampEpochMs = 1_766_000_001_000L,
        body = body,
        isIncoming = true,
    )

private fun sampleMms(
    id: String,
    parts: List<MmsPartBackupSource>,
    subject: String? = null,
): MmsMessageBackupSource =
    MmsMessageBackupSource(
        timestampEpochMs = 1_766_000_010_000L,
        messageBox = 1,
        messageId = id,
        subject = subject,
        addresses = listOf(MmsAddressRecord(type = 137, address = "+14155550102")),
        parts = parts,
    )

private fun singleBinaryPartMms(
    id: String,
    contentType: String,
    fileName: String,
    openBinaryStream: () -> InputStream,
): MmsMessageBackupSource =
    sampleMms(
        id = id,
        parts =
            listOf(
                MmsPartBackupSource(
                    seq = 0,
                    contentType = contentType,
                    fileName = fileName,
                    openBinaryStream = openBinaryStream,
                ),
            ),
    )

private fun sampleVaultMms(
    id: String,
    parts: List<VaultTrashMmsPartBackupSource>,
): VaultTrashMmsBackupSource =
    VaultTrashMmsBackupSource(
        originalMessageMetaId = 99L,
        threadId = 42L,
        address = "+14155550199",
        storageState = "VAULT",
        timestampMillis = 1_766_000_020_000L,
        createdAtMillis = 1_766_000_020_000L,
        updatedAtMillis = 1_766_000_020_000L,
        simSlot = 1,
        pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = 1_766_000_020L, messageIdHeader = id, subject = "Vault Media"),
        addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = "+14155550199", addrType = 137)),
        parts = parts,
    )

private fun simpleDataSource(
    sms: List<SmsMessageRecord> = emptyList(),
    mms: List<MmsMessageBackupSource> = emptyList(),
    vaultMms: List<VaultTrashMmsBackupSource> = emptyList(),
): StreamingBackupDataSource =
    object : StreamingBackupDataSource {
        override val createdAtEpochMs: Long = 1_766_000_000_000L

        override fun smsMessages(): Flow<SmsMessageRecord> = sms.asFlow()

        override fun mmsMessages(): Flow<MmsMessageBackupSource> = mms.asFlow()

        override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = vaultMms.asFlow()
    }

private fun buildRoundTripDataSource(
    jpegBytes: ByteArray,
    mp4Bytes: ByteArray,
    vcardBytes: ByteArray,
    vaultImgBytes: ByteArray,
): StreamingBackupDataSource =
    simpleDataSource(
        sms = listOf(sampleSms("Your login OTP is 482910")),
        mms =
            listOf(
                sampleMms(
                    id = "rt-mms-1",
                    subject = "Trip OTP 918273",
                    parts =
                        listOf(
                            MmsPartBackupSource(seq = 0, contentType = "application/smil", inlineText = "<smil/>"),
                            MmsPartBackupSource(seq = 1, contentType = "text/plain", fileName = "msg.txt", inlineText = "Code 665544"),
                            MmsPartBackupSource(
                                seq = 2,
                                contentType = "image/jpeg",
                                fileName = "photo.jpg",
                                openBinaryStream = { ByteArrayInputStream(jpegBytes) },
                            ),
                            MmsPartBackupSource(
                                seq = 3,
                                contentType = "video/mp4",
                                fileName = "clip.mp4",
                                openBinaryStream = { ByteArrayInputStream(mp4Bytes) },
                            ),
                            MmsPartBackupSource(
                                seq = 4,
                                contentType = "text/x-vcard",
                                fileName = "contact.vcf",
                                openBinaryStream = { ByteArrayInputStream(vcardBytes) },
                            ),
                        ),
                ),
            ),
        vaultMms =
            listOf(
                sampleVaultMms(
                    id = "rt-vault-mms-1",
                    parts =
                        listOf(
                            VaultTrashMmsPartBackupSource(
                                seqOrder = 0,
                                seq = 0,
                                contentType = "image/png",
                                name = null,
                                contentLocation = "vault_pic.png",
                                openBinaryStream = { ByteArrayInputStream(vaultImgBytes) },
                            ),
                        ),
                ),
            ),
    )
