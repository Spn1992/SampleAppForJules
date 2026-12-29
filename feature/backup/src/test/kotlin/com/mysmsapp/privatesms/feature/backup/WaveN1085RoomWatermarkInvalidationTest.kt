package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PassbookReceiptAttachmentEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingBackupSourceProvider
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1085RoomWatermarkInvalidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: BoundedOnlyTelephonyProvider
    private lateinit var mmsProvider: BoundedOnlyTelephonyProvider

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider = BoundedOnlyTelephonyProvider()
        mmsProvider = BoundedOnlyTelephonyProvider()
        ShadowContentResolver.registerProviderInternal(Telephony.Sms.CONTENT_URI.authority!!, smsProvider)
        ShadowContentResolver.registerProviderInternal(Telephony.Mms.CONTENT_URI.authority!!, mmsProvider)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun inPlaceFinancialTransactionEdit_invalidatesWatermarkAndTriggersScheduledBackup() =
        runBlocking {
            val baseMs = 1_730_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            val originalTxn = sampleTransaction("txn_inplace", baseMs, merchant = "Old Merchant", amountPaise = 10_000L)
            seedTransaction(originalTxn)

            val safDir = tempFolder.newFolder("saf-inplace-txn")
            val treeUri = "content://tree/inplace-txn"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val storage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger())
            val repo =
                createTestConfigRepo("n1085_inplace_txn") { nowMs ->
                    StreamingDeviceBackupDataSource(application, database, null, null, nowMs)
                }
            repo.updateSafFolderConfig(
                SafFolderConfig(treeUri, "Backups", SafProviderType.LOCAL_STORAGE, hasPersistedReadWritePermission = true),
            )
            repo.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true))
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = storage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config = fastArgon2,
                    dispatcherProvider = immediateDispatchers,
                )

            val initialRun = orchestrator.runBackupNow(nowEpochMs = baseMs, trigger = BackupRunTrigger.MANUAL)
            assertFalse(initialRun.skippedUnchanged)

            val unchangedScheduled = orchestrator.runBackupNow(nowEpochMs = baseMs + 10_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue("Unchanged scheduled run must skip", unchangedScheduled.skippedUnchanged)

            // In-place edit keeping identical row count and occurredAtEpochMillis
            database.passbookDao().upsertTransactions(
                listOf(originalTxn.copy(merchantDisplayName = "Edited Merchant", amountPaise = 25_000L)),
            )
            val afterEditScheduled = orchestrator.runBackupNow(nowEpochMs = baseMs + 20_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertFalse("In-place financial_transactions edit must trigger scheduled backup", afterEditScheduled.skippedUnchanged)

            val secondUnchanged = orchestrator.runBackupNow(nowEpochMs = baseMs + 30_000L, trigger = BackupRunTrigger.SCHEDULED)
            assertTrue("Consecutive unchanged run after edit must skip", secondUnchanged.skippedUnchanged)
        }

    @Test
    fun vaultAndVaultTrashMutations_invalidateWatermarkEvenWhenVaultUiLocked() =
        runBlocking {
            val baseMs = 1_731_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            val initial = computeWatermark(baseMs)

            // Insert vaulted thread
            database.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(42L, "+155500042", baseMs))
            val afterVaultInsert = computeWatermark(baseMs)
            assertNotEquals("Inserting VaultedThread must change watermark", initial, afterVaultInsert)

            // Insert Vault Trash SMS
            val metaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 42L,
                        address = "+155500042",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 99L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = baseMs,
                        isRead = true,
                        displayTitle = "Secret",
                        previewSummary = "Hidden",
                        createdAtMillis = baseMs,
                        updatedAtMillis = baseMs,
                    ),
                )
            database.vaultTrashDao().upsertArchivedSms(
                ArchivedSmsEnvelopeEntity(
                    messageMetaId = metaId,
                    originalProviderId = 99L,
                    originalThreadId = 42L,
                    address = "+155500042",
                    body = "Secret body",
                    dateMillis = baseMs,
                    dateSentMillis = baseMs,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    read = true,
                    seen = true,
                    status = -1,
                    subject = null,
                    serviceCenter = null,
                    protocolId = null,
                    replyPathPresent = false,
                    locked = false,
                    subId = 1,
                    errorCode = 0,
                    creator = null,
                    person = null,
                ),
            )
            val afterVaultSms = computeWatermark(baseMs)
            assertNotEquals("Inserting Vault SMS must change watermark", afterVaultInsert, afterVaultSms)

            // Delete VaultedThread
            database.vaultTrashDao().deleteVaultedThreadsByIds(listOf(42L))
            val afterVaultDelete = computeWatermark(baseMs)
            assertNotEquals("Deleting VaultedThread must change watermark", afterVaultSms, afterVaultDelete)
        }

    @Test
    fun passbookReceiptsMetadata_invalidatesWatermarkWithoutDecryptingBinaryFiles() =
        runBlocking {
            val baseMs = 1_732_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            seedTransaction(sampleTransaction("txn_rcpt", baseMs, merchant = "Cafe", amountPaise = 5_000L))
            val mockReceiptCrypto = mockk<PassbookReceiptVaultCrypto>(relaxed = true)

            val before = computeWatermark(baseMs, receiptVaultCrypto = mockReceiptCrypto)
            database.passbookReceiptAttachmentDao().upsert(
                PassbookReceiptAttachmentEntity(
                    attachmentId = "rcpt_1",
                    transactionId = "txn_rcpt",
                    displayName = "receipt.jpg",
                    mimeType = "image/jpeg",
                    relativeFilePath = "receipts/rcpt_1.tink",
                    plaintextByteSize = 12_345L,
                    encryptedByteSize = 12_400L,
                    sha256Hex = "a".repeat(64),
                    createdAtEpochMillis = baseMs,
                    updatedAtEpochMillis = baseMs,
                ),
            )
            val afterInsert = computeWatermark(baseMs, receiptVaultCrypto = mockReceiptCrypto)
            assertNotEquals("Inserting receipt metadata must change watermark", before, afterInsert)

            verify(exactly = 0) { mockReceiptCrypto.decryptReceipt(any(), any(), any(), any()) }
        }

    @Test
    fun passbookGoalsAndReminderPayments_invalidateWatermarkAndRespectSelection() =
        runBlocking {
            val baseMs = 1_733_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            val initial = computeWatermark(baseMs)

            // 1. Passbook savings goal (respects includeFinance)
            val noFinanceBefore = computeWatermark(baseMs, BackupContentSelection(includeFinance = false))
            database.passbookSavingsGoalDao().upsertGoal(
                PassbookSavingsGoalEntity("goal_1", "Vacation", 100_000L, createdAtEpochMillis = baseMs, updatedAtEpochMillis = baseMs),
            )
            val afterGoal = computeWatermark(baseMs)
            assertNotEquals("Savings goal insert must change watermark", initial, afterGoal)
            assertEquals(
                "Disabled finance must ignore savings goal",
                noFinanceBefore,
                computeWatermark(baseMs, BackupContentSelection(includeFinance = false)),
            )

            // 2. Reminder payment (respects includeReminders)
            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    "rem_1",
                    null,
                    "BILL",
                    "Power",
                    eventEpochMillis = baseMs + 60_000L,
                    status = "ACTIVE",
                    createdAtEpochMillis = baseMs,
                    updatedAtEpochMillis = baseMs,
                ),
            )
            val afterReminder = computeWatermark(baseMs)
            assertNotEquals("Reminder insert must change watermark", afterGoal, afterReminder)
            val noRemindersBefore = computeWatermark(baseMs, BackupContentSelection(includeReminders = false))
            database.reminderScheduleDao().insertReminderPaymentsIgnoreConflict(
                listOf(
                    ReminderPaymentEntity(
                        paymentId = "pay_1",
                        reminderId = "rem_1",
                        amountPaise = 50_000L,
                        paidAtEpochMillis = baseMs,
                        sourceType = ReminderPaymentSource.MANUAL,
                        cycleEventEpochMillis = baseMs + 60_000L,
                        createdAtEpochMillis = baseMs,
                    ),
                ),
            )
            val afterPayment = computeWatermark(baseMs)
            assertNotEquals("Reminder payment insert must change watermark", afterReminder, afterPayment)
            assertEquals(
                "Disabled reminders must ignore payments",
                noRemindersBefore,
                computeWatermark(baseMs, BackupContentSelection(includeReminders = false)),
            )
        }

    @Test
    fun rulesFoldersBookmarksAndScheduledSms_invalidateWatermarkAndRespectSelection() =
        runBlocking {
            val baseMs = 1_733_000_000_000L
            smsProvider.rows.add(1L to baseMs)
            var current = computeWatermark(baseMs)

            // 1. Block rule & custom folder (respects includeRules)
            val noRulesBefore = computeWatermark(baseMs, BackupContentSelection(includeRules = false))
            database.blockRuleDao().upsertRule(BlockRuleEntity("blk_1", "SENDER", "+1999", "+1999", baseMs, baseMs))
            val afterBlockRule = computeWatermark(baseMs)
            assertNotEquals("Block rule insert must change watermark", current, afterBlockRule)
            database.customFolderDao().upsertFolder(CustomFolderEntity("fld_1", "Work", "work", baseMs, baseMs))
            val afterFolder = computeWatermark(baseMs)
            assertNotEquals("Custom folder insert must change watermark", afterBlockRule, afterFolder)
            assertEquals(
                "Disabled rules must ignore block rules and folders",
                noRulesBefore,
                computeWatermark(baseMs, BackupContentSelection(includeRules = false)),
            )
            current = afterFolder

            // 2. Saved offer bookmark
            seedSmsMeta("sms:offer_1", baseMs)
            database.extractedOfferDao().upsertAll(listOf(sampleSavedOffer("offer_1", "sms:offer_1", baseMs)))
            val afterBookmark = computeWatermark(baseMs)
            assertNotEquals("Saved offer bookmark must change watermark", current, afterBookmark)
            current = afterBookmark

            // 3. Pending scheduled SMS
            database.scheduledMessageLedgerDao().upsertMessage(sampleScheduledSms("sched_sms_1", baseMs))
            val afterScheduledSms = computeWatermark(baseMs)
            assertNotEquals("Pending scheduled SMS must change watermark", current, afterScheduledSms)

            assertTrue(
                "Telephony queries must stay bounded without projecting BODY, THREAD_ID, or ADDRESS",
                smsProvider.recordedProjections.none { proj ->
                    proj?.contains(Telephony.Sms.BODY) == true ||
                        proj?.contains(Telephony.Sms.THREAD_ID) == true ||
                        proj?.contains(Telephony.Sms.ADDRESS) == true
                },
            )
        }

    private fun sampleSavedOffer(
        offerId: String,
        sourceSmsId: String,
        baseMs: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "AD-SHOP",
            merchantNormalized = "shop",
            merchantDisplayName = "Shop",
            couponCode = "SAVE20",
            discountSummary = "20% off",
            expiryEpochMillis = baseMs + 86_400_000L,
            confidence = 0.9f,
            status = "ACTIVE",
            sourceBodyPreview = "Use SAVE20",
            receivedAtEpochMillis = baseMs,
            createdAtEpochMillis = baseMs,
            updatedAtEpochMillis = baseMs,
            isSaved = true,
            savedAtEpochMillis = baseMs,
        )

    private fun sampleScheduledSms(
        scheduleUuid: String,
        baseMs: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = scheduleUuid,
            conversationId = 1L,
            recipientAddress = "+15551234",
            recipientDisplayName = "Alice",
            bodyText = "Happy Birthday!",
            scheduledForEpochMillis = baseMs + 3_600_000L,
            exactAlarmGranted = true,
            state = ScheduledMessageState.SCHEDULED.name,
            attemptCount = 0,
            createdAtEpochMillis = baseMs,
            updatedAtEpochMillis = baseMs,
        )

    private suspend fun computeWatermark(
        nowMs: Long,
        selection: BackupContentSelection = BackupContentSelection(),
        receiptVaultCrypto: PassbookReceiptVaultCrypto = PassbookReceiptVaultCrypto(application),
    ): String {
        val dataSource =
            StreamingDeviceBackupDataSource(
                context = application,
                database = database,
                providerGateway = null,
                attachmentCrypto = null,
                createdAtEpochMs = nowMs,
                receiptVaultCrypto = receiptVaultCrypto,
            )
        return dataSource.use {
            requireNotNull(it.computeLightweightChangeWatermark(selection))
        }
    }

    private fun createTestConfigRepo(
        prefsName: String,
        sourceFactory: (Long) -> StreamingBackupDataSource,
    ): SharedPrefsBackupConfigRepository {
        val prefs = application.getSharedPreferences(prefsName, Application.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credDir = File(application.noBackupFilesDir, "${prefsName}_creds").apply { mkdirs() }
        val credStore = KeystoreBackupCredentialStore(noBackupDir = credDir, wrappingKeyProvider = { aesKey })
        return SharedPrefsBackupConfigRepository(
            context = application,
            prefs = prefs,
            credentialStore = credStore,
            payloadProvider = BackupPayloadProvider { BackupPayload(createdAtEpochMs = it, messages = emptyList()) },
            streamingSourceProvider = StreamingBackupSourceProvider { sourceFactory(it) },
            registerErasureHook = false,
        )
    }

    private suspend fun seedSmsMeta(
        smsId: String,
        timestampMs: Long,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "AD-BANK-T",
                    previewBody = "Spent INR 100.00",
                    timestampEpochMillis = timestampMs,
                    simSlot = 0,
                    category = "TRANSACTIONS",
                    createdAt = timestampMs,
                    updatedAt = timestampMs,
                ),
            ),
        )
    }

    private suspend fun seedTransaction(txn: FinancialTransactionEntity) {
        seedSmsMeta(txn.sourceSmsId, txn.occurredAtEpochMillis)
        database.passbookDao().upsertTransactions(listOf(txn))
    }

    private fun sampleTransaction(
        id: String,
        timestampMs: Long,
        merchant: String,
        amountPaise: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = "sms:$id",
            pairedSourceSmsId = null,
            accountId = "acct_1",
            counterpartyAccountId = null,
            institution = "Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = null,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = timestampMs,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = timestampMs,
            updatedAt = timestampMs,
            currencyCode = "INR",
            parsedAmountPaise = amountPaise,
        )
}

