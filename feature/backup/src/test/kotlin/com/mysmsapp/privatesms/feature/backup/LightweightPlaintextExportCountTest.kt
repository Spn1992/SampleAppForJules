package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.CoroutineDispatcher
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
import org.junit.Assert.assertEquals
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
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LightweightPlaintextExportCountTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: SeededTelephonyContentProvider
    private lateinit var mmsProvider: SeededTelephonyContentProvider
    private val viewModelStore = ViewModelStore()

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider = SeededTelephonyContentProvider()
        mmsProvider = SeededTelephonyContentProvider()
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun lightweightCount_matchesStreamingFallbackAcrossFormatsVaultTrashAndDateRanges() =
        runBlocking {
            val t1 = 1_700_000_000_000L
            val t2 = 1_710_000_000_000L
            val t3 = 1_720_000_000_000L
            val t4 = 1_730_000_000_000L
            seedParityDataset(t1, t2, t3, t4)

            val deviceDataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = CountingTelephonyProviderGateway(mmsProvider.mmsRows),
                    attachmentCrypto = null,
                    createdAtEpochMs = t4,
                )
            val streamingOnlyWrapper = StreamingOnlyFallbackDataSource(deviceDataSource)
            val exporter = PlaintextMessageExporter()
            val ranges = listOf(null to null, t2 to t3, t3 to t2, t4 + 1_000L to t4 + 5_000L)

            for (format in PlaintextExportFormat.entries) {
                for (includeVault in listOf(false, true)) {
                    for ((startMs, endMs) in ranges) {
                        val lightweightCount =
                            exporter.countMatchingMessages(
                                dataSource = deviceDataSource,
                                format = format,
                                includeVaultAndTrash = includeVault,
                                startEpochMs = startMs,
                                endEpochMs = endMs,
                            )
                        val streamingCount =
                            exporter.countMatchingMessages(
                                dataSource = streamingOnlyWrapper,
                                format = format,
                                includeVaultAndTrash = includeVault,
                                startEpochMs = startMs,
                                endEpochMs = endMs,
                            )
                        assertEquals(
                            "Mismatch for format=$format includeVault=$includeVault range=[$startMs,$endMs]",
                            streamingCount,
                            lightweightCount,
                        )
                    }
                }
            }
        }

    private suspend fun seedParityDataset(
        t1: Long,
        t2: Long,
        t3: Long,
        t4: Long,
    ) {
        smsProvider.smsRows.addAll(
            listOf(
                SeededSmsRow(1L, 10L, "+15550001", t1, 0L, "msg1"),
                SeededSmsRow(2L, 10L, "+15550001", 0L, t2, "msg2-fallback"),
                SeededSmsRow(3L, 20L, "+15550002", t3, t3, "msg3"),
                SeededSmsRow(4L, 20L, "+15550002", t4, t4, "msg4"),
            ),
        )
        mmsProvider.mmsRows.addAll(
            listOf(
                SeededMmsRow(101L, 10L, t1 / 1000L, "mms-sec-1"),
                SeededMmsRow(102L, 20L, t2, "mms-ms-legacy-2"),
                SeededMmsRow(103L, 20L, t4 / 1000L, "mms-sec-3"),
            ),
        )
        seedVaultOrTrashSms(t1, MessageStorageState.VAULT_OWNED, 501L)
        seedVaultOrTrashSms(t3, MessageStorageState.TRASH_OWNED, 502L)
        database.vaultTrashDao().insertMessageMeta(sampleMessageMeta(MessageProtocol.SMS, MessageStorageState.VAULT_OWNED, t2))
        seedVaultOrTrashMms(t2, t1 / 1000L, MessageStorageState.VAULT_OWNED, 601L)
        seedVaultOrTrashMms(0L, t3 / 1000L, MessageStorageState.TRASH_OWNED, 602L)
        database.vaultTrashDao().insertMessageMeta(sampleMessageMeta(MessageProtocol.MMS, MessageStorageState.VAULT_OWNED, t2))
    }

    @Test
    fun lightweightCount_avoidsClassificationAuditBodyProjectionAndMmsAddrPartStreams() =
        runBlocking {
            val nowMs = 1_720_000_000_000L
            smsProvider.smsRows.add(
                SeededSmsRow(id = 1L, threadId = 10L, address = "+15550001", dateMs = nowMs, dateSentMs = nowMs, body = "secret body"),
            )
            mmsProvider.mmsRows.add(
                SeededMmsRow(id = 101L, threadId = 10L, dateRaw = nowMs / 1000L, sub = "secret subject"),
            )

            val auditCalls = AtomicInteger(0)
            val spiedAuditDao = spyk(database.classificationAuditDao())
            val spiedDb = spyk(database)
            every { spiedDb.classificationAuditDao() } answers {
                auditCalls.incrementAndGet()
                spiedAuditDao
            }

            val mmsGateway = CountingTelephonyProviderGateway(mmsProvider.mmsRows)
            val deviceDataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = spiedDb,
                    providerGateway = mmsGateway,
                    attachmentCrypto = null,
                    createdAtEpochMs = nowMs,
                )

            val countXml =
                PlaintextMessageExporter().countMatchingMessages(
                    dataSource = deviceDataSource,
                    format = PlaintextExportFormat.XML,
                    includeVaultAndTrash = true,
                )
            assertEquals(2, countXml)
            assertEquals("Lightweight count must never touch classificationAuditDao", 0, auditCalls.get())
            assertEquals("Lightweight count must never open full MMS stream", 0, mmsGateway.streamOpens.get())
            assertTrue(
                "SMS count query must never request BODY column",
                smsProvider.recordedProjections.none { proj -> proj?.contains(Telephony.Sms.BODY) == true },
            )
            assertTrue(
                "MMS count query must never query addr/part URIs",
                mmsProvider.recordedUris.none { uri -> uri.toString().contains("/addr") || uri.toString().contains("/part") },
            )
        }

    @Test
    fun viewModel_confirmReusesValidatedPreviewCountAndInvalidatesOnCriteriaOrDialogChange() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val sourceOpens = AtomicInteger(0)
                val dataSource =
                    object : StreamingBackupDataSource {
                        override val createdAtEpochMs: Long = 1_766_000_000_000L

                        override fun smsMessages(): Flow<SmsMessageRecord> =
                            listOf(
                                SmsMessageRecord(
                                    providerMessageId = 1L,
                                    address = "+15550001",
                                    body = "Hello",
                                    timestampEpochMs = 1_700_000_000_000L,
                                    isIncoming = true,
                                    simSlot = 1,
                                    category = "PERSONAL",
                                    smsType = 1,
                                ),
                            ).asFlow()
                    }
                val viewModel = createViewModel(dataSource, sourceOpens, dispatcher)
                advanceUntilIdle()
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)

                val allMessages = ExportDateRangeFilter.allMessages()
                viewModel.onUpdatePlaintextExportPreview(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = allMessages,
                )
                advanceUntilIdle()
                assertEquals(1, viewModel.uiState.value.plaintextExportPreviewCount)
                assertEquals(1, sourceOpens.get())

                // Confirming with identical criteria reuses cached preview count without opening another data source
                val pickerLaunched = AtomicBoolean(false)
                viewModel.onConfirmPlaintextExportWithPrecheck(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = allMessages,
                    onReadyToLaunchPicker = { pickerLaunched.set(true) },
                )
                advanceUntilIdle()
                assertTrue("Picker must launch using cached preview count", pickerLaunched.get())
                assertEquals("Confirm must reuse validated preview count", 1, sourceOpens.get())

                // Different criteria must miss cache and re-count
                val differentRange = ExportDateRangeFilter.custom(1_690_000_000_000L, 1_710_000_000_000L)
                pickerLaunched.set(false)
                viewModel.onConfirmPlaintextExportWithPrecheck(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = differentRange,
                    onReadyToLaunchPicker = { pickerLaunched.set(true) },
                )
                advanceUntilIdle()
                assertTrue(pickerLaunched.get())
                assertEquals("Changed date range must trigger a fresh precheck", 2, sourceOpens.get())

                // Dismissing dialog invalidates cache
                viewModel.onOpenPlaintextExportDialog(false)
                advanceUntilIdle()
                viewModel.onPlaintextExportAuthenticated(financeVerified = true)
                pickerLaunched.set(false)
                viewModel.onConfirmPlaintextExportWithPrecheck(
                    format = PlaintextExportFormat.TXT,
                    includeVaultAndTrash = false,
                    dateRange = allMessages,
                    onReadyToLaunchPicker = { pickerLaunched.set(true) },
                )
                advanceUntilIdle()
                assertTrue(pickerLaunched.get())
                assertEquals("Dismissed dialog must invalidate preview cache", 3, sourceOpens.get())
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun benchmark_lightweightCountVsStreamingOnSeededDataset() =
        runBlocking {
            val baseMs = 1_700_000_000_000L
            seedBenchmarkDataset(baseMs)

            val deviceDataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = CountingTelephonyProviderGateway(mmsProvider.mmsRows),
                    attachmentCrypto = null,
                    createdAtEpochMs = baseMs + 100_000_000L,
                )
            val streamingFallback = StreamingOnlyFallbackDataSource(deviceDataSource)
            val exporter = PlaintextMessageExporter()

            val streamingStartNs = System.nanoTime()
            val streamingCount = exporter.countMatchingMessages(streamingFallback, PlaintextExportFormat.XML, true)
            val streamingElapsedMs = (System.nanoTime() - streamingStartNs) / 1_000_000.0

            val lightweightStartNs = System.nanoTime()
            val lightweightCount = exporter.countMatchingMessages(deviceDataSource, PlaintextExportFormat.XML, true)
            val lightweightElapsedMs = (System.nanoTime() - lightweightStartNs) / 1_000_000.0

            println(
                "BENCHMARK[PlaintextExportCount] rows=1900 " +
                    "streamingMs=${"%.2f".format(streamingElapsedMs)} " +
                    "lightweightMs=${"%.2f".format(lightweightElapsedMs)}",
            )
            assertEquals(1_900, streamingCount)
            assertEquals(streamingCount, lightweightCount)
        }

    private suspend fun seedBenchmarkDataset(baseMs: Long) {
        for (i in 1..1_500) {
            smsProvider.smsRows.add(
                SeededSmsRow(i.toLong(), (i % 50 + 1).toLong(), "+1555000${i % 50}", baseMs + i * 60_000L, baseMs + i * 60_000L, "SMS #$i"),
            )
        }
        for (i in 1..250) {
            mmsProvider.mmsRows.add(SeededMmsRow(10_000L + i, (i % 25 + 1).toLong(), (baseMs + i * 120_000L) / 1000L, "MMS #$i"))
        }
        for (i in 1..150) {
            seedVaultOrTrashSms(baseMs + i * 60_000L, MessageStorageState.VAULT_OWNED, 20_000L + i)
        }
    }

    private fun sampleMessageMeta(
        protocol: MessageProtocol,
        storageState: MessageStorageState,
        timestampMs: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 99L,
            address = "+15559999",
            protocol = protocol,
            providerMessageId = null,
            storageState = storageState,
            timestampMillis = timestampMs,
            isRead = true,
            displayTitle = "Vault Sender",
            previewSummary = "archived",
            createdAtMillis = timestampMs,
            updatedAtMillis = timestampMs,
        )

    private suspend fun seedVaultOrTrashSms(
        timestampMs: Long,
        storageState: MessageStorageState,
        originalId: Long,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                sampleMessageMeta(
                    protocol = MessageProtocol.SMS,
                    storageState = storageState,
                    timestampMs = timestampMs,
                ),
            )
        database.vaultTrashDao().upsertArchivedSms(
            ArchivedSmsEnvelopeEntity(
                messageMetaId = metaId,
                originalProviderId = originalId,
                originalThreadId = 99L,
                address = "+15559999",
                body = "archived body $originalId",
                dateMillis = timestampMs,
                dateSentMillis = timestampMs,
                smsType = 1,
                read = true,
                seen = true,
                status = -1,
                subject = null,
                serviceCenter = null,
                protocolId = 0,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
        )
    }

    private suspend fun seedVaultOrTrashMms(
        metaTimestampMs: Long,
        pduDateSeconds: Long,
        storageState: MessageStorageState,
        originalPduId: Long,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                sampleMessageMeta(
                    protocol = MessageProtocol.MMS,
                    storageState = storageState,
                    timestampMs = metaTimestampMs,
                ),
            )
        database.vaultTrashDao().upsertArchivedMmsPdu(
            ArchivedMmsPduEntity(
                messageMetaId = metaId,
                originalPduId = originalPduId,
                originalThreadId = 99L,
                msgBox = 1,
                dateSeconds = pduDateSeconds,
                dateSentSeconds = pduDateSeconds,
                read = true,
                seen = true,
                messageIdHeader = null,
                subject = "archived mms $originalPduId",
                subjectCharset = 106,
                contentType = "application/vnd.wap.multipart.related",
                contentLocation = null,
                expiry = null,
                messageClass = null,
                pduMessageType = 132,
                mmsVersion = 18,
                messageSize = 1024L,
                priority = 129,
                readReport = null,
                reportAllowed = null,
                responseStatus = null,
                status = null,
                transactionId = null,
                retrieveStatus = null,
                retrieveText = null,
                retrieveTextCharset = null,
                readStatus = null,
                contentClass = null,
                responseText = null,
                deliveryTime = null,
                deliveryReport = null,
                locked = false,
                subId = 1,
                textOnly = false,
                creator = null,
            ),
        )
    }

    private fun createViewModel(
        dataSource: StreamingBackupDataSource,
        sourceOpens: AtomicInteger,
        dispatcher: CoroutineDispatcher,
    ): BackupSettingsViewModel {
        val safDir = tempFolder.newFolder("saf-lightweight-${System.nanoTime()}")
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger)
        val repo =
            object : FakeBackupConfigRepository() {
                override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource {
                    sourceOpens.incrementAndGet()
                    return dataSource
                }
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
        val restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger)
        val dispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
                override val main: CoroutineDispatcher = dispatcher
            }
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = application.resources,
                vaultAuthSessionManager = vaultAuth,
            ),
        )
    }
}

