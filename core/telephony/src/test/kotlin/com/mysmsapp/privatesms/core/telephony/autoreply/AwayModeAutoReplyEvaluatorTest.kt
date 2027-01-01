@file:Suppress("LongMethod", "LongParameterList", "LargeClass")

package com.mysmsapp.privatesms.core.telephony.autoreply

import android.app.Application
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.CellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AwayModeAutoReplyEvaluatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: AwayModePreferencesStore
    private lateinit var statusNotifier: RecordingAwayModeStatusNotifier
    private val sentReplies = mutableListOf<RecordedOutboundReply>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "away_mode_test_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
        statusNotifier = RecordingAwayModeStatusNotifier()
        sentReplies.clear()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `persists cooldown timestamp before sending and blocks rapid repeat messages until cooldown expires`() =
        runTest {
            val baseTime = 1_750_000_000_000L
            var now = baseTime
            var cooldownObservedDuringSend: Long? = null

            store.setEnabled(true, nowMillis = now)
            store.setCooldownMinutes(30, nowMillis = now)
            store.setActivePreset(AwayModePreset.DRIVING, nowMillis = now)

            val evaluator =
                AwayModeAutoReplyEvaluator(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    sendOutboundSms = { recipient, body, subId, timestamp ->
                        // Critical anti-loop guarantee: cooldown timestamp must already be persisted
                        // in AppMetadataDao BEFORE the outbound SMS dispatch executes.
                        cooldownObservedDuringSend = store.getLastAutoReplyTimestampMillis("+14155550199")
                        sentReplies += RecordedOutboundReply(recipient, body, subId, timestamp)
                        OutboundSmsResult.Sent(
                            messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, 1L)),
                            resolvedSubId = subId,
                        )
                    },
                    clockMillis = { now },
                )

            val firstOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+1 (415) 555-0199",
                        body = "Are you on your way?",
                        subId = 2,
                        threadId = 10L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )

            assertTrue(firstOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(baseTime, cooldownObservedDuringSend)
            assertEquals(1, sentReplies.size)
            assertEquals(2, sentReplies.single().subId)
            assertEquals(AwayModePreset.DRIVING.defaultReplyText, sentReplies.single().body)

            // 10 minutes later (within 30-min cooldown) -> skipped
            now = baseTime + 10 * 60_000L
            val secondOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550199",
                        body = "Hello?",
                        subId = 2,
                        threadId = 10L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.COOLDOWN_ACTIVE), secondOutcome)
            assertEquals(1, sentReplies.size)

            // 31 minutes later (cooldown elapsed) -> sends again
            now = baseTime + 31 * 60_000L
            val thirdOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550199",
                        body = "Still driving?",
                        subId = 2,
                        threadId = 10L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertTrue(thirdOutcome is AwayModeEvaluationOutcome.Replied)
            assertEquals(2, sentReplies.size)
        }

    @Test
    fun `skips short codes, alphanumeric TRAI headers, email gateways, empty addresses, and self numbers`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)

            val simProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getDefaultSmsSubscriptionId(): Int = 1

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 1,
                                simSlotIndex = 0,
                                displayName = "SIM 1",
                                carrierName = "Carrier",
                                phoneNumber = "+14155550100",
                                isDefaultSms = true,
                            ),
                        )
                }

            val evaluator =
                createEvaluator(
                    activeSimProvider = simProvider,
                    clockMillis = { now },
                )

            val nonPersonalSenders =
                listOf(
                    "1909",
                    "56767",
                    "5676789",
                    "+1234",
                    "VM-HDFCBK-T",
                    "AD-ICICIB",
                    "alerts@bank.example.com",
                    "",
                    "   ",
                    "insert-address-token",
                    "1408001234",
                    "01408001234",
                    "911408001234",
                    "0911408001234",
                    "+911408001234",
                    "00911408001234",
                    "1600123456",
                    "01600123456",
                    "911600123456",
                    "0911600123456",
                    "+911600123456",
                    "00911600123456",
                    "1800123456",
                    "01800123456",
                    "911800123456",
                    "0911800123456",
                    "+911800123456",
                    "00911800123456",
                    "18001234567",
                    "018001234567",
                    "9118001234567",
                    "09118001234567",
                    "+9118001234567",
                    "009118001234567",
                    "1860123456",
                    "01860123456",
                    "911860123456",
                    "0911860123456",
                    "+911860123456",
                    "00911860123456",
                    "18601234567",
                    "018601234567",
                    "9118601234567",
                    "09118601234567",
                    "+9118601234567",
                    "009118601234567",
                )

            nonPersonalSenders.forEach { sender ->
                val outcome =
                    evaluator.evaluateAndReplyIfEligible(
                        AwayModeInboundCandidate(
                            senderAddress = sender,
                            body = "Hello there",
                            subId = 1,
                            threadId = 20L,
                            receivedAtEpochMs = now,
                            isSavedContact = true,
                        ),
                    )
                assertEquals(
                    "Expected non-personal sender '$sender' to be skipped",
                    AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.NON_PERSONAL_SENDER),
                    outcome,
                )
            }

            // Device's own SIM number must be skipped to prevent self-loop
            val selfOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550100",
                        body = "Note to self",
                        subId = 1,
                        threadId = 21L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SELF_NUMBER), selfOutcome)
            assertTrue(sentReplies.isEmpty())

            // Personal Indian mobile, 091-prefixed mobile, Indian STD landline, and international numbers still pass
            val personalSenders =
                listOf(
                    "9876543210",
                    "+919876543211",
                    "0919876543212",
                    "+912212345678",
                    "01123456789",
                    "+14085551234",
                    "+16045551234",
                )

            personalSenders.forEachIndexed { index, sender ->
                assertTrue(
                    "Expected personal sender '$sender' to pass isPersonalPhoneAddress",
                    AwayModeAutoReplyEvaluator.isPersonalPhoneAddress(sender),
                )
                val outcome =
                    evaluator.evaluateAndReplyIfEligible(
                        AwayModeInboundCandidate(
                            senderAddress = sender,
                            body = "Hello there",
                            subId = 1,
                            threadId = 30L + index,
                            receivedAtEpochMs = now,
                            isSavedContact = true,
                        ),
                    )
                assertTrue(
                    "Expected personal sender '$sender' to receive Away Mode reply, got $outcome",
                    outcome is AwayModeEvaluationOutcome.Replied,
                )
            }
            assertEquals(personalSenders.size, sentReplies.size)
        }

    @Test
    fun `enforces audience scope, Do Not Reply exclusions, blocked senders, vaulted threads, OTP, scam, and group MMS`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setAudienceScope(AwayModeAudienceScope.SAVED_CONTACTS_ONLY, nowMillis = now)
            store.addDoNotReplyExclusion("+14155550222", nowMillis = now)

            val blockRuleDao: BlockRuleDao = database.blockRuleDao()
            blockRuleDao.upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-blocked",
                    ruleType = "SENDER",
                    pattern = "+14155550333",
                    normalizedPattern = "+14155550333",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 99L,
                    normalizedAddressKey = "+14155550444",
                    lockedAtMillis = now,
                ),
            )

            val evaluator =
                createEvaluator(
                    blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
                    vaultTrashDao = database.vaultTrashDao(),
                    clockMillis = { now },
                )

            // Unsaved contact skipped when SAVED_CONTACTS_ONLY
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.NOT_SAVED_CONTACT),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550111",
                        body = "Hey",
                        subId = 1,
                        threadId = 1L,
                        receivedAtEpochMs = now,
                        isSavedContact = false,
                    ),
                ),
            )

            // Do Not Reply exclusion skipped
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.EXCLUDED_SENDER),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550222",
                        body = "Hey",
                        subId = 1,
                        threadId = 2L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )

            // Blocked sender skipped
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.BLOCKED_SENDER),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550333",
                        body = "Hey",
                        subId = 1,
                        threadId = 3L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )

            // Vaulted thread skipped even if candidate flag was false
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.VAULTED_THREAD),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550444",
                        body = "Secret",
                        subId = 1,
                        threadId = 99L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )

            // OTP message skipped
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.OTP_MESSAGE),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550555",
                        body = "Your verification code is 482910",
                        subId = 1,
                        threadId = 5L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )

            // Scam-flagged message skipped
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SCAM_FLAGGED),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550666",
                        body = "Click here to claim prize",
                        subId = 1,
                        threadId = 6L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                        isScamFlagged = true,
                    ),
                ),
            )

            // Non 1-to-1 / group MMS skipped
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.NOT_ONE_TO_ONE_SMS),
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550777",
                        body = "Group message",
                        subId = 1,
                        threadId = 7L,
                        receivedAtEpochMs = now,
                        isOneToOneSms = false,
                        isSavedContact = true,
                    ),
                ),
            )

            assertTrue(sentReplies.isEmpty())
        }

    @Test
    fun `auto-expiry deactivates Away Mode, cancels status notification, and sends no reply`() =
        runTest {
            val baseTime = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = baseTime)
            store.setExpiresAtEpochMillis(baseTime + 60_000L, nowMillis = baseTime)

            val evaluator =
                createEvaluator(
                    clockMillis = { baseTime + 120_000L },
                )

            val outcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550888",
                        body = "Are you free now?",
                        subId = 1,
                        threadId = 8L,
                        receivedAtEpochMs = baseTime + 120_000L,
                        isSavedContact = true,
                    ),
                )

            assertEquals(AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.EXPIRED), outcome)
            assertFalse(store.loadSettings().isEnabled)
            assertNull(store.loadSettings().expiresAtEpochMillis)
            assertEquals(1, statusNotifier.cancelCount)
            assertTrue(sentReplies.isEmpty())
        }

    @Test
    fun `pauses while roaming, respects per-SIM toggle, and fails closed during Direct Boot`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setPauseWhileRoaming(true, nowMillis = now)
            store.setSimEnabled(subscriptionId = 2, enabled = false, nowMillis = now)

            // Roaming active -> skipped
            val roamingEvaluator =
                createEvaluator(
                    cellularRoamingChecker = CellularRoamingChecker { true },
                    clockMillis = { now },
                )
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.ROAMING_PAUSED),
                roamingEvaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550901",
                        body = "Hi",
                        subId = 1,
                        threadId = 11L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )

            // SIM 2 disabled -> skipped on subId 2, allowed on subId 1
            val dualSimEvaluator = createEvaluator(clockMillis = { now })
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.SIM_DISABLED),
                dualSimEvaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550902",
                        body = "Hi on SIM 2",
                        subId = 2,
                        threadId = 12L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )
            assertTrue(
                dualSimEvaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550902",
                        body = "Hi on SIM 1",
                        subId = 1,
                        threadId = 12L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ) is AwayModeEvaluationOutcome.Replied,
            )

            // Direct Boot locked -> fail closed
            val lockedEvaluator =
                createEvaluator(
                    isUserUnlocked = { false },
                    clockMillis = { now },
                )
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.DIRECT_BOOT_LOCKED),
                lockedEvaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550903",
                        body = "Hi while locked",
                        subId = 1,
                        threadId = 13L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                ),
            )
        }

    @Test
    fun `coordinator invokes evaluator for 1-to-1 SMS and skips muted threads and MMS`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setActivePreset(AwayModePreset.MEETING, nowMillis = now)
            val evaluator = createEvaluator(clockMillis = { now })

            val contacts =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address == "+14155550123") {
                            ContactSummary(displayName = "Priya", phoneNumber = "+14155550123")
                        } else {
                            null
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = NoOpNotificationDispatcher,
                    backgroundInboxSorter = NoOpInboxSorter,
                    contactsResolver = contacts,
                    notificationAllowPredicate = { _, _, _ -> true },
                    preferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    awayModeAutoReplyEvaluator = evaluator,
                    isUserUnlocked = { true },
                )

            // 1-to-1 SMS from saved contact -> replies on inbound subId
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 100L),
                    sender = "+14155550123",
                    body = "Can you call me?",
                    subId = 3,
                    threadId = 50L,
                    receivedAtEpochMs = now,
                ),
            )
            assertEquals(1, sentReplies.size)
            assertEquals(3, sentReplies.single().subId)
            assertEquals(AwayModePreset.MEETING.defaultReplyText, sentReplies.single().body)

            // Inbound MMS -> never auto-replied
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.Inbox.CONTENT_URI, 101L),
                    senderAddress = "+14155550123",
                    subject = "Photo",
                    previewText = "Photo",
                    retryableDownloadPending = false,
                    subId = 3,
                    threadId = 50L,
                    receivedAtEpochMs = now + 40 * 60_000L,
                    isGroupThread = true,
                ),
            )
            assertEquals(1, sentReplies.size)

            // Muted thread -> never auto-replied
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:51",
                    isMuted = true,
                ),
            )
            coordinator.processInboundSms(
                InboundSmsPostPersistenceRequest(
                    messageUri = ContentUris.withAppendedId(Telephony.Sms.Inbox.CONTENT_URI, 102L),
                    sender = "+14155550124",
                    body = "Muted ping",
                    subId = 3,
                    threadId = 51L,
                    receivedAtEpochMs = now,
                ),
            )
            assertEquals(1, sentReplies.size)
        }

    @Test
    fun `NotificationActionReceiver turns off Away Mode and cancels ongoing notification`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setExpiresAtEpochMillis(now + 3_600_000L, nowMillis = now)

            val receiver =
                NotificationActionReceiver(
                    awayModePreferencesStoreOverride = store,
                    awayModeStatusNotifierOverride = statusNotifier,
                    userUnlockedOverride = { true },
                )
            val intent =
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = AwayModeStatusNotifier.ACTION_TURN_OFF_AWAY_MODE
                }
            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            assertFalse(store.loadSettings().isEnabled)
            assertNull(store.loadSettings().expiresAtEpochMillis)
            assertTrue(statusNotifier.cancelCount >= 1)
            assertNotNull(store.loadSettings())
        }

    @Test
    fun `NotificationActionReceiver blocks turning off Away Mode while Whole-App Lock is locked and allows when unlocked`() =
        runTest {
            val now = 1_750_000_000_000L
            val expiresAt = now + 3_600_000L
            store.setEnabled(true, nowMillis = now)
            store.setExpiresAtEpochMillis(expiresAt, nowMillis = now)

            val authSessionManager =
                VaultAuthSessionManager().apply {
                    setAppLockEnabled(true)
                }
            assertTrue(authSessionManager.isWholeAppLocked())

            val receiver =
                NotificationActionReceiver(
                    vaultAuthSessionManagerOverride = authSessionManager,
                    awayModePreferencesStoreOverride = store,
                    awayModeStatusNotifierOverride = statusNotifier,
                    userUnlockedOverride = { true },
                )
            val intent =
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = AwayModeStatusNotifier.ACTION_TURN_OFF_AWAY_MODE
                }

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            assertTrue(store.loadSettings().isEnabled)
            assertEquals(expiresAt, store.loadSettings().expiresAtEpochMillis)
            assertEquals(0, statusNotifier.cancelCount)

            authSessionManager.unlockAppWithBiometricSuccess()
            authSessionManager.setAppLockEnabled(false)
            assertFalse(authSessionManager.isWholeAppLocked())

            receiver.onReceive(context, intent)
            receiver.lastAsyncJob?.join()

            assertFalse(store.loadSettings().isEnabled)
            assertNull(store.loadSettings().expiresAtEpochMillis)
            assertEquals(1, statusNotifier.cancelCount)
        }

    @Test
    fun `saved contact is exempt from KEYWORD and REGEX block rules but still blocked by explicit SENDER rule`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setAudienceScope(AwayModeAudienceScope.ALL_PERSONAL_NUMBERS, nowMillis = now)
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "kw-loan",
                    ruleType = "KEYWORD",
                    pattern = "instant loan",
                    normalizedPattern = "instant loan",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rx-vote",
                    ruleType = "REGEX",
                    pattern = """vote\s+now""",
                    normalizedPattern = """vote\s+now""",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "sender-explicit",
                    ruleType = "SENDER",
                    pattern = "+14155550999",
                    normalizedPattern = "+14155550999",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )

            val matcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao())
            val evaluator =
                createEvaluator(
                    blockRuleMatcher = matcher,
                    clockMillis = { now },
                )

            // Saved contact matching KEYWORD rule -> exempt, receives auto-reply
            val savedKeywordOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550111",
                        body = "Did you hear about that instant loan offer?",
                        subId = 1,
                        threadId = 11L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertTrue(savedKeywordOutcome is AwayModeEvaluationOutcome.Replied)

            // Saved contact matching REGEX rule -> exempt, receives auto-reply
            val savedRegexOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550222",
                        body = "Please vote now for pizza!",
                        subId = 1,
                        threadId = 12L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertTrue(savedRegexOutcome is AwayModeEvaluationOutcome.Replied)

            // Unsaved sender matching KEYWORD rule -> skipped as BLOCKED_SENDER
            val unsavedKeywordOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550333",
                        body = "Apply for an instant loan today!",
                        subId = 1,
                        threadId = 13L,
                        receivedAtEpochMs = now,
                        isSavedContact = false,
                    ),
                )
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.BLOCKED_SENDER),
                unsavedKeywordOutcome,
            )

            // Saved contact matching explicit SENDER rule -> still skipped as BLOCKED_SENDER
            val savedExplicitSenderOutcome =
                evaluator.evaluateAndReplyIfEligible(
                    AwayModeInboundCandidate(
                        senderAddress = "+14155550999",
                        body = "Hello there",
                        subId = 1,
                        threadId = 14L,
                        receivedAtEpochMs = now,
                        isSavedContact = true,
                    ),
                )
            assertEquals(
                AwayModeEvaluationOutcome.Skipped(AwayModeSkipReason.BLOCKED_SENDER),
                savedExplicitSenderOutcome,
            )
            assertEquals(2, sentReplies.size)
        }

    private fun createEvaluator(
        cellularRoamingChecker: CellularRoamingChecker = CellularRoamingChecker { false },
        activeSimProvider: ActiveSimProvider = com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider,
        blockRuleMatcher: BlockRuleMatcher? = null,
        vaultTrashDao: com.mysmsapp.privatesms.core.database.VaultTrashDao? = null,
        isUserUnlocked: () -> Boolean = { true },
        clockMillis: () -> Long = { System.currentTimeMillis() },
    ): AwayModeAutoReplyEvaluator =
        AwayModeAutoReplyEvaluator(
            preferencesStore = store,
            statusNotifier = statusNotifier,
            sendOutboundSms = { recipient, body, subId, timestamp ->
                sentReplies += RecordedOutboundReply(recipient, body, subId, timestamp)
                OutboundSmsResult.Sent(
                    messageUris = listOf(ContentUris.withAppendedId(Telephony.Sms.Sent.CONTENT_URI, sentReplies.size.toLong())),
                    resolvedSubId = subId,
                )
            },
            cellularRoamingChecker = cellularRoamingChecker,
            activeSimProvider = activeSimProvider,
            blockRuleMatcher = blockRuleMatcher,
            vaultTrashDao = vaultTrashDao,
            isUserUnlocked = isUserUnlocked,
            clockMillis = clockMillis,
        )

    private data class RecordedOutboundReply(
        val recipient: String,
        val body: String,
        val subId: Int,
        val timestampEpochMs: Long,
    )

    private class RecordingAwayModeStatusNotifier : AwayModeStatusNotifier {
        var lastShownSettings: AwayModeSettings? = null
        var cancelCount: Int = 0

        override fun showOrUpdate(
            settings: AwayModeSettings,
            nowEpochMillis: Long,
        ) {
            if (!settings.isEnabled) {
                cancel()
            } else {
                lastShownSettings = settings
            }
        }

        override fun cancel() {
            cancelCount += 1
        }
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

    private object NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }
}
