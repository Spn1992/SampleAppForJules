package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN420PinnedMessageBatchLookupTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: BatchAwareSmsProvider
    private lateinit var mmsProvider: BatchAwareMmsProvider

    private val tombstoneQueryCount = AtomicInteger(0)
    private val messageMetaQueryCount = AtomicInteger(0)

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_SMS)
        smsProvider = Robolectric.setupContentProvider(BatchAwareSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(BatchAwareMmsProvider::class.java, "mms")
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .setQueryCallback(
                    { sqlQuery, _ ->
                        val normalized = sqlQuery.lowercase(Locale.ROOT)
                        if (normalized.contains("select") && normalized.contains("from suppression_tombstone")) {
                            tombstoneQueryCount.incrementAndGet()
                        }
                        if (normalized.contains("select") && normalized.contains("from message_meta")) {
                            messageMetaQueryCount.incrementAndGet()
                        }
                    },
                    Runnable::run,
                ).build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `restorePinnedMessagesBatch batches mixed SMS and MMS and preserves exclusion and fallback order`() =
        runBlocking {
            smsProvider.seed(101L to 1001L, 102L to 1002L, 103L to 1003L, 104L to 1004L)
            mmsProvider.seed(201L to 2001L, 202L to 2002L)

            insertTombstone(MessageProtocol.SMS, 102L)
            insertMeta(MessageProtocol.SMS, 103L, threadId = 3003L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(MessageProtocol.SMS, 104L, threadId = 3004L, state = MessageStorageState.PROVIDER_BACKED)
            insertMeta(MessageProtocol.SMS, 104L, threadId = 3004L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(MessageProtocol.SMS, 105L, threadId = 4005L, state = MessageStorageState.PROVIDER_BACKED)
            insertTombstone(MessageProtocol.MMS, 202L)

            val records =
                listOf(
                    pinnedRecord("sms:901", fingerprint = "fp-101", pinnedAt = 10L),
                    pinnedRecord("mms:201", protocol = "mms", fingerprint = null, pinnedAt = 20L),
                    pinnedRecord("sms:902", fingerprint = "fp-102", pinnedAt = 30L),
                    pinnedRecord("sms:903", fingerprint = "fp-103", pinnedAt = 40L),
                    pinnedRecord("sms:904", fingerprint = "fp-104", pinnedAt = 50L),
                    pinnedRecord("sms:105", fingerprint = null, pinnedAt = 60L),
                    pinnedRecord("sms:906", fingerprint = "fp-106", normalizedAddressKey = "+919800001060", pinnedAt = 70L),
                    pinnedRecord("sms:107", fingerprint = null, normalizedAddressKey = "+919800001070", pinnedAt = 80L),
                    pinnedRecord("mms:202", protocol = "mms", fingerprint = null, pinnedAt = 90L),
                )
            val smsFingerprintToId =
                mapOf(
                    "fp-101" to 101L,
                    "fp-102" to 102L,
                    "fp-103" to 103L,
                    "fp-104" to 104L,
                    "fp-106" to 106L,
                )

            resetQueryCounters()
            val restoredCount =
                createRestoreStore().restorePinnedMessagesBatch(
                    items = records,
                    resolveSmsProviderId = { smsFingerprintToId[it] },
                    resolveThreadIdByNormalizedAddress = { key ->
                        when (key) {
                            "+919800001060" -> 5006L
                            "+919800001070" -> 5007L
                            else -> null
                        }
                    },
                )

            assertEquals(4, restoredCount)
            val restored = database.pinnedMessageDao().getAllPinnedMessages().sortedBy { it.pinnedAtEpochMillis }
            assertEquals(
                listOf("sms:101" to 1001L, "mms:201" to 2001L, "sms:105" to 4005L, "sms:106" to 5006L),
                restored.map { it.messageId to it.threadId },
            )
            assertEquals(2, tombstoneQueryCount.get())
            assertEquals(2, messageMetaQueryCount.get())
            assertEquals(1, smsProvider.queryCount.get())
            assertEquals(1, mmsProvider.queryCount.get())
            assertFalse(smsProvider.queriedIds.contains(102L))
            assertFalse(smsProvider.queriedIds.contains(103L))
            assertFalse(smsProvider.queriedIds.contains(104L))
            assertFalse(mmsProvider.queriedIds.contains(202L))
        }

    @Test
    fun `restorePinnedMessagesBatch handles over 500 pins with bounded Room and ContentResolver queries`() =
        runBlocking {
            val smsCount = 550
            val mmsCount = 10
            val smsSeed = (1..smsCount).map { idx -> idx.toLong() to (10_000L + idx) }
            val mmsSeed = (1..mmsCount).map { idx -> (20_000L + idx) to (30_000L + idx) }
            smsProvider.seed(*smsSeed.toTypedArray())
            mmsProvider.seed(*mmsSeed.toTypedArray())

            val smsFingerprintToId = (1..smsCount).associate { idx -> "fp-sms-$idx" to idx.toLong() }
            val records =
                (1..smsCount).map { idx ->
                    pinnedRecord("sms:${100_000 + idx}", fingerprint = "fp-sms-$idx", pinnedAt = idx.toLong())
                } +
                    (1..mmsCount).map { idx ->
                        pinnedRecord(
                            messageId = "mms:${20_000L + idx}",
                            protocol = "mms",
                            fingerprint = null,
                            pinnedAt = (smsCount + idx).toLong(),
                        )
                    }

            resetQueryCounters()
            val restoredCount =
                createRestoreStore().restorePinnedMessagesBatch(
                    items = records,
                    resolveSmsProviderId = { smsFingerprintToId[it] },
                    resolveThreadIdByNormalizedAddress = { null },
                )

            assertEquals(smsCount + mmsCount, restoredCount)
            val restoredById = database.pinnedMessageDao().getAllPinnedMessages().associateBy { it.messageId }
            assertEquals(10_001L, restoredById["sms:1"]?.threadId)
            assertEquals(10_550L, restoredById["sms:550"]?.threadId)
            assertEquals(30_010L, restoredById["mms:20010"]?.threadId)

            assertEquals(3, tombstoneQueryCount.get())
            assertEquals(3, messageMetaQueryCount.get())
            assertEquals(3, smsProvider.queryCount.get())
            assertEquals(1, mmsProvider.queryCount.get())
        }

    @Test
    fun `restorePinnedMessagesBatch falls back per-item when ContentProvider fails batch queries`() =
        runBlocking {
            val modes =
                listOf(
                    BatchProviderMode.NULL_ON_BATCH,
                    BatchProviderMode.OMIT_THREAD_ID_ON_BATCH,
                    BatchProviderMode.THROW_ON_IN_CLAUSE,
                )
            for (mode in modes) {
                database.clearAllTables()
                smsProvider.reset(mode)
                smsProvider.seed(1L to 701L, 2L to 702L, 3L to 703L)
                val records =
                    listOf(
                        pinnedRecord("sms:1", fingerprint = "fp-1", pinnedAt = 1L),
                        pinnedRecord("sms:2", fingerprint = "fp-2", pinnedAt = 2L),
                        pinnedRecord("sms:3", fingerprint = "fp-3", pinnedAt = 3L),
                    )

                val restoredCount =
                    createRestoreStore().restorePinnedMessagesBatch(
                        items = records,
                        resolveSmsProviderId = { fp -> fp.removePrefix("fp-").toLongOrNull() },
                        resolveThreadIdByNormalizedAddress = { null },
                    )

                assertEquals("mode=$mode", 3, restoredCount)
                val restored = database.pinnedMessageDao().getAllPinnedMessages().sortedBy { it.pinnedAtEpochMillis }
                assertEquals(
                    "mode=$mode",
                    listOf("sms:1" to 701L, "sms:2" to 702L, "sms:3" to 703L),
                    restored.map { it.messageId to it.threadId },
                )
                assertEquals("mode=$mode", 4, smsProvider.queryCount.get())
            }
        }

    @Test
    fun `pinnedMessages backup batches over 500 mixed SMS and MMS pins with bounded Room queries`() =
        runBlocking {
            val activeSmsCount = 520
            val activeMmsCount = 5
            val entities = mutableListOf<PinnedMessageEntity>()
            for (idx in 1..activeSmsCount) {
                entities +=
                    PinnedMessageEntity(
                        threadId = 1000L + idx,
                        messageId = "sms:$idx",
                        previewText = "sms-$idx",
                        messageTimestampEpochMillis = 1_766_000_000_000L + idx,
                        pinnedAtEpochMillis = 2_000_000L - idx,
                    )
            }
            for (idx in 1..activeMmsCount) {
                entities +=
                    PinnedMessageEntity(
                        threadId = 2000L + idx,
                        messageId = "mms:${9000 + idx}",
                        previewText = "mms-$idx",
                        messageTimestampEpochMillis = 1_766_000_100_000L + idx,
                        pinnedAtEpochMillis = 1_000_000L - idx,
                    )
            }
            entities += PinnedMessageEntity(3001L, "sms:8001", "tombstoned", 1_766_000_200_001L, 500_003L)
            entities += PinnedMessageEntity(3002L, "sms:8002", "vaulted", 1_766_000_200_002L, 500_002L)
            entities += PinnedMessageEntity(3003L, "sms:8003", "multi-row-vaulted", 1_766_000_200_003L, 500_001L)
            entities += PinnedMessageEntity(3004L, "invalid-id", "unparseable", 1_766_000_200_004L, 500_000L)
            database.pinnedMessageDao().pinMessages(entities)

            insertTombstone(MessageProtocol.SMS, 8001L)
            insertMeta(MessageProtocol.SMS, 8002L, threadId = 3002L, state = MessageStorageState.VAULT_OWNED)
            insertMeta(MessageProtocol.SMS, 8003L, threadId = 3003L, state = MessageStorageState.PROVIDER_BACKED)
            insertMeta(MessageProtocol.SMS, 8003L, threadId = 3003L, state = MessageStorageState.TRASH_OWNED)

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_766_000_999_000L,
                )

            resetQueryCounters()
            val emitted = dataSource.pinnedMessages().toList()

            assertEquals(activeSmsCount + activeMmsCount, emitted.size)
            assertEquals("sms:1", emitted.first().messageId)
            assertEquals("mms:9005", emitted.last().messageId)
            val emittedIds = emitted.mapTo(HashSet()) { it.messageId }
            assertFalse("sms:8001" in emittedIds)
            assertFalse("sms:8002" in emittedIds)
            assertFalse("sms:8003" in emittedIds)
            assertFalse("invalid-id" in emittedIds)
            assertTrue(tombstoneQueryCount.get() <= 3)
            assertTrue(messageMetaQueryCount.get() <= 3)
            assertEquals(3, tombstoneQueryCount.get())
            assertEquals(3, messageMetaQueryCount.get())
        }

    private fun createRestoreStore(): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
        )

    private fun pinnedRecord(
        messageId: String,
        protocol: String = "sms",
        fingerprint: String?,
        normalizedAddressKey: String? = null,
        pinnedAt: Long,
    ): PinnedMessageBackupRecord =
        PinnedMessageBackupRecord(
            threadId = 1L,
            normalizedAddressKey = normalizedAddressKey,
            messageId = messageId,
            previewText = "Preview $messageId",
            messageTimestampEpochMillis = 1_766_000_000_000L + pinnedAt,
            pinnedAtEpochMillis = pinnedAt,
            messageFingerprint = fingerprint,
            protocol = protocol,
        )

    private suspend fun insertMeta(
        protocol: MessageProtocol,
        providerId: Long?,
        threadId: Long,
        state: MessageStorageState,
    ): Long =
        database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = "+919800000000",
                protocol = protocol,
                providerMessageId = providerId,
                storageState = state,
                timestampMillis = 1_766_000_000_000L,
                isRead = true,
                displayTitle = "+919800000000",
                previewSummary = "summary",
                createdAtMillis = 1_766_000_000_000L,
                updatedAtMillis = 1_766_000_000_000L,
            ),
        )

    private suspend fun insertTombstone(
        protocol: MessageProtocol,
        suppressedProviderId: Long,
    ) {
        val metaId =
            insertMeta(
                protocol = protocol,
                providerId = null,
                threadId = 9999L,
                state = MessageStorageState.VAULT_OWNED,
            )
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = protocol,
                suppressedProviderId = suppressedProviderId,
                suppressedProviderUri = "content://${protocol.name.lowercase(Locale.ROOT)}/$suppressedProviderId",
                envelopeFingerprint = "fp-tombstone-$suppressedProviderId",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = 1_766_000_000_000L,
            ),
        )
    }

    private fun resetQueryCounters() {
        tombstoneQueryCount.set(0)
        messageMetaQueryCount.set(0)
        smsProvider.queryCount.set(0)
        smsProvider.queriedIds.clear()
        mmsProvider.queryCount.set(0)
        mmsProvider.queriedIds.clear()
    }
}

