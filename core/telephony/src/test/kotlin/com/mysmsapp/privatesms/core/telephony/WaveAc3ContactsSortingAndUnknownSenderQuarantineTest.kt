package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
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
import android.telephony.SmsMessage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAc3ContactsSortingAndUnknownSenderQuarantineTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: QuarantineTestProvider
    private lateinit var mmsProvider: QuarantineTestProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider = Robolectric.setupContentProvider(QuarantineTestProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(QuarantineTestProvider::class.java, "mms")
        smsProvider.clear()
        mmsProvider.clear()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `BackgroundInboxSorter batch-resolves isSavedContact via resolveSavedContactStatus and classifies saved contact as PERSONAL`() =
        runTest {
            val nowMs = 1_750_000_000_000L
            smsProvider.seedRow(
                id = 1L,
                threadId = 10L,
                address = "56789",
                body = "Your parcel is at the gate.",
                dateMs = nowMs - 10_000L,
            )
            smsProvider.seedRow(
                id = 2L,
                threadId = 11L,
                address = "56790",
                body = "Your parcel is at the gate.",
                dateMs = nowMs - 5_000L,
            )

            val batchCalls = mutableListOf<Collection<String>>()
            val contactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address == "56789") {
                            ContactSummary(displayName = "Security Desk", phoneNumber = address)
                        } else {
                            null
                        }

                    override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
                        batchCalls += addresses.toList()
                        return addresses.associateWith { address ->
                            if (address == "56789") {
                                ContactSummary(displayName = "Security Desk", phoneNumber = address)
                            } else {
                                null
                            }
                        }
                    }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    contactsResolver = contactsResolver,
                )

            val threads = loader.loadThreadsReadOnly()
            assertEquals(1, batchCalls.size)
            assertEquals(setOf("56789", "56790"), batchCalls.single().toSet())

            val savedThread = threads.first { it.senderAddress == "56789" }
            val unknownThread = threads.first { it.senderAddress == "56790" }
            assertEquals(SmsCategory.PERSONAL, savedThread.category)
            assertEquals(SmsCategory.GENERAL, unknownThread.category)
        }

    @Test
    fun `unknown-sender quarantine silences unsaved SMS when enabled and READ_CONTACTS granted while keeping rows persisted`() =
        runTest {
            setQuarantineUnknownSenders(true)
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = CountingInboxSorter()
            val contactsResolver =
                fakeContactsResolver(
                    permissionGranted = true,
                    savedNumbers = setOf("+919800001111"),
                )
            val preferenceReader =
                TelephonyMetadataPreferenceReader(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                )
            val smsHandler =
                InboundSmsPersistenceHandler(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    contactsResolver = contactsResolver,
                    preferenceReader = preferenceReader,
                )

            val unknownSmsUri =
                smsHandler.persistInboundSmsSuspend(
                    messages = arrayOf(build3gppSmsMessage("+919800009999", "Unknown sender text")),
                    subId = 1,
                )
            assertNotNull(unknownSmsUri)
            assertEquals(1, smsProvider.insertedCount)
            assertEquals(0, dispatcher.smsCalls.size)
            assertEquals(1, sorter.refreshCount)

            val savedSmsUri =
                smsHandler.persistInboundSmsSuspend(
                    messages = arrayOf(build3gppSmsMessage("+919800001111", "Hey from saved contact")),
                    subId = 1,
                )
            assertNotNull(savedSmsUri)
            assertEquals(2, smsProvider.insertedCount)
            assertEquals(1, dispatcher.smsCalls.size)
            assertEquals("+919800001111", dispatcher.smsCalls.single())
        }

    @Test
    fun `unknown-sender quarantine silences unsaved MMS when enabled and READ_CONTACTS granted while keeping rows persisted`() =
        runTest {
            setQuarantineUnknownSenders(true)
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = CountingInboxSorter()
            val contactsResolver =
                fakeContactsResolver(
                    permissionGranted = true,
                    savedNumbers = setOf("+919800001111"),
                )
            val preferenceReader =
                TelephonyMetadataPreferenceReader(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                )
            val mmsHandler =
                InboundMmsPersistenceHandler(
                    context = context,
                    smsTransportGateway = NoOpSmsTransportGateway(),
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = false
                        },
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = context,
                            notificationDispatcher = dispatcher,
                            backgroundInboxSorter = sorter,
                            notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                            contactsResolver = contactsResolver,
                            preferenceReader = preferenceReader,
                        ),
                )

            val unknownMms =
                mmsHandler.persistAndDownloadInboundMmsSuspend(
                    wapPushPduBytes = buildNotificationIndPdu("+919800008888", "Unknown MMS"),
                    subId = 1,
                )
            assertNotNull(unknownMms)
            assertEquals(1, mmsProvider.insertedCount)
            assertEquals(0, dispatcher.mmsCalls.size)

            val savedMms =
                mmsHandler.persistAndDownloadInboundMmsSuspend(
                    wapPushPduBytes = buildNotificationIndPdu("+919800001111", "Saved MMS"),
                    subId = 1,
                )
            assertNotNull(savedMms)
            assertEquals(2, mmsProvider.insertedCount)
            assertEquals(1, dispatcher.mmsCalls.size)
            assertEquals("+919800001111", dispatcher.mmsCalls.single())
        }

    @Test
    fun `unknown-sender quarantine fails open when toggle is disabled or READ_CONTACTS permission is denied`() =
        runTest {
            val dispatcher = RecordingNotificationDispatcher()
            val preferenceReader =
                TelephonyMetadataPreferenceReader(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                )

            // Case 1: toggle disabled + READ_CONTACTS granted -> fail open (notify)
            setQuarantineUnknownSenders(false)
            val handlerToggleOff =
                InboundSmsPersistenceHandler(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = CountingInboxSorter(),
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    contactsResolver = fakeContactsResolver(permissionGranted = true, savedNumbers = emptySet()),
                    preferenceReader = preferenceReader,
                )
            handlerToggleOff.persistInboundSmsSuspend(
                messages = arrayOf(build3gppSmsMessage("+919800007777", "Toggle off message")),
                subId = 1,
            )
            assertEquals(1, dispatcher.smsCalls.size)

            // Case 2: toggle enabled + READ_CONTACTS denied -> fail open (notify)
            setQuarantineUnknownSenders(true)
            val handlerNoPermission =
                InboundSmsPersistenceHandler(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = CountingInboxSorter(),
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    contactsResolver = fakeContactsResolver(permissionGranted = false, savedNumbers = emptySet()),
                    preferenceReader = preferenceReader,
                )
            handlerNoPermission.persistInboundSmsSuspend(
                messages = arrayOf(build3gppSmsMessage("+919800006666", "No contacts permission")),
                subId = 1,
            )
            assertEquals(2, dispatcher.smsCalls.size)
            assertTrue(dispatcher.smsCalls.contains("+919800006666"))
        }

    private suspend fun setQuarantineUnknownSenders(enabled: Boolean) {
        database.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = TelephonyMetadataPreferenceReader.KEY_QUARANTINE_UNKNOWN_SENDERS,
                metadataValue = enabled.toString(),
                createdAtEpochMillis = 1000L,
                updatedAtEpochMillis = 1000L,
            ),
        )
    }

    private fun fakeContactsResolver(
        permissionGranted: Boolean,
        savedNumbers: Set<String>,
    ): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = permissionGranted

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                if (permissionGranted && address in savedNumbers) {
                    ContactSummary(displayName = "Saved Contact", phoneNumber = address)
                } else {
                    null
                }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit

                    override suspend fun resetOnboarding() = Unit
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )

    private fun buildNotificationIndPdu(
        sender: String,
        subject: String,
    ): ByteArray =
        MmsPduCodec.encode(
            NotificationIndPdu(
                transactionId = "tx-$sender",
                contentLocation = "http://mmsc.example.net/mms/$sender",
                messageSizeBytes = 2048L,
                expirySeconds = 86_400L,
                from = MmsAddress(sender),
                subject = MmsEncodedText(subject),
            ),
        )

    private fun build3gppSmsMessage(
        sender: String,
        body: String,
    ): SmsMessage {
        val out = ByteArrayOutputStream()
        out.write(0x00)
        out.write(0x04)
        val digits = sender.filter { it.isDigit() }
        val isInternational = sender.startsWith("+")
        out.write(digits.length)
        out.write(if (isInternational) 0x91 else 0x81)
        var i = 0
        while (i < digits.length) {
            val d1 = digits[i].digitToInt()
            val d2 = if (i + 1 < digits.length) digits[i + 1].digitToInt() else 0x0F
            out.write((d2 shl 4) or d1)
            i += 2
        }
        out.write(0x00)
        out.write(0x08)
        out.write(byteArrayOf(0x62, 0x30, 0x51, 0x21, 0x03, 0x00, 0x22))
        val utf16 = body.toByteArray(Charsets.UTF_16BE)
        out.write(utf16.size)
        out.write(utf16)
        return SmsMessage.createFromPdu(out.toByteArray(), "3gpp")
    }

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val smsCalls = mutableListOf<String>()
        val mmsCalls = mutableListOf<String?>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            smsCalls += sender
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            mmsCalls += sender
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class CountingInboxSorter : BackgroundInboxSorter {
        var refreshCount = 0
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() {
            refreshCount++
        }
    }

    private class NoOpSmsTransportGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    data class SeededRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val dateMs: Long,
    )

    class QuarantineTestProvider : ContentProvider() {
        val rows = mutableListOf<SeededRow>()
        var insertedCount = 0
        private var nextId = 500L

        fun clear() {
            rows.clear()
            insertedCount = 0
            nextId = 500L
        }

        fun seedRow(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
        ) {
            rows += SeededRow(id, threadId, address, body, dateMs)
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            if (!uri.path.orEmpty().endsWith("/addr")) {
                insertedCount++
            }
            val id = nextId++
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection ?: arrayOf(
                    BaseColumns._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.READ,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val cursor = MatrixCursor(cols)
            if (uri.authority == "sms") {
                val minId =
                    selectionArgs
                        ?.firstOrNull()
                        ?.toLongOrNull()
                        ?.takeIf { selection?.contains(">") == true }
                        ?: 0L
                rows
                    .filter { it.id > minId }
                    .sortedBy { it.id }
                    .forEach { row ->
                        val values: Array<Any?> =
                            cols
                                .map<String, Any?> { col ->
                                    when (col) {
                                        BaseColumns._ID -> row.id
                                        Telephony.Sms.THREAD_ID -> row.threadId
                                        Telephony.Sms.ADDRESS -> row.address
                                        Telephony.Sms.BODY -> row.body
                                        Telephony.Sms.DATE -> row.dateMs
                                        Telephony.Sms.READ -> 1
                                        Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
                                        Telephony.Sms.SUBSCRIPTION_ID -> 1
                                        else -> null
                                    }
                                }.toTypedArray()
                        cursor.addRow(values)
                    }
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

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
        ): Int = 1
    }
}
