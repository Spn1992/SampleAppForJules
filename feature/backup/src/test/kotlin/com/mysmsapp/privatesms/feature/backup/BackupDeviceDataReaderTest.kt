package com.mysmsapp.privatesms.feature.backup

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupDeviceDataReaderTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(application)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun readTelephonySmsMessages_fallsBackToNullProjectionOnIllegalArgumentException() {
        val provider =
            Robolectric.setupContentProvider(
                FallbackTelephonySmsProvider::class.java,
                Telephony.Sms.CONTENT_URI.authority,
            )
        provider.mode = FallbackTelephonySmsProvider.Mode.THROW_IAE_ON_PROJECTION

        val messages = BackupDeviceDataReader.readTelephonySmsMessages(application.contentResolver)

        assertEquals(2, provider.queryCount)
        assertEquals(2, messages.size)

        val first = messages[0]
        assertEquals(101L, first.providerMessageId)
        assertEquals("+919876543210", first.address)
        assertEquals("Date zero falls back to date_sent", first.body)
        assertEquals(1_765_000_111_000L, first.timestampEpochMs)
        assertTrue(first.isIncoming)
        assertEquals(1, first.simSlot)
        assertTrue(first.isStarred)
        assertFalse(first.isRead)
        assertFalse(first.isSeen)
        assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, first.smsType)

        val second = messages[1]
        assertEquals(102L, second.providerMessageId)
        assertEquals("AX-HDFCBK-S", second.address)
        assertEquals("Outbound sent message", second.body)
        assertEquals(1_765_000_222_000L, second.timestampEpochMs)
        assertFalse(second.isIncoming)
        assertEquals(2, second.simSlot)
        assertFalse(second.isStarred)
        assertTrue(second.isRead)
        assertTrue(second.isSeen)
        assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, second.smsType)
    }

    @Test
    fun securityExceptionHandling_propagatesInReaderAndBackupProvider_butReturnsEmptyInRestoreStore() {
        val provider =
            Robolectric.setupContentProvider(
                FallbackTelephonySmsProvider::class.java,
                Telephony.Sms.CONTENT_URI.authority,
            )
        provider.mode = FallbackTelephonySmsProvider.Mode.THROW_SECURITY_EXCEPTION

        assertThrows(SecurityException::class.java) {
            BackupDeviceDataReader.readTelephonySmsMessages(application.contentResolver)
        }

        val dbProviderCalls = AtomicInteger(0)
        val countingDbProvider =
            Provider {
                dbProviderCalls.incrementAndGet()
                database
            }

        Shadows.shadowOf(application).denyPermissions(Manifest.permission.READ_SMS)
        val payloadProvider =
            DeviceBackupPayloadProvider(
                context = application,
                databaseProvider = countingDbProvider,
            )
        assertThrows(SecurityException::class.java) {
            runBlocking { payloadProvider.collectPayload(1_765_000_000_000L) }
        }
        assertEquals(
            "DeviceBackupPayloadProvider must throw SecurityException before querying Room",
            0,
            dbProviderCalls.get(),
        )

        val restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = ReaderTestSmsRoleController(held = true),
                logger = PrivacySafeLogger(),
            )
        assertEquals(emptyList<SmsMessageRecord>(), runBlocking { restoreStore.currentMessages() })
    }

    @Test
    fun senderRuleAndReminderMappers_handleEdgeCasesAccurately() {
        val ruleEntity =
            ScopedMoveRuleEntity(
                ruleId = "rule-edge",
                normalizedSender = "HDFCBK",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.ALL_NON_OTP.name,
                targetCategory = SmsCategory.TRANSACTIONS.name,
                customFolderName = null,
                normalizedTemplateHash = "",
                scopedCompositeKey = "ALL_NON_OTP:HDFCBK",
                intentLabelsCsv = "",
                createdAtEpochMs = 1_765_000_000_000L,
                updatedAtEpochMs = 1_765_000_500_000L,
            )
        val ruleRecord = ruleEntity.toSenderRuleRecord()
        assertEquals("HDFCBK", ruleRecord.senderPattern)
        assertEquals(SmsCategory.TRANSACTIONS.name, ruleRecord.targetCategory)
        assertEquals(1_765_000_500_000L, ruleRecord.updatedAtEpochMs)

        val reminderEntity =
            ReminderEntity(
                reminderId = "rem-1",
                sourceMessageId = null,
                reminderType = ReminderType.BILL.name,
                title = "Pay Electricity Bill",
                providerName = "BESCOM",
                eventEpochMillis = 1_765_200_000_000L,
                amountPaise = 150_000L,
                referenceCode = "ref-elec-1",
                status = ReminderStatus.ACTIVE.name,
                recurrenceRule = "FREQ=MONTHLY",
                createdAtEpochMillis = 1_765_000_000_000L,
                updatedAtEpochMillis = 1_765_000_000_000L,
            )
        val bareReminder = reminderEntity.toReminderRecord()
        assertEquals("rem-1", bareReminder.id)
        assertEquals("Pay Electricity Bill", bareReminder.title)
        assertEquals(1_765_200_000_000L, bareReminder.dueEpochMs)
        assertEquals(150_000L, bareReminder.amountMinorUnits)
        assertEquals("ref-elec-1", bareReminder.sourceMessageFingerprint)
        assertEquals("BESCOM", bareReminder.providerName)
        assertEquals("FREQ=MONTHLY", bareReminder.recurrenceRule)
        assertTrue(bareReminder.schedules.isEmpty())

        val scheduleEntity =
            ReminderScheduleEntity(
                scheduleId = "sched-1",
                reminderId = "rem-1",
                triggerEpochMillis = 1_765_196_400_000L,
                exactAlarmGranted = true,
                firedAtEpochMillis = 1_765_196_401_000L,
                firedInDirectBoot = false,
                snoozedUntilMillis = 1_765_197_000_000L,
                createdAtEpochMillis = 1_765_000_000_000L,
                updatedAtEpochMillis = 1_765_000_000_000L,
            )
        val manualPayment =
            ReminderPaymentEntity(
                paymentId = "pay-manual-1",
                reminderId = "rem-1",
                amountPaise = 50_000L,
                paidAtEpochMillis = 1_765_100_000_000L,
                sourceType = ReminderPaymentSource.MANUAL,
                note = "Part 1 UPI",
                linkedTransactionId = null,
                cycleEventEpochMillis = 1_765_200_000_000L,
                createdAtEpochMillis = 1_765_100_001_000L,
            )
        val autoPayment =
            ReminderPaymentEntity(
                paymentId = "pay-auto-1",
                reminderId = "rem-1",
                amountPaise = 100_000L,
                paidAtEpochMillis = 1_765_150_000_000L,
                sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                note = null,
                linkedTransactionId = "txn-elec-1",
                cycleEventEpochMillis = 1_765_200_000_000L,
                createdAtEpochMillis = 1_765_150_001_000L,
            )
        val bundledReminder =
            ReminderWithSchedules(
                reminder = reminderEntity,
                schedules = listOf(scheduleEntity),
                payments = listOf(manualPayment, autoPayment),
            ).toReminderRecord()
        assertEquals(1, bundledReminder.schedules.size)
        assertEquals("sched-1", bundledReminder.schedules[0].scheduleId)
        assertEquals(1_765_196_400_000L, bundledReminder.schedules[0].triggerEpochMillis)
        assertEquals(1_765_196_401_000L, bundledReminder.schedules[0].firedAtEpochMillis)
        assertEquals(1_765_197_000_000L, bundledReminder.schedules[0].snoozedUntilMillis)
        assertEquals(2, bundledReminder.payments.size)
        assertEquals("pay-manual-1", bundledReminder.payments[0].paymentId)
        assertEquals(50_000L, bundledReminder.payments[0].amountPaise)
        assertEquals(ReminderPaymentSource.MANUAL, bundledReminder.payments[0].sourceType)
        assertEquals("Part 1 UPI", bundledReminder.payments[0].note)
        assertEquals(null, bundledReminder.payments[0].linkedTransactionId)
        assertEquals(1_765_200_000_000L, bundledReminder.payments[0].cycleEventEpochMillis)
        assertEquals(1_765_100_001_000L, bundledReminder.payments[0].createdAtEpochMillis)
        assertEquals("pay-auto-1", bundledReminder.payments[1].paymentId)
        assertEquals(100_000L, bundledReminder.payments[1].amountPaise)
        assertEquals(ReminderPaymentSource.AUTO_RECONCILED, bundledReminder.payments[1].sourceType)
        assertEquals("txn-elec-1", bundledReminder.payments[1].linkedTransactionId)
    }

    @Test
    fun financeMapper_fallbackMerchantAndMandateFields_mapAccurately() {
        val fallbackFinance =
            FinancialTransactionEntity(
                id = "tx-1",
                sourceSmsId = "sms-1",
                pairedSourceSmsId = null,
                accountId = "acc-1",
                counterpartyAccountId = null,
                institution = "HDFC",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "4821",
                counterpartyLast4 = "9999",
                state = FinancialTransactionState.UPCOMING_MANDATE,
                mandateStatus = MandateLifecycleStatus.OPEN,
                supersededByTransactionId = null,
                matchedMandateId = null,
                umnOrMandateRef = "UMN-12345",
                rrn = null,
                merchantRaw = "NETFLIX",
                merchantNormalized = "netflix",
                merchantDisplayName = "   ",
                amountPaise = 64_900L,
                maxMandateCapPaise = 1_500_000L,
                scheduledDebitEpochMillis = 1_765_300_000_000L,
                occurredAtEpochMillis = 1_765_000_000_000L,
                paymentRail = PaymentRail.UPI_AUTOPAY,
                direction = TransactionDirection.NOTICE,
                reportedBalanceAfterPaise = null,
                availableLimitAfterPaise = 5_000_000L,
                confidence = 0.95f,
                userOverridden = true,
                createdAt = 1_765_000_000_000L,
                updatedAt = 1_765_000_000_000L,
                parsedAmountPaise = 79_900L,
            ).toFinanceTransactionRecord()
        assertFalse(fallbackFinance.isCredit)
        assertEquals("INR", fallbackFinance.currency)
        assertEquals("NETFLIX", fallbackFinance.merchantOrPayee)
        assertEquals("UMN-12345", fallbackFinance.referenceId)
        assertEquals(AccountKind.RUPAY_CREDIT_CARD.name, fallbackFinance.accountKind)
        assertEquals(FinancialTransactionState.UPCOMING_MANDATE.name, fallbackFinance.state)
        assertEquals(MandateLifecycleStatus.OPEN.name, fallbackFinance.mandateStatus)
        assertEquals(PaymentRail.UPI_AUTOPAY.name, fallbackFinance.paymentRail)
        assertEquals(5_000_000L, fallbackFinance.availableLimitAfterPaise)
        assertEquals(1_500_000L, fallbackFinance.maxMandateCapPaise)
        assertEquals(1_765_300_000_000L, fallbackFinance.scheduledDebitEpochMillis)
        assertEquals("9999", fallbackFinance.counterpartyLast4)
        assertTrue(fallbackFinance.userOverridden)
        assertEquals(79_900L, fallbackFinance.parsedAmountPaise)
    }

    @Test
    fun financeMapper_blankMerchantCredit_mapsAccurately() {
        val blankMerchantCredit =
            FinancialTransactionEntity(
                id = "tx-2",
                sourceSmsId = "sms-2",
                pairedSourceSmsId = null,
                accountId = "acc-2",
                counterpartyAccountId = null,
                institution = "ICICI",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                counterpartyLast4 = null,
                state = FinancialTransactionState.POSTED_EXPENSE,
                mandateStatus = MandateLifecycleStatus.NONE,
                supersededByTransactionId = null,
                matchedMandateId = null,
                umnOrMandateRef = null,
                rrn = "RRN999",
                merchantRaw = "  ",
                merchantNormalized = "",
                merchantDisplayName = "",
                amountPaise = 100_000L,
                maxMandateCapPaise = null,
                scheduledDebitEpochMillis = null,
                occurredAtEpochMillis = 1_765_000_100_000L,
                paymentRail = PaymentRail.IMPS,
                direction = TransactionDirection.CREDIT,
                reportedBalanceAfterPaise = 9_900_000L,
                availableLimitAfterPaise = null,
                confidence = 1.0f,
                userOverridden = false,
                createdAt = 1_765_000_100_000L,
                updatedAt = 1_765_000_100_000L,
            ).toFinanceTransactionRecord()
        assertTrue(blankMerchantCredit.isCredit)
        assertNull(blankMerchantCredit.merchantOrPayee)
        assertEquals("RRN999", blankMerchantCredit.referenceId)
        assertEquals(9_900_000L, blankMerchantCredit.availableBalancePaise)
        assertNull(blankMerchantCredit.parsedAmountPaise)
    }

    @Test
    fun financeMapper_preservesAndNormalizesCurrencyCodesAndMinorUnits() {
        val cases =
            listOf(
                Triple("tx-inr", "INR", 50_000L) to "INR",
                Triple("tx-usd", "USD", 1_234L) to "USD",
                Triple("tx-eur", "EUR", 4_567L) to "EUR",
                Triple("tx-jpy", "JPY", 1_500L) to "JPY",
                Triple("tx-usd-dirty", "  usd ", 8_999L) to "USD",
                Triple("tx-eur-lower", "eur", 2_500L) to "EUR",
                Triple("tx-jpy-padded", "\tjpy\n", 980L) to "JPY",
                Triple("tx-empty", "", 3_210L) to "INR",
                Triple("tx-blank", "   ", 7_654L) to "INR",
            )

        for ((input, expectedCurrency) in cases) {
            val (id, rawCurrency, amountMinorUnits) = input
            val record =
                FinancialTransactionEntity(
                    id = id,
                    sourceSmsId = "manual_$id",
                    pairedSourceSmsId = null,
                    accountId = "acc-$id",
                    counterpartyAccountId = null,
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = "Global Merchant",
                    merchantNormalized = "global merchant",
                    merchantDisplayName = "Global Merchant",
                    amountPaise = amountMinorUnits,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = 1_765_000_200_000L,
                    paymentRail = PaymentRail.CARD,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 1.0f,
                    userOverridden = false,
                    createdAt = 1_765_000_200_000L,
                    updatedAt = 1_765_000_200_000L,
                    currencyCode = rawCurrency,
                ).toFinanceTransactionRecord()

            assertEquals("Currency mismatch for $id", expectedCurrency, record.currency)
            assertEquals("Minor units must be unchanged for $id", amountMinorUnits, record.amountMinorUnits)
        }
    }

    @Test
    fun mergeSmsBatch_overwriteConfirmed_updatesRowIndexAndMetadataAndPreventsSubsequentDuplicate() {
        val smsProvider =
            Robolectric.setupContentProvider(
                InMemoryTelephonySmsProvider::class.java,
                Telephony.Sms.CONTENT_URI.authority,
            )
        val existingId =
            smsProvider.seedRow(
                address = "+919876543210",
                body = "Original body at conflicting slot",
                date = 1_765_000_555_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        val store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = ReaderTestSmsRoleController(held = true),
                logger = PrivacySafeLogger(),
            )
        store.beginRestoreSession()
        try {
            val conflictingIncoming =
                SmsMessageRecord(
                    address = "+919876543210",
                    timestampEpochMs = 1_765_000_555_000L,
                    body = "Overwritten body from backup",
                    isIncoming = true,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    category = SmsCategory.TRANSACTIONS.name,
                    labels = listOf("BANKING", "ALERT"),
                )

            val preservedStats = runBlocking { store.mergeSmsBatch(listOf(conflictingIncoming), ConflictResolutionPolicy.KEEP_EXISTING) }
            assertEquals(0, preservedStats.inserted)
            assertEquals(0, preservedStats.conflictsOverwritten)
            assertEquals(1, preservedStats.conflictsPreserved)
            assertEquals("Original body at conflicting slot", smsProvider.allRows().single().body)

            val overwriteStats =
                runBlocking { store.mergeSmsBatch(listOf(conflictingIncoming), ConflictResolutionPolicy.OVERWRITE_CONFIRMED) }
            assertEquals(0, overwriteStats.inserted)
            assertEquals(1, overwriteStats.conflictsOverwritten)
            assertEquals(0, overwriteStats.conflictsPreserved)
            assertEquals(1, smsProvider.rowCount())
            assertEquals("Overwritten body from backup", smsProvider.allRows().single().body)

            val savedAudit = runBlocking { database.classificationAuditDao().getByMessageId("sms:$existingId") }
            assertNotNull("Expected classification metadata linked to overwritten row", savedAudit)
            assertEquals(SmsCategory.TRANSACTIONS.name, savedAudit!!.category)
            assertEquals("ALERT,BANKING", savedAudit.labelsCsv)

            val duplicateStats =
                runBlocking { store.mergeSmsBatch(listOf(conflictingIncoming), ConflictResolutionPolicy.OVERWRITE_CONFIRMED) }
            assertEquals(0, duplicateStats.inserted)
            assertEquals(0, duplicateStats.conflictsOverwritten)
            assertEquals(1, duplicateStats.duplicatesSkipped)
        } finally {
            store.endRestoreSession()
        }
    }
}

