package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class ReadStateWriteThroughAndReconciliationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private val nowMillis = 1_765_500_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `markThreadAsRead, markThreadsAsRead, markThreadAsUnread, and markThreadsAsUnread write through to message_meta`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(ReadStateSyncSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(ReadStateSyncMmsProvider::class.java, "mms")
            smsProvider.rows.clear()
            mmsProvider.rows.clear()

            smsProvider.rows += SyncSmsRow(id = 1L, threadId = 10L, address = "+919800000001", dateMs = nowMillis - 20_000L, read = 0)
            smsProvider.rows += SyncSmsRow(id = 2L, threadId = 10L, address = "+919800000001", dateMs = nowMillis - 10_000L, read = 0)
            smsProvider.rows += SyncSmsRow(id = 3L, threadId = 0L, address = "AX-BANK-S", dateMs = nowMillis - 5_000L, read = 0)
            mmsProvider.rows += SyncMmsRow(id = 201L, threadId = 20L, dateSec = (nowMillis - 3_000L) / 1000L, read = 0)

            val metaSms1 =
                seedMeta(threadId = 10L, address = "+919800000001", protocol = MessageProtocol.SMS, providerId = 1L, isRead = false)
            val metaSms2 =
                seedMeta(threadId = 10L, address = "+919800000001", protocol = MessageProtocol.SMS, providerId = 2L, isRead = false)
            val metaFallback =
                seedMeta(threadId = 0L, address = "AX-BANK-S", protocol = MessageProtocol.SMS, providerId = 3L, isRead = false)
            val metaMms =
                seedMeta(threadId = 20L, address = "+919800000002", protocol = MessageProtocol.MMS, providerId = 201L, isRead = false)
            val metaVaulted =
                seedMeta(
                    threadId = 10L,
                    address = "+919800000001",
                    protocol = MessageProtocol.SMS,
                    providerId = 99L,
                    isRead = false,
                    storageState = MessageStorageState.VAULT_OWNED,
                )

            val dispatcher = StandardTestDispatcher(testScheduler)
            val repo = buildRepository(dispatcher = dispatcher, roleHeld = true, unlocked = true)

            assertTrue(repo.markThreadAsRead(threadId = 10L, fallbackAddress = "+919800000001") > 0)
            assertTrue(db.vaultTrashDao().getMessageMetaById(metaSms1)!!.isRead)
            assertTrue(db.vaultTrashDao().getMessageMetaById(metaSms2)!!.isRead)
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaVaulted)!!.isRead)

            assertTrue(
                repo.markThreadsAsRead(
                    listOf(
                        ThreadReadTarget(threadId = 20L, fallbackAddress = null),
                        ThreadReadTarget(threadId = -1L, fallbackAddress = "AX-BANK-S"),
                    ),
                ) > 0,
            )
            assertTrue(db.vaultTrashDao().getMessageMetaById(metaMms)!!.isRead)
            assertTrue(db.vaultTrashDao().getMessageMetaById(metaFallback)!!.isRead)

            // Mark thread 10 unread -> only latest inbound SMS (id = 2) becomes isRead = false
            assertEquals(1, repo.markThreadAsUnread(threadId = 10L, fallbackAddress = "+919800000001"))
            assertTrue(db.vaultTrashDao().getMessageMetaById(metaSms1)!!.isRead)
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaSms2)!!.isRead)

            // Mark thread 20 (MMS) and fallback address AX-BANK-S unread in bulk
            assertEquals(
                2,
                repo.markThreadsAsUnread(
                    listOf(
                        ThreadReadTarget(threadId = 20L, fallbackAddress = null),
                        ThreadReadTarget(threadId = -1L, fallbackAddress = "AX-BANK-S"),
                    ),
                ),
            )
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaMms)!!.isRead)
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaFallback)!!.isRead)
        }

    @Test
    fun `write-through skips SQLCipher safely when Direct Boot locked or ROLE_SMS not held`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(ReadStateSyncSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(ReadStateSyncMmsProvider::class.java, "mms")
            smsProvider.rows.clear()
            mmsProvider.rows.clear()
            smsProvider.rows += SyncSmsRow(id = 5L, threadId = 50L, address = "+919800000050", dateMs = nowMillis, read = 0)
            val metaId =
                seedMeta(threadId = 50L, address = "+919800000050", protocol = MessageProtocol.SMS, providerId = 5L, isRead = false)

            val dispatcher = StandardTestDispatcher(testScheduler)
            val daoInvocations = AtomicInteger(0)

            // ROLE_SMS not held -> zero provider updates and zero DAO calls
            val noRoleRepo =
                buildRepository(
                    dispatcher = dispatcher,
                    roleHeld = false,
                    unlocked = true,
                    daoProvider = {
                        daoInvocations.incrementAndGet()
                        db.vaultTrashDao()
                    },
                )
            assertEquals(0, noRoleRepo.markThreadAsRead(threadId = 50L, fallbackAddress = "+919800000050"))
            assertEquals(0, daoInvocations.get())
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaId)!!.isRead)

            // Direct Boot locked -> provider updates succeed, SQLCipher is NOT touched
            val lockedRepo =
                buildRepository(
                    dispatcher = dispatcher,
                    roleHeld = true,
                    unlocked = false,
                    daoProvider = {
                        daoInvocations.incrementAndGet()
                        db.vaultTrashDao()
                    },
                )
            assertEquals(1, lockedRepo.markThreadAsRead(threadId = 50L, fallbackAddress = "+919800000050"))
            assertEquals(0, daoInvocations.get())
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaId)!!.isRead)
        }

    @Test
    fun `NotificationActionReceiver ACTION_MARK_AS_READ updates message_meta when unlocked and skips when locked`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(ReadStateSyncSmsProvider::class.java, "sms")
            smsProvider.rows.clear()
            smsProvider.rows += SyncSmsRow(id = 7L, threadId = 70L, address = "+919800000070", dateMs = nowMillis, read = 0)
            val metaId =
                seedMeta(threadId = 70L, address = "+919800000070", protocol = MessageProtocol.SMS, providerId = 7L, isRead = false)

            val dispatcher = StandardTestDispatcher(testScheduler)
            val unlockedAuth = VaultAuthSessionManager(UnlockedPinStoreStub)
            val noOpDispatcher = NoOpNotificationDispatcherStub
            val intent =
                Intent(NotificationActionContract.ACTION_MARK_AS_READ).apply {
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 70L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919800000070")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 700)
                }

            // Locked user -> skipped cleanly
            val lockedReceiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = buildRepository(dispatcher = dispatcher, roleHeld = true, unlocked = false),
                    notificationDispatcherOverride = noOpDispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuth,
                    asyncDispatcher = dispatcher,
                    vaultTrashDaoOverride = db.vaultTrashDao(),
                    userUnlockedOverride = { false },
                )
            lockedReceiver.onReceive(context, intent)
            dispatcher.scheduler.advanceUntilIdle()
            lockedReceiver.lastAsyncJob?.join()
            assertFalse(db.vaultTrashDao().getMessageMetaById(metaId)!!.isRead)

            // Unlocked user (with threadRepositoryOverride lacking daoProvider, exercising receiver fallback sync)
            val unlockedReceiver =
                NotificationActionReceiver(
                    threadRepositoryOverride =
                        buildRepository(
                            dispatcher = dispatcher,
                            roleHeld = true,
                            unlocked = true,
                            daoProvider = null,
                        ),
                    notificationDispatcherOverride = noOpDispatcher,
                    vaultAuthSessionManagerOverride = unlockedAuth,
                    asyncDispatcher = dispatcher,
                    vaultTrashDaoOverride = db.vaultTrashDao(),
                    userUnlockedOverride = { true },
                )
            unlockedReceiver.onReceive(context, intent)
            dispatcher.scheduler.advanceUntilIdle()
            unlockedReceiver.lastAsyncJob?.join()
            assertTrue(db.vaultTrashDao().getMessageMetaById(metaId)!!.isRead)
        }

    @Test
    @Suppress("LongMethod")
    fun `TelephonySyncReconciler reconciles SMS and MMS unread set when zero provider rows are deleted`() =
        runTest {
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = db.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { nowMillis },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = db.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { nowMillis },
                )

            val sms1 = provider.seedSms(address = "+919800000011", body = "Initially unread SMS", read = false)
            val sms2 = provider.seedSms(address = "+919800000012", body = "Initially read SMS", read = true)
            val mms1 =
                provider.seedGroupMms(
                    subject = "MMS 1",
                    addresses = listOf(MmsAddressEntry(0, "+919800000013", MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(seq = 0, contentType = "text/plain", textContent = "MMS unread"),
                        ),
                    dateSeconds = nowMillis / 1000L,
                    read = false,
                )
            val mms2 =
                provider.seedGroupMms(
                    subject = "MMS 2",
                    addresses = listOf(MmsAddressEntry(0, "+919800000014", MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(seq = 0, contentType = "text/plain", textContent = "MMS read"),
                        ),
                    dateSeconds = nowMillis / 1000L + 1L,
                    read = true,
                )

            val initial = reconciler.reconcileWithProvider()
            assertEquals(4, initial.importedProviderMessages)
            assertFalse(db.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, sms1)!!.isRead)
            assertTrue(db.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, sms2)!!.isRead)
            assertFalse(db.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, mms1)!!.isRead)
            assertTrue(db.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, mms2)!!.isRead)

            // Flip read states in provider with ZERO deletions
            provider.setSmsRead(sms1, read = true)
            provider.setSmsRead(sms2, read = false)
            provider.setMmsRead(mms1, read = true)
            provider.setMmsRead(mms2, read = false)

            val second = reconciler.reconcileWithProvider()
            assertEquals(0, second.importedProviderMessages)
            assertEquals(0, second.prunedExternallyDeletedProviderMessages)
            assertTrue(db.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, sms1)!!.isRead)
            assertFalse(db.vaultTrashDao().findByProviderMessage(MessageProtocol.SMS, sms2)!!.isRead)
            assertTrue(db.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, mms1)!!.isRead)
            assertFalse(db.vaultTrashDao().findByProviderMessage(MessageProtocol.MMS, mms2)!!.isRead)
        }

    @Test
    fun `AndroidTelephonyProviderGateway listUnreadSmsProviderIds and listUnreadMmsProviderIds query READ = 0`() {
        val smsProvider = Robolectric.setupContentProvider(ReadStateSyncSmsProvider::class.java, "sms")
        val mmsProvider = Robolectric.setupContentProvider(ReadStateSyncMmsProvider::class.java, "mms")
        smsProvider.rows.clear()
        mmsProvider.rows.clear()

        smsProvider.rows += SyncSmsRow(id = 11L, threadId = 1L, address = "+911", dateMs = nowMillis, read = 0)
        smsProvider.rows += SyncSmsRow(id = 12L, threadId = 1L, address = "+911", dateMs = nowMillis, read = 1)
        mmsProvider.rows += SyncMmsRow(id = 21L, threadId = 2L, dateSec = nowMillis / 1000L, read = 0)
        mmsProvider.rows += SyncMmsRow(id = 22L, threadId = 2L, dateSec = nowMillis / 1000L, read = 1)

        val gateway = AndroidTelephonyProviderGateway(context)
        assertEquals(setOf(11L), gateway.listUnreadSmsProviderIds())
        assertEquals(setOf(21L), gateway.listUnreadMmsProviderIds())
    }

    private fun buildRepository(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        roleHeld: Boolean,
        unlocked: Boolean,
        daoProvider: (() -> com.mysmsapp.privatesms.core.database.VaultTrashDao?)? = { db.vaultTrashDao() },
    ): AndroidTelephonyThreadRepository {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = roleHeld

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = dispatcher,
            )
        return AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
            vaultTrashDaoProvider = daoProvider,
            isUserUnlocked = { unlocked },
        )
    }

    @Suppress("LongParameterList")
    private suspend fun seedMeta(
        threadId: Long,
        address: String,
        protocol: MessageProtocol,
        providerId: Long,
        isRead: Boolean,
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long =
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                protocol = protocol,
                providerMessageId = providerId,
                storageState = storageState,
                timestampMillis = nowMillis + providerId,
                isRead = isRead,
                displayTitle = address,
                previewSummary = "Preview $providerId",
                createdAtMillis = nowMillis,
                updatedAtMillis = nowMillis,
            ),
        )
}

