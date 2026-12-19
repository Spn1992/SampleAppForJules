package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Activity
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
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduledSmsTransliterationSegmentationTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var smsProvider: BodyTrackingSmsProvider
    private lateinit var providerStore: TelephonySmsProviderStore
    private lateinit var smsRoleController: SmsRoleController
    private lateinit var transport: CapturingRadioTransport

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_SMS,
        )
        context = app
        smsProvider = Robolectric.setupContentProvider(BodyTrackingSmsProvider::class.java, "sms")
        smsProvider.clear()
        providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter())
        smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }

        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "scheduled_transliteration_segmentation_test.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        transport = CapturingRadioTransport()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `scheduleMessage transliterates expanding symbols plus emoji before UCS-2 splitting to avoid oversized single segment`() =
        runTest {
            setSimpleCharactersEnabled(true)
            val now = 1_750_000_000_000L
            val uuid = "11111111-1111-4111-8111-111111111111"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            // 66 ASCII chars + 2 UTF-16 units for emoji + 1 unit for ellipsis = 69 UTF-16 units raw.
            // Transliterating ellipsis (…) -> "..." expands to 71 UTF-16 units (> 70 UCS-2 single limit).
            val rawBody = "A".repeat(66) + "😊…"
            assertEquals(69, rawBody.length)

            val scheduled =
                dispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 1L,
                    recipientAddress = "+919820100001",
                    recipientDisplayName = "Aarav",
                    bodyText = rawBody,
                    subId = 1,
                    scheduledForEpochMillis = now + 60_000L,
                    nowEpochMillis = now,
                )

            val expectedBody = "A".repeat(66) + "😊..."
            assertEquals(71, expectedBody.length)
            assertEquals(expectedBody, scheduled.message.bodyText)
            assertEquals(2, scheduled.orderedParts.size)
            scheduled.orderedParts.forEach { part ->
                val slice = scheduled.slicePartText(part)
                assertTrue("Each UCS-2 multipart slice must be <= 67 UTF-16 units, got ${slice.length}", slice.length <= 67)
                assertFalse("Slice must not end with dangling high surrogate", Character.isHighSurrogate(slice.last()))
                assertFalse("Slice must not start with dangling low surrogate", Character.isLowSurrogate(slice.first()))
            }

            assertTrue(dispatcher.dispatchDueMessage(uuid, nowEpochMillis = now + 60_000L))
            assertEquals(0, transport.singlePartCalls.size)
            assertEquals(1, transport.multipartCalls.size)
            val sentParts = transport.multipartCalls.single().parts
            assertEquals(2, sentParts.size)
            assertTrue(sentParts.all { it.length <= 67 })
            assertEquals(expectedBody, sentParts.joinToString(""))
            assertEquals(
                expectedBody,
                smsProvider.rows.values
                    .single()
                    .body,
            )
        }

    @Test
    fun `scheduleMessage transliterates expanding symbols near 160-char GSM-7 boundary into valid multipart segments`() =
        runTest {
            setSimpleCharactersEnabled(true)
            val now = 1_750_000_000_000L
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            // 154 ASCII chars + ©®™Œ (4 chars raw = 158) -> expands to 154 + "(c)(R)TMOE" (10 chars) = 164 GSM-7 chars (> 160)
            val expandingUuid = "22222222-2222-4222-8222-222222222222"
            val expandingBody = "B".repeat(154) + "©®™Œ"
            val scheduled =
                dispatcher.scheduleMessage(
                    scheduleUuid = expandingUuid,
                    conversationId = 2L,
                    recipientAddress = "+919820100002",
                    recipientDisplayName = "Diya",
                    bodyText = expandingBody,
                    subId = 1,
                    scheduledForEpochMillis = now + 60_000L,
                    nowEpochMillis = now,
                )

            val expectedExpanded = "B".repeat(154) + "(c)(R)TMOE"
            assertEquals(164, expectedExpanded.length)
            assertEquals(expectedExpanded, scheduled.message.bodyText)
            assertEquals(2, scheduled.orderedParts.size)
            assertTrue(dispatcher.dispatchDueMessage(expandingUuid, nowEpochMillis = now + 60_000L))
            assertEquals(1, transport.multipartCalls.size)
            val sentParts = transport.multipartCalls.single().parts
            assertEquals(listOf(153, 11), sentParts.map { it.length })
            assertEquals(expectedExpanded, sentParts.joinToString(""))
            assertEquals(
                expectedExpanded,
                smsProvider.rows.values
                    .single()
                    .body,
            )
        }

    @Test
    fun `dispatchDueMessage re-splits and collapses UCS-2 smart quotes into single GSM-7 segment when toggled on after scheduling`() =
        runTest {
            setSimpleCharactersEnabled(false)
            val now = 1_750_000_000_000L
            val uuid = "33333333-3333-4333-8333-333333333333"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            // 100-char message with smart quotes: requires UCS-2 (2 parts: 67 + 33) when simple chars OFF
            val smartQuotesBody = "“" + "C".repeat(98) + "”"
            assertEquals(100, smartQuotesBody.length)
            val scheduled =
                dispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 3L,
                    recipientAddress = "+919820100003",
                    recipientDisplayName = "Kabir",
                    bodyText = smartQuotesBody,
                    subId = 1,
                    scheduledForEpochMillis = now + 60_000L,
                    nowEpochMillis = now,
                )
            assertEquals(2, scheduled.orderedParts.size)
            assertEquals(smartQuotesBody, scheduled.message.bodyText)

            // Toggle simple characters ON after scheduling, before dispatch
            setSimpleCharactersEnabled(true)

            assertTrue(dispatcher.dispatchDueMessage(uuid, nowEpochMillis = now + 60_000L))

            val expectedCollapsed = "\"" + "C".repeat(98) + "\""
            assertEquals(1, transport.singlePartCalls.size)
            assertEquals(0, transport.multipartCalls.size)
            assertEquals(expectedCollapsed, transport.singlePartCalls.single().text)
            assertEquals(
                PendingIntentRequestCodes.forSmsSegment(uuid, 0),
                shadowOf(transport.singlePartCalls.single().sentIntent).requestCode,
            )
            assertEquals(
                expectedCollapsed,
                smsProvider.rows.values
                    .single()
                    .body,
            )

            val persisted = database.scheduledMessageLedgerDao().getWithParts(uuid)
            assertNotNull(persisted)
            assertEquals(expectedCollapsed, persisted!!.message.bodyText)
            assertEquals(1, persisted.orderedParts.size)
            assertEquals(
                PendingIntentRequestCodes.forSmsSegment(uuid, 0),
                persisted.orderedParts.single().requestCode,
            )
        }

    @Test
    fun `retryFailedParts sends exact frozen persisted slice without re-transliterating when toggled on after partial send`() =
        runTest {
            setSimpleCharactersEnabled(false)
            val now = 1_750_000_000_000L
            val uuid = "44444444-4444-4444-8444-444444444444"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            // 2-part UCS-2 message where part 1 contains expanding symbol (…) and emoji (😊)
            val part0 = "D".repeat(67)
            val part1 = "E".repeat(64) + "😊…" // 64 + 2 + 1 = 67 UTF-16 units; transliterating would make it 69 > 67
            val fullBody = part0 + part1
            val scheduled =
                dispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 4L,
                    recipientAddress = "+919820100004",
                    recipientDisplayName = "Meera",
                    bodyText = fullBody,
                    subId = 1,
                    scheduledForEpochMillis = now + 60_000L,
                    nowEpochMillis = now,
                )
            assertEquals(2, scheduled.orderedParts.size)

            assertTrue(dispatcher.dispatchDueMessage(uuid, nowEpochMillis = now + 60_000L))
            assertEquals(1, transport.multipartCalls.size)

            // Part 0 succeeds, Part 1 fails
            dispatcher.onSegmentRadioResult(uuid, 0, Activity.RESULT_OK, now + 61_000L)
            dispatcher.onSegmentRadioResult(uuid, 1, SmsManager.RESULT_ERROR_NO_SERVICE, now + 62_000L)

            // Toggle simple characters ON before retrying part 1
            setSimpleCharactersEnabled(true)

            val retriedCount = dispatcher.retryFailedParts(uuid, nowEpochMillis = now + 63_000L)
            assertEquals(1, retriedCount)
            assertEquals(1, transport.singlePartCalls.size)
            assertEquals(
                "Retry must transmit exact frozen persisted slice without re-transliteration",
                part1,
                transport.singlePartCalls.single().text,
            )
            assertEquals(
                PendingIntentRequestCodes.forSmsSegment(uuid, 1),
                shadowOf(transport.singlePartCalls.single().sentIntent).requestCode,
            )

            val persisted = database.scheduledMessageLedgerDao().getWithParts(uuid)!!
            assertEquals(fullBody, persisted.message.bodyText)
            assertEquals(ScheduledMessagePartState.SENT.name, persisted.orderedParts[0].state)
            assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, persisted.orderedParts[1].state)
        }

    @Test
    fun `updateScheduledMessage transliterates before splitting when no parts are sent`() =
        runTest {
            setSimpleCharactersEnabled(true)
            val now = 1_750_000_000_000L
            val uuid = "55555555-5555-4555-8555-555555555555"
            val dispatcher = createDispatcher(UnconfinedTestDispatcher(testScheduler))

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 5L,
                recipientAddress = "+919820100005",
                recipientDisplayName = "Rohan",
                bodyText = "Initial draft",
                subId = 1,
                scheduledForEpochMillis = now + 60_000L,
                nowEpochMillis = now,
            )

            // Edit to 69-unit UCS-2 body with emoji + ellipsis -> must transliterate to 71 units and split into 2 parts
            val editedRaw = "F".repeat(66) + "😊…"
            val updated =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = uuid,
                    scheduledForEpochMillis = now + 120_000L,
                    bodyText = editedRaw,
                    nowEpochMillis = now + 1_000L,
                )

            assertNotNull(updated)
            val expectedBody = "F".repeat(66) + "😊..."
            assertEquals(expectedBody, updated!!.message.bodyText)
            assertEquals(2, updated.orderedParts.size)
            assertTrue(updated.orderedParts.all { updated.slicePartText(it).length <= 67 })
        }

    private suspend fun setSimpleCharactersEnabled(enabled: Boolean) {
        database.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED,
                metadataValue = enabled.toString(),
                createdAtEpochMillis = 1000L,
                updatedAtEpochMillis = 1000L,
            ),
        )
    }

    private fun createDispatcher(ioDispatcher: CoroutineDispatcher): ScheduledSmsRadioDispatcher {
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = transport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = ioDispatcher,
                preferenceReader =
                    TelephonyMetadataPreferenceReader(
                        context = context,
                        appMetadataDao = database.appMetadataDao(),
                    ),
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                notificationHelper = ScheduleNotificationHelper(context),
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = ioDispatcher,
            )
        return dispatcher
    }

    private data class SinglePartCall(
        val text: String,
        val sentIntent: PendingIntent,
    )

    private data class MultipartCall(
        val parts: List<String>,
        val sentIntents: List<PendingIntent>,
    )

    private class CapturingRadioTransport : SmsRadioTransport {
        val singlePartCalls = mutableListOf<SinglePartCall>()
        val multipartCalls = mutableListOf<MultipartCall>()

        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
        ) {
            singlePartCalls += SinglePartCall(text = text, sentIntent = sentIntent)
        }

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
        ) {
            multipartCalls += MultipartCall(parts = parts, sentIntents = sentIntents)
        }
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    data class TrackedSmsRow(
        val id: Long,
        val body: String,
    )

    class BodyTrackingSmsProvider : ContentProvider() {
        val rows = LinkedHashMap<Long, TrackedSmsRow>()
        private var nextId = 100L

        fun clear() {
            rows.clear()
            nextId = 100L
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            rows[id] =
                TrackedSmsRow(
                    id = id,
                    body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                )
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: emptyArray())

        override fun getType(uri: Uri): String? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
