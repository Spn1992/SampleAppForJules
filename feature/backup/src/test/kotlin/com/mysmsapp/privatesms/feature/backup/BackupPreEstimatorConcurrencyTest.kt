package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupPreEstimatorConcurrencyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var ioExecutorDispatcher: ExecutorCoroutineDispatcher
    private lateinit var multiThreadedDispatchers: DispatcherProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        BarrierTelephonyProvider.reset()
        Robolectric.buildContentProvider(BarrierTelephonyProvider::class.java).create("sms")
        Robolectric.buildContentProvider(BarrierTelephonyProvider::class.java).create("mms")
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        ioExecutorDispatcher = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
        multiThreadedDispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = ioExecutorDispatcher
                override val io: CoroutineDispatcher = ioExecutorDispatcher
                override val default: CoroutineDispatcher = ioExecutorDispatcher
            }
    }

    @After
    fun tearDown() {
        BarrierTelephonyProvider.reset()
        if (database.isOpen) {
            database.close()
        }
        ioExecutorDispatcher.close()
    }

    @Test
    fun estimateBackup_runsSmsMmsVaultAndStorageConcurrently() =
        runBlocking {
            val attachmentFile = tempFolder.newFile("concurrent_mms.jpg").apply { writeBytes(ByteArray(2048) { 5 }) }
            seedTelephonyFixture(attachmentFile.absolutePath)
            seedVaultFixture()

            val barrier = CyclicBarrier(4)
            BarrierTelephonyProvider.onSmsQuery = { barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            BarrierTelephonyProvider.onMmsQuery = { barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS) }

            val estimator =
                DeviceBackupPreEstimator(
                    context = context,
                    databaseProvider =
                        Provider {
                            barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            database
                        },
                    dispatcherProvider = multiThreadedDispatchers,
                    storageSpaceProvider = {
                        barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        512L * 1024L * 1024L
                    },
                    requireReadSmsPermissionCheck = false,
                )

            val estimate = estimator.estimateBackup(BackupContentSelection(), NOW_MS)

            assertEquals(3, estimate.smsCount)
            assertEquals(2, estimate.mmsCount)
            assertEquals(2, estimate.mmsAttachmentCount)
            assertEquals(2048L + 4096L, estimate.estimatedAttachmentBytes)
            assertEquals(512L * 1024L * 1024L, estimate.availableStorageBytes)
        }

    @Test
    fun listConversations_runsSmsMmsAndVaultConcurrentlyAndPreservesDeterministicTieBreaking() =
        runBlocking {
            val tiedTs = NOW_MS - 1_000L
            seedTiedConversationFixture(tiedTs)

            val barrier = CyclicBarrier(3)
            BarrierTelephonyProvider.onSmsQuery = { barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            BarrierTelephonyProvider.onMmsQuery = { barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS) }

            val estimator =
                DeviceBackupPreEstimator(
                    context = context,
                    databaseProvider =
                        Provider {
                            barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            database
                        },
                    dispatcherProvider = multiThreadedDispatchers,
                    storageSpaceProvider = { 512L * 1024L * 1024L },
                    requireReadSmsPermissionCheck = false,
                )

            val conversations = estimator.listConversations()

            // Deterministic order on equal timestamps: SMS threads (10, 20, 30), then MMS-only (40), then Vault-only (50)
            assertEquals(listOf(10L, 20L, 30L, 40L, 50L), conversations.map { it.threadId })

            // Thread 10: SMS + MMS + Vault at equal timestamp -> Vault label wins, count = 3
            val thread10 = conversations.first { it.threadId == 10L }
            assertEquals("Vault Alice", thread10.displayLabel)
            assertEquals("+14155550101", thread10.address)
            assertEquals(3, thread10.messageCount)

            // Thread 20: SMS + MMS (blank label/address) at equal timestamp -> SMS label/address preserved, count = 2
            val thread20 = conversations.first { it.threadId == 20L }
            assertEquals("+14155550202", thread20.displayLabel)
            assertEquals("+14155550202", thread20.address)
            assertEquals(2, thread20.messageCount)
        }

    @Test
    fun missingReadSmsPermission_skipsTelephonyBranchesWhileVaultAndStorageStillRunConcurrently() =
        runBlocking {
            seedVaultFixture()

            val barrier = CyclicBarrier(2)
            val estimator =
                DeviceBackupPreEstimator(
                    context = context,
                    databaseProvider =
                        Provider {
                            barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            database
                        },
                    dispatcherProvider = multiThreadedDispatchers,
                    storageSpaceProvider = {
                        barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        256L * 1024L * 1024L
                    },
                    requireReadSmsPermissionCheck = true,
                )

            val estimate = estimator.estimateBackup(BackupContentSelection(), NOW_MS)

            assertEquals(0, BarrierTelephonyProvider.smsQueryCount.get())
            assertEquals(0, BarrierTelephonyProvider.mmsQueryCount.get())
            assertEquals(1, estimate.smsCount)
            assertEquals(1, estimate.mmsCount)
            assertEquals(4096L, estimate.estimatedAttachmentBytes)
            assertEquals(256L * 1024L * 1024L, estimate.availableStorageBytes)
        }

    @Test
    fun estimateBackup_propagatesCancellationAndCancelsActiveBranches() =
        runBlocking {
            val startedLatch = CountDownLatch(2)
            val releaseLatch = CountDownLatch(1)
            BarrierTelephonyProvider.smsRows =
                (1..50).map { i -> arrayOf<Any?>(i.toLong(), "+14155550101", NOW_MS - 1_000L, NOW_MS - 1_000L) }
            BarrierTelephonyProvider.onSmsQuery = {
                startedLatch.countDown()
                releaseLatch.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
            BarrierTelephonyProvider.onMmsQuery = {
                startedLatch.countDown()
                releaseLatch.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }

            val estimator =
                DeviceBackupPreEstimator(
                    context = context,
                    databaseProvider = Provider { database },
                    dispatcherProvider = multiThreadedDispatchers,
                    storageSpaceProvider = { 512L * 1024L * 1024L },
                    requireReadSmsPermissionCheck = false,
                )

            var caughtCancellation = false
            val job =
                launch(Dispatchers.Default) {
                    try {
                        estimator.estimateBackup(BackupContentSelection(), NOW_MS)
                    } catch (e: CancellationException) {
                        caughtCancellation = true
                        throw e
                    }
                }

            assertTrue("Expected concurrent branches to start", startedLatch.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            job.cancel()
            releaseLatch.countDown()
            job.join()

            assertTrue("Expected CancellationException to propagate", caughtCancellation)
            assertTrue(job.isCancelled)
        }

    @Test
    fun benchmark_simulatedIoLatency_wallClockTimeMatchesSlowestSourceNotSum() =
        runBlocking {
            val attachmentFile = tempFolder.newFile("bench_concurrent.jpg").apply { writeBytes(ByteArray(1024) { 1 }) }
            seedTelephonyFixture(attachmentFile.absolutePath)
            seedVaultFixture()

            val perSourceDelayMs = 120L
            BarrierTelephonyProvider.onSmsQuery = { Thread.sleep(perSourceDelayMs) }
            BarrierTelephonyProvider.onMmsQuery = { Thread.sleep(perSourceDelayMs) }

            val estimator =
                DeviceBackupPreEstimator(
                    context = context,
                    databaseProvider =
                        Provider {
                            Thread.sleep(perSourceDelayMs)
                            database
                        },
                    dispatcherProvider = multiThreadedDispatchers,
                    storageSpaceProvider = {
                        Thread.sleep(perSourceDelayMs)
                        512L * 1024L * 1024L
                    },
                    requireReadSmsPermissionCheck = false,
                )

            val estimateStartNs = System.nanoTime()
            val estimate = estimator.estimateBackup(BackupContentSelection(), NOW_MS)
            val estimateElapsedMs = (System.nanoTime() - estimateStartNs) / 1_000_000.0

            val listStartNs = System.nanoTime()
            val conversations = estimator.listConversations()
            val listElapsedMs = (System.nanoTime() - listStartNs) / 1_000_000.0

            val sequentialEstimateSumMs = perSourceDelayMs * 4
            val sequentialListSumMs = perSourceDelayMs * 3
            println(
                "CONCURRENT_PRE_ESTIMATOR_BENCHMARK: " +
                    "estimateBackup=${"%.1f".format(estimateElapsedMs)}ms (sequential sum=${sequentialEstimateSumMs}ms) | " +
                    "listConversations=${"%.1f".format(listElapsedMs)}ms (sequential sum=${sequentialListSumMs}ms)",
            )

            assertEquals(3, estimate.smsCount)
            assertEquals(2, estimate.mmsCount)
            assertEquals(2, conversations.size)
            assertTrue(
                "Expected estimateBackup (${estimateElapsedMs}ms) to be significantly faster than sequential sum (${sequentialEstimateSumMs}ms)",
                estimateElapsedMs < sequentialEstimateSumMs - 100.0,
            )
            assertTrue(
                "Expected listConversations (${listElapsedMs}ms) to be significantly faster than sequential sum (${sequentialListSumMs}ms)",
                listElapsedMs < sequentialListSumMs - 80.0,
            )
        }

    private fun seedTelephonyFixture(attachmentPath: String) {
        val recentMs = NOW_MS - 5_000L
        BarrierTelephonyProvider.smsRows =
            listOf(
                arrayOf<Any?>(10L, "+14155550101", recentMs, recentMs),
                arrayOf<Any?>(20L, "+14155550202", recentMs, recentMs),
            )
        BarrierTelephonyProvider.mmsRows =
            listOf(
                arrayOf<Any?>(101L, 10L, recentMs / 1000L, 2048L),
            )
        BarrierTelephonyProvider.partRowsByMmsId =
            mapOf(
                101L to listOf(arrayOf<Any?>(1L, "image/jpeg", attachmentPath, null)),
            )
    }

    private suspend fun seedTiedConversationFixture(tiedTs: Long) {
        BarrierTelephonyProvider.smsRows =
            listOf(
                arrayOf<Any?>(10L, "+14155550101", tiedTs, tiedTs),
                arrayOf<Any?>(20L, "+14155550202", tiedTs, tiedTs),
                arrayOf<Any?>(30L, "+14155550303", tiedTs, tiedTs),
            )
        BarrierTelephonyProvider.mmsRows =
            listOf(
                arrayOf<Any?>(101L, 10L, tiedTs / 1000L, 1024L),
                arrayOf<Any?>(102L, 20L, tiedTs / 1000L, 1024L),
                arrayOf<Any?>(103L, 40L, tiedTs / 1000L, 1024L),
            )
        val dao = database.vaultTrashDao()
        dao.insertMessageMeta(buildVaultMeta(10L, MessageProtocol.SMS, "+14155550101", "Vault Alice", tiedTs))
        dao.insertMessageMeta(buildVaultMeta(50L, MessageProtocol.SMS, "+14155550505", "Vault Only", tiedTs))
    }

    private suspend fun seedVaultFixture() {
        val recentMs = NOW_MS - 4_000L
        val dao = database.vaultTrashDao()
        dao.insertMessageMeta(buildVaultMeta(10L, MessageProtocol.SMS, "+14155550101", "Alice", recentMs))
        val vaultMmsId =
            dao.insertMessageMeta(buildVaultMeta(20L, MessageProtocol.MMS, "+14155550202", "Bob", recentMs))
        dao.upsertArchivedMmsPdu(
            ArchivedMmsPduEntity.fromDomain(
                messageMetaId = vaultMmsId,
                header =
                    MmsPduHeader(
                        originalPduId = 9001L,
                        originalThreadId = 20L,
                        msgBox = 1,
                        dateSeconds = recentMs / 1000L,
                        dateSentSeconds = recentMs / 1000L,
                        read = true,
                        seen = true,
                        messageIdHeader = "vault-mms-9001",
                        contentType = "application/vnd.wap.multipart.related",
                    ),
            ),
        )
        dao.insertArchivedMmsParts(listOf(buildVaultMmsPart(vaultMmsId, 4096L)))
    }

    private fun buildVaultMeta(
        threadId: Long,
        protocol: MessageProtocol,
        address: String,
        displayTitle: String,
        timestampMillis: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            protocol = protocol,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            address = address,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = displayTitle,
            previewSummary = displayTitle,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )

    private fun buildVaultMmsPart(
        messageMetaId: Long,
        plaintextByteSize: Long,
    ): ArchivedMmsPartEntity =
        ArchivedMmsPartEntity(
            messageMetaId = messageMetaId,
            seqOrder = 0,
            seq = 0,
            contentType = "image/jpeg",
            name = null,
            charset = null,
            contentDisposition = null,
            fileName = null,
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = null,
            originalPartId = null,
            encryptedFileRelativePath = "vault_attachments/concurrent_part.tink",
            plaintextSha256 = "a".repeat(64),
            ciphertextSha256 = "b".repeat(64),
            plaintextByteSize = plaintextByteSize,
            associatedData = "aad",
        )

    internal class BarrierTelephonyProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val uriText = uri.toString()
            return when {
                uriText.startsWith("content://sms") -> {
                    smsQueryCount.incrementAndGet()
                    onSmsQuery?.invoke()
                    MatrixCursor(
                        arrayOf(
                            Telephony.Sms.THREAD_ID,
                            Telephony.Sms.ADDRESS,
                            Telephony.Sms.DATE,
                            Telephony.Sms.DATE_SENT,
                        ),
                    ).apply { smsRows.forEach { addRow(it) } }
                }
                uriText.endsWith("/part") -> {
                    val mmsId = uri.pathSegments.getOrNull(0)?.toLongOrNull() ?: -1L
                    MatrixCursor(
                        arrayOf(
                            Telephony.Mms.Part._ID,
                            Telephony.Mms.Part.CONTENT_TYPE,
                            Telephony.Mms.Part._DATA,
                            Telephony.Mms.Part.TEXT,
                        ),
                    ).apply { partRowsByMmsId[mmsId].orEmpty().forEach { addRow(it) } }
                }
                uriText.startsWith("content://mms") -> {
                    mmsQueryCount.incrementAndGet()
                    onMmsQuery?.invoke()
                    MatrixCursor(
                        arrayOf(
                            Telephony.Mms._ID,
                            Telephony.Mms.THREAD_ID,
                            Telephony.Mms.DATE,
                            Telephony.Mms.MESSAGE_SIZE,
                        ),
                    ).apply { mmsRows.forEach { addRow(it) } }
                }
                else -> MatrixCursor(emptyArray())
            }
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

        companion object {
            @Volatile
            var smsRows: List<Array<Any?>> = emptyList()

            @Volatile
            var mmsRows: List<Array<Any?>> = emptyList()

            @Volatile
            var partRowsByMmsId: Map<Long, List<Array<Any?>>> = emptyMap()

            @Volatile
            var onSmsQuery: (() -> Unit)? = null

            @Volatile
            var onMmsQuery: (() -> Unit)? = null

            val smsQueryCount = AtomicInteger(0)
            val mmsQueryCount = AtomicInteger(0)

            fun reset() {
                smsRows = emptyList()
                mmsRows = emptyList()
                partRowsByMmsId = emptyMap()
                onSmsQuery = null
                onMmsQuery = null
                smsQueryCount.set(0)
                mmsQueryCount.set(0)
            }
        }
    }

    private companion object {
        const val NOW_MS: Long = 1_760_000_000_000L
        const val BARRIER_TIMEOUT_SECONDS: Long = 5L
    }
}
