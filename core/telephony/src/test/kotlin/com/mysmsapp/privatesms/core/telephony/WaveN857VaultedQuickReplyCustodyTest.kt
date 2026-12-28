package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.app.RemoteInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.manifest.HeadlessSmsSendService
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN857VaultedQuickReplyCustodyTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var smsProvider: RecordingSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider = Robolectric.setupContentProvider(RecordingSmsProvider::class.java, "sms")
        smsProvider.reset()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `headless quick reply to vaulted contact writes only to VAULT_OWNED storage with zero Telephony Sms writes`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 501L,
                    normalizedAddressKey = VAULTED_RECIPIENT,
                    lockedAtMillis = 1_000L,
                ),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Vault Sig", 1_000L, 1_000L),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val dispatcher = RecordingNotificationDispatcher()
            val service =
                createHeadlessService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    notificationDispatcher = dispatcher,
                    threadRepo = createThreadLookupRepo(mapOf(VAULTED_RECIPIENT to 501L)),
                )

            service.onStartCommand(
                buildQuickReplyIntent("smsto:$VAULTED_RECIPIENT", "Confidential quick reply", subId = 1),
                0,
                1,
            )
            service.lastSendJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals(
                Triple(1, VAULTED_RECIPIENT, "Confidential quick reply\n-- Vault Sig"),
                recordedSends.single(),
            )
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, smsProvider.updateCount.get())
            assertEquals(0, smsProvider.deleteCount.get())

            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            val meta = vaultRows.single()
            assertEquals(501L, meta.threadId)
            assertNull(meta.providerMessageId)
            assertEquals(true, meta.isOutbound)

            val envelope = vaultDao.getArchivedSms(meta.messageMetaId)
            assertNotNull(envelope)
            assertEquals("Confidential quick reply\n-- Vault Sig", envelope!!.body)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, envelope.smsType)

            assertTrue(vaultDao.searchProviderBackedMessages("Confidential*").isEmpty())
        }

    @Test
    fun `headless quick reply routes to Vault when only threadId matches vaulted_thread_rule`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 601L,
                    normalizedAddressKey = "+919900000001",
                    lockedAtMillis = 1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createHeadlessService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    threadRepo = createThreadLookupRepo(mapOf(PUBLIC_RECIPIENT to 601L)),
                )

            service.onStartCommand(
                buildQuickReplyIntent("smsto:$PUBLIC_RECIPIENT", "Thread-level vaulted reply", subId = 1),
                0,
                1,
            )
            service.lastSendJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals(0, smsProvider.insertCount.get())
            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            assertEquals(601L, vaultRows.single().threadId)
        }

    @Test
    fun `multi-recipient headless quick reply isolates recipient exception and still dispatches remaining recipient`() =
        runTest {
            val recipient1Crash = IllegalStateException("Simulated outbound crash for recipient 1")
            val roleChecks = AtomicInteger(0)
            val crashingFirstRecipientRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean {
                        if (roleChecks.incrementAndGet() == 1) throw recipient1Crash
                        return true
                    }

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                }
            val recordedErrors = mutableListOf<Pair<LogEvent, Throwable?>>()
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createHeadlessService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    threadRepo = createThreadLookupRepo(mapOf(VAULTED_RECIPIENT to 701L, PUBLIC_RECIPIENT to 702L)),
                    outboundRoleController = crashingFirstRecipientRoleController,
                    logger = createRecordingLogger(recordedErrors),
                )

            service.onStartCommand(
                buildQuickReplyIntent("smsto:$VAULTED_RECIPIENT;$PUBLIC_RECIPIENT", "Calling back soon", subId = 1),
                0,
                10,
            )
            service.lastSendJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals(Triple(1, PUBLIC_RECIPIENT, "Calling back soon"), recordedSends.single())
            assertEquals(recipient1Crash, service.lastSendError)
            assertEquals(1, recordedErrors.size)
            assertEquals(LogEvent.OUTBOUND_SMS_FAILED, recordedErrors.single().first)
            assertEquals(recipient1Crash, recordedErrors.single().second)
            assertTrue(shadowOf(service).isStoppedBySelf)
        }

    @Test
    fun `multi-recipient headless quick reply routes vaulted recipient to Vault and public recipient to Telephony Sms`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 502L,
                    normalizedAddressKey = VAULTED_RECIPIENT,
                    lockedAtMillis = 1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createHeadlessService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    threadRepo = createThreadLookupRepo(mapOf(VAULTED_RECIPIENT to 502L, PUBLIC_RECIPIENT to 703L)),
                )

            service.onStartCommand(
                buildQuickReplyIntent("smsto:$VAULTED_RECIPIENT;$PUBLIC_RECIPIENT", "Mixed quick reply", subId = 1),
                0,
                11,
            )
            service.lastSendJob?.join()

            assertEquals(2, recordedSends.size)
            assertEquals(VAULTED_RECIPIENT, recordedSends[0].second)
            assertEquals(PUBLIC_RECIPIENT, recordedSends[1].second)

            // Exactly 1 public insert for PUBLIC_RECIPIENT, 0 for VAULTED_RECIPIENT
            assertEquals(1, smsProvider.insertCount.get())
            assertEquals(listOf(PUBLIC_RECIPIENT), smsProvider.insertedAddresses)

            // Exactly 1 VAULT_OWNED row for VAULTED_RECIPIENT
            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            assertEquals(VAULTED_RECIPIENT, vaultRows.single().address)
        }

    @Test
    fun `stale notification inline reply for vaulted thread routes to Vault and cancels notification`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 701L,
                    normalizedAddressKey = VAULTED_RECIPIENT,
                    lockedAtMillis = 1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val dispatcher = RecordingNotificationDispatcher()
            val handler =
                createOutboundHandler(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    notificationDispatcher = dispatcher,
                )
            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = handler,
                    threadRepositoryOverride = createThreadLookupRepo(mapOf(VAULTED_RECIPIENT to 701L)),
                    notificationDispatcherOverride = dispatcher,
                    contactsResolverOverride = EmptyContactsResolver,
                    activeSimProviderOverride = EmptyActiveSimProvider,
                    appMetadataDaoOverride = db.appMetadataDao(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            receiver.onReceive(
                context,
                buildReplyIntent(
                    notificationId = 444,
                    sender = VAULTED_RECIPIENT,
                    threadId = 701L,
                    subId = 2,
                    replyText = "Private inline reply",
                ),
            )
            receiver.lastAsyncJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals(Triple(2, VAULTED_RECIPIENT, "Private inline reply"), recordedSends.single())
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(listOf(444), dispatcher.cancelledNotificationIds)
            assertEquals(0, dispatcher.appendInlineReplyCalls)
            assertEquals(0, dispatcher.notifyInlineReplyFailedCalls)

            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            assertEquals(701L, vaultRows.single().threadId)
            assertTrue(vaultDao.searchProviderBackedMessages("Private*").isEmpty())
        }

    @Test
    fun `failed vaulted quick reply on inactive SIM persists failed VAULT_OWNED row and triggers discreet vault notice`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 801L,
                    normalizedAddressKey = VAULTED_RECIPIENT,
                    lockedAtMillis = 1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val dispatcher = RecordingNotificationDispatcher()
            val dualSimProvider =
                object : ActiveSimProvider {
                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 11,
                                simSlotIndex = 0,
                                displayName = "SIM 1",
                                carrierName = "Carrier A",
                                isDefaultSms = true,
                            ),
                            ActiveSimSlot(
                                subscriptionId = 22,
                                simSlotIndex = 1,
                                displayName = "SIM 2",
                                carrierName = "Carrier B",
                                isDefaultSms = false,
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 11

                    override fun hasReadPhoneStatePermission(): Boolean = true
                }
            val handler =
                createOutboundHandler(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    notificationDispatcher = dispatcher,
                    activeSimProvider = dualSimProvider,
                )

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf(VAULTED_RECIPIENT),
                    body = "Inactive SIM vaulted reply",
                    subId = 99,
                    threadId = 801L,
                )

            assertTrue("Expected Failed result, got $result", result is OutboundSmsResult.Failed)
            val failed = result as OutboundSmsResult.Failed
            assertEquals(1, failed.failedUris.size)
            assertTrue(VaultSmsUriContract.isVaultSmsUri(failed.failedUris.single()))
            assertTrue(recordedSends.isEmpty())
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, dispatcher.notifyFailedMessageCalls)
            assertEquals(1, dispatcher.discreetVaultNotificationCalls)

            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            val envelope = vaultDao.getArchivedSms(vaultRows.single().messageMetaId)
            assertNotNull(envelope)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, envelope!!.smsType)
        }

    @Test
    fun `failed vaulted inline reply on transport error cancels stale notification and triggers discreet vault alert only`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 802L,
                    normalizedAddressKey = VAULTED_RECIPIENT,
                    lockedAtMillis = 1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val dispatcher = RecordingNotificationDispatcher()
            val handler =
                createOutboundHandler(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    notificationDispatcher = dispatcher,
                    throwOnSend = IllegalStateException("Carrier radio unavailable"),
                )
            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = handler,
                    threadRepositoryOverride = createThreadLookupRepo(mapOf(VAULTED_RECIPIENT to 802L)),
                    notificationDispatcherOverride = dispatcher,
                    contactsResolverOverride = EmptyContactsResolver,
                    activeSimProviderOverride = EmptyActiveSimProvider,
                    appMetadataDaoOverride = db.appMetadataDao(),
                    asyncDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            receiver.onReceive(
                context,
                buildReplyIntent(
                    notificationId = 555,
                    sender = VAULTED_RECIPIENT,
                    threadId = 802L,
                    subId = 1,
                    replyText = "Failed vaulted reply",
                ),
            )
            receiver.lastAsyncJob?.join()

            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(listOf(555), dispatcher.cancelledNotificationIds)
            assertEquals(0, dispatcher.appendInlineReplyCalls)
            assertEquals(0, dispatcher.notifyInlineReplyFailedCalls)
            assertEquals(0, dispatcher.notifyFailedMessageCalls)
            assertEquals(1, dispatcher.discreetVaultNotificationCalls)

            val vaultRows = vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED)
            assertEquals(1, vaultRows.size)
            val envelope = vaultDao.getArchivedSms(vaultRows.single().messageMetaId)
            assertNotNull(envelope)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, envelope!!.smsType)
        }

    @Test
    fun `transient VaultTrashDao lookup error fails closed and never falls back to public Telephony Sms write`() =
        runTest {
            val throwingDao =
                object : VaultTrashDao by vaultDao {
                    override suspend fun isThreadOrNormalizedAddressVaulted(
                        threadId: Long?,
                        normalizedAddressKey: String?,
                    ): Boolean = error("Simulated SQLCipher transient error")

                    override suspend fun isThreadOrNormalizedAddressesVaulted(
                        threadId: Long?,
                        normalizedAddressKeys: Collection<String>,
                    ): Boolean = error("Simulated SQLCipher transient error")
                }
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val dispatcher = RecordingNotificationDispatcher()
            val handler =
                createOutboundHandler(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    notificationDispatcher = dispatcher,
                    vaultTrashDaoProvider = { throwingDao },
                )

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf(PUBLIC_RECIPIENT),
                    body = "Must not leak publicly",
                    subId = 1,
                    threadId = 901L,
                )

            assertTrue("Expected fail-closed Failed result, got $result", result is OutboundSmsResult.Failed)
            assertTrue((result as OutboundSmsResult.Failed).failedUris.isEmpty())
            assertTrue(recordedSends.isEmpty())
            assertEquals(0, smsProvider.insertCount.get())
            assertEquals(0, dispatcher.notifyFailedMessageCalls)
        }

    @Test
    fun `null VaultTrashDao from provider fails closed and CancellationException is rethrown`() =
        runTest {
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val nullDaoHandler =
                createOutboundHandler(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    vaultTrashDaoProvider = { null },
                )

            val nullResult =
                nullDaoHandler.sendAndPersistSmsSuspend(
                    recipients = listOf(PUBLIC_RECIPIENT),
                    body = "Must not leak when DAO unavailable",
                    subId = 1,
                    threadId = 902L,
                )
            assertTrue(nullResult is OutboundSmsResult.Failed)
            assertEquals(0, smsProvider.insertCount.get())
            assertTrue(recordedSends.isEmpty())

            val cancellingDao =
                object : VaultTrashDao by vaultDao {
                    override suspend fun isThreadOrNormalizedAddressVaulted(
                        threadId: Long?,
                        normalizedAddressKey: String?,
                    ): Boolean = throw CancellationException("Coroutine cancelled during vault lookup")

                    override suspend fun isThreadOrNormalizedAddressesVaulted(
                        threadId: Long?,
                        normalizedAddressKeys: Collection<String>,
                    ): Boolean = throw CancellationException("Coroutine cancelled during vault lookup")
                }
            val cancellingHandler =
                createOutboundHandler(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    vaultTrashDaoProvider = { cancellingDao },
                )
            var caughtCancellation = false
            try {
                cancellingHandler.sendAndPersistSmsSuspend(
                    recipients = listOf(PUBLIC_RECIPIENT),
                    body = "Cancelled lookup",
                    subId = 1,
                    threadId = 903L,
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("CancellationException must be rethrown", caughtCancellation)
            assertEquals(0, smsProvider.insertCount.get())
            assertFalse(recordedSends.isNotEmpty())
        }

    @Suppress("LongParameterList")
    private fun createOutboundHandler(
        scheduler: TestCoroutineScheduler,
        recordedSends: MutableList<Triple<Int, String, String>>,
        notificationDispatcher: SmsNotificationDispatcher = RecordingNotificationDispatcher(),
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
        throwOnSend: Throwable? = null,
        outboundRoleController: SmsRoleController = RoleStub(roleHeld = true),
        vaultTrashDaoProvider: (() -> VaultTrashDao?)? = { vaultDao },
    ): OutboundSmsCustodyHandler {
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        val store = CompletedOnboardingStore()
        val guardRoleController = RoleStub(roleHeld = true)
        val guard = TelephonyAccessGuard(store, guardRoleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = guardRoleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                ioDispatcher = dispatcher,
            )
        return OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = createFakeGateway(recordedSends, throwOnSend),
            notificationDispatcher = notificationDispatcher,
            providerStore = TelephonySmsProviderStore(context, sorter),
            smsRoleController = outboundRoleController,
            activeSimProvider = activeSimProvider,
            vaultTrashDaoProvider = vaultTrashDaoProvider,
        )
    }

    @Suppress("LongParameterList")
    private fun createHeadlessService(
        scheduler: TestCoroutineScheduler,
        recordedSends: MutableList<Triple<Int, String, String>>,
        notificationDispatcher: SmsNotificationDispatcher = RecordingNotificationDispatcher(),
        threadRepo: TelephonyThreadRepository? = null,
        outboundRoleController: SmsRoleController = RoleStub(roleHeld = true),
        logger: AppLogger = createRecordingLogger(mutableListOf()),
    ): HeadlessSmsSendService {
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        val store = CompletedOnboardingStore()
        val roleController = RoleStub(roleHeld = true)
        val guard = TelephonyAccessGuard(store, roleController)
        val outboundHandler =
            createOutboundHandler(
                scheduler = scheduler,
                recordedSends = recordedSends,
                notificationDispatcher = notificationDispatcher,
                outboundRoleController = outboundRoleController,
            )
        return HeadlessSmsSendService(
            accessGuardOverride = guard,
            outboundHandlerOverride = outboundHandler,
            serviceDispatcher = dispatcher,
            appMetadataDaoOverride = db.appMetadataDao(),
            activeSimProviderOverride = EmptyActiveSimProvider,
            threadRepositoryOverride = threadRepo,
            logger = logger,
        )
    }

    private fun createFakeGateway(
        recordedSends: MutableList<Triple<Int, String, String>>,
        throwOnSend: Throwable? = null,
    ): SmsTransportGateway =
        object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) {
                throwOnSend?.let { throw it }
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            ) {
                throwOnSend?.let { throw it }
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }

    private fun createThreadLookupRepo(threadIdByAddress: Map<String, Long>): TelephonyThreadRepository {
        val store = CompletedOnboardingStore()
        val roleController = RoleStub(roleHeld = true)
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
            )
        return object : TelephonyThreadRepository by AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = guard,
            backgroundInboxSorter = sorter,
            vaultTrashDaoProvider = { null },
        ) {
            override suspend fun findExistingThreadId(address: String): Long? = threadIdByAddress[address]

            override suspend fun resolveThreadId(address: String): Long? = threadIdByAddress[address]
        }
    }

    private fun buildQuickReplyIntent(
        uriString: String,
        body: String,
        subId: Int,
    ): Intent =
        Intent(TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse(uriString)).apply {
            putExtra(Intent.EXTRA_TEXT, body)
            if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, subId)
            }
        }

    private fun buildReplyIntent(
        notificationId: Int,
        sender: String,
        threadId: Long,
        subId: Int,
        replyText: String,
    ): Intent {
        val replyIntent =
            Intent(NotificationActionContract.ACTION_REPLY).apply {
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                putExtra(NotificationActionContract.EXTRA_SUB_ID, subId)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val remoteInputBundle =
            Bundle().apply {
                putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, replyText)
            }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
            replyIntent,
            remoteInputBundle,
        )
        return replyIntent
    }

    private fun createRecordingLogger(recordedErrors: MutableList<Pair<LogEvent, Throwable?>>): AppLogger =
        object : AppLogger {
            override fun error(
                tag: String,
                event: LogEvent,
                throwable: Throwable?,
                attributes: Map<String, LogAttributeValue>,
            ) {
                recordedErrors += event to throwable
            }

            override fun info(
                tag: String,
                event: String,
            ) = Unit

            override fun warn(
                tag: String,
                event: String,
            ) = Unit

            override fun error(
                tag: String,
                event: String,
                throwableClass: String?,
            ) = Unit
        }

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val cancelledNotificationIds = mutableListOf<Int>()
        var appendInlineReplyCalls = 0
        var notifyInlineReplyFailedCalls = 0
        var notifyFailedMessageCalls = 0
        var discreetVaultNotificationCalls = 0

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

        override suspend fun notifyDiscreetVaultMessageSuspend(
            threadId: Long?,
            sender: String?,
            messageUri: Uri?,
            messageBody: String?,
            routingOptions: IncomingNotificationRoutingOptions,
        ): Boolean {
            discreetVaultNotificationCalls++
            return true
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) {
            notifyFailedMessageCalls++
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            notifyFailedMessageCalls++
        }

        override fun notifyInlineReplyFailed(
            notificationId: Int,
            sender: String,
            threadId: Long?,
            senderDisplayName: String?,
            failureReason: String?,
            failedMessageUri: Uri?,
        ) {
            notifyInlineReplyFailedCalls++
        }

        override suspend fun notifyInlineReplyFailedSuspend(
            notificationId: Int,
            sender: String,
            threadId: Long?,
            senderDisplayName: String?,
            failureReason: String?,
            failedMessageUri: Uri?,
        ) {
            notifyInlineReplyFailedCalls++
        }

        override fun appendInlineReply(
            notificationId: Int,
            sender: String,
            replyText: String,
            threadId: Long?,
            subId: Int,
            senderDisplayName: String?,
        ) {
            appendInlineReplyCalls++
        }

        override suspend fun appendInlineReplySuspend(
            notificationId: Int,
            sender: String,
            replyText: String,
            threadId: Long?,
            subId: Int,
            senderDisplayName: String?,
        ) {
            appendInlineReplyCalls++
        }

        override fun cancelThreadNotification(notificationId: Int) {
            cancelledNotificationIds += notificationId
        }

        override fun cancelAllActiveNotifications() = Unit
    }

    class RecordingSmsProvider : ContentProvider() {
        val insertCount = AtomicInteger(0)
        val updateCount = AtomicInteger(0)
        val deleteCount = AtomicInteger(0)
        val insertedAddresses = mutableListOf<String>()
        private val nextId = AtomicInteger(100)

        fun reset() {
            insertCount.set(0)
            updateCount.set(0)
            deleteCount.set(0)
            insertedAddresses.clear()
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            insertCount.incrementAndGet()
            values?.getAsString(Telephony.Sms.ADDRESS)?.let { insertedAddresses += it }
            return Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, nextId.incrementAndGet().toString())
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleteCount.incrementAndGet()
            return 1
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            updateCount.incrementAndGet()
            return 1
        }
    }

    private class CompletedOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)

        override val completionState: StateFlow<OnboardingCompletionState> = state

        override suspend fun markOnboardingCompleted() = Unit
    }

    private class RoleStub(
        private val roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    companion object {
        private const val VAULTED_RECIPIENT = "+919876543210"
        private const val PUBLIC_RECIPIENT = "+919811122233"
    }
}