internal enum class BatchProviderMode {
    BATCH_SUPPORTED,
    NULL_ON_BATCH,
    OMIT_THREAD_ID_ON_BATCH,
    THROW_ON_IN_CLAUSE,
}

internal abstract class BaseBatchThreadContentProvider : ContentProvider() {
    val queryCount = AtomicInteger(0)
    val queriedIds = LinkedHashSet<Long>()
    private val threadIdByMessageId = LinkedHashMap<Long, Long>()
    private var mode: BatchProviderMode = BatchProviderMode.BATCH_SUPPORTED

    fun seed(vararg entries: Pair<Long, Long>) {
        for ((id, threadId) in entries) {
            threadIdByMessageId[id] = threadId
        }
    }

    fun reset(newMode: BatchProviderMode = BatchProviderMode.BATCH_SUPPORTED) {
        threadIdByMessageId.clear()
        queriedIds.clear()
        queryCount.set(0)
        mode = newMode
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        queryCount.incrementAndGet()
        val itemId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        if (itemId != null) {
            queriedIds.add(itemId)
            val cursor = MatrixCursor(arrayOf(Telephony.Sms.THREAD_ID))
            threadIdByMessageId[itemId]?.let { cursor.addRow(arrayOf<Any?>(it)) }
            return cursor
        }
        val requestedIds = selectionArgs?.mapNotNull { it.toLongOrNull() }.orEmpty()
        queriedIds.addAll(requestedIds)
        return buildBatchCursor(requestedIds, selection)
    }

    private fun buildBatchCursor(
        requestedIds: List<Long>,
        selection: String?,
    ): Cursor? {
        if (mode == BatchProviderMode.NULL_ON_BATCH) return null
        if (mode == BatchProviderMode.THROW_ON_IN_CLAUSE) {
            require(selection?.contains(" IN ") != true) { "IN clause unsupported" }
            return MatrixCursor(arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID))
        }
        if (mode == BatchProviderMode.OMIT_THREAD_ID_ON_BATCH) {
            val cursor = MatrixCursor(arrayOf(Telephony.Sms._ID))
            for (id in requestedIds) {
                if (id in threadIdByMessageId) cursor.addRow(arrayOf<Any?>(id))
            }
            return cursor
        }
        val cursor = MatrixCursor(arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID))
        for (id in requestedIds) {
            val threadId = threadIdByMessageId[id] ?: continue
            cursor.addRow(arrayOf<Any?>(id, threadId))
        }
        return cursor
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

internal class BatchAwareSmsProvider : BaseBatchThreadContentProvider()

internal class BatchAwareMmsProvider : BaseBatchThreadContentProvider()
