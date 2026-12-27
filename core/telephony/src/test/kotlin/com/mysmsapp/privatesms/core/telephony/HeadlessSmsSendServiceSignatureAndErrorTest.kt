package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.manifest.HeadlessSmsSendService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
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
class HeadlessSmsSendServiceSignatureAndErrorTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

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
        Robolectric.setupContentProvider(NotificationActionTestSmsProvider::class.java, "sms")
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `headless quick reply appends global signature when enabled and omits when disabled`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Sent from MySMSApp", 1_000L, 1_000L),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service = createService(testScheduler, recordedSends)

            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "In a meeting", subId = 1), 0, 1)
            service.lastSendJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals(Triple(1, RECIPIENT_A, "In a meeting\n-- Sent from MySMSApp"), recordedSends.single())

            // Disable global signatures and confirm raw body is sent
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "false", 2_000L, 2_000L),
            )
            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Call you later", subId = 1), 0, 2)
            service.lastSendJob?.join()

            assertEquals(2, recordedSends.size)
            assertEquals("Call you later", recordedSends.last().third)
        }

    @Test
    fun `headless quick reply prefers per-SIM signature for explicit subId and default SIM fallback`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.simSignatureKey(2), "-- Work SIM 2", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.simSignatureKey(7), "-- Default SIM 7", 1_000L, 1_000L),
            )

            val fakeSimProvider =
                object : ActiveSimProvider {
                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(subscriptionId = 2, simSlotIndex = 0, displayName = "SIM 2", carrierName = "Airtel"),
                            ActiveSimSlot(
                                subscriptionId = 7,
                                simSlotIndex = 1,
                                displayName = "SIM 7",
                                carrierName = "Jio",
                                isDefaultSms = true,
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 7

                    override fun hasReadPhoneStatePermission(): Boolean = true
                }

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    activeSimProvider = fakeSimProvider,
                )

            // Explicit subId = 2 -> uses SIM 2 signature
            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Busy now", subId = 2), 0, 1)
            service.lastSendJob?.join()
            assertEquals("Busy now\n-- Work SIM 2", recordedSends.last().third)

            // Invalid/omitted subId -> falls back to default SMS SIM 7 signature
            service.onStartCommand(
                buildQuickReplyIntent("smsto:$RECIPIENT_A", "On another call", subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID),
                0,
                2,
            )
            service.lastSendJob?.join()
            assertEquals("On another call\n-- Default SIM 7", recordedSends.last().third)
        }

    @Test
    fun `headless quick reply applies per-conversation Custom override over per-SIM and disabled global`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "false", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.simSignatureKey(2), "-- Work SIM", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    SmsSignatureResolver.threadSignatureKey("thread:301"),
                    SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Custom("-- VIP Thread"))!!,
                    1_000L,
                    1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    threadRepo = createThreadLookupRepo(mapOf(RECIPIENT_A to 301L)),
                )

            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Will call right back", subId = 2), 0, 1)
            service.lastSendJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals("Will call right back\n-- VIP Thread", recordedSends.single().third)
        }

    @Test
    fun `headless quick reply omits signature when per-conversation override is Disabled`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    SmsSignatureResolver.threadSignatureKey("thread:302"),
                    SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)!!,
                    1_000L,
                    1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    threadRepo = createThreadLookupRepo(mapOf(RECIPIENT_A to 302L)),
                )

            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Driving right now", subId = 1), 0, 1)
            service.lastSendJob?.join()

            assertEquals(1, recordedSends.size)
            assertEquals("Driving right now", recordedSends.single().third)
        }

    @Test
    fun `headless quick reply resolves per-conversation overrides independently for multiple recipients`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    SmsSignatureResolver.threadSignatureKey("thread:401"),
                    SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Custom("-- Family"))!!,
                    1_000L,
                    1_000L,
                ),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    SmsSignatureResolver.threadSignatureKey("thread:402"),
                    SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)!!,
                    1_000L,
                    1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    threadRepo =
                        createThreadLookupRepo(
                            mapOf(
                                RECIPIENT_A to 401L,
                                RECIPIENT_B to 402L,
                                RECIPIENT_C to 403L,
                            ),
                        ),
                )

            service.onStartCommand(
                buildQuickReplyIntent("smsto:$RECIPIENT_A;$RECIPIENT_B;$RECIPIENT_C", "Can't pick up", subId = 1),
                0,
                1,
            )
            service.lastSendJob?.join()

            assertEquals(3, recordedSends.size)
            assertEquals(
                mapOf(
                    RECIPIENT_A to "Can't pick up\n-- Family",
                    RECIPIENT_B to "Can't pick up",
                    RECIPIENT_C to "Can't pick up\n-- Global Sig",
                ),
                recordedSends.associate { it.second to it.third },
            )
        }

    @Test
    fun `headless quick reply falls back to raw body when metadataDao is null or throws non-cancellation error`() =
        runTest {
            val recordedNullDaoSends = mutableListOf<Triple<Int, String, String>>()
            val serviceWithoutDao =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedNullDaoSends,
                    appMetadataDao = null,
                )
            serviceWithoutDao.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Raw fallback 1", subId = 1), 0, 1)
            serviceWithoutDao.lastSendJob?.join()
            assertEquals("Raw fallback 1", recordedNullDaoSends.single().third)

            val throwingDao =
                object : AppMetadataDao by db.appMetadataDao() {
                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> =
                        throw IllegalStateException("Direct Boot encrypted DB unavailable")
                }
            val recordedThrowingDaoSends = mutableListOf<Triple<Int, String, String>>()
            val serviceWithThrowingDao =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedThrowingDaoSends,
                    appMetadataDao = throwingDao,
                )
            serviceWithThrowingDao.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Raw fallback 2", subId = 1), 0, 2)
            serviceWithThrowingDao.lastSendJob?.join()
            assertEquals("Raw fallback 2", recordedThrowingDaoSends.single().third)
        }

    @Test
    fun `headless quick reply rethrows CancellationException during metadata lookup without logging error`() =
        runTest {
            val cancellingDao =
                object : AppMetadataDao by db.appMetadataDao() {
                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> =
                        throw CancellationException("Cancelled lookup")
                }
            val recordedErrors = mutableListOf<Pair<LogEvent, Throwable?>>()
            val recordingLogger = createRecordingLogger(recordedErrors)
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    appMetadataDao = cancellingDao,
                    logger = recordingLogger,
                )

            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Should cancel", subId = 1), 0, 1)
            service.lastSendJob?.join()

            assertTrue("Expected cancelled job", service.lastSendJob?.isCancelled == true)
            assertTrue("No SMS should be sent after cancellation", recordedSends.isEmpty())
            assertNull("CancellationException must not be recorded as a send error", service.lastSendError)
            assertTrue("CancellationException must not trigger AppLogger.error", recordedErrors.isEmpty())
            assertTrue("stopSelf must still execute in finally", shadowOf(service).isStoppedBySelf)
        }

    @Test
    fun `headless quick reply catches uncaught coroutine exception via CoroutineExceptionHandler and stops self`() =
        runTest {
            val unexpectedError = IllegalStateException("Unexpected outbound handler failure")
            val crashingRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = throw unexpectedError

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                }
            val recordedErrors = mutableListOf<Pair<LogEvent, Throwable?>>()
            val recordingLogger = createRecordingLogger(recordedErrors)
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val service =
                createService(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    outboundRoleController = crashingRoleController,
                    logger = recordingLogger,
                )

            service.onStartCommand(buildQuickReplyIntent("smsto:$RECIPIENT_A", "Trigger error", subId = 1), 0, 42)
            service.lastSendJob?.join()

            assertNotNull("Expected CoroutineExceptionHandler to record lastSendError", service.lastSendError)
            assertEquals(unexpectedError, service.lastSendError)
            assertEquals(1, recordedErrors.size)
            assertEquals(LogEvent.OUTBOUND_SMS_FAILED, recordedErrors.single().first)
            assertEquals(unexpectedError, recordedErrors.single().second)
            assertTrue("stopSelf must still execute in finally", shadowOf(service).isStoppedBySelf)
            assertTrue("No SMS should be dispatched after uncaught exception", recordedSends.isEmpty())
        }

    @Suppress("LongParameterList")
    private fun createService(
        scheduler: TestCoroutineScheduler,
        recordedSends: MutableList<Triple<Int, String, String>>,
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
        appMetadataDao: AppMetadataDao? = db.appMetadataDao(),
        threadRepo: TelephonyThreadRepository? = null,
        outboundRoleController: SmsRoleController = RoleStub(roleHeld = true),
        logger: AppLogger = createRecordingLogger(mutableListOf()),
    ): HeadlessSmsSendService {
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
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
        val outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = createFakeGateway(recordedSends),
                notificationDispatcher = notifications,
                providerStore = TelephonySmsProviderStore(context, sorter),
                smsRoleController = outboundRoleController,
                activeSimProvider = activeSimProvider,
            )
        return HeadlessSmsSendService(
            accessGuardOverride = guard,
            outboundHandlerOverride = outboundHandler,
            serviceDispatcher = dispatcher,
            appMetadataDaoOverride = appMetadataDao,
            activeSimProviderOverride = activeSimProvider,
            threadRepositoryOverride = threadRepo,
            logger = logger,
        )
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

    private class CompletedOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)

        override val completionState: StateFlow<OnboardingCompletionState> = state

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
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
        private const val RECIPIENT_A = "+919876543210"
        private const val RECIPIENT_B = "+919811122233"
        private const val RECIPIENT_C = "+919899988877"
    }
}
