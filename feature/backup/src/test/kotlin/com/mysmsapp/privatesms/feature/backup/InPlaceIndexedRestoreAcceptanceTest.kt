package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.PsmsbakHeader
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.Slot1KdfSpec
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.AndroidSmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InPlaceIndexedRestoreAcceptanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var smsProvider: InstrumentedTelephonySmsProvider
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(application).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider =
            Robolectric.setupContentProvider(
                InstrumentedTelephonySmsProvider::class.java,
                Telephony.Sms.CONTENT_URI.authority,
            )
        sourceDb = PrivateSmsDatabase.buildInMemoryForTest(application)
        targetDb = PrivateSmsDatabase.buildInMemoryForTest(application)
        val dpDir = application.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        sourceDb.close()
        targetDb.close()
    }

    @Test
    fun ac1_overwriteConfirmed_updatesConflictingSmsInPlace_withZeroDuplicates_andRelinksAudit() {
        val logger = PrivacySafeLogger()
        val passphrase = "overwrite-in-place-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val archivedMessage =
            SmsMessageRecord(
                address = "+919876543210",
                timestampEpochMs = 1_765_000_000_000L,
                body = "Archived canonical SMS body from backup",
                isIncoming = true,
                simSlot = 1,
                isStarred = true,
                category = SmsCategory.TRANSACTIONS.name,
                labels = listOf("IMPORTANT", "BANK"),
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                isRead = false,
                isSeen = false,
            )
        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload =
                    BackupPayload(
                        createdAtEpochMs = 1_765_000_100_000L,
                        messages = listOf(archivedMessage),
                    ),
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        // Seed a conflicting local message at the exact same (address, timestamp, smsType) slot.
        smsProvider.clearAll()
        smsProvider.resetSequence(42L)
        val existingId =
            smsProvider.seedRow(
                address = "+919876543210",
                body = "Locally modified conflicting body",
                date = 1_765_000_000_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = 1,
                seen = 1,
            )
        assertEquals(42L, existingId)
        assertEquals(1, smsProvider.rowCount())
        smsProvider.resetCounters()

        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { targetDb },
                smsRoleController = TestSmsRoleController(held = true),
                logger = logger,
            )
        val manager = BackupRestoreManager(store, logger)

        val outcome =
            runBlocking {
                manager.restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                )
            }
        assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)
        val summary = (outcome as RestoreOutcome.Completed).summary

        assertEquals(0, summary.messagesInserted)
        assertEquals(1, summary.conflictsOverwritten)
        assertEquals(0, summary.duplicatesSkipped)
        assertEquals(0, summary.conflictsPreserved)
        assertEquals(1, smsProvider.rowCount())
        assertEquals(1, smsProvider.updateCalls())
        assertEquals(0, smsProvider.insertCalls())
        assertEquals(0, smsProvider.deleteCalls())

        val updatedRow = smsProvider.allRows().single()
        assertEquals(existingId, updatedRow.id)
        assertEquals("Archived canonical SMS body from backup", updatedRow.body)
        assertEquals(0, updatedRow.read)
        assertEquals(0, updatedRow.seen)

        val audit = runBlocking { targetDb.classificationAuditDao().getByMessageId(existingId.toString()) }
        assertNotNull("Expected ClassificationAuditEntity re-linked to existingId=$existingId", audit)
        assertEquals(SmsCategory.TRANSACTIONS.name, audit!!.category)
        assertEquals("BANK,IMPORTANT", audit.labelsCsv)
    }

    @Test
    fun ac1_overwriteConfirmed_fallsBackToDeleteThenInsertOnlyWhenUpdateReturnsZero() {
        val logger = PrivacySafeLogger()
        val passphrase = "overwrite-fallback-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val archivedMessage =
            SmsMessageRecord(
                address = "+919876543210",
                timestampEpochMs = 1_765_000_000_000L,
                body = "Archived fallback body",
                isIncoming = true,
                category = SmsCategory.TRANSACTIONS.name,
                labels = listOf("FALLBACK"),
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload =
                    BackupPayload(
                        createdAtEpochMs = 1_765_000_100_000L,
                        messages = listOf(archivedMessage),
                    ),
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        smsProvider.clearAll()
        smsProvider.resetSequence(77L)
        smsProvider.seedRow(
            address = "+919876543210",
            body = "Local body before fallback overwrite",
            date = 1_765_000_000_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        smsProvider.forceUpdateZero = true
        smsProvider.resetCounters()

        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { targetDb },
                smsRoleController = TestSmsRoleController(held = true),
                logger = logger,
            )
        val manager = BackupRestoreManager(store, logger)

        val outcome =
            runBlocking {
                manager.restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                )
            } as RestoreOutcome.Completed

        assertEquals(0, outcome.summary.messagesInserted)
        assertEquals(1, outcome.summary.conflictsOverwritten)
        assertEquals(1, smsProvider.rowCount())
        assertEquals(1, smsProvider.updateCalls())
        assertEquals(1, smsProvider.deleteCalls())
        assertEquals(1, smsProvider.insertCalls())
        val finalRow = smsProvider.allRows().single()
        assertEquals("Archived fallback body", finalRow.body)

        val audit = runBlocking { targetDb.classificationAuditDao().getByMessageId(finalRow.id.toString()) }
        assertNotNull(audit)
        assertEquals("FALLBACK", audit!!.labelsCsv)
    }

    @Test
    fun ac2_pass1ConflictDetectionOn1000Messages_queriesTelephonySmsExactlyOnce() {
        val logger = PrivacySafeLogger()
        val passphrase = "indexed-1000-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val messages =
            (1..1_000).map { i ->
                SmsMessageRecord(
                    address = "+91981000${"%04d".format(i)}",
                    timestampEpochMs = 1_765_100_000_000L + i * 1_000L,
                    body = "Archived message #$i",
                    isIncoming = true,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            }
        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload =
                    BackupPayload(
                        createdAtEpochMs = 1_765_102_000_000L,
                        messages = messages,
                    ),
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        // Seed a non-empty local store with 1 conflicting message and 1 exact duplicate.
        smsProvider.clearAll()
        smsProvider.seedRow(
            address = "+919810000001",
            body = "Archived message #1",
            date = 1_765_100_001_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        smsProvider.seedRow(
            address = "+919810000500",
            body = "Conflicting local body for message #500",
            date = 1_765_100_500_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )
        smsProvider.resetCounters()

        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { targetDb },
                smsRoleController = TestSmsRoleController(held = true),
                logger = logger,
            )
        val manager = BackupRestoreManager(store, logger)

        // Pass 1 only (returns ConfirmationRequired): must query Telephony.Sms.CONTENT_URI exactly once.
        val pass1Outcome =
            runBlocking {
                manager.restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                )
            }
        assertTrue("Expected ConfirmationRequired, got $pass1Outcome", pass1Outcome is RestoreOutcome.ConfirmationRequired)
        val confirmation = pass1Outcome as RestoreOutcome.ConfirmationRequired
        assertEquals(1, confirmation.conflictingMessageCount)
        assertEquals(1_000, confirmation.totalArchiveMessages)
        assertEquals(
            "Pass 1 conflict check across 1,000 messages must query Telephony.Sms.CONTENT_URI exactly once",
            1,
            smsProvider.queryCalls(),
        )

        // Pass 1 + Pass 2 full overwrite session: must also query Telephony.Sms.CONTENT_URI exactly once.
        smsProvider.resetCounters()
        val fullOutcome =
            runBlocking {
                manager.restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                )
            } as RestoreOutcome.Completed
        assertEquals(998, fullOutcome.summary.messagesInserted)
        assertEquals(1, fullOutcome.summary.duplicatesSkipped)
        assertEquals(1, fullOutcome.summary.conflictsOverwritten)
        assertEquals(1_000, smsProvider.rowCount())
        assertEquals(
            "Pass 1 + Pass 2 restore session must query Telephony.Sms.CONTENT_URI exactly once",
            1,
            smsProvider.queryCalls(),
        )
    }

    @Test
    fun ac3_typedRemindersWithMultipleSchedules_roundTripAndArmTriggersViaCoordinator() {
        val logger = PrivacySafeLogger()
        val passphrase = "reminders-roundtrip-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val futureBase = System.currentTimeMillis() + 24 * 60 * 60 * 1_000L

        val travelSched1 = "11111111-1111-4111-8111-111111111111"
        val travelSched2 = "22222222-2222-4222-8222-222222222222"
        val billSched1 = "33333333-3333-4333-8333-333333333333"
        val billSched2 = "44444444-4444-4444-8444-444444444444"
        val customSched1 = "55555555-5555-4555-8555-555555555555"

        runBlocking {
            val dao = sourceDb.reminderScheduleDao()
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = "rem-travel-1",
                    reminderType = ReminderType.TRAVEL.name,
                    title = "IndiGo 6E-204 DEL to BLR",
                    providerName = "IndiGo",
                    eventEpochMillis = futureBase + 7_200_000L,
                    amountPaise = null,
                    referenceCode = "PNR9X8Y7",
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = null,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )
            dao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = travelSched1,
                    reminderId = "rem-travel-1",
                    triggerEpochMillis = futureBase + 3_600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )
            dao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = travelSched2,
                    reminderId = "rem-travel-1",
                    triggerEpochMillis = futureBase + 5_400_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )

            dao.upsertReminder(
                ReminderEntity(
                    reminderId = "rem-bill-1",
                    reminderType = ReminderType.BILL.name,
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = futureBase + 86_400_000L,
                    amountPaise = 185_000L,
                    referenceCode = "ACC-9981",
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )
            dao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = billSched1,
                    reminderId = "rem-bill-1",
                    triggerEpochMillis = futureBase + 43_200_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )
            dao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = billSched2,
                    reminderId = "rem-bill-1",
                    triggerEpochMillis = futureBase + 80_000_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )

            dao.upsertReminder(
                ReminderEntity(
                    reminderId = "rem-custom-1",
                    reminderType = ReminderType.CUSTOM.name,
                    title = "Renew Passport",
                    providerName = "PSK",
                    eventEpochMillis = futureBase + 172_800_000L,
                    amountPaise = null,
                    referenceCode = null,
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = null,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )
            dao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = customSched1,
                    reminderId = "rem-custom-1",
                    triggerEpochMillis = futureBase + 100_000_000L,
                    exactAlarmGranted = true,
                    snoozedUntilMillis = futureBase + 110_000_000L,
                    createdAtEpochMillis = futureBase,
                    updatedAtEpochMillis = futureBase,
                ),
            )
        }

        val payload =
            runBlocking {
                DeviceBackupPayloadProvider(
                    context = application,
                    databaseProvider = Provider { sourceDb },
                ).collectPayload(futureBase)
            }
        assertEquals(3, payload.reminders.size)

        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload = payload,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        val directBootIndexStore = createDirectBootIndexStore()
        val coordinator = createCoordinator(targetDb, directBootIndexStore)
        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { targetDb },
                smsRoleController = TestSmsRoleController(held = true),
                logger = logger,
                scheduleCoordinatorProvider = Provider { coordinator },
            )

        val outcome =
            runBlocking {
                BackupRestoreManager(store, logger).restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                )
            } as RestoreOutcome.Completed
        assertEquals(3, outcome.summary.remindersMerged)

        val restoredBundles =
            runBlocking {
                targetDb.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            }.associateBy { it.reminder.reminderId }

        assertEquals(3, restoredBundles.size)

        val travel = restoredBundles.getValue("rem-travel-1")
        assertEquals(ReminderType.TRAVEL.name, travel.reminder.reminderType)
        assertEquals(ReminderStatus.ACTIVE.name, travel.reminder.status)
        assertEquals("IndiGo", travel.reminder.providerName)
        assertEquals(setOf(travelSched1, travelSched2), travel.schedules.map { it.scheduleId }.toSet())

        val bill = restoredBundles.getValue("rem-bill-1")
        assertEquals(ReminderType.BILL.name, bill.reminder.reminderType)
        assertEquals("BESCOM", bill.reminder.providerName)
        assertEquals("FREQ=MONTHLY;INTERVAL=1", bill.reminder.recurrenceRule)
        assertEquals(setOf(billSched1, billSched2), bill.schedules.map { it.scheduleId }.toSet())

        val custom = restoredBundles.getValue("rem-custom-1")
        assertEquals(ReminderType.CUSTOM.name, custom.reminder.reminderType)
        assertEquals(1, custom.schedules.size)
        assertEquals(customSched1, custom.schedules.single().scheduleId)
        assertEquals(futureBase + 110_000_000L, custom.schedules.single().snoozedUntilMillis)

        // DirectBootScheduleCoordinator.reconcileAll(BACKUP_RESTORED) must have armed all 5 pending schedules.
        val armedEntries = directBootIndexStore.readEntries()
        assertEquals(5, armedEntries.size)
        assertEquals(
            setOf(travelSched1, travelSched2, billSched1, billSched2, customSched1),
            armedEntries.map { it.scheduleUuid }.toSet(),
        )
        assertEquals(5, coordinator.armedDirectBootCount.value)
    }

    @Test
    fun ac4_passbookMultiStateTransactions_roundTripWithoutFlatteningOrInflatingNetSpend() {
        val logger = PrivacySafeLogger()
        val passphrase = "passbook-roundtrip-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val baseTime = 1_765_200_000_000L

        runBlocking {
            val dao = sourceDb.passbookDao()
            dao.upsertSmsMessages(
                listOf("sms-1", "sms-2", "sms-3", "sms-4").mapIndexed { idx, smsId ->
                    SmsMessageMetaEntity(
                        smsId = smsId,
                        senderAddress = "AX-HDFCBK-S",
                        previewBody = "",
                        timestampEpochMillis = baseTime + idx * 1_000L,
                        simSlot = 1,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = baseTime + idx * 1_000L,
                        updatedAt = baseTime + idx * 1_000L,
                    )
                },
            )
            dao.upsertTransactions(
                listOf(
                    FinancialTransactionEntity(
                        id = "tx-upcoming-mandate",
                        sourceSmsId = "sms-1",
                        pairedSourceSmsId = null,
                        accountId = "bank_account_hdfc_1111",
                        counterpartyAccountId = null,
                        institution = "HDFC",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1111",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.OPEN,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = "UMN99887766@hdfcbank",
                        rrn = null,
                        merchantRaw = "NETFLIX",
                        merchantNormalized = "netflix",
                        merchantDisplayName = "Netflix",
                        amountPaise = 64_900L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = baseTime + 86_400_000L,
                        occurredAtEpochMillis = baseTime,
                        paymentRail = PaymentRail.UPI_AUTOPAY,
                        direction = TransactionDirection.NOTICE,
                        reportedBalanceAfterPaise = 5_000_000L,
                        availableLimitAfterPaise = null,
                        confidence = 0.99f,
                        userOverridden = false,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    FinancialTransactionEntity(
                        id = "tx-mandate-reg",
                        sourceSmsId = "sms-2",
                        pairedSourceSmsId = null,
                        accountId = "bank_account_hdfc_1111",
                        counterpartyAccountId = null,
                        institution = "HDFC",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1111",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.MANDATE_REGISTRATION,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = "UMN11223344@hdfcbank",
                        rrn = null,
                        merchantRaw = "SPOTIFY",
                        merchantNormalized = "spotify",
                        merchantDisplayName = "Spotify",
                        amountPaise = 0L,
                        maxMandateCapPaise = 1_500_000L,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = baseTime + 1_000L,
                        paymentRail = PaymentRail.E_MANDATE,
                        direction = TransactionDirection.NOTICE,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = null,
                        confidence = 0.97f,
                        userOverridden = false,
                        createdAt = baseTime + 1_000L,
                        updatedAt = baseTime + 1_000L,
                    ),
                    FinancialTransactionEntity(
                        id = "tx-rupay-cc-upi",
                        sourceSmsId = "sms-3",
                        pairedSourceSmsId = null,
                        accountId = "rupay_credit_card_icici_4321",
                        counterpartyAccountId = null,
                        institution = "ICICI",
                        accountKind = AccountKind.RUPAY_CREDIT_CARD,
                        last4 = "4321",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = "412345678901",
                        merchantRaw = "ZOMATO",
                        merchantNormalized = "zomato",
                        merchantDisplayName = "Zomato",
                        amountPaise = 125_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = baseTime + 2_000L,
                        paymentRail = PaymentRail.RUPAY_CREDIT_UPI,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = 9_875_000L,
                        confidence = 0.99f,
                        userOverridden = false,
                        createdAt = baseTime + 2_000L,
                        updatedAt = baseTime + 2_000L,
                    ),
                    FinancialTransactionEntity(
                        id = "tx-internal-transfer",
                        sourceSmsId = "sms-4",
                        pairedSourceSmsId = null,
                        accountId = "bank_account_hdfc_1111",
                        counterpartyAccountId = null,
                        institution = "HDFC",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1111",
                        counterpartyLast4 = "4321",
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = "412345678999",
                        merchantRaw = "ICICI CC BILLPAY",
                        merchantNormalized = "icici cc billpay",
                        merchantDisplayName = "ICICI CC BillPay",
                        amountPaise = 500_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = baseTime + 3_000L,
                        paymentRail = PaymentRail.NEFT,
                        direction = TransactionDirection.NEUTRAL,
                        reportedBalanceAfterPaise = 4_500_000L,
                        availableLimitAfterPaise = null,
                        confidence = 0.95f,
                        userOverridden = true,
                        createdAt = baseTime + 3_000L,
                        updatedAt = baseTime + 3_000L,
                    ),
                ),
            )
        }

        val payload =
            runBlocking {
                DeviceBackupPayloadProvider(
                    context = application,
                    databaseProvider = Provider { sourceDb },
                ).collectPayload(baseTime + 10_000L)
            }
        assertEquals(4, payload.financeTransactions.size)

        val archiveBytes =
            encryptPayloadToPsmsbk01Bytes(
                payload = payload,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            )

        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { targetDb },
                smsRoleController = TestSmsRoleController(held = true),
                logger = logger,
            )
        val outcome =
            runBlocking {
                BackupRestoreManager(store, logger).restoreFromArchiveStream(
                    openArchiveStream = { archiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                )
            } as RestoreOutcome.Completed
        assertEquals(4, outcome.summary.financeRecordsMerged)

        val restoredTxns =
            runBlocking { targetDb.passbookDao().getTransactionsSnapshot() }
                .associateBy { it.id }
        assertEquals(4, restoredTxns.size)

        val upcoming = restoredTxns.getValue("tx-upcoming-mandate")
        assertEquals(AccountKind.BANK_ACCOUNT, upcoming.accountKind)
        assertEquals(FinancialTransactionState.UPCOMING_MANDATE, upcoming.state)
        assertEquals(MandateLifecycleStatus.OPEN, upcoming.mandateStatus)
        assertEquals(PaymentRail.UPI_AUTOPAY, upcoming.paymentRail)
        assertEquals(baseTime + 86_400_000L, upcoming.scheduledDebitEpochMillis)
        assertEquals("UMN99887766@hdfcbank", upcoming.umnOrMandateRef)

        val mandateReg = restoredTxns.getValue("tx-mandate-reg")
        assertEquals(FinancialTransactionState.MANDATE_REGISTRATION, mandateReg.state)
        assertEquals(PaymentRail.E_MANDATE, mandateReg.paymentRail)
        assertEquals(1_500_000L, mandateReg.maxMandateCapPaise)
        assertEquals("UMN11223344@hdfcbank", mandateReg.umnOrMandateRef)

        val rupaySpend = restoredTxns.getValue("tx-rupay-cc-upi")
        assertEquals(AccountKind.RUPAY_CREDIT_CARD, rupaySpend.accountKind)
        assertEquals(FinancialTransactionState.CREDIT_CARD_UPI_SPEND, rupaySpend.state)
        assertEquals(PaymentRail.RUPAY_CREDIT_UPI, rupaySpend.paymentRail)
        assertEquals(9_875_000L, rupaySpend.availableLimitAfterPaise)
        assertEquals("412345678901", rupaySpend.rrn)

        val transfer = restoredTxns.getValue("tx-internal-transfer")
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, transfer.state)
        assertEquals(PaymentRail.NEFT, transfer.paymentRail)
        assertEquals("4321", transfer.counterpartyLast4)
        assertEquals("412345678999", transfer.rrn)
        assertTrue(transfer.userOverridden)

        // Net spend must ONLY count CREDIT_CARD_UPI_SPEND (125_000 paise), NOT mandates or internal transfers.
        val netSpendPaise =
            restoredTxns.values
                .filter { it.state.countsTowardNetSpend }
                .sumOf { it.amountPaise }
        assertEquals(125_000L, netSpendPaise)

        // Matching FinancialAccountEntity rows must be upserted via PassbookDao.upsertAccounts.
        val accounts = runBlocking { targetDb.passbookDao().getAccountsSnapshot() }
        assertEquals(2, accounts.size)
        val bankAcc = accounts.first { it.accountKind == AccountKind.BANK_ACCOUNT }
        assertEquals("HDFC", bankAcc.institution)
        assertEquals("1111", bankAcc.last4)
        assertEquals(4_500_000L, bankAcc.reportedBalancePaise)

        val cardAcc = accounts.first { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
        assertEquals("ICICI", cardAcc.institution)
        assertEquals("4321", cardAcc.last4)
        assertEquals(9_875_000L, cardAcc.availableCreditLimitPaise)
        assertEquals(125_000L, cardAcc.cycleUpiSpendPaise)
    }

    @Test
    fun ac5_legacyV1ArchiveOmittingNewFields_restoresWithSafeDefaultsAndSynthesizesActiveSchedule() {
        val logger = PrivacySafeLogger()
        val passphrase = "legacy-v1-compat-passphrase".toCharArray()
        val futureDue = System.currentTimeMillis() + 48 * 60 * 60 * 1_000L

        // Raw legacy BackupPayload JSON omitting all new ReminderRecord and FinanceTransactionRecord fields.
        val legacyPayloadJson =
            """
            {
              "schemaVersion": 1,
              "createdAtEpochMs": 1765000000000,
              "appVersion": "0.9.0",
              "messages": [
                {
                  "address": "+919876500001",
                  "timestampEpochMs": 1765000001000,
                  "body": "Legacy v1 archived SMS",
                  "isIncoming": true
                }
              ],
              "reminders": [
                {
                  "id": "legacy-rem-1",
                  "title": "Legacy Broadband Bill",
                  "dueEpochMs": $futureDue,
                  "amountMinorUnits": 99900,
                  "sourceMessageFingerprint": "legacy-fp-1"
                }
              ],
              "financeTransactions": [
                {
                  "id": "legacy-fin-1",
                  "institution": "SBI",
                  "isCredit": false,
                  "amountMinorUnits": 45000,
                  "currency": "INR",
                  "maskedAccountLast4": "9876",
                  "timestampEpochMs": 1765000001000,
                  "sourceMessageFingerprint": "legacy-sms-1",
                  "merchantOrPayee": "BIGBASKET",
                  "availableBalancePaise": 2500000,
                  "referenceId": "UTR998877665544"
                }
              ]
            }
            """.trimIndent()

        val legacyArchiveBytes = encryptLegacyPsmsbak1Archive(legacyPayloadJson, passphrase)
        smsProvider.clearAll()

        val directBootIndexStore = createDirectBootIndexStore()
        val coordinator = createCoordinator(targetDb, directBootIndexStore)
        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { targetDb },
                smsRoleController = TestSmsRoleController(held = true),
                logger = logger,
                scheduleCoordinatorProvider = Provider { coordinator },
            )

        val outcome =
            runBlocking {
                BackupRestoreManager(store, logger).restoreFromArchiveStream(
                    openArchiveStream = { legacyArchiveBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                )
            } as RestoreOutcome.Completed

        assertEquals(1, outcome.summary.messagesInserted)
        assertEquals(1, outcome.summary.remindersMerged)
        assertEquals(1, outcome.summary.financeRecordsMerged)

        val reminderBundles =
            runBlocking {
                targetDb.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            }
        assertEquals(1, reminderBundles.size)
        val restoredRem = reminderBundles.single()
        assertEquals("legacy-rem-1", restoredRem.reminder.reminderId)
        assertEquals(ReminderType.BILL.name, restoredRem.reminder.reminderType)
        assertEquals(ReminderStatus.ACTIVE.name, restoredRem.reminder.status)
        assertEquals(1, restoredRem.schedules.size)
        val synthesizedSchedule = restoredRem.schedules.single()
        assertEquals(futureDue, synthesizedSchedule.triggerEpochMillis)
        assertNotNull(runCatching { UUID.fromString(synthesizedSchedule.scheduleId) }.getOrNull())

        // Coordinator armed the synthesized schedule.
        assertEquals(1, directBootIndexStore.readEntries().size)
        assertEquals(synthesizedSchedule.scheduleId, directBootIndexStore.readEntries().single().scheduleUuid)

        val restoredTx = runBlocking { targetDb.passbookDao().getTransactionsSnapshot() }.single()
        assertEquals(AccountKind.BANK_ACCOUNT, restoredTx.accountKind)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, restoredTx.state)
        assertEquals(MandateLifecycleStatus.NONE, restoredTx.mandateStatus)
        assertEquals(PaymentRail.UPI, restoredTx.paymentRail)
        assertEquals("UTR998877665544", restoredTx.rrn)
        assertEquals(1, runBlocking { targetDb.passbookDao().getAccountsSnapshot().size })
    }

    private fun encryptPayloadToPsmsbk01Bytes(
        payload: BackupPayload,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): ByteArray {
        val backupId = UUID.randomUUID()
        val archiveFile = File(tempFolder.root, "test-$backupId.psmsbak")
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): java.io.OutputStream = archiveFile.outputStream()

                override fun openInputStream(): java.io.InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
            backupId = backupId,
            createdAtEpochMillis = payload.createdAtEpochMs,
        ) { plaintextSink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextSink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = payload.schemaVersion,
                    backupId = backupId.toString(),
                    createdAtEpochMs = payload.createdAtEpochMs,
                    appVersion = payload.appVersion,
                    settings = payload.settings,
                ),
            )
            payload.messages.forEach { writer.writeRecord(NdjsonArchiveRecord.Sms(it)) }
            payload.mmsMessages.forEach { writer.writeRecord(NdjsonArchiveRecord.Mms(it)) }
            payload.senderRules.forEach { writer.writeRecord(NdjsonArchiveRecord.Rule(it)) }
            payload.reminders.forEach { writer.writeRecord(NdjsonArchiveRecord.Reminder(it)) }
            payload.financeTransactions.forEach { writer.writeRecord(NdjsonArchiveRecord.Finance(it)) }
            writer.flush()
        }
        return archiveFile.readBytes()
    }

    private fun encryptLegacyPsmsbak1Archive(
        plaintextJson: String,
        passphrase: CharArray,
    ): ByteArray {
        AeadConfig.register()
        val random = SecureRandom()
        val salt = ByteArray(KdfSpec.SALT_BYTES).also { random.nextBytes(it) }
        val dek = ByteArray(KdfSpec.KEY_BYTES).also { random.nextBytes(it) }
        val kdfSpec =
            KdfSpec(
                algorithm = KdfAlgorithm.ARGON2ID,
                argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                argon2Parallelism = 1,
            )
        val kek =
            BackupKeyDerivation().deriveSlot1KekFromHeader(
                passphrase = passphrase,
                salt = salt,
                spec =
                    Slot1KdfSpec(
                        algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                        memoryKiB = kdfSpec.argon2MemoryKiB,
                        iterations = kdfSpec.argon2Iterations,
                        parallelism = kdfSpec.argon2Parallelism,
                    ),
            )
        val wrappedDek =
            AesGcmJce(kek).encrypt(
                dek,
                "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII),
            )
        val plaintextBytes = plaintextJson.toByteArray(StandardCharsets.UTF_8)
        val header =
            PsmsbakHeader(
                formatVersion = PsmsbakHeader.CURRENT_FORMAT_VERSION,
                createdAtEpochMs = 1_765_000_000_000L,
                kdfSpec = kdfSpec,
                passphraseSaltBase64 = Base64.getEncoder().encodeToString(salt),
                wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDek),
                payloadSha256Hex = PsmsbakArchiveCodec.sha256Hex(plaintextBytes),
                messageCount = 1,
            )
        val headerBytes = headerJson.encodeToString(header).toByteArray(StandardCharsets.UTF_8)
        val ciphertext = AesGcmJce(dek).encrypt(plaintextBytes, headerBytes)
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { dos ->
            dos.write(PsmsbakArchiveCodec.MAGIC_BYTES)
            dos.writeInt(headerBytes.size)
            dos.write(headerBytes)
            dos.write(ciphertext)
        }
        return baos.toByteArray()
    }

    private fun createDirectBootIndexStore(): DirectBootTriggerIndexStore {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return DirectBootTriggerIndexStore(
            context = application,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    }

    private fun createCoordinator(
        db: PrivateSmsDatabase,
        indexStore: DirectBootTriggerIndexStore,
    ): DirectBootScheduleCoordinator {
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
        lateinit var coordinator: DirectBootScheduleCoordinator
        val notificationHelper = ScheduleNotificationHelper(application)
        val noopInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = application,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = AndroidSmsRadioTransport(application),
                providerStore = TelephonySmsProviderStore(application, noopInboxSorter),
                smsRoleController = TestSmsRoleController(held = true),
                coordinatorProvider = Provider { coordinator },
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = application,
                directBootIndexStore = indexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider<ReminderScheduleDao> { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
            )
        return coordinator
    }

    private companion object {
        val headerJson = Json { encodeDefaults = true }
    }
}

