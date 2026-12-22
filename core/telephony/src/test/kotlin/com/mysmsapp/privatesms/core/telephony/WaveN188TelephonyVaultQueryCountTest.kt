package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAutoReplyEvaluator
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeEvaluationOutcome
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeInboundCandidate
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSkipReason
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.shouldQuarantineUnknownSenderSuspend
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN188TelephonyVaultQueryCountTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `AwayModeAutoReplyEvaluator uses indexed vault lookup without getAllVaultedThreads and fails closed on errors`() =
        runTest {
            val now = 1_765_000_000_000L
            val store = AwayModePreferencesStore(appMetadataDao = db.appMetadataDao(), isUserUnlocked = { true })
            store.setEnabled(true, nowMillis = now)
            store.setActivePreset(AwayModePreset.MEETING, nowMillis = now)

            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+14155550199",
                    lockedAtMillis = now,
                ),
            )

            val getAllCalls = AtomicInteger(0)
            val indexedCalls = AtomicInteger(0)
            val realDao = db.vaultTrashDao()
            val countingDao =
                object : VaultTrashDao by realDao {
                    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
                        getAllCalls.incrementAndGet()
                        error("AwayModeAutoReplyEvaluator must not call getAllVaultedThreads()")
                    }

                    override suspend fun isThreadOrNormalizedAddressVaulted(
                        threadId: Long?,
                        normalizedAddressKey: String?,
                    ): Boolean {
                        indexedCalls.incrementAndGet()
                        return realDao.isThreadOrNormalizedAddressVaulted(threadId, normalizedAddressKey)
                    }
                }

            val evaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = store,
                    statusNotifier = NoOpAwayModeStatusNotifier,
                    sendOutboundSms = { _, _, subId, _ ->
                        OutboundSmsResult.Sent(
                            messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, 1L)),
                            resolvedSubId = subId,
                        )
                    },
                    vaultTrashDao = countingDao,
                    clockMillis = { now },
                )

            val vaultedOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+1 (415) 555-0199",
                        body = "Are you free?",
                        subId = 1,
                        threadId = 999L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD), vaultedOutcome)
            assertEquals(0, getAllCalls.get())
            assertEquals(1, indexedCalls.get())

            val allowedOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550123",
                        body = "Hey there",
                        subId = 1,
                        threadId = 500L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertTrue("Non-vaulted contact should receive auto-reply", allowedOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(0, getAllCalls.get())
            assertEquals(2, indexedCalls.get())

            // Fail-closed when VaultTrashDao lookup throws a non-cancellation error
            val throwingDao =
                object : VaultTrashDao by realDao {
                    override suspend fun isThreadOrNormalizedAddressVaulted(
                        threadId: Long?,
                        normalizedAddressKey: String?,
                    ): Boolean = error("SQLCipher locked")
                }
            val failClosedEvaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = store,
                    statusNotifier = NoOpAwayModeStatusNotifier,
                    sendOutboundSms = { _, _, subId, _ ->
                        OutboundSmsResult.Sent(emptyList(), resolvedSubId = subId)
                    },
                    vaultTrashDao = throwingDao,
                    clockMillis = { now },
                )
            val failClosedOutcome =
                failClosedEvaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550188",
                        body = "Should fail closed",
                        subId = 1,
                        threadId = 501L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD), failClosedOutcome)
        }

    @Test
    @Suppress("LongMethod")
    fun `shouldQuarantineUnknownSenderSuspend uses indexed vault lookup without getAllVaultedThreads and fails closed`() =
        runTest {
            val now = 1_765_000_000_000L
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 70L,
                    normalizedAddressKey = "+919876543210",
                    lockedAtMillis = now,
                ),
            )

            val getAllCalls = AtomicInteger(0)
            val indexedCalls = AtomicInteger(0)
            val realDao = db.vaultTrashDao()
            val countingDao =
                object : VaultTrashDao by realDao {
                    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
                        getAllCalls.incrementAndGet()
                        error("TelephonyCustodyHandlers must not call getAllVaultedThreads()")
                    }

                    override suspend fun isThreadOrNormalizedAddressVaulted(
                        threadId: Long?,
                        normalizedAddressKey: String?,
                    ): Boolean {
                        indexedCalls.incrementAndGet()
                        return realDao.isThreadOrNormalizedAddressVaulted(threadId, normalizedAddressKey)
                    }
                }

            val noContacts =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val vaultedQuarantine =
                shouldQuarantineUnknownSenderSuspend(
                    context = context,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    contactsResolver = noContacts,
                    senderAddress = "9876543210",
                    trustedSenderDaoProvider = { db.trustedSenderDao() },
                    vaultTrashDaoProvider = { countingDao },
                    threadId = 999L,
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 100L),
                    isUserUnlocked = { true },
                )
            assertFalse("Vaulted sender must never be quarantined", vaultedQuarantine)
            assertEquals(0, getAllCalls.get())
            assertEquals(1, indexedCalls.get())

            val normalQuarantine =
                shouldQuarantineUnknownSenderSuspend(
                    context = context,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    contactsResolver = noContacts,
                    senderAddress = "+919800001111",
                    trustedSenderDaoProvider = { db.trustedSenderDao() },
                    vaultTrashDaoProvider = { countingDao },
                    threadId = 505L,
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 101L),
                    isUserUnlocked = { true },
                )
            assertTrue("Non-vaulted unknown sender should be quarantined", normalQuarantine)
            assertEquals(0, getAllCalls.get())
            assertEquals(2, indexedCalls.get())

            // Fail-closed when vaultTrashDaoProvider throws
            val failClosedQuarantine =
                shouldQuarantineUnknownSenderSuspend(
                    context = context,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    contactsResolver = noContacts,
                    senderAddress = "+919800002222",
                    trustedSenderDaoProvider = { db.trustedSenderDao() },
                    vaultTrashDaoProvider = { error("SQLCipher locked") },
                    threadId = 506L,
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 102L),
                    isUserUnlocked = { true },
                )
            assertFalse("Provider error must fail closed and skip quarantine", failClosedQuarantine)
        }

    @Test
    @Suppress("LongMethod")
    fun `ScheduledSmsRadioDispatcher uses indexed vault lookups without getAllVaultedThreads or getAllVaultedThreadsForDispatch`() =
        runTest {
            val now = System.currentTimeMillis()
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 88L,
                    normalizedAddressKey = "+15550100888",
                    lockedAtMillis = now,
                ),
            )

            val vaultGetAllCalls = AtomicInteger(0)
            val vaultIndexedCalls = AtomicInteger(0)
            val ledgerGetAllCalls = AtomicInteger(0)
            val ledgerIndexedCalls = AtomicInteger(0)
            val radioSentCount = AtomicInteger(0)
            val realVaultDao = db.vaultTrashDao()
            val realLedgerDao = db.scheduledMessageLedgerDao()

            val countingVaultDao =
                object : VaultTrashDao by realVaultDao {
                    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
                        vaultGetAllCalls.incrementAndGet()
                        error("ScheduledSmsRadioDispatcher must not call getAllVaultedThreads()")
                    }

                    override suspend fun isThreadOrNormalizedAddressesVaulted(
                        threadId: Long?,
                        normalizedAddressKeys: Collection<String>,
                    ): Boolean {
                        vaultIndexedCalls.incrementAndGet()
                        return realVaultDao.isThreadOrNormalizedAddressesVaulted(threadId, normalizedAddressKeys)
                    }
                }
            val countingLedgerDao =
                object : ScheduledMessageLedgerDao by realLedgerDao {
                    override suspend fun getAllVaultedThreadsForDispatch(): List<VaultedThreadEntity> {
                        ledgerGetAllCalls.incrementAndGet()
                        error("ScheduledSmsRadioDispatcher must not call getAllVaultedThreadsForDispatch()")
                    }

                    override suspend fun isThreadOrNormalizedAddressesVaultedForDispatch(
                        threadId: Long?,
                        normalizedAddressKeys: Collection<String>,
                    ): Boolean {
                        ledgerIndexedCalls.incrementAndGet()
                        return realLedgerDao.isThreadOrNormalizedAddressesVaultedForDispatch(
                            threadId,
                            normalizedAddressKeys,
                        )
                    }
                }

            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val directBootIndexStore =
                DirectBootTriggerIndexStore(
                    context = context,
                    wrappingKeyProvider =
                        object : DirectBootWrappingKeyProvider {
                            override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                        },
                )
            val exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
                }
            val notificationHelper = ScheduleNotificationHelper(context)
            val smsTransport =
                object : SmsRadioTransport {
                    override fun sendSinglePart(
                        subId: Int?,
                        recipientAddress: String,
                        text: String,
                        sentIntent: PendingIntent,
                    ) {
                        radioSentCount.incrementAndGet()
                    }

                    override fun sendMultipart(
                        subId: Int?,
                        recipientAddress: String,
                        parts: List<String>,
                        sentIntents: List<PendingIntent>,
                    ) {
                        radioSentCount.incrementAndGet()
                    }
                }
            val roleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                }
            val noOpInboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit
                }

            lateinit var coordinator: DirectBootScheduleCoordinator
            val dispatcherWithVaultDao =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { countingLedgerDao },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport = smsTransport,
                    providerStore = TelephonySmsProviderStore(context, noOpInboxSorter),
                    smsRoleController = roleController,
                    coordinatorProvider = Provider { coordinator },
                    ioDispatcher = Dispatchers.Unconfined,
                    vaultTrashDaoProvider = Provider { countingVaultDao },
                )
            val dispatcherWithLedgerFallback =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { countingLedgerDao },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport = smsTransport,
                    providerStore = TelephonySmsProviderStore(context, noOpInboxSorter),
                    smsRoleController = roleController,
                    coordinatorProvider = Provider { coordinator },
                    ioDispatcher = Dispatchers.Unconfined,
                    vaultTrashDaoProvider = null,
                )
            coordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    userUnlockedChecker =
                        object : UserUnlockedChecker {
                            override fun isUserUnlocked(): Boolean = true
                        },
                    fallbackWorkScheduler =
                        object : FallbackWorkScheduler {
                            override fun scheduleInexactFallbackWork(
                                uniqueKey: String,
                                delayMillis: Long,
                            ) = Unit

                            override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                        },
                    reminderDaoProvider = Provider { db.reminderScheduleDao() },
                    ledgerDaoProvider = Provider { countingLedgerDao },
                    radioDispatcherProvider = Provider { dispatcherWithVaultDao },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            // 1) Vaulted recipient via VaultTrashDao path -> suppressed, zero radio sends, zero full scans
            val vaultedBundle =
                dispatcherWithVaultDao.scheduleMessage(
                    conversationId = 900L,
                    recipientAddress = "+15550100888",
                    recipientDisplayName = "Vaulted",
                    bodyText = "Should be suppressed",
                    scheduledForEpochMillis = now - 1_000L,
                    nowEpochMillis = now - 5_000L,
                )
            vaultIndexedCalls.set(0)
            val vaultedDispatched =
                dispatcherWithVaultDao.dispatchDueMessage(vaultedBundle.message.scheduleUuid, nowEpochMillis = now)
            assertFalse("Vaulted scheduled message must not dispatch", vaultedDispatched)
            assertEquals(0, radioSentCount.get())
            assertEquals(1, vaultIndexedCalls.get())
            assertEquals(0, vaultGetAllCalls.get())
            assertEquals(0, ledgerGetAllCalls.get())

            // 2) Vaulted recipient via ScheduledMessageLedgerDao fallback path -> suppressed, zero radio sends, zero full scans
            val fallbackBundle =
                dispatcherWithLedgerFallback.scheduleMessage(
                    conversationId = 901L,
                    recipientAddress = "+15550100888",
                    recipientDisplayName = "Vaulted Fallback",
                    bodyText = "Should be suppressed on fallback",
                    scheduledForEpochMillis = now - 1_000L,
                    nowEpochMillis = now - 5_000L,
                )
            ledgerIndexedCalls.set(0)
            val fallbackDispatched =
                dispatcherWithLedgerFallback.dispatchDueMessage(
                    fallbackBundle.message.scheduleUuid,
                    nowEpochMillis = now,
                )
            assertFalse("Vaulted scheduled message must not dispatch on fallback path", fallbackDispatched)
            assertEquals(0, radioSentCount.get())
            assertEquals(1, ledgerIndexedCalls.get())
            assertEquals(0, vaultGetAllCalls.get())
            assertEquals(0, ledgerGetAllCalls.get())
        }

    private object NoOpAwayModeStatusNotifier : AwayModeStatusNotifier {
        override fun showOrUpdate(
            settings: AwayModeSettings,
            nowEpochMillis: Long,
        ) = Unit

        override fun cancel() = Unit
    }
}
