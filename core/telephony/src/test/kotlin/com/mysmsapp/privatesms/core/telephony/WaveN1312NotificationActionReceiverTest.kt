package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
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
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1312NotificationActionReceiverTest {
    private lateinit var context: Context
    private lateinit var smsProvider: WaveN1312SmsProvider
    private lateinit var privacyDb: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider = Robolectric.setupContentProvider(WaveN1312SmsProvider::class.java, "sms")
        privacyDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(privacyDb.vaultTrashDao())
    }

    @After
    fun tearDown() {
        privacyDb.close()
    }

    @Test
    fun `ACTION_MARK_ALL_AS_READ marks snapshot threads read in provider and message_meta and preserves discreet vault alert`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val threadRepo = createThreadRepo(dispatcher)
            val manager = context.getSystemService(NotificationManager::class.java)!!

            val metaId1 = seedUnreadProviderAndMeta(id = 1L, threadId = 101L, address = "+15550001001", body = "Hi 1", name = "Alice")
            val metaId2 = seedUnreadProviderAndMeta(id = 2L, threadId = 102L, address = "+15550001002", body = "Hi 2", name = "Bob")

            notifications.notifyIncomingSms(
                Uri.parse("content://sms/1"),
                "+15550001001",
                "Hi 1",
                threadId = 101L,
                senderDisplayName = "Alice",
            )
            notifications.notifyIncomingSms(
                Uri.parse("content://sms/2"),
                "+15550001002",
                "Hi 2",
                threadId = 102L,
                senderDisplayName = "Bob",
            )
            manager.notify(
                NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID,
                NotificationCompat
                    .Builder(context, NotificationChannelRouter.CHANNEL_VAULT_DISCREET)
                    .setSmallIcon(android.R.drawable.sym_action_chat)
                    .setContentTitle("App Updates")
                    .setContentText("New update available")
                    .build(),
            )

            val summary = shadowOf(manager).getNotification(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID)
            assertNotNull(summary)
            val markAllIntent = shadowOf(summary!!.actions.single().actionIntent).savedIntent

            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(),
                    vaultTrashDaoOverride = privacyDb.vaultTrashDao(),
                    asyncDispatcher = dispatcher,
                )
            receiver.onReceive(context, markAllIntent)
            receiver.lastAsyncJob?.join()

            assertEquals(1, smsProvider.readStateForId(1L))
            assertEquals(1, smsProvider.readStateForId(2L))
            assertTrue(privacyDb.vaultTrashDao().getMessageMetaById(metaId1)!!.isRead)
            assertTrue(privacyDb.vaultTrashDao().getMessageMetaById(metaId2)!!.isRead)
            assertNull(shadowOf(manager).getNotification(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID))
            assertNotNull(shadowOf(manager).getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID))
        }

    private suspend fun seedUnreadProviderAndMeta(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        name: String,
    ): Long {
        smsProvider.seedInboxMessage(id = id, threadId = threadId, address = address, body = body)
        return privacyDb.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                protocol = MessageProtocol.SMS,
                providerMessageId = id,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = id * 1_000L,
                isRead = false,
                displayTitle = name,
                previewSummary = body,
                createdAtMillis = id * 1_000L,
                updatedAtMillis = id * 1_000L,
            ),
        )
    }

    @Test
    fun `ACTION_MARK_ALL_AS_READ fails closed when whole-app lock or Direct Boot lock is active`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val threadRepo = createThreadRepo(dispatcher)
            smsProvider.seedInboxMessage(id = 3L, threadId = 103L, address = "+15550001003", body = "Locked")

            val intent =
                Intent(NotificationActionContract.ACTION_MARK_ALL_AS_READ).apply {
                    putExtra(NotificationActionContract.EXTRA_MARK_ALL_THREAD_IDS, longArrayOf(103L))
                    putExtra(NotificationActionContract.EXTRA_MARK_ALL_SENDERS, arrayOf("+15550001003"))
                    putExtra(NotificationActionContract.EXTRA_MARK_ALL_NOTIFICATION_IDS, intArrayOf(3001))
                }

            val lockedSession =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val appLockedReceiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = lockedSession,
                    asyncDispatcher = dispatcher,
                )
            appLockedReceiver.onReceive(context, intent)
            appLockedReceiver.lastAsyncJob?.join()
            assertEquals(0, smsProvider.readStateForId(3L))

            val directBootReceiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(),
                    userUnlockedOverride = { false },
                    asyncDispatcher = dispatcher,
                )
            directBootReceiver.onReceive(context, intent)
            directBootReceiver.lastAsyncJob?.join()
            assertEquals(0, smsProvider.readStateForId(3L))
        }

    @Test
    fun `ACTION_RETRY_FAILED_SMS resends and cancels notification on success`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val sentPayloads = mutableListOf<Triple<Int, String, String>>()
            val fakeGateway = createFakeGateway(sentPayloads)
            val failedUri =
                smsProvider.seedFailedMessage(
                    id = 40L,
                    threadId = 400L,
                    address = "+15550004001",
                    body = "Retry me",
                )

            notifications.notifyInlineReplyFailedSuspend(
                notificationId = 4001,
                sender = "+15550004001",
                threadId = 400L,
                senderDisplayName = "Alex",
                failureReason = "Radio busy",
                failedMessageUri = failedUri,
            )
            val failedNotif = shadowOf(manager).getNotification(4001)
            assertNotNull(failedNotif)
            val retryIntent = shadowOf(failedNotif!!.actions.single().actionIntent).savedIntent

            val outboundHandler = createOutboundHandler(dispatcher, notifications, fakeGateway, roleHeld = true)
            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = outboundHandler,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(),
                    asyncDispatcher = dispatcher,
                )
            receiver.onReceive(context, retryIntent)
            receiver.lastAsyncJob?.join()

            assertEquals(1, sentPayloads.size)
            assertEquals("+15550004001", sentPayloads.single().second)
            assertNull(shadowOf(manager).getNotification(4001))
        }

    @Test
    fun `ACTION_RETRY_FAILED_SMS refreshes alert with reason on failure`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val sentPayloads = mutableListOf<Triple<Int, String, String>>()
            val fakeGateway = createFakeGateway(sentPayloads)
            val failedUri2 =
                smsProvider.seedFailedMessage(
                    id = 41L,
                    threadId = 401L,
                    address = "+15550004002",
                    body = "Retry fail",
                )
            val failingHandler = createOutboundHandler(dispatcher, notifications, fakeGateway, roleHeld = false)
            val failingReceiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = failingHandler,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(),
                    asyncDispatcher = dispatcher,
                )
            val retryIntent2 =
                Intent(NotificationActionContract.ACTION_RETRY_FAILED_SMS).apply {
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, failedUri2.toString())
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 4002)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+15550004002")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 401L)
                }
            failingReceiver.onReceive(context, retryIntent2)
            failingReceiver.lastAsyncJob?.join()

            val refreshedNotif = shadowOf(manager).getNotification(4002)
            assertNotNull(refreshedNotif)
            val refreshedText =
                refreshedNotif!!
                    .extras
                    .getCharSequence(android.app.Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected default SMS role guidance, got: $refreshedText", refreshedText.contains("default SMS app"))
        }

    @Test
    fun `ACTION_RETRY_FAILED_SMS rejects blank and Vault URIs and fails closed when locked`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val sentPayloads = mutableListOf<Triple<Int, String, String>>()
            val outboundHandler = createOutboundHandler(dispatcher, notifications, createFakeGateway(sentPayloads), roleHeld = true)

            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = outboundHandler,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(),
                    asyncDispatcher = dispatcher,
                )
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_RETRY_FAILED_SMS).apply {
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, "   ")
                },
            )
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_RETRY_FAILED_SMS).apply {
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, VaultSmsUriContract.buildUri(99L).toString())
                },
            )
            receiver.lastAsyncJob?.join()
            assertTrue(sentPayloads.isEmpty())

            val failedUri = smsProvider.seedFailedMessage(id = 42L, threadId = 402L, address = "+15550004003", body = "Locked retry")
            val lockedSession =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                    lockSession()
                }
            val lockedReceiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = outboundHandler,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = lockedSession,
                    asyncDispatcher = dispatcher,
                )
            lockedReceiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_RETRY_FAILED_SMS).apply {
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, failedUri.toString())
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 4003)
                },
            )
            lockedReceiver.lastAsyncJob?.join()
            assertTrue(sentPayloads.isEmpty())
        }

    private fun createThreadRepo(dispatcher: kotlinx.coroutines.CoroutineDispatcher): AndroidTelephonyThreadRepository {
        val store = WaveN1312OnboardingStoreStub()
        val roleController = WaveN1312RoleControllerStub(held = true)
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                ioDispatcher = dispatcher,
            )
        return AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            ioDispatcher = dispatcher,
        )
    }

    private fun createOutboundHandler(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        notifications: AndroidSmsNotificationDispatcher,
        gateway: SmsTransportGateway,
        roleHeld: Boolean,
    ): OutboundSmsCustodyHandler {
        val store = WaveN1312OnboardingStoreStub()
        val roleController = WaveN1312RoleControllerStub(held = roleHeld)
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                ioDispatcher = dispatcher,
            )
        return OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = notifications,
            providerStore = TelephonySmsProviderStore(context, sorter),
            smsRoleController = roleController,
        )
    }

    private fun createFakeGateway(recordedSends: MutableList<Triple<Int, String, String>>): SmsTransportGateway =
        object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) {
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            ) {
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }
}