private class TestSmsRoleController(
    private val held: Boolean,
) : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = held

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

class InstrumentedTelephonySmsProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val address: String,
        val body: String,
        val date: Long,
        val dateSent: Long,
        val type: Int,
        val read: Int,
        val seen: Int,
        val subId: Int,
        val locked: Int,
    )

    private val nextId = AtomicLong(1L)
    private val rows = mutableListOf<Row>()
    private val queries = AtomicInteger(0)
    private val inserts = AtomicInteger(0)
    private val updates = AtomicInteger(0)
    private val deletes = AtomicInteger(0)
    var forceUpdateZero: Boolean = false

    fun seedRow(
        address: String,
        body: String,
        date: Long,
        type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
        read: Int = 1,
        seen: Int = 1,
        subId: Int = 1,
        locked: Int = 0,
    ): Long {
        val id = nextId.getAndIncrement()
        rows += Row(id, address, body, date, date, type, read, seen, subId, locked)
        return id
    }

    fun clearAll() {
        rows.clear()
        forceUpdateZero = false
    }

    fun resetSequence(startId: Long) {
        nextId.set(startId)
    }

    fun resetCounters() {
        queries.set(0)
        inserts.set(0)
        updates.set(0)
        deletes.set(0)
    }

    fun queryCalls(): Int = queries.get()

    fun insertCalls(): Int = inserts.get()

    fun updateCalls(): Int = updates.get()

    fun deleteCalls(): Int = deletes.get()

    fun allRows(): List<Row> = rows.toList()

    fun rowCount(): Int = rows.size

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queries.incrementAndGet()
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.TYPE,
                Telephony.Sms.READ,
                Telephony.Sms.SEEN,
                Telephony.Sms.SUBSCRIPTION_ID,
                Telephony.Sms.LOCKED,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows) {
            cursor.addRow(
                arrayOf<Any>(
                    row.id,
                    row.address,
                    row.body,
                    row.date,
                    row.dateSent,
                    row.type,
                    row.read,
                    row.seen,
                    row.subId,
                    row.locked,
                ),
            )
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        inserts.incrementAndGet()
        val v = values ?: ContentValues()
        val id =
            seedRow(
                address = v.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                body = v.getAsString(Telephony.Sms.BODY).orEmpty(),
                date = v.getAsLong(Telephony.Sms.DATE) ?: 0L,
                type = v.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = v.getAsInteger(Telephony.Sms.READ) ?: 1,
                seen = v.getAsInteger(Telephony.Sms.SEEN) ?: 1,
                subId = v.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: 1,
                locked = v.getAsInteger(Telephony.Sms.LOCKED) ?: 0,
            )
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        deletes.incrementAndGet()
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        val removed = rows.removeIf { it.id == id }
        return if (removed) 1 else 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        updates.incrementAndGet()
        if (forceUpdateZero) return 0
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        val idx = rows.indexOfFirst { it.id == id }
        if (idx < 0 || values == null) return 0
        val current = rows[idx]
        rows[idx] =
            current.copy(
                address = values.getAsString(Telephony.Sms.ADDRESS) ?: current.address,
                body = values.getAsString(Telephony.Sms.BODY) ?: current.body,
                date = values.getAsLong(Telephony.Sms.DATE) ?: current.date,
                type = values.getAsInteger(Telephony.Sms.TYPE) ?: current.type,
                read = values.getAsInteger(Telephony.Sms.READ) ?: current.read,
                seen = values.getAsInteger(Telephony.Sms.SEEN) ?: current.seen,
                subId = values.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: current.subId,
                locked = values.getAsInteger(Telephony.Sms.LOCKED) ?: current.locked,
            )
        return 1
    }
}