private class BoundedOnlyTelephonyProvider : ContentProvider() {
    val rows = mutableListOf<Pair<Long, Long>>()
    val recordedProjections = mutableListOf<Array<out String>?>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        queryArgs: Bundle?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        recordedProjections.add(projection)
        val limit = queryArgs?.getInt(ContentResolver.QUERY_ARG_LIMIT, Int.MAX_VALUE) ?: Int.MAX_VALUE
        val sortCol = queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS)?.firstOrNull()
        return buildCursor(projection, sortCol, limit)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        recordedProjections.add(projection)
        val sortCol = sortOrder?.substringBefore(" ")?.trim()
        val limit = if (sortOrder?.contains("LIMIT 1", ignoreCase = true) == true) 1 else Int.MAX_VALUE
        return buildCursor(projection, sortCol, limit)
    }

    private fun buildCursor(
        projection: Array<out String>?,
        sortCol: String?,
        limit: Int,
    ): Cursor {
        val cols = projection?.toList() ?: listOf(Telephony.Sms._ID, Telephony.Sms.DATE)
        val ordered =
            when (sortCol) {
                Telephony.Sms._ID -> rows.sortedByDescending { it.first }
                Telephony.Sms.DATE -> rows.sortedByDescending { it.second }
                else -> rows
            }.take(limit)
        val cursor = MatrixCursor(cols.toTypedArray())
        for ((id, date) in ordered) {
            val values: Array<Any?> = cols.map { columnValue(it, id, date) }.toTypedArray()
            cursor.addRow(values)
        }
        return cursor
    }

    private fun columnValue(
        col: String,
        id: Long,
        date: Long,
    ): Any? =
        when (col) {
            Telephony.Sms._ID -> id
            Telephony.Sms.DATE, Telephony.Sms.DATE_SENT -> date
            Telephony.Sms.ADDRESS -> "+15550001"
            Telephony.Sms.BODY -> "body-$id"
            Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
            Telephony.Sms.THREAD_ID -> 1L
            Telephony.Sms.READ, Telephony.Sms.SEEN, Telephony.Sms.SUBSCRIPTION_ID -> 1
            Telephony.Sms.STATUS -> -1
            else -> null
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

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