private object UnlockedPinStoreStub : VaultPinStore {
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

    override fun read(): VaultPinRecord = VaultPinRecord(appLockEnabled = false)

    override fun write(record: VaultPinRecord) = Unit

    override fun clear() = Unit
}

private object NoOpNotificationDispatcherStub : SmsNotificationDispatcher {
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

    override fun appendInlineReply(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long?,
        subId: Int,
        senderDisplayName: String?,
    ) = Unit

    override fun cancelThreadNotification(notificationId: Int) = Unit
}

data class SyncSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val dateMs: Long,
    var read: Int,
    val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
)

data class SyncMmsRow(
    val id: Long,
    val threadId: Long,
    val dateSec: Long,
    var read: Int,
    val msgBox: Int = Telephony.Mms.MESSAGE_BOX_INBOX,
)

@Suppress("CyclomaticComplexMethod")
class ReadStateSyncSmsProvider : ContentProvider() {
    val rows = mutableListOf<SyncSmsRow>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            projection ?: arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.READ)
        var filtered = rows.toList()
        if (selection?.contains("${Telephony.Sms.READ} = 0") == true) {
            filtered = filtered.filter { it.read == 0 }
        }
        if (selection?.contains("${Telephony.Sms.THREAD_ID} IN") == true && selectionArgs != null) {
            val tids = selectionArgs.dropLast(1).mapNotNull { it.toLongOrNull() }.toSet()
            filtered = filtered.filter { it.threadId in tids }
        } else if (selection?.contains("${Telephony.Sms.THREAD_ID} = ?") == true && selectionArgs?.isNotEmpty() == true) {
            val tid = selectionArgs[0].toLongOrNull()
            filtered = filtered.filter { it.threadId == tid }
        } else if (selection?.contains("${Telephony.Sms.ADDRESS} = ?") == true && selectionArgs?.isNotEmpty() == true) {
            val addr = selectionArgs[0]
            filtered = filtered.filter { it.address.equals(addr, ignoreCase = true) }
        }
        if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
            filtered = filtered.sortedByDescending { it.dateMs }
        }
        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        Telephony.Sms._ID -> row.id
                        Telephony.Sms.THREAD_ID -> row.threadId
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.DATE -> row.dateMs
                        Telephony.Sms.READ -> row.read
                        Telephony.Sms.TYPE -> row.type
                        else -> null
                    }
                },
            )
        }
        return cursor
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val readValue = values?.getAsInteger(Telephony.Sms.READ) ?: return 0
        val rowIdFromUri = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        val targets =
            when {
                rowIdFromUri != null -> rows.filter { it.id == rowIdFromUri }
                selection?.contains("${Telephony.Sms._ID} IN") == true && selectionArgs != null -> {
                    val ids = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
                    rows.filter { it.id in ids }
                }
                selection?.contains("${Telephony.Sms.THREAD_ID} IN") == true && selectionArgs != null -> {
                    val tids = selectionArgs.dropLast(1).mapNotNull { it.toLongOrNull() }.toSet()
                    rows.filter { it.threadId in tids && (readValue == 0 || it.read == 0) }
                }
                selection?.contains("${Telephony.Sms.THREAD_ID} = ?") == true && selectionArgs?.isNotEmpty() == true -> {
                    val tid = selectionArgs[0].toLongOrNull()
                    rows.filter { it.threadId == tid && (readValue == 0 || it.read == 0) }
                }
                selection?.contains("${Telephony.Sms.ADDRESS} IN") == true && selectionArgs != null -> {
                    val addrs = selectionArgs.dropLast(1).map { it.lowercase() }.toSet()
                    rows.filter { it.address.lowercase() in addrs && (readValue == 0 || it.read == 0) }
                }
                selection?.contains("${Telephony.Sms.ADDRESS} = ?") == true && selectionArgs?.isNotEmpty() == true -> {
                    val addr = selectionArgs[0]
                    rows.filter { it.address.equals(addr, ignoreCase = true) && (readValue == 0 || it.read == 0) }
                }
                else -> emptyList()
            }
        targets.forEach { it.read = readValue }
        return targets.size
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
}

