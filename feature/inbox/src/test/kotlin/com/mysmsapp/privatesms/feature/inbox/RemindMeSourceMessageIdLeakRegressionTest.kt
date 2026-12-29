package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.ZoneId
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemindMeSourceMessageIdLeakRegressionTest {
    @Test
    fun scheduleRemindMe_andOfferReminderForSms42_purgeCompletelyOnVaultAndRejectReschedule() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(app)
            val now = 1_765_000_000_000L
            try {
                val (coordinator, indexStore) = createCoordinator(app, db)
                val vm = createBoundViewModel(app, db, coordinator, threadId = 420L, sender = "+919876543210")
                val sms42 = sampleEvaluatedMessage(messageId = "sms:42", body = "Confidential OTP follow-up")

                vm.scheduleRemindMe(
                    message = sms42,
                    request = RemindMeScheduleRequest.forPreset(RemindMePreset.IN_ONE_HOUR),
                    nowMillis = now,
                )
                coordinator.scheduleReminder(
                    reminderId = UUID.randomUUID().toString(),
                    scheduleId = UUID.randomUUID().toString(),
                    reminderType = ReminderType.CUSTOM,
                    title = "Swiggy — Flat Rs.150 OFF",
                    providerName = "Swiggy",
                    eventEpochMillis = now + 7_200_000L,
                    triggerEpochMillis = now + 3_600_000L,
                    referenceCode = "SWIGGY150",
                    nowEpochMillis = now,
                    sourceMessageId = 42L,
                )

                val beforeVault = db.reminderScheduleDao().observeNonDismissedRemindersWithSchedules().first()
                assertEquals(2, beforeVault.size)
                assertTrue(beforeVault.all { it.reminder.sourceMessageId == 42L })
                assertEquals(2, readDirectBootEntries(indexStore).size)

                markMessageVaultOwned(db, protocol = MessageProtocol.SMS, providerId = 42L, now = now)
                val purgedCount = coordinator.purgeRemindersForSourceMessageIds(listOf(42L), now + 1_000L)

                assertEquals(2, purgedCount)
                assertTrue(readDirectBootEntries(indexStore).isEmpty())
                assertTrue(
                    db
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first()
                        .isEmpty(),
                )

                // Stale UI retrying RemindMe on already-vaulted SMS 42 must be rejected.
                vm.scheduleRemindMe(
                    message = sms42,
                    request = RemindMeScheduleRequest.forPreset(RemindMePreset.IN_ONE_HOUR),
                    nowMillis = now + 2_000L,
                )
                assertTrue(readDirectBootEntries(indexStore).isEmpty())
                assertTrue(
                    db
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first()
                        .isEmpty(),
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun scheduleRemindMe_handlesMmsWithoutLeakingBodySnippetAndRejectsVaultedMms() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(app)
            val now = 1_765_000_000_000L
            try {
                val (coordinator, indexStore) = createCoordinator(app, db)
                val vm = createBoundViewModel(app, db, coordinator, threadId = 421L, sender = "+919876543211")
                val mms99 = sampleEvaluatedMessage(messageId = "mms:99", body = "Private MMS medical report")

                vm.scheduleRemindMe(
                    message = mms99,
                    request = RemindMeScheduleRequest.forPreset(RemindMePreset.IN_ONE_HOUR),
                    nowMillis = now,
                )

                val reminders = db.reminderScheduleDao().observeNonDismissedRemindersWithSchedules().first()
                assertEquals(1, reminders.size)
                assertNull(reminders.single().reminder.sourceMessageId)
                assertFalse(
                    reminders
                        .single()
                        .reminder.title
                        .contains("Private MMS medical report"),
                )

                // Vaulting MMS 99 must prevent any further RemindMe creation for it.
                markMessageVaultOwned(db, protocol = MessageProtocol.MMS, providerId = 99L, now = now)
                vm.scheduleRemindMe(
                    message = mms99,
                    request = RemindMeScheduleRequest.forPreset(RemindMePreset.LATER_TODAY),
                    nowMillis = now + 1_000L,
                )

                assertEquals(
                    1,
                    db
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first()
                        .size,
                )
                assertEquals(1, readDirectBootEntries(indexStore).size)
            } finally {
                db.close()
            }
        }

    private fun readDirectBootEntries(indexStore: Any): List<*> =
        indexStore.javaClass.getMethod("readEntries").invoke(indexStore) as List<*>

    private suspend fun markMessageVaultOwned(
        db: PrivateSmsDatabase,
        protocol: MessageProtocol,
        providerId: Long,
        now: Long,
    ) {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 420L,
                    address = "+919876543210",
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = "Vaulted",
                    previewSummary = "",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        db.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = protocol,
                suppressedProviderId = providerId,
                suppressedProviderUri = "content://${protocol.name.lowercase()}/$providerId",
                envelopeFingerprint = "fp-${protocol.name}-$providerId",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now,
            ),
        )
    }

    private fun sampleEvaluatedMessage(
        messageId: String,
        body: String,
    ): EvaluatedSmsMessage {
        val sender = "+919876543210"
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = messageId,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_765_000_000_000L,
                ),
            decision =
                ClassificationDecision(
                    messageId = messageId,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash",
                    winningRuleId = "rule-personal",
                    rulePackVersion = "1",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal number",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-personal",
                            winningSignalSummary = "Personal message",
                            compactCardSummary = "Personal",
                            passbookNote = "Not a financial alert",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private fun createCoordinator(
        app: Application,
        db: PrivateSmsDatabase,
    ): Pair<DirectBootScheduleCoordinator, Any> {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val providerInterface = Class.forName("com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider")
        val wrappingKeyProvider =
            Proxy.newProxyInstance(providerInterface.classLoader, arrayOf(providerInterface)) { _, _, _ ->
                wrappingKey
            }
        val storeClass = Class.forName("com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore")
        val indexStore = storeClass.getConstructor(Context::class.java, providerInterface).newInstance(app, wrappingKeyProvider)
        val coordinatorCtor =
            DirectBootScheduleCoordinator::class.java.constructors.first { ctor ->
                !ctor.isSynthetic &&
                    ctor.parameterCount == 11 &&
                    ctor.parameterTypes[9].name.endsWith("CoroutineDispatcher")
            }
        val notificationHelper =
            ScheduleNotificationHelper::class.java.constructors
                .first { it.parameterCount == 3 && it.parameterTypes[1].name.endsWith("VaultAuthSessionManager") }
                .newInstance(app, null, null) as ScheduleNotificationHelper
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        val coordinator =
            coordinatorCtor.newInstance(
                app,
                indexStore,
                notificationHelper,
                exactAlarmCapability,
                userUnlockedChecker,
                fallbackWorkScheduler,
                Provider<ReminderScheduleDao> { db.reminderScheduleDao() },
                Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
                Provider<ScheduledSmsRadioDispatcher> { error("Not used in RemindMe tests") },
                Dispatchers.Unconfined,
                { ZoneId.systemDefault() },
            ) as DirectBootScheduleCoordinator
        return coordinator to indexStore
    }

    private fun createBoundViewModel(
        app: Application,
        db: PrivateSmsDatabase,
        coordinator: DirectBootScheduleCoordinator,
        threadId: Long,
        sender: String,
    ): LiveConversationViewModel {
        val scopedRepo = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> =
                    listOf(
                        ThreadSmsRecord(
                            providerId = 42L,
                            threadId = threadId,
                            address = sender,
                            body = "Confidential OTP follow-up",
                            timestampEpochMs = 1_765_000_000_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                        ),
                    )

                override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

                override suspend fun resolveThreadId(address: String): Long? = threadId

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0

                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
            }
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = scopedRepo,
                telephonyThreadRepository = repo,
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(app),
                directBootScheduleCoordinator = coordinator,
                reminderDao = db.reminderDao(),
                vaultTrashDao = db.vaultTrashDao(),
                contactsResolver = EmptyContactsResolver,
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
                appContext = app,
            )
        vm.bindConversation(senderAddress = sender, threadId = threadId)
        return vm
    }
}
