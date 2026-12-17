package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ClipboardClearScheduler
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationActionOtpClipboardAutoClearTest {
    private lateinit var context: Context
    private lateinit var smsProvider: NotificationActionTestSmsProvider
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter
    private lateinit var tempAttachmentDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider = Robolectric.setupContentProvider(NotificationActionTestSmsProvider::class.java, "sms")
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
        tempAttachmentDir = File(context.cacheDir, "otp_autoclear_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        tempAttachmentDir.deleteRecursively()
    }

    @Test
    @Suppress("LongMethod")
    fun `ACTION_COPY_OTP passes EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS and clears matching clip while preserving overwrites`() =
        runTest {
            ShadowLog.clear()
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val threadRepo = buildThreadRepository(dispatcher)
            smsProvider.insertUnreadInboxRow(threadId = 45L, address = "AD-HDFCBK-S", body = "OTP is 829140")
            notifications.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/45"),
                sender = "AD-HDFCBK-S",
                body = "OTP is 829140",
                subId = 1,
                threadId = 45L,
            )
            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val childNotif =
                notifManager.activeNotifications.first {
                    it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
                }

            val scheduledTasks = mutableListOf<Pair<Long, () -> Unit>>()
            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = dispatcher,
                    userUnlockedOverride = { true },
                    clipboardClearSchedulerOverride =
                        ClipboardClearScheduler { delayMillis, action ->
                            scheduledTasks += delayMillis to action
                        },
                )

            val copyOtpIntent =
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "829140")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 45L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
                    putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, 60)
                }
            receiver.onReceive(context, copyOtpIntent)
            receiver.lastAsyncJob?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertEquals("829140", clipboardText(clipboard))
            assertTrue(
                clipboard.primaryClipDescription
                    ?.extras
                    ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
            )
            assertEquals(1, scheduledTasks.size)
            assertEquals(60_000L, scheduledTasks.single().first)
            assertEquals(0, smsProvider.unreadCountForThread(45L))
            assertEquals(0, notifManager.activeNotifications.size)
            assertFalse(
                "OTP value must never appear in log output",
                ShadowLog.getLogs().any { logItem ->
                    logItem.msg.orEmpty().contains("829140") || logItem.tag.orEmpty().contains("829140")
                },
            )

            // Firing scheduled clear removes matching OTP from clipboard
            scheduledTasks.single().second.invoke()
            assertFalse("Clipboard must be cleared when matching OTP timer fires", clipboard.hasPrimaryClip())

            // Copy again, overwrite clipboard before timer fires, and verify new content is preserved
            scheduledTasks.clear()
            receiver.onReceive(context, copyOtpIntent)
            receiver.lastAsyncJob?.join()
            clipboard.setPrimaryClip(ClipData.newPlainText("user", "keep-me"))
            scheduledTasks.single().second.invoke()
            assertEquals("keep-me", clipboardText(clipboard))
        }

    @Test
    fun `ACTION_COPY_OTP disables auto-clear by default when extra is omitted or negative`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val threadRepo = buildThreadRepository(dispatcher)
            var scheduledCount = 0
            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = dispatcher,
                    userUnlockedOverride = { true },
                    clipboardClearSchedulerOverride =
                        ClipboardClearScheduler { _, _ ->
                            scheduledCount++
                        },
                )

            val omittedExtraIntent =
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "512903")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 46L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                }
            receiver.onReceive(context, omittedExtraIntent)
            receiver.lastAsyncJob?.join()

            val negativeExtraIntent =
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "512904")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 46L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -30)
                }
            receiver.onReceive(context, negativeExtraIntent)
            receiver.lastAsyncJob?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertEquals("512904", clipboardText(clipboard))
            assertEquals("Auto-clear must not schedule when extra is omitted or negative", 0, scheduledCount)
        }

    @Test
    fun `OTP copy actions fall back to saved clipboard auto-clear preference when extra is missing or zero`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val threadRepo = buildThreadRepository(dispatcher)
            val scheduledDelays = mutableListOf<Long>()
            val savedPrefs = TelephonyMetadataPreferenceReader.fixed(otpClipboardAutoClearSeconds = 45)
            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = dispatcher,
                    userUnlockedOverride = { true },
                    clipboardClearSchedulerOverride =
                        ClipboardClearScheduler { delayMillis, _ ->
                            scheduledDelays += delayMillis
                        },
                    preferenceReaderOverride = savedPrefs,
                )

            // Missing extra on ACTION_COPY_OTP -> falls back to 45s
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "640123")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 48L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                },
            )
            receiver.lastAsyncJob?.join()

            // Zero extra on ACTION_COPY_AND_DELETE_OTP -> falls back to 45s
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "640124")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 48L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, 0)
                },
            )
            receiver.lastAsyncJob?.join()

            // Explicit positive extra takes precedence over saved preference
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "640125")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 48L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, 120)
                },
            )
            receiver.lastAsyncJob?.join()

            assertEquals(listOf(45_000L, 45_000L, 120_000L), scheduledDelays)
        }

    @Test
    fun `ACTION_COPY_OTP auto-clears via default main looper scheduler after configured delay`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val threadRepo = buildThreadRepository(dispatcher)
            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = threadRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = dispatcher,
                    userUnlockedOverride = { true },
                )

            val copyOtpIntent =
                Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "309412")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 47L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, 30)
                }
            receiver.onReceive(context, copyOtpIntent)
            receiver.lastAsyncJob?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertEquals("309412", clipboardText(clipboard))

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29))
            assertEquals("OTP must remain copied before delay elapses", "309412", clipboardText(clipboard))

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse("OTP must be auto-cleared after configured delay elapses", clipboard.hasPrimaryClip())
        }

    @Test
    @Suppress("LongMethod")
    fun `ACTION_COPY_AND_DELETE_OTP wires EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS and clears clipboard on expiry`() =
        runTest {
            val dao = db.vaultTrashDao()
            val metaId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 56L,
                        address = "AD-HDFCBK-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 910L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 6_000L,
                        isRead = false,
                        displayTitle = "AD-HDFCBK-S",
                        previewSummary = "Your OTP is 492018",
                        createdAtMillis = 6_000L,
                        updatedAtMillis = 6_000L,
                    ),
                )
            val gateway =
                StubSmsGateway(
                    smsEnvelopes =
                        mapOf(
                            910L to
                                SmsEnvelope(
                                    originalProviderId = 910L,
                                    originalThreadId = 56L,
                                    address = "AD-HDFCBK-S",
                                    body = "Your OTP is 492018",
                                    dateMillis = 6_000L,
                                    dateSentMillis = 6_000L,
                                    smsType = 1,
                                    read = false,
                                    seen = true,
                                    status = -1,
                                    subId = 1,
                                    serviceCenter = null,
                                    subject = null,
                                    locked = false,
                                ),
                        ),
                )
            val crypto = TinkStreamingAttachmentCrypto(tempAttachmentDir, EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao = dao, providerGateway = gateway, attachmentCrypto = crypto)
            val sorter = RecordingInboxSorter()
            val scheduledTasks = mutableListOf<Pair<Long, () -> Unit>>()
            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride =
                        AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(dao)),
                    vaultAuthSessionManagerOverride = unlockedAuthManager(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                    vaultTrashDaoOverride = dao,
                    vaultTrashStateMachineOverride = stateMachine,
                    backgroundInboxSorterOverride = sorter,
                    userUnlockedOverride = { true },
                    clipboardClearSchedulerOverride =
                        ClipboardClearScheduler { delayMillis, action ->
                            scheduledTasks += delayMillis to action
                        },
                )

            val intent =
                Intent(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "492018")
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, "content://sms/inbox/910")
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 56L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 1235)
                    putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, 45)
                }

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertEquals("492018", clipboardText(clipboard))
            assertTrue(
                clipboard.primaryClipDescription
                    ?.extras
                    ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
            )
            assertEquals(1, scheduledTasks.size)
            assertEquals(45_000L, scheduledTasks.single().first)
            assertEquals(MessageStorageState.TRASH_OWNED, dao.getMessageMetaById(metaId)?.storageState)
            assertTrue(sorter.refreshCount > 0)

            scheduledTasks.single().second.invoke()
            assertFalse("Clipboard must be cleared after scheduled auto-clear delay", clipboard.hasPrimaryClip())
        }

    private fun clipboardText(clipboard: ClipboardManager): String? =
        clipboard.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.text
            ?.toString()

    private fun unlockedAuthManager(): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private fun buildThreadRepository(dispatcher: kotlinx.coroutines.CoroutineDispatcher): AndroidTelephonyThreadRepository {
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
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

    private class CompletedOnboardingStoreStub : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class RoleHeldControllerStub : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)
        override val threads: StateFlow<List<InboxThreadSummary>> = MutableStateFlow(emptyList())
        var refreshCount = 0

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() {
            refreshCount++
        }

        override fun refreshInboxIfAuthorized() {
            refreshCount++
        }
    }

    private class StubSmsGateway(
        private val smsEnvelopes: Map<Long, SmsEnvelope>,
    ) : TelephonyProviderGateway {
        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsEnvelopes[providerSmsId]

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsEnvelopes.values.toList()

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean = true

        override fun deleteMms(providerPduId: Long): Boolean = true

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage =
            InsertedProviderMessage(
                providerId = envelope.originalProviderId,
                providerUri = "content://sms/${envelope.originalProviderId}",
                threadId = envelope.originalThreadId,
            )

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage =
            InsertedProviderMessage(
                providerId = 1L,
                providerUri = "content://mms/1",
                threadId = 1L,
            )

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String = "content://sms/$providerId"
    }
}
