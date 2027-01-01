package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.OperationApplicationException
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1405BatchCacheMmsRestoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var mmsProvider: RecordingBatchMmsContentProvider
    private lateinit var threadsProvider: RecordingThreadLookupProvider
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao
    private lateinit var simProvider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var reconciler: TelephonySyncReconciler
    private var clockMillis: Long = 1_767_000_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        mmsProvider = Robolectric.setupContentProvider(RecordingBatchMmsContentProvider::class.java, "mms")
        mmsProvider.attachmentDir = tempFolder.newFolder("mms_part_files")
        threadsProvider = Robolectric.setupContentProvider(RecordingThreadLookupProvider::class.java, "mms-sms")

        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        dao = database.vaultTrashDao()
        simProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("aosp_mms_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        val baseStateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = simProvider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            )
        reconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = simProvider,
                stateMachine = baseStateMachine,
                clockMillis = { clockMillis },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertMmsBatch_cachesActiveSimAndCanonicalThreadIds_andBatchesChildRows() {
        val simLookupCount = AtomicInteger(0)
        val countingSimProvider = countingSingleSimProvider(simLookupCount, "+15550009999")
        val gateway = AndroidTelephonyProviderGateway(app, activeSimProvider = countingSimProvider)
        val binaryPayload = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val items = buildCanonicalCachingBatchItems(binaryPayload)

        val inserted = gateway.insertMmsBatch(items)
        assertEquals(4, inserted.size)
        // Active SIM phone numbers resolved ONCE for the entire batch
        assertEquals(1, simLookupCount.get())
        // 2 distinct canonical participant sets across 4 MMS -> exactly 2 thread lookups
        assertEquals(2, threadsProvider.threadLookupCount.get())
        assertEquals(inserted[0].threadId, inserted[1].threadId)
        assertEquals(inserted[2].threadId, inserted[3].threadId)
        assertTrue(inserted[0].threadId != inserted[2].threadId)

        // Each MMS submitted 1 PDU insert + 1 applyBatch for all addr+part rows (0 sequential child inserts)
        assertEquals(4, mmsProvider.pduInsertCount.get())
        assertEquals(4, mmsProvider.applyBatchCount.get())
        assertEquals(0, mmsProvider.directChildInsertCount.get())
        assertEquals(10, mmsProvider.storedAddrs.size)
        assertEquals(5, mmsProvider.storedParts.size)
        assertEquals(1, mmsProvider.writtenBinaryPartFiles.size)
        assertArrayEquals(
            binaryPayload,
            mmsProvider.writtenBinaryPartFiles.values
                .single()
                .readBytes(),
        )

        // Separate insertMmsBatch call does NOT leak stale session cache
        gateway.insertMmsBatch(items.take(2))
        assertEquals(2, simLookupCount.get())
        assertEquals(3, threadsProvider.threadLookupCount.get())
    }

    private fun countingSingleSimProvider(
        lookupCount: AtomicInteger,
        phoneNumber: String,
    ): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> {
                lookupCount.incrementAndGet()
                return listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Jio",
                        displayName = "SIM 1",
                        isDefaultSms = true,
                        phoneNumber = phoneNumber,
                    ),
                )
            }

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun buildCanonicalCachingBatchItems(binaryPayload: ByteArray): List<MmsBatchInsertItem> =
        listOf(
            MmsBatchInsertItem(
                envelope =
                    buildEnvelope(
                        addresses =
                            listOf(
                                MmsAddressEntry(0, "+1 (555) 111-2222", MmsAddressEntry.PDU_HEADER_FROM),
                                MmsAddressEntry(1, "+15550009999", MmsAddressEntry.PDU_HEADER_TO),
                            ),
                        includeBinaryPart = true,
                    ),
                writeBinaryPart = { _, out -> out.write(binaryPayload) },
            ),
            MmsBatchInsertItem(
                envelope =
                    buildEnvelope(
                        addresses =
                            listOf(
                                MmsAddressEntry(0, "+15550009999", MmsAddressEntry.PDU_HEADER_FROM),
                                MmsAddressEntry(1, "+15551112222", MmsAddressEntry.PDU_HEADER_TO),
                            ),
                        includeBinaryPart = false,
                    ),
                writeBinaryPart = { _, _ -> },
            ),
            MmsBatchInsertItem(
                envelope =
                    buildEnvelope(
                        addresses =
                            listOf(
                                MmsAddressEntry(0, "+15552223333", MmsAddressEntry.PDU_HEADER_FROM),
                                MmsAddressEntry(1, "+15553334444", MmsAddressEntry.PDU_HEADER_TO),
                                MmsAddressEntry(2, "+15550009999", MmsAddressEntry.PDU_HEADER_CC),
                            ),
                        includeBinaryPart = false,
                    ),
                writeBinaryPart = { _, _ -> },
            ),
            MmsBatchInsertItem(
                envelope =
                    buildEnvelope(
                        addresses =
                            listOf(
                                MmsAddressEntry(0, "+15553334444", MmsAddressEntry.PDU_HEADER_FROM),
                                MmsAddressEntry(1, "+15552223333", MmsAddressEntry.PDU_HEADER_TO),
                                MmsAddressEntry(2, "+15550009999", MmsAddressEntry.PDU_HEADER_TO),
                            ),
                        includeBinaryPart = false,
                    ),
                writeBinaryPart = { _, _ -> },
            ),
        )

    @Test
    fun insertMms_applyBatchFallbacksWithoutDuplicates_andRollsBackOnBinaryFailure() {
        val gateway = AndroidTelephonyProviderGateway(app)
        val binaryBytes = byteArrayOf(0x10, 0x20, 0x30)
        val envelope =
            buildEnvelope(
                addresses =
                    listOf(
                        MmsAddressEntry(0, "+15551110001", MmsAddressEntry.PDU_HEADER_FROM),
                        MmsAddressEntry(1, "+15551110002", MmsAddressEntry.PDU_HEADER_TO),
                    ),
                includeBinaryPart = true,
            )

        // 1. UnsupportedOperationException -> falls back to sequential inserts AND disables applyBatch for rest of session
        mmsProvider.reset()
        mmsProvider.failureMode = RecordingBatchMmsContentProvider.FailureMode.UNSUPPORTED_OPERATION
        gateway.openMmsInsertSession().use { session ->
            session.insertMms(envelope) { _, out -> out.write(binaryBytes) }
            session.insertMms(envelope) { _, out -> out.write(binaryBytes) }
        }
        assertEquals(1, mmsProvider.applyBatchCount.get())
        assertEquals(8, mmsProvider.directChildInsertCount.get())
        assertEquals(4, mmsProvider.storedAddrs.size)
        assertEquals(4, mmsProvider.storedParts.size)
        assertEquals(2, mmsProvider.writtenBinaryPartFiles.size)

        // 2. OperationApplicationException -> falls back cleanly
        mmsProvider.reset()
        mmsProvider.failureMode = RecordingBatchMmsContentProvider.FailureMode.OPERATION_APPLICATION
        gateway.insertMms(envelope) { _, out -> out.write(binaryBytes) }
        assertEquals(1, mmsProvider.applyBatchCount.get())
        assertEquals(4, mmsProvider.directChildInsertCount.get())
        assertEquals(2, mmsProvider.storedAddrs.size)
        assertEquals(2, mmsProvider.storedParts.size)

        // 3. RemoteException -> falls back cleanly
        mmsProvider.reset()
        mmsProvider.failureMode = RecordingBatchMmsContentProvider.FailureMode.REMOTE_EXCEPTION
        gateway.insertMms(envelope) { _, out -> out.write(binaryBytes) }
        assertEquals(1, mmsProvider.applyBatchCount.get())
        assertEquals(4, mmsProvider.directChildInsertCount.get())
        assertEquals(2, mmsProvider.storedAddrs.size)
        assertEquals(2, mmsProvider.storedParts.size)

        // 4. Partial null URIs -> keeps valid URIs from batch and inserts ONLY missing ones (no duplicates)
        mmsProvider.reset()
        mmsProvider.failureMode = RecordingBatchMmsContentProvider.FailureMode.PARTIAL_NULL_URIS
        gateway.insertMms(envelope) { _, out -> out.write(binaryBytes) }
        assertEquals(1, mmsProvider.applyBatchCount.get())
        // 4 child ops total; op 0 and op 2 succeed in batch -> only 2 missing ops fall back
        assertEquals(2, mmsProvider.directChildInsertCount.get())
        assertEquals(2, mmsProvider.storedAddrs.size)
        assertEquals(2, mmsProvider.storedParts.size)
        assertArrayEquals(
            binaryBytes,
            mmsProvider.writtenBinaryPartFiles.values
                .single()
                .readBytes(),
        )

        // 5. Binary stream failure -> rolls back incomplete PDU via deleteMms
        mmsProvider.reset()
        try {
            gateway.insertMms(envelope) { _, _ -> throw IOException("Simulated stream failure") }
            fail("Expected IOException when binary part write fails")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("Simulated stream failure"))
        }
        assertEquals(1, mmsProvider.deletedPduIds.size)
    }

    @Test
    fun androidActiveSimProvider_cachesWithinTtl_respectsInvalidationAndPermissionRevocation() {
        val subscriptionManager = app.getSystemService(SubscriptionManager::class.java)!!
        val sub1 =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setSimSlotIndex(0)
                .setCarrierName("Jio")
                .setDisplayName("SIM 1")
                .setNumber("+919820100001")
                .buildSubscriptionInfo()
        shadowOf(subscriptionManager).setActiveSubscriptionInfos(sub1)
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)

        val getSystemServiceCalls = AtomicInteger(0)
        val countingContext =
            object : ContextWrapper(app) {
                override fun getSystemService(name: String): Any? {
                    if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) {
                        getSystemServiceCalls.incrementAndGet()
                    }
                    return super.getSystemService(name)
                }
            }
        val fakeClockNanos = AtomicLong(1_000_000_000L)
        val provider =
            AndroidActiveSimProvider(
                context = countingContext,
                cacheTtlNanos = 5_000_000_000L,
                nanoTimeProvider = { fakeClockNanos.get() },
            )

        // Tight loop within TTL -> only 1 SubscriptionManager lookup
        repeat(10) {
            assertEquals(setOf("+919820100001"), provider.getActiveSimPhoneNumbers())
        }
        assertEquals(1, getSystemServiceCalls.get())

        // Advancing past TTL triggers refresh
        fakeClockNanos.addAndGet(6_000_000_000L)
        assertEquals(1, provider.getActiveSims().size)
        assertEquals(2, getSystemServiceCalls.get())

        // Explicit invalidation triggers refresh
        provider.invalidateCache()
        assertEquals(1, provider.getActiveSims().size)
        assertEquals(3, getSystemServiceCalls.get())

        // Permission revocation invalidates cache and never caches empty denied state
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        assertTrue(provider.getActiveSims().isEmpty())
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        assertEquals(1, provider.getActiveSims().size)
        assertEquals(4, getSystemServiceCalls.get())
    }

    @Test
    fun vaultTrashStateMachine_bulkMmsUnvault_usesInsertMmsBatch_andPreservesPartialFailureSafety() =
        runTest {
            val mms1 = seedMms("Batch MMS 1", (clockMillis / 1000L) + 1)
            val mms2 = seedMms("Batch MMS 2", (clockMillis / 1000L) + 2)
            val mms3 = seedMms("Batch MMS 3", (clockMillis / 1000L) + 3)
            reconciler.reconcileWithProvider()
            val m1 = dao.findByProviderMessage(MessageProtocol.MMS, mms1)!!.messageMetaId
            val m2 = dao.findByProviderMessage(MessageProtocol.MMS, mms2)!!.messageMetaId
            val m3 = dao.findByProviderMessage(MessageProtocol.MMS, mms3)!!.messageMetaId

            VaultTrashStateMachine(
                dao = dao,
                providerGateway = simProvider,
                attachmentCrypto = crypto,
                clockMillis = { clockMillis },
            ).lockToVault(listOf(m1, m2, m3))

            val batchCalls = AtomicInteger(0)
            val partialFailingGateway =
                object : TelephonyProviderGateway by simProvider {
                    override fun insertMmsBatch(items: List<MmsBatchInsertItem>): List<InsertedProviderMessage> {
                        batchCalls.incrementAndGet()
                        val firstInserted = simProvider.insertMms(items[0].envelope, items[0].writeBinaryPart)
                        throw PartialMmsBatchInsertException(
                            insertedByIndex = mapOf(0 to firstInserted),
                            failedIndex = 1,
                            cause = IOException("Simulated MMS #2 provider failure"),
                        )
                    }
                }

            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = partialFailingGateway,
                    attachmentCrypto = crypto,
                    clockMillis = { clockMillis },
                )

            try {
                stateMachine.unvaultToInbox(listOf(m1, m2, m3))
                fail("Expected VaultTrashTransitionException on partial MMS batch failure")
            } catch (e: VaultTrashTransitionException) {
                assertTrue(e.message.orEmpty().contains("Failed to re-materialize MMS $m2"))
            }

            assertEquals(1, batchCalls.get())
            // m1 was inserted & verified -> committed to PROVIDER_BACKED; m2 and m3 stay safely VAULT_OWNED
            assertEquals(MessageStorageState.PROVIDER_BACKED, dao.getMessageMetaById(m1)?.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(m2)?.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, dao.getMessageMetaById(m3)?.storageState)
        }

    private fun seedMms(
        subject: String,
        dateSeconds: Long,
    ): Long =
        simProvider.seedGroupMms(
            subject = subject,
            addresses =
                listOf(
                    MmsAddressEntry(0, "+15556660001", MmsAddressEntry.PDU_HEADER_FROM),
                    MmsAddressEntry(1, "+15556660002", MmsAddressEntry.PDU_HEADER_TO),
                ),
            parts =
                listOf(
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 0,
                        contentType = "text/plain",
                        fileName = "body.txt",
                        textContent = "Text for $subject",
                    ),
                    AospSimulatingTelephonyProvider.SeedPartSpec(
                        seq = 1,
                        contentType = "image/jpeg",
                        fileName = "photo.jpg",
                        binaryBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44),
                    ),
                ),
            dateSeconds = dateSeconds,
        )

    private fun buildEnvelope(
        addresses: List<MmsAddressEntry>,
        includeBinaryPart: Boolean,
    ): MmsEnvelope {
        val parts = mutableListOf(MmsPartEntry(seqOrder = 0, seq = 0, contentType = "text/plain", textContent = "Hello"))
        if (includeBinaryPart) {
            parts +=
                MmsPartEntry(
                    seqOrder = 1,
                    seq = 1,
                    contentType = "image/jpeg",
                    fileName = "pic.jpg",
                    encryptedAttachment =
                        EncryptedAttachmentMetadata(
                            relativeFilePath = "vault_attachments/pic.tink",
                            plaintextSha256 = "0000000000000000000000000000000000000000000000000000000000000001",
                            ciphertextSha256 = "0000000000000000000000000000000000000000000000000000000000000002",
                            plaintextByteSize = 5L,
                            associatedData = "test-aad",
                        ),
                )
        }
        return MmsEnvelope(
            pdu =
                MmsPduHeader(
                    originalPduId = 500L,
                    originalThreadId = 42L,
                    msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    dateSeconds = 1_700_000_000L,
                    dateSentSeconds = 1_700_000_000L,
                    read = true,
                    seen = true,
                    subId = 1,
                ),
            addresses = addresses,
            parts = parts,
        )
    }

    class RecordingThreadLookupProvider : ContentProvider() {
        val threadLookupCount = AtomicInteger(0)
        private val nextThreadId = AtomicLong(700L)
        private val threadIds = linkedMapOf<String, Long>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            threadLookupCount.incrementAndGet()
            val key = uri.getQueryParameters("recipient").sorted().joinToString("|")
            val threadId = threadIds.getOrPut(key) { nextThreadId.incrementAndGet() }
            return MatrixCursor(arrayOf("_id")).apply { addRow(arrayOf(threadId)) }
        }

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

        override fun getType(uri: Uri): String? = null
    }

    class RecordingBatchMmsContentProvider : ContentProvider() {
        enum class FailureMode {
            NONE,
            UNSUPPORTED_OPERATION,
            OPERATION_APPLICATION,
            REMOTE_EXCEPTION,
            PARTIAL_NULL_URIS,
        }

        lateinit var attachmentDir: File
        var failureMode: FailureMode = FailureMode.NONE
        val pduInsertCount = AtomicInteger(0)
        val applyBatchCount = AtomicInteger(0)
        val directChildInsertCount = AtomicInteger(0)
        val storedAddrs = mutableListOf<ContentValues>()
        val storedParts = mutableListOf<ContentValues>()
        val writtenBinaryPartFiles = linkedMapOf<Long, File>()
        val deletedPduIds = mutableListOf<Long>()
        private val nextId = AtomicLong(1000L)

        fun reset() {
            failureMode = FailureMode.NONE
            pduInsertCount.set(0)
            applyBatchCount.set(0)
            directChildInsertCount.set(0)
            storedAddrs.clear()
            storedParts.clear()
            writtenBinaryPartFiles.clear()
            deletedPduIds.clear()
        }

        override fun onCreate(): Boolean = true

        override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
            applyBatchCount.incrementAndGet()
            return when (failureMode) {
                FailureMode.NONE ->
                    Array(operations.size) { idx ->
                        val op = operations[idx]
                        val values = op.resolveValueBackReferences(emptyArray(), 0) ?: ContentValues()
                        ContentProviderResult(recordChildInsert(op.uri, values))
                    }
                FailureMode.UNSUPPORTED_OPERATION -> throw UnsupportedOperationException("Simulated unsupported")
                FailureMode.OPERATION_APPLICATION -> throw OperationApplicationException("Simulated op failure")
                FailureMode.REMOTE_EXCEPTION -> throw RemoteException("Simulated remote exception")
                FailureMode.PARTIAL_NULL_URIS ->
                    Array(operations.size) { idx ->
                        if (idx % 2 == 0) {
                            val op = operations[idx]
                            val values = op.resolveValueBackReferences(emptyArray(), 0) ?: ContentValues()
                            ContentProviderResult(recordChildInsert(op.uri, values))
                        } else {
                            ContentProviderResult(0)
                        }
                    }
            }
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val nonNullValues = values ?: ContentValues()
            if (uri == Telephony.Mms.CONTENT_URI) {
                pduInsertCount.incrementAndGet()
                val pduId = nextId.incrementAndGet()
                return ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, pduId)
            }
            directChildInsertCount.incrementAndGet()
            return recordChildInsert(uri, nonNullValues)
        }

        private fun recordChildInsert(
            uri: Uri,
            values: ContentValues,
        ): Uri {
            val id = nextId.incrementAndGet()
            when (uri.pathSegments.lastOrNull()) {
                "addr" -> storedAddrs += ContentValues(values)
                "part" -> storedParts += ContentValues(values)
            }
            return Uri.withAppendedPath(uri, id.toString())
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val partId = uri.lastPathSegment?.toLongOrNull() ?: nextId.incrementAndGet()
            val file = File(attachmentDir, "part_$partId.bin")
            writtenBinaryPartFiles[partId] = file
            return ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE,
            )
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            uri.lastPathSegment?.toLongOrNull()?.let { deletedPduIds += it }
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }
}