@Suppress("CyclomaticComplexMethod")
class ReadStateSyncMmsProvider : ContentProvider() {
    val rows = mutableListOf<SyncMmsRow>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection ?: arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE, Telephony.Mms.READ)
        var filtered = rows.toList()
        if (selection?.contains("${Telephony.Mms.READ} = 0") == true) {
            filtered = filtered.filter { it.read == 0 }
        }
        if (selection?.contains("${Telephony.Mms.THREAD_ID} IN") == true && selectionArgs != null) {
            val tids = selectionArgs.dropLast(1).mapNotNull { it.toLongOrNull() }.toSet()
            filtered = filtered.filter { it.threadId in tids }
        } else if (selection?.contains("${Telephony.Mms.THREAD_ID} = ?") == true && selectionArgs?.isNotEmpty() == true) {
            val tid = selectionArgs[0].toLongOrNull()
            filtered = filtered.filter { it.threadId == tid }
        }
        if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
            filtered = filtered.sortedByDescending { it.dateSec }
        }
        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        BaseColumns._ID -> row.id
                        Telephony.Mms.THREAD_ID -> row.threadId
                        Telephony.Mms.DATE -> row.dateSec
                        Telephony.Mms.READ -> row.read
                        Telephony.Mms.MESSAGE_BOX -> row.msgBox
                        else -> null
                    }
                },
            )
        }
        return cursor
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val readValue = values?.getAsInteger(Telephony.Mms.READ) ?: return 0
        val rowIdFromUri = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        val targets =
            when {
                rowIdFromUri != null -> rows.filter { it.id == rowIdFromUri }
                selection?.contains("${BaseColumns._ID} IN") == true && selectionArgs != null -> {
                    val ids = selectionArgs.mapNotNull { it.toLongOrNull() }.toSet()
                    rows.filter { it.id in ids }
                }
                selection?.contains("${Telephony.Mms.THREAD_ID} IN") == true && selectionArgs != null -> {
                    val tids = selectionArgs.dropLast(1).mapNotNull { it.toLongOrNull() }.toSet()
                    rows.filter { it.threadId in tids && (readValue == 0 || it.read == 0) }
                }
                selection?.contains("${Telephony.Mms.THREAD_ID} = ?") == true && selectionArgs?.isNotEmpty() == true -> {
                    val tid = selectionArgs[0].toLongOrNull()
                    rows.filter { it.threadId == tid && (readValue == 0 || it.read == 0) }
                }
                else -> emptyList()
            }
        targets.forEach { it.read = readValue }
        return targets.size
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
}
