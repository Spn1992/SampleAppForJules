package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditRetrySyncAndVaultBodyOverrideTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var smsProvider: SyncTestSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        smsProvider = Robolectric.setupContentProvider(SyncTestSmsProvider::class.java, "sms")
        Robolectric.setupContentProvider(EmptyTestMmsProvider::class.java, "mms")
        smsProvider.clear()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `targeted SMS refresh updates thread snippet and re-ingests edited row below watermark without full rescan`() =
        runBlocking {
            val threadId = 101L
            smsProvider.seed(
                SeedSmsRow(
                    id = 10L,
                    threadId = threadId,
                    address = "+15550001111",
                    body = "Older message",
                    type = Telephony.Sms.MESSAGE_TYPE_SENT,
                    dateMs = 1_797_000_000_000L,
                ),
            )
            smsProvider.seed(
                SeedSmsRow(
                    id = 42L,
                    threadId = threadId,
                    address = "+15550001111",
                    body = "Original typo snippet",
                    type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    dateMs = 1_797_000_005_000L,
                ),
            )

            val summaryDao = InMemorySummaryDao()
            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val recordingIngestor = RecordingBatchIngestor()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    batchIngestor = recordingIngestor,
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = summaryDao,
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals("Original typo snippet", initial.single { it.threadKey == "thread:101" }.snippet)
            assertEquals(42L, watermarkStore.getLastSmsId())
            recordingIngestor.ingestedBatches.clear()

            smsProvider.updateRow(
                id = 42L,
                body = "Corrected inbox snippet",
                type = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                dateMs = 1_797_000_020_000L,
            )
            loader.enqueueSmsRowRefresh(42L)

            val refreshed = loader.loadThreadsReadOnly()
            assertEquals("Corrected inbox snippet", refreshed.single { it.threadKey == "thread:101" }.snippet)
            assertEquals(42L, watermarkStore.getLastSmsId())
            val reingested = recordingIngestor.ingestedBatches.flatten()
            assertEquals(listOf("sms:42"), reingested.map { it.smsId })
            assertEquals("Corrected inbox snippet", reingested.single().body)
        }

    @Test
    fun `retryFailedSmsSuspend with bodyOverride reconciles message_meta and message_search_fts in place`() =
        runBlocking {
            val smsId = 42L
            val smsUri =
                smsProvider.seed(
                    SeedSmsRow(
                        id = smsId,
                        threadId = 101L,
                        address = "+15550001111",
                        body = "OriginalOldToken typo",
                        type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                        dateMs = 1_797_000_000_000L,
                    ),
                )
            val dao = db.vaultTrashDao()
            val metaId = seedProviderBackedMeta(dao = dao, smsId = smsId, body = "OriginalOldToken typo")

            val reconciler = createReconciler()
            val sorter = RecordingInboxSorter()
            val transport = RecordingTransportGateway()
            val handler = createHandler(sorter = sorter, transport = transport, reconciler = reconciler)
            val newTimestamp = 1_797_000_099_000L

            val result =
                handler.retryFailedSmsSuspend(
                    smsUri = smsUri,
                    timestampEpochMs = newTimestamp,
                    bodyOverride = "UpdatedNewToken fixed",
                )

            assertTrue("Expected Sent but got $result", result is OutboundSmsResult.Sent)
            assertEquals(listOf(smsId), sorter.refreshedSmsIds)
            assertEquals(1, smsProvider.rowCount())
            val updatedMeta = dao.getMessageMetaById(metaId)
            assertNotNull(updatedMeta)
            assertEquals("UpdatedNewToken fixed", updatedMeta!!.previewSummary)
            assertEquals(newTimestamp, updatedMeta.timestampMillis)
            assertEquals(listOf(metaId), dao.searchProviderBackedMessages("UpdatedNewToken").map { it.messageMetaId })
            assertTrue("Old token should be removed from FTS", dao.searchProviderBackedMessages("OriginalOldToken").isEmpty())
        }

    @Test
    fun `retryFailedSmsSuspend forwards bodyOverride to Vault SMS without touching public provider or FTS`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val metaId = seedVaultFailedSms(dao, body = "OriginalVaultSecret")
            val vaultUri = VaultSmsUriContract.buildUri(metaId)
            val transport = RecordingTransportGateway()
            val handler = createHandler(sorter = RecordingInboxSorter(), transport = transport)

            val result =
                handler.retryFailedSmsSuspend(
                    smsUri = vaultUri,
                    timestampEpochMs = 1_797_000_050_000L,
                    bodyOverride = "EditedVaultSecret",
                )

            assertTrue("Expected Sent but got $result", result is OutboundSmsResult.Sent)
            assertEquals(listOf("+15559990000" to "EditedVaultSecret"), transport.sentMessages)
            assertEquals("EditedVaultSecret", dao.getArchivedSms(metaId)?.body)
            assertEquals("EditedVaultSecret", dao.getMessageMetaById(metaId)?.previewSummary)
            assertEquals("Zero public provider rows may be written for Vault SMS", 0, smsProvider.rowCount())
            assertTrue("Vault SMS must never appear in FTS", dao.searchProviderBackedMessages("EditedVaultSecret").isEmpty())
        }

    @Test
    fun `retryFailedSmsSuspend reports persistedBodyOverride accurately for pre and post persistence failures`() =
        runBlocking {
            val dao = db.vaultTrashDao()
            val vaultMetaId = seedVaultFailedSms(dao, body = "VaultOriginal")
            val vaultUri = VaultSmsUriContract.buildUri(vaultMetaId)

            val blankResult =
                createHandler(sorter = RecordingInboxSorter(), transport = RecordingTransportGateway())
                    .retryFailedSmsSuspend(smsUri = vaultUri, bodyOverride = "   ")
            assertTrue(blankResult is OutboundSmsResult.Failed && !blankResult.persistedBodyOverride)
            assertEquals("VaultOriginal", dao.getArchivedSms(vaultMetaId)?.body)

            val inactiveSimResult =
                createHandler(
                    sorter = RecordingInboxSorter(),
                    transport = RecordingTransportGateway(),
                    activeSimProvider = NoActiveSimsProvider,
                ).retryFailedSmsSuspend(smsUri = vaultUri, bodyOverride = "EditedBeforeSimFail")
            assertTrue(inactiveSimResult is OutboundSmsResult.Failed && !inactiveSimResult.persistedBodyOverride)
            assertEquals("VaultOriginal", dao.getArchivedSms(vaultMetaId)?.body)

            val throwingTransport = RecordingTransportGateway(throwOnSend = IllegalStateException("radio fail"))
            val postPersistVaultFail =
                createHandler(sorter = RecordingInboxSorter(), transport = throwingTransport)
                    .retryFailedSmsSuspend(smsUri = vaultUri, bodyOverride = "PersistedVaultEdit")
            assertTrue(postPersistVaultFail is OutboundSmsResult.Failed && postPersistVaultFail.persistedBodyOverride)
            assertEquals("PersistedVaultEdit", dao.getArchivedSms(vaultMetaId)?.body)

            val smsUri =
                smsProvider.seed(
                    SeedSmsRow(
                        id = 88L,
                        threadId = 202L,
                        address = "+15550002222",
                        body = "StandardOriginal",
                        type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                        dateMs = 1_797_000_000_000L,
                    ),
                )
            val postPersistStdFail =
                createHandler(sorter = RecordingInboxSorter(), transport = throwingTransport)
                    .retryFailedSmsSuspend(smsUri = smsUri, bodyOverride = "PersistedStandardEdit")
            assertTrue(postPersistStdFail is OutboundSmsResult.Failed && postPersistStdFail.persistedBodyOverride)
            assertEquals("PersistedStandardEdit", smsProvider.rowBody(88L))
        }

    private suspend fun seedProviderBackedMeta(
        dao: VaultTrashDao,
        smsId: Long,
        body: String,
    ): Long {
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 101L,
                    address = "+15550001111",
                    normalizedAddress = "+15550001111",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = smsId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 1_797_000_000_000L,
                    isRead = true,
                    displayTitle = "+15550001111",
                    previewSummary = body,
                    isOutbound = true,
                    createdAtMillis = 1_797_000_000_000L,
                    updatedAtMillis = 1_797_000_000_000L,
                ),
            )
        dao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = metaId,
                senderAddress = "+15550001111",
                displayTitle = "+15550001111",
                searchableBody = body,
            ),
        )
        return metaId
    }

    private suspend fun seedVaultFailedSms(
        dao: VaultTrashDao,
        body: String,
    ): Long =
        dao.insertVaultOutboundSmsAtomic(
            meta =
                MessageMetaEntity(
                    threadId = 700L,
                    address = "+15559990000",
                    normalizedAddress = "+15559990000",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_797_000_000_000L,
                    isRead = true,
                    displayTitle = "+15559990000",
                    previewSummary = body,
                    isOutbound = true,
                    createdAtMillis = 1_797_000_000_000L,
                    updatedAtMillis = 1_797_000_000_000L,
                ),
            smsEnvelope =
                ArchivedSmsEnvelopeEntity(
                    messageMetaId = 0L,
                    originalProviderId = 0L,
                    originalThreadId = 700L,
                    address = "+15559990000",
                    body = body,
                    subject = null,
                    serviceCenter = null,
                    dateMillis = 1_797_000_000_000L,
                    dateSentMillis = 0L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    read = true,
                    seen = true,
                    status = Telephony.Sms.STATUS_NONE,
                    subId = 1,
                    errorCode = 1,
                    protocolId = 0,
                    replyPathPresent = false,
                    locked = false,
                    creator = null,
                    person = null,
                ),
        )

    private fun createReconciler(): TelephonySyncReconciler {
        val gateway = AndroidTelephonyProviderGateway(context)
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = gateway,
                attachmentCrypto = crypto,
                ioDispatcher = Dispatchers.Unconfined,
            )
        return TelephonySyncReconciler(
            dao = dao,
            providerGateway = gateway,
            stateMachine = stateMachine,
            ioDispatcher = Dispatchers.Unconfined,
            runInTransaction = { block -> db.withTransaction { block() } },
        )
    }

    private fun createHandler(
        sorter: BackgroundInboxSorter,
        transport: RecordingTransportGateway,
        reconciler: TelephonySyncReconciler? = null,
        activeSimProvider: ActiveSimProvider = SingleSimProvider(1),
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = transport,
            notificationDispatcher = NoOpNotificationDispatcher,
            providerStore = TelephonySmsProviderStore(context, sorter),
            smsRoleController = HeldSmsRoleController,
            preferenceReader = TelephonyMetadataPreferenceReader(context, null),
            activeSimProvider = activeSimProvider,
            vaultTrashDaoProvider = { db.vaultTrashDao() },
            telephonySyncReconcilerProvider = reconciler?.let { { it } },
        )

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                    override suspend fun markOnboardingCompleted() = Unit
                },
            smsRoleController = HeldSmsRoleController,
        )

    private class RecordingInboxSorter : BackgroundInboxSorter {
        val refreshedSmsIds = CopyOnWriteArrayList<Long>()
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshSmsRowInPlaceIfAuthorized(smsId: Long) {
            refreshedSmsIds += smsId
        }
    }

    private class RecordingBatchIngestor : TelephonySmsBatchIngestor {
        val ingestedBatches = CopyOnWriteArrayList<List<IngestedTelephonyMessage>>()

        override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
            ingestedBatches += messages
            return emptyMap()
        }
    }

    private class InMemorySummaryDao : InboxThreadSummaryDao {
        private val map = linkedMapOf<String, InboxThreadSummaryEntity>()

        override suspend fun getAll(): List<InboxThreadSummaryEntity> = map.values.sortedByDescending { it.timestampEpochMs }

        override suspend fun countAll(): Int = map.size

        override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) {
            for (entry in summaries) {
                map[entry.threadKey] = entry
            }
        }

        override suspend fun updateUnreadCount(
            threadKey: String,
            unreadCount: Int,
            updatedAtEpochMs: Long,
        ) {
            val current = map[threadKey] ?: return
            map[threadKey] = current.copy(unreadCount = unreadCount, updatedAtEpochMs = updatedAtEpochMs)
        }

        override suspend fun clearAll() {
            map.clear()
        }
    }

    private class RecordingTransportGateway(
        private val throwOnSend: Throwable? = null,
    ) : SmsTransportGateway {
        val sentMessages = CopyOnWriteArrayList<Pair<String, String>>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            throwOnSend?.let { throw it }
            sentMessages += destinationAddress to body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class SingleSimProvider(
        private val subId: Int,
    ) : ActiveSimProvider {
        override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(subId, 0, "SIM 1", "Test", isDefaultSms = true))

        override fun getDefaultSmsSubscriptionId(): Int = subId

        override fun hasReadPhoneStatePermission(): Boolean = true
    }

    private object NoActiveSimsProvider : ActiveSimProvider {
        override fun getActiveSims(): List<ActiveSimSlot> = emptyList()

        override fun getDefaultSmsSubscriptionId(): Int = -1

        override fun hasReadPhoneStatePermission(): Boolean = true
    }

    private object HeldSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private object NoOpNotificationDispatcher : SmsNotificationDispatcher {
        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) = Unit

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    class EmptyTestMmsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }

    class SyncTestSmsProvider : ContentProvider() {
        private val lock = Any()
        private val rows = linkedMapOf<Long, ContentValues>()

        fun clear() = synchronized(lock) { rows.clear() }

        fun rowCount(): Int = synchronized(lock) { rows.size }

        fun rowBody(id: Long): String? = synchronized(lock) { rows[id]?.getAsString(Telephony.Sms.BODY) }

        fun seed(row: SeedSmsRow): Uri {
            synchronized(lock) {
                rows[row.id] =
                    ContentValues().apply {
                        put(BaseColumns._ID, row.id)
                        put(Telephony.Sms.THREAD_ID, row.threadId)
                        put(Telephony.Sms.ADDRESS, row.address)
                        put(Telephony.Sms.BODY, row.body)
                        put(Telephony.Sms.DATE, row.dateMs)
                        put(Telephony.Sms.DATE_SENT, 0L)
                        put(Telephony.Sms.TYPE, row.type)
                        put(Telephony.Sms.READ, 1)
                        put(Telephony.Sms.SEEN, 1)
                        put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
                        put(Telephony.Sms.SUBSCRIPTION_ID, 1)
                        put(Telephony.Sms.ERROR_CODE, 0)
                    }
            }
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, row.id)
        }

        fun updateRow(
            id: Long,
            body: String,
            type: Int,
            dateMs: Long,
        ) {
            synchronized(lock) {
                rows[id]?.apply {
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.TYPE, type)
                    put(Telephony.Sms.DATE, dateMs)
                }
            }
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection ?: arrayOf(
                    BaseColumns._ID,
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
                    Telephony.Sms.ERROR_CODE,
                )
            val cursor = MatrixCursor(cols)
            synchronized(lock) {
                val matched = matchRowsLocked(uri, selection, selectionArgs)
                for ((rowId, cv) in matched.sortedBy { it.first }) {
                    cursor.addRow(
                        Array<Any?>(cols.size) { idx ->
                            val col = cols[idx]
                            if (col == BaseColumns._ID) rowId else cv.get(col)
                        },
                    )
                }
            }
            return cursor
        }

        private fun matchRowsLocked(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<Pair<Long, ContentValues>> {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            if (id != null && id > 0L) {
                return listOfNotNull(rows[id]?.let { id to it })
            }
            val args = selectionArgs ?: return rows.entries.map { it.key to it.value }
            return when {
                selection?.contains(" IN (") == true -> {
                    val idSet = args.mapNotNull { it.toLongOrNull() }.toSet()
                    rows.entries.filter { it.key in idSet }.map { it.key to it.value }
                }
                selection?.contains("> ?") == true -> {
                    val after = args.firstOrNull()?.toLongOrNull() ?: 0L
                    rows.entries.filter { it.key > after }.map { it.key to it.value }
                }
                selection?.contains("= ?") == true -> {
                    val expected = args.firstOrNull()?.toIntOrNull()
                    rows.entries.filter { it.value.getAsInteger(Telephony.Sms.TYPE) == expected }.map { it.key to it.value }
                }
                else -> rows.entries.map { it.key to it.value }
            }
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 999L)

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            synchronized(lock) {
                val existing = rows[id] ?: return 0
                if (selection != null && selection.contains(Telephony.Sms.TYPE)) {
                    val expectedType = selectionArgs?.firstOrNull()?.toIntOrNull()
                    if (existing.getAsInteger(Telephony.Sms.TYPE) != expectedType) return 0
                }
                if (values != null) {
                    existing.putAll(values)
                }
                return 1
            }
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }

    data class SeedSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val type: Int,
        val dateMs: Long,
    )
}