private class StreamingOnlyFallbackDataSource(
    private val delegate: StreamingDeviceBackupDataSource,
) : StreamingBackupDataSource by delegate {
    override suspend fun countPlaintextExportMessages(
        includeMms: Boolean,
        includeVaultAndTrash: Boolean,
        dateRangeFilter: ExportDateRangeFilter?,
        isRealVaultExportAuthorized: () -> Boolean,
        threadId: Long?,
        includedThreadIds: Set<Long>,
    ): Int? = null
}

private data class SeededSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val dateMs: Long,
    val dateSentMs: Long,
    val body: String,
)

private data class SeededMmsRow(
    val id: Long,
    val threadId: Long,
    val dateRaw: Long,
    val sub: String,
)

private class CountingTelephonyProviderGateway(
    private val rows: List<SeededMmsRow>,
) : TelephonyProviderGateway {
    val streamOpens = AtomicInteger(0)

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = null

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

    override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = emptyList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> {
        streamOpens.incrementAndGet()
        return rows.map { row ->
            val dateSeconds = if (row.dateRaw > 100_000_000_000L) row.dateRaw / 1000L else row.dateRaw
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = row.id,
                        originalThreadId = row.threadId,
                        msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                        dateSeconds = dateSeconds,
                        dateSentSeconds = dateSeconds,
                        read = true,
                        seen = true,
                        subject = row.sub,
                    ),
                addresses = emptyList(),
                parts = emptyList(),
            )
        }
    }

    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> = CloseableSequence.from(listAllMmsRecords())

    override fun deleteSms(providerSmsId: Long): Boolean = false

    override fun deleteMms(providerPduId: Long): Boolean = false

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage = InsertedProviderMessage(1L, 1L, "content://sms/1")

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage = InsertedProviderMessage(1L, 1L, "content://mms/1")

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = if (protocol == MessageProtocol.SMS) "content://sms/$providerId" else "content://mms/$providerId"
}

