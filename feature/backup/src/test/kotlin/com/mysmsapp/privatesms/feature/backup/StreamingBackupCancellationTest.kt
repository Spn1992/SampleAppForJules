package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamingBackupCancellationTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun cancellingStreamingDeviceBackupDataSourceMidStreamAbortsAndClosesCursor() =
        runTest {
            val mmsStreamClosed = AtomicBoolean(false)
            val totalMessages = 20
            val trackingGateway =
                object : FakeTelephonyProviderGateway() {
                    override fun openMmsRecordStream(): CloseableSequence<ProviderMmsRecord> =
                        object : CloseableSequence<ProviderMmsRecord> {
                            override fun asSequence(): Sequence<ProviderMmsRecord> = listAllMmsRecords().asSequence()

                            override fun close() {
                                mmsStreamClosed.set(true)
                            }
                        }
                }
            for (idx in 1..totalMessages) {
                trackingGateway.seedMms(
                    SeedMmsSpec(
                        dateSeconds = 1_765_004_000L + idx,
                        sender = "+1555000${idx.toString().padStart(4, '0')}",
                        text = "MMS #$idx",
                        fileName = "p$idx.jpg",
                        contentType = "image/jpeg",
                        binaryBytes = byteArrayOf(idx.toByte(), 2, 3),
                    ),
                )
            }

            val collected = AtomicInteger(0)
            var cancelled = false

            val job =
                launch {
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = database,
                        providerGateway = trackingGateway,
                        attachmentCrypto = null,
                        createdAtEpochMs = 1_700_000_000_000L,
                    ).use { dataSource ->
                        try {
                            dataSource.mmsMessages().collect {
                                val count = collected.incrementAndGet()
                                if (count == 5) {
                                    cancel("User cancelled backup")
                                }
                            }
                        } catch (e: CancellationException) {
                            cancelled = true
                            throw e
                        }
                    }
                }
            job.join()

            assertTrue("Expected coroutine to be cancelled", cancelled)
            assertTrue("Expected cancellation before emitting all $totalMessages messages", collected.get() < totalMessages)
            assertTrue("Expected underlying MMS cursor to be closed on cancellation", mmsStreamClosed.get())
        }

    @Test
    fun cancellingPlaintextExportMidStreamAbortsAndClosesDataSource() =
        runTest {
            val dataSourceClosed = AtomicBoolean(false)
            val emitted = AtomicInteger(0)
            val fakeDataSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = 1_700_000_000_000L

                    override fun smsMessages(): Flow<SmsMessageRecord> =
                        flow {
                            for (i in 1..1_000) {
                                emitted.incrementAndGet()
                                emit(
                                    SmsMessageRecord(
                                        address = "+15551234567",
                                        body = "Export body $i",
                                        timestampEpochMs = 1_700_000_000_000L + i,
                                        isIncoming = true,
                                        simSlot = 1,
                                    ),
                                )
                            }
                        }

                    override fun close() {
                        dataSourceClosed.set(true)
                    }
                }

            val exporter = PlaintextMessageExporter()
            val out = ByteArrayOutputStream()
            var cancelled = false

            val job =
                launch {
                    fakeDataSource.use { ds ->
                        try {
                            exporter.exportStream(
                                dataSource = ds,
                                format = PlaintextExportFormat.TXT,
                                outputStream = out,
                                includeVaultAndTrash = false,
                                onProgress = { progress ->
                                    if (progress.exportedCount >= 50) {
                                        cancel("User cancelled plaintext export")
                                    }
                                },
                            )
                        } catch (e: CancellationException) {
                            cancelled = true
                            throw e
                        }
                    }
                }
            job.join()

            assertTrue("Expected plaintext export to be cancelled", cancelled)
            assertTrue("Expected export to stop well before 1000 messages", emitted.get() < 1_000)
            assertTrue("Expected data source to be closed on cancellation", dataSourceClosed.get())
            assertTrue("Expected export job to be cancelled", job.isCancelled)
        }
}
