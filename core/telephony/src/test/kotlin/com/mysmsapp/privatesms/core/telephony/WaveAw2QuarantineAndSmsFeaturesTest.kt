package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.StrictMmsAttachmentBatchResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.loadDraftMmsAttachmentsStrict
import dagger.Lazy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAw2QuarantineAndSmsFeaturesTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun simpleCharacterTransliterator_convertsPunctuationAndDiacriticsWhilePreservingGsm7AndNonLatin() {
        val input = "\u201CCaf\u00E9\u201D \u2014 na\u00EFve r\u00E9sum\u00E9\u2026 \u00FCber \u0153\u00DF \u00A0"
        val converted = SmsSimpleCharacterTransliterator.transliterate(input)
        assertEquals("\"Caf\u00E9\" - naive r\u00E9sum\u00E9... \u00FCber oe\u00DF  ", converted)
        assertTrue(SmsSimpleCharacterTransliterator.hasConvertibleCharacters(input))

        val gsm7Only = "Hello @\u00A3\$\u00A5\u20AC"
        assertEquals(gsm7Only, SmsSimpleCharacterTransliterator.transliterate(gsm7Only))
        assertFalse(SmsSimpleCharacterTransliterator.hasConvertibleCharacters(gsm7Only))

        val hindiAndEmoji = "\u0928\u092E\u0938\u094D\u0924\u0947 \uD83D\uDE4F"
        assertEquals(hindiAndEmoji, SmsSimpleCharacterTransliterator.transliterate(hindiAndEmoji))
        assertFalse(SmsSimpleCharacterTransliterator.hasConvertibleCharacters(hindiAndEmoji))
    }

    @Test
    fun smsSegmentMetrics_formatSummaryIncludesRemainingCharacters() {
        val empty = SmsSegmentCounter.calculate("")
        assertEquals("0 chars · 0 SMS", empty.formatSummary())
        assertEquals("0 chars · 0 SMS", empty.formatSummary(includeRemaining = true))
        assertEquals("0 chars · 0 SMS", empty.formatUserSummary())
        assertEquals("0 chars · 0 SMS", empty.formatUserSummary(includeRemaining = true))

        val gsm7 = SmsSegmentCounter.calculate("Hello world")
        assertEquals("Standard", gsm7.plainEncodingLabel())
        assertEquals("11 chars · 1 SMS (GSM-7)", gsm7.formatSummary())
        assertEquals("11 chars · 149 left · 1 SMS (GSM-7)", gsm7.formatSummary(includeRemaining = true))
        assertEquals("11 chars · 1 SMS (Standard)", gsm7.formatUserSummary())
        assertEquals("11 chars · 149 left · 1 SMS (Standard)", gsm7.formatUserSummary(includeRemaining = true))

        val ucs2 = SmsSegmentCounter.calculate("नमस्ते")
        assertEquals("Unicode", ucs2.plainEncodingLabel())
        assertEquals("6 chars · 1 SMS (UCS-2)", ucs2.formatSummary())
        assertEquals("6 chars · 64 left · 1 SMS (UCS-2)", ucs2.formatSummary(includeRemaining = true))
        assertEquals("6 chars · 1 SMS (Unicode)", ucs2.formatUserSummary())
        assertEquals("6 chars · 64 left · 1 SMS (Unicode)", ucs2.formatUserSummary(includeRemaining = true))
    }

    @Test
    fun loadDraftMmsAttachmentsStrict_sanitizesFailureMessageWithoutRawUris() {
        val attachments =
            listOf(
                DraftMmsAttachment(
                    uri = "content://com.example.secret/documents/123",
                    displayName = "invoice.pdf",
                    contentType = "application/pdf",
                    sizeBytes = 1024L,
                ),
                DraftMmsAttachment(
                    uri = "file:///storage/emulated/0/DCIM/broken.jpg",
                    displayName = "broken.jpg",
                    contentType = "image/jpeg",
                    sizeBytes = 2048L,
                ),
            )
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? =
                    if (uri.toString().contains("invoice")) {
                        MmsAttachmentInput(
                            contentType = "application/pdf",
                            filename = "invoice.pdf",
                            bytes = byteArrayOf(1, 2, 3),
                        )
                    } else {
                        throw SecurityException("Permission denial reading file:///storage/emulated/0/DCIM/broken.jpg")
                    }
            }

        val result = loadDraftMmsAttachmentsStrict(attachments, loader)
        assertTrue(result is StrictMmsAttachmentBatchResult.Failed)
        val failed = result as StrictMmsAttachmentBatchResult.Failed
        val message = failed.formatErrorMessage()
        assertTrue(message.contains("broken.jpg"))
        assertFalse(message.contains("content://"))
        assertFalse(message.contains("file://"))
        assertFalse(message.contains("SecurityException"))
    }

    @Test
    fun outboundSmsCustodyHandler_appliesSimpleCharacterTransliterationWhenEnabled() =
        runTest {
            val capturedBodies = mutableListOf<String>()
            val gateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: PendingIntent?,
                    ) {
                        capturedBodies += body
                    }

                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
                        deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
                    ) {
                        capturedBodies += body
                    }

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: PendingIntent?,
                    ) = Unit
                }
            val providerStore =
                TelephonySmsProviderStore(
                    context = context,
                    backgroundInboxSorter =
                        DefaultBackgroundInboxSorter(
                            onboardingStateStore = CompletedOnboardingStore,
                            smsRoleController = HeldSmsRoleController,
                            accessGuard = alwaysAuthorizedGuard(),
                            inboxCounter =
                                object : TelephonyInboxCounter {
                                    override suspend fun countInboxMessagesReadOnly(): Int = 0
                                },
                        ),
                )
            val notifications =
                Proxy.newProxyInstance(
                    SmsNotificationDispatcher::class.java.classLoader,
                    arrayOf(SmsNotificationDispatcher::class.java),
                ) { _, _, _ -> null } as SmsNotificationDispatcher

            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = gateway,
                    notificationDispatcher = notifications,
                    providerStore = providerStore,
                    smsRoleController = HeldSmsRoleController,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsSimpleCharactersEnabled = true),
                )

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+919876543210"),
                    body = "\u201CHello\u201D \u2014 na\u00EFve\u2026",
                    subId = -1,
                )
            assertTrue(result is OutboundSmsResult.Sent)
            assertEquals(listOf("\"Hello\" - naive..."), capturedBodies)
        }

    @Test
    fun backgroundInboxSorter_filtersUnknownSendersRespectsOverridesAndFailsOpenWhenDenied() =
        runTest {
            registerFakeSmsProvider(
                listOf(
                    FakeSmsRow(1L, 10L, "+919876500001", "Saved contact msg", 1_700_000_005_000L),
                    FakeSmsRow(2L, 20L, "+919999000111", "Unknown sender msg", 1_700_000_004_000L),
                    FakeSmsRow(3L, 30L, "+919999000222", "Restored unknown msg", 1_700_000_003_000L),
                    FakeSmsRow(4L, 40L, "+919999000333", "Trusted unknown msg", 1_700_000_002_000L),
                    FakeSmsRow(5L, 50L, "VM-HDFCBK", "DLT bank alert", 1_700_000_001_000L),
                ),
            )
            val contacts =
                MutableFakeContactsResolver(
                    savedNumbers = setOf("+919876500001"),
                    permissionGranted = true,
                )
            val overrides =
                listOf(
                    SingleMessageOverrideEntity(
                        messageId = "sms:3",
                        targetCategory = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        updatedAtEpochMs = 1_000L,
                    ),
                )
            val trusted =
                listOf(
                    TrustedSenderEntity(
                        trustedId = "t1",
                        displayAddress = "+919999000333",
                        normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize("+919999000333"),
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    ),
                )
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = alwaysAuthorizedGuard(),
                    ioDispatcher = StandardTestDispatcher(testScheduler),
                    contactsResolver = contacts,
                    preferenceReader =
                        TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true),
                    singleMessageOverrideDao = fakeOverrideDao(overrides),
                    trustedSenderDao = fakeTrustedSenderDao(trusted),
                )

            val filtered = loader.loadThreadsReadOnly()
            assertEquals(
                setOf("+919876500001", "+919999000222", "+919999000333", "VM-HDFCBK"),
                filtered.map { it.senderAddress }.toSet(),
            )

            // Fail open when READ_CONTACTS is denied
            contacts.permissionGranted = false
            val failedOpen = loader.loadThreadsReadOnly()
            assertEquals(5, failedOpen.size)
        }

    @Test
    fun defaultBackgroundInboxSorter_autoRefreshesWhenToggleOrContactsChange() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val metadataDao = InMemoryAppMetadataDao()
            val contacts = MutableFakeContactsResolver(savedNumbers = emptySet(), permissionGranted = true)
            var loadCount = 0
            val countingLoader =
                object : TelephonyInboxThreadLoader {
                    override suspend fun loadThreadsReadOnly(onBatchProgress: (processed: Int, total: Int) -> Unit) =
                        emptyList<com.mysmsapp.privatesms.core.model.InboxThreadSummary>().also {
                            loadCount += 1
                        }
                }
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = CompletedOnboardingStore,
                    smsRoleController = HeldSmsRoleController,
                    accessGuard = alwaysAuthorizedGuard(),
                    inboxCounter =
                        object : TelephonyInboxCounter {
                            override suspend fun countInboxMessagesReadOnly(): Int = 0
                        },
                    ioDispatcher = testDispatcher,
                    threadLoader = countingLoader,
                    refreshDebounceMs = 0L,
                    appMetadataDaoLazy = Lazy { metadataDao },
                    contactsResolver = contacts,
                )

            sorter.startInitialSortIfAuthorized()
            advanceUntilIdle()
            assertEquals(1, loadCount)

            metadataDao.upsertValue(
                key = TelephonyMetadataPreferenceReader.KEY_QUARANTINE_UNKNOWN_SENDERS,
                value = "true",
                nowMillis = 1_000L,
            )
            advanceUntilIdle()
            assertTrue(loadCount >= 2)

            val beforeContactsChange = loadCount
            contacts.notifyContactsChanged()
            advanceUntilIdle()
            assertTrue(loadCount > beforeContactsChange)
        }

    private fun alwaysAuthorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore = CompletedOnboardingStore,
            smsRoleController = HeldSmsRoleController,
        )

    private object CompletedOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

        override val completionState = state.asStateFlow()

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override fun isOnboardingCompletedSync(): Boolean = true

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private object HeldSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class MutableFakeContactsResolver(
        private val savedNumbers: Set<String>,
        var permissionGranted: Boolean,
    ) : ContactsResolver {
        private val _contactsChangeFlow = MutableStateFlow(0L)
        override val contactsChangeFlow: Flow<Long> = _contactsChangeFlow.asStateFlow()

        fun notifyContactsChanged() {
            _contactsChangeFlow.value += 1L
        }

        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? =
            if (permissionGranted && address in savedNumbers) {
                ContactSummary(displayName = "Saved", phoneNumber = address)
            } else {
                null
            }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private data class FakeSmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val dateMs: Long,
    )

    private fun registerFakeSmsProvider(rows: List<FakeSmsRow>) {
        val provider =
            object : ContentProvider() {
                override fun onCreate(): Boolean = true

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols =
                        arrayOf(
                            Telephony.Sms._ID,
                            Telephony.Sms.THREAD_ID,
                            Telephony.Sms.ADDRESS,
                            Telephony.Sms.BODY,
                            Telephony.Sms.DATE,
                            Telephony.Sms.READ,
                            Telephony.Sms.TYPE,
                        )
                    val cursor = MatrixCursor(cols)
                    if (uri.toString().startsWith(Telephony.Sms.CONTENT_URI.toString())) {
                        for (row in rows) {
                            cursor.addRow(
                                arrayOf<Any?>(
                                    row.id,
                                    row.threadId,
                                    row.address,
                                    row.body,
                                    row.dateMs,
                                    1,
                                    Telephony.Sms.MESSAGE_TYPE_INBOX,
                                ),
                            )
                        }
                    }
                    return cursor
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
        ShadowContentResolver.registerProviderInternal("sms", provider)
    }

    private fun fakeOverrideDao(overrides: List<SingleMessageOverrideEntity>): SingleMessageOverrideDao =
        Proxy.newProxyInstance(
            SingleMessageOverrideDao::class.java.classLoader,
            arrayOf(SingleMessageOverrideDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getAllOverrides" -> overrides
                "getNonSpamMessageIds" ->
                    overrides
                        .filterNot { it.targetCategory.equals("SPAM", ignoreCase = true) }
                        .map { it.messageId }
                "getByMessageId" -> {
                    val id = args?.firstOrNull() as? String
                    overrides.firstOrNull { it.messageId == id }
                }
                "getByMessageIds" -> {
                    val ids = (args?.firstOrNull() as? Collection<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()
                    overrides.filter { it.messageId in ids }
                }
                else -> null
            }
        } as SingleMessageOverrideDao

    private fun fakeTrustedSenderDao(trusted: List<TrustedSenderEntity>): TrustedSenderDao =
        Proxy.newProxyInstance(
            TrustedSenderDao::class.java.classLoader,
            arrayOf(TrustedSenderDao::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAll" -> trusted
                else -> null
            }
        } as TrustedSenderDao
}