private class WaveN1312OnboardingStoreStub : OnboardingStateStore {
    private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

    override val completionState: StateFlow<OnboardingCompletionState> = state

    override suspend fun markOnboardingCompleted() {
        state.value = OnboardingCompletionState.Completed
    }
}

private class WaveN1312RoleControllerStub(
    private val held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = held

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

class WaveN1312SmsProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        var type: Int,
        var read: Int,
        var subId: Int = 1,
    )

    private val rows = mutableListOf<Row>()

    fun seedInboxMessage(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
    ): Uri {
        rows += Row(id = id, threadId = threadId, address = address, body = body, type = Telephony.Sms.MESSAGE_TYPE_INBOX, read = 0)
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    fun seedFailedMessage(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
    ): Uri {
        rows += Row(id = id, threadId = threadId, address = address, body = body, type = Telephony.Sms.MESSAGE_TYPE_FAILED, read = 1)
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    fun readStateForId(id: Long): Int = rows.first { it.id == id }.read

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            projection?.toList()
                ?: listOf(
                    BaseColumns._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.READ,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
        val idFromUri = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        val matching = if (idFromUri != null) rows.filter { it.id == idFromUri } else rows.toList()
        val cursor = MatrixCursor(cols.toTypedArray())
        for (row in matching) {
            val values =
                cols.map { col ->
                    when (col) {
                        BaseColumns._ID -> row.id
                        Telephony.Sms.THREAD_ID -> row.threadId
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.BODY -> row.body
                        Telephony.Sms.TYPE -> row.type
                        Telephony.Sms.READ -> row.read
                        Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                        else -> 0
                    }
                }
            cursor.addRow(values)
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"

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
    ): Int {
        val idFromUri = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        val targetThreadIds =
            if (selection?.contains(Telephony.Sms.THREAD_ID) == true) {
                selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
            } else {
                emptySet()
            }
        var updated = 0
        for (row in rows) {
            val matches =
                when {
                    idFromUri != null -> row.id == idFromUri
                    targetThreadIds.isNotEmpty() -> row.threadId in targetThreadIds
                    else -> true
                }
            if (matches) {
                values?.getAsInteger(Telephony.Sms.READ)?.let { row.read = it }
                values?.getAsInteger(Telephony.Sms.TYPE)?.let { row.type = it }
                updated++
            }
        }
        return updated
    }
}