private class ReaderTestSmsRoleController(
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

class FallbackTelephonySmsProvider : ContentProvider() {
    enum class Mode {
        THROW_IAE_ON_PROJECTION,
        THROW_SECURITY_EXCEPTION,
    }

    var mode: Mode = Mode.THROW_IAE_ON_PROJECTION
    var queryCount: Int = 0

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queryCount++
        when (mode) {
            Mode.THROW_SECURITY_EXCEPTION -> throw SecurityException("READ_SMS denied")
            Mode.THROW_IAE_ON_PROJECTION -> {
                require(projection == null) { "Unsupported column in projection" }
            }
        }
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
        return MatrixCursor(cols).apply {
            addRow(
                arrayOf<Any>(
                    101L,
                    "  +919876543210  ",
                    "Date zero falls back to date_sent",
                    0L,
                    1_765_000_111_000L,
                    Telephony.Sms.MESSAGE_TYPE_INBOX,
                    0,
                    0,
                    -1,
                    1,
                ),
            )
            addRow(
                arrayOf<Any>(
                    102L,
                    "AX-HDFCBK-S",
                    "Outbound sent message",
                    1_765_000_222_000L,
                    1_765_000_220_000L,
                    Telephony.Sms.MESSAGE_TYPE_SENT,
                    1,
                    1,
                    2,
                    0,
                ),
            )
        }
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
    ): Int = 0
}