private class SeededTelephonyContentProvider : ContentProvider() {
    val smsRows = mutableListOf<SeededSmsRow>()
    val mmsRows = mutableListOf<SeededMmsRow>()
    val recordedProjections = mutableListOf<Array<out String>?>()
    val recordedUris = mutableListOf<Uri>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        recordedUris.add(uri)
        recordedProjections.add(projection)
        return if (uri.authority == Telephony.Sms.CONTENT_URI.authority) {
            querySms(projection)
        } else {
            queryMms(projection)
        }
    }

    private fun querySms(projection: Array<out String>?): Cursor {
        val cols = projection?.toList() ?: DEFAULT_SMS_COLUMNS
        val cursor = MatrixCursor(cols.toTypedArray())
        for (row in smsRows) {
            cursor.addRow(cols.map { col -> smsColumnValue(row, col) }.toTypedArray())
        }
        return cursor
    }

    private fun smsColumnValue(
        row: SeededSmsRow,
        col: String,
    ): Any? = SMS_COLUMN_READERS[col]?.invoke(row)

    private companion object {
        val DEFAULT_SMS_COLUMNS =
            listOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.STATUS,
                Telephony.Sms.SUBSCRIPTION_ID,
            )

        val SMS_COLUMN_READERS: Map<String, (SeededSmsRow) -> Any?> =
            mapOf(
                Telephony.Sms._ID to { it.id },
                Telephony.Sms.THREAD_ID to { it.threadId },
                Telephony.Sms.ADDRESS to { it.address },
                Telephony.Sms.BODY to { it.body },
                Telephony.Sms.DATE to { it.dateMs },
                Telephony.Sms.DATE_SENT to { it.dateSentMs },
                Telephony.Sms.TYPE to { Telephony.Sms.MESSAGE_TYPE_INBOX },
                Telephony.Sms.READ to { 1 },
                Telephony.Sms.SEEN to { 1 },
                Telephony.Sms.STATUS to { -1 },
                Telephony.Sms.SUBSCRIPTION_ID to { 1 },
            )
    }

    private fun queryMms(projection: Array<out String>?): Cursor {
        val cols = projection?.toList() ?: listOf(Telephony.Mms._ID, Telephony.Mms.DATE, Telephony.Mms.THREAD_ID)
        val cursor = MatrixCursor(cols.toTypedArray())
        for (row in mmsRows) {
            val values: Array<Any?> =
                cols
                    .map { col ->
                        when (col) {
                            Telephony.Mms._ID -> row.id
                            Telephony.Mms.DATE -> row.dateRaw
                            Telephony.Mms.THREAD_ID -> row.threadId
                            else -> null
                        }
                    }.toTypedArray()
            cursor.addRow(values)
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
