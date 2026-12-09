package com.mysmsapp.privatesms.core.telephony

import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import android.telephony.TelephonyManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.telephony.manifest.HeadlessSmsSendService
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliverReceiver
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class TelephonyGuardAndInstallSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `AndroidInstallSourceDetector detects PACKAGE_SOURCE_DOWNLOADED_FILE on API 34`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        shadowPm.setInstallSourceInfo(
            context.packageName,
            "com.android.chrome",
            null,
            null,
            "com.android.packageinstaller",
            null,
            PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE,
        )

        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(34, classification.sdkInt)
        assertEquals(PackageSourceKind.DOWNLOADED_FILE, classification.sourceKind)
        assertTrue(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
    fun `AndroidInstallSourceDetector detects PACKAGE_SOURCE_LOCAL_FILE on API 35`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        shadowPm.setInstallSourceInfo(
            context.packageName,
            "com.google.android.documentsui",
            null,
            null,
            "com.google.android.packageinstaller",
            null,
            PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE,
        )

        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(35, classification.sdkInt)
        assertEquals(PackageSourceKind.LOCAL_FILE, classification.sourceKind)
        assertTrue(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `AndroidInstallSourceDetector handles API 33 default unspecified install source`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(33, classification.sdkInt)
        assertEquals(PackageSourceKind.UNSPECIFIED, classification.sourceKind)
        assertFalse(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `AndroidInstallSourceDetector classifies API 28 as legacy non-guarded`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val detector = AndroidInstallSourceDetector(context)
        val classification = detector.classifyInstallSource()

        assertEquals(28, classification.sdkInt)
        assertEquals(PackageSourceKind.LEGACY_PRE_API_33, classification.sourceKind)
        assertFalse(classification.isRestrictedSettingsGuarded)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `createAppInfoSettingsIntent targets Settings ACTION_APPLICATION_DETAILS_SETTINGS with package Uri`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = AndroidSmsRoleController(context)
        val intent = roleController.createAppInfoSettingsIntent()

        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:${context.packageName}", intent.dataString)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `AndroidSmsRoleController fails closed on ROLE_SMS requests while SmsPersistenceCapability is disabled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = AndroidSmsRoleController(context)

        assertFalse(SmsPersistenceCapability.IS_ENABLED)
        assertFalse(roleController.isSmsPersistenceEnabled)
        assertFalse(roleController.isSmsRoleAvailable())

        assertThrows(IllegalStateException::class.java) {
            roleController.createRequestSmsRoleIntent()
        }

        val defaultAppsIntent = roleController.createDefaultAppsSettingsIntent()
        assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, defaultAppsIntent.action)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `DataStoreOnboardingStateStore exposes Loading on cold start before resolving Completed or Incomplete`() = runTest {
        val tempDir = Files.createTempDirectory("onboarding-datastore-test").toFile()
        try {
            val prefsFile = tempDir.resolve("completed.preferences_pb")

            // Seed persisted DataStore file on disk with onboarding_completed = true
            val seedScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val seedDataStore = PreferenceDataStoreFactory.create(
                scope = seedScope,
                produceFile = { prefsFile },
            )
            seedDataStore.edit { prefs ->
                prefs[booleanPreferencesKey("onboarding_completed")] = true
            }
            seedScope.cancel()

            // Cold-start new DataStoreOnboardingStateStore with paused StandardTestDispatcher
            val coldDispatcher = StandardTestDispatcher(testScheduler)
            val coldScope = CoroutineScope(SupervisorJob() + coldDispatcher)
            try {
                val coldDataStore = PreferenceDataStoreFactory.create(
                    scope = coldScope,
                    produceFile = { prefsFile },
                )
                val store = DataStoreOnboardingStateStore(
                    dataStore = coldDataStore,
                    ioDispatcher = coldDispatcher,
                )

                assertEquals(OnboardingCompletionState.Loading, store.onboardingState.value)
                assertFalse(store.isOnboardingCompletedSync())

                coldDispatcher.scheduler.advanceUntilIdle()

                assertEquals(OnboardingCompletionState.Completed, store.onboardingState.value)
                assertTrue(store.isOnboardingCompletedSync())
            } finally {
                coldScope.cancel()
            }

            // Also verify empty cold start transitions Loading -> Incomplete
            val emptyFile = tempDir.resolve("empty.preferences_pb")
            val emptyDispatcher = StandardTestDispatcher(testScheduler)
            val emptyScope = CoroutineScope(SupervisorJob() + emptyDispatcher)
            try {
                val emptyDataStore = PreferenceDataStoreFactory.create(
                    scope = emptyScope,
                    produceFile = { emptyFile },
                )
                val emptyStore = DataStoreOnboardingStateStore(
                    dataStore = emptyDataStore,
                    ioDispatcher = emptyDispatcher,
                )

                assertEquals(OnboardingCompletionState.Loading, emptyStore.onboardingState.value)
                emptyDispatcher.scheduler.advanceUntilIdle()
                assertEquals(OnboardingCompletionState.Incomplete, emptyStore.onboardingState.value)
                assertFalse(emptyStore.isOnboardingCompletedSync())
            } finally {
                emptyScope.cancel()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `SmsDeliverReceiver emergency fallback writes SMS PDUs to content sms inbox even when onboarding is incomplete`() {
        RecordingSmsContentProvider.insertedRows.clear()
        Robolectric.setupContentProvider(RecordingSmsContentProvider::class.java, "sms")

        val context = ApplicationProvider.getApplicationContext<Context>()
        val sender = "+919876543210"
        val body = "Bank OTP 482910 - valid 5 mins"
        val pdu = build3gppUcs2SmsDeliverPdu(
            internationalDigits = "919876543210",
            messageText = body,
        )

        val deliverIntent = Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
            putExtra("pdus", arrayOf<Any>(pdu))
            putExtra("format", "3gpp")
            putExtra("subscription", 2)
        }

        // Invoke emergency receiver directly with no onboarding completed
        SmsDeliverReceiver().onReceive(context, deliverIntent)

        assertEquals(1, RecordingSmsContentProvider.insertedRows.size)
        val (uri, values) = RecordingSmsContentProvider.insertedRows.single()
        assertEquals(Telephony.Sms.Inbox.CONTENT_URI, uri)
        assertEquals(sender, values.getAsString(Telephony.Sms.ADDRESS))
        assertEquals(body, values.getAsString(Telephony.Sms.BODY))
        assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, values.getAsInteger(Telephony.Sms.TYPE))
        assertEquals(0, values.getAsInteger(Telephony.Sms.READ))
        assertEquals(0, values.getAsInteger(Telephony.Sms.SEEN))
        assertEquals(2, values.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `HeadlessSmsSendService posts PII-free failure notification pointing to Default Apps Settings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()

        val respondIntent = Intent(
            TelephonyManager.ACTION_RESPOND_VIA_MESSAGE,
            Uri.parse("smsto:+919876543210"),
        ).apply {
            putExtra(Intent.EXTRA_TEXT, "Private quick reply body")
        }

        val controller = Robolectric.buildService(HeadlessSmsSendService::class.java, respondIntent)
            .create()
            .startCommand(0, 1)
        val service = controller.get()

        assertTrue(shadowOf(service).isStoppedBySelf)

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(1, notifications.size)
        val notification = notifications.single()
        assertEquals(HeadlessSmsSendService.CHANNEL_FAILED_MESSAGES, notification.channelId)

        val title = notification.extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = notification.extras.getCharSequence("android.text")?.toString().orEmpty()
        assertEquals("Quick-reply SMS not sent", title)
        assertTrue(text.contains("Safe Preview"))
        // Zero PII leak check
        assertFalse(title.contains("9876543210"))
        assertFalse(text.contains("9876543210"))
        assertFalse(text.contains("Private quick reply body"))

        assertNotNull(notification.contentIntent)
        val targetIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, targetIntent.action)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `BackgroundInboxSorter with real DataStoreOnboardingStateStore never queries Telephony while Loading or Incomplete and pauses on role loss`() = runTest {
        val queryCount = AtomicInteger(0)
        val prefsFile = File(tempFolder.newFolder("prefs_guard"), "mysms_onboarding_prefs.preferences_pb")
        val dsScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { prefsFile },
            )
            val pausedCollectorDispatcher = StandardTestDispatcher(testScheduler)
            val realStore = DataStoreOnboardingStateStore(
                dataStore = dataStore,
                ioDispatcher = pausedCollectorDispatcher,
            )
            val fakeRole = FakeRoleController(roleHeld = true)
            val guard = TelephonyAccessGuard(realStore, fakeRole)

            // 1. Cold start BEFORE DataStore finishes loading -> Loading state!
            //    Inbound custody is allowed because ROLE_SMS is held, while historical reads are blocked.
            assertEquals(OnboardingCompletionState.Loading, realStore.completionStateSync())
            assertTrue(guard.canAcceptInboundCustody())
            assertFalse(guard.canReadHistoricalTelephony())

            val counter = object : TelephonyInboxCounter {
                override suspend fun countInboxMessagesReadOnly(): Int {
                    check(guard.canReadHistoricalTelephony())
                    return queryCount.incrementAndGet() * 42
                }
            }
            val sorter = DefaultBackgroundInboxSorter(
                onboardingStateStore = realStore,
                smsRoleController = fakeRole,
                accessGuard = guard,
                inboxCounter = counter,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )

            sorter.startInitialSortIfAuthorized()
            assertEquals(0, queryCount.get())
            assertEquals(InboxSortingState.BlockedUntilOnboardingComplete, sorter.sortingState.value)

            // 2. Advance DataStore initial disk read -> resolves to Incomplete on fresh install
            pausedCollectorDispatcher.scheduler.advanceUntilIdle()
            val resolvedInitial = realStore.completionState.first { it != OnboardingCompletionState.Loading }
            assertEquals(OnboardingCompletionState.Incomplete, resolvedInitial)
            assertTrue(guard.canAcceptInboundCustody())
            assertFalse(guard.canReadHistoricalTelephony())

            sorter.startInitialSortIfAuthorized()
            assertEquals(0, queryCount.get())
            assertEquals(InboxSortingState.BlockedUntilOnboardingComplete, sorter.sortingState.value)

            // 3. Complete onboarding in real DataStore with ROLE_SMS held -> provider read succeeds!
            realStore.markOnboardingCompleted()
            assertEquals(OnboardingCompletionState.Completed, realStore.completionStateSync())
            assertTrue(guard.canReadHistoricalTelephony())

            sorter.startInitialSortIfAuthorized()
            assertEquals(1, queryCount.get())
            assertEquals(InboxSortingState.UpToDate(categorizedMessages = 42), sorter.sortingState.value)

            // 4. Lose ROLE_SMS -> immediately blocks both inbound custody and historical reads!
            fakeRole.roleHeld = false
            sorter.syncAuthorizationState()
            assertEquals(InboxSortingState.PausedDefaultSmsRoleLost, sorter.sortingState.value)
            assertFalse(guard.canAcceptInboundCustody())
            assertFalse(guard.canReadHistoricalTelephony())
        } finally {
            dsScope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `real DataStoreOnboardingStateStore cold-start transitions Loading to Completed and counts both SMS and MMS rows`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val smsProvider = Robolectric.setupContentProvider(SimpleCountProvider::class.java, "sms")
        val mmsProvider = Robolectric.setupContentProvider(SimpleCountProvider::class.java, "mms")

        context.contentResolver.insert(Telephony.Sms.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.ADDRESS, "AD-AIRTEL-S")
            put(Telephony.Sms.BODY, "Your OTP is 849201")
        })
        context.contentResolver.insert(Telephony.Sms.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.ADDRESS, "VM-HDFCBK-T")
            put(Telephony.Sms.BODY, "Rs. 1,450.00 debited")
        })
        context.contentResolver.insert(Telephony.Mms.CONTENT_URI, ContentValues().apply {
            put(Telephony.Mms.DATE, 1_796_485_331L)
            put(Telephony.Mms.SUBJECT, "Family photo")
        })
        assertEquals(2, smsProvider.rowCount())
        assertEquals(1, mmsProvider.rowCount())

        val prefsFile = File(tempFolder.newFolder("prefs_cold"), "mysms_onboarding_prefs.preferences_pb")
        val firstSessionScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val firstDataStore = PreferenceDataStoreFactory.create(
                scope = firstSessionScope,
                produceFile = { prefsFile },
            )
            val firstSessionStore = DataStoreOnboardingStateStore(
                dataStore = firstDataStore,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )
            firstSessionStore.markOnboardingCompleted()
        } finally {
            firstSessionScope.cancel()
        }

        // Simulate cold restart reading the persisted DataStore file from disk
        val coldIoDispatcher = StandardTestDispatcher(testScheduler)
        val secondSessionScope = CoroutineScope(SupervisorJob() + coldIoDispatcher)
        try {
            val secondDataStore = PreferenceDataStoreFactory.create(
                scope = secondSessionScope,
                produceFile = { prefsFile },
            )
            val coldStartStore = DataStoreOnboardingStateStore(
                dataStore = secondDataStore,
                ioDispatcher = coldIoDispatcher,
            )

            // Starts in Loading (NOT false/Incomplete!) before disk read finishes
            assertEquals(OnboardingCompletionState.Loading, coldStartStore.completionState.value)

            // Advance disk I/O -> transitions directly from Loading -> Completed
            coldIoDispatcher.scheduler.advanceUntilIdle()
            val afterLoad = coldStartStore.completionState.first { it != OnboardingCompletionState.Loading }
            assertEquals(OnboardingCompletionState.Completed, afterLoad)

            val roleController = FakeRoleController(roleHeld = true)
            val guard = TelephonyAccessGuard(coldStartStore, roleController)
            val counter = ContentResolverTelephonyInboxCounter(context, guard)
            assertEquals(3, counter.countInboxMessagesReadOnly())
        } finally {
            secondSessionScope.cancel()
        }
    }

    class RecordingSmsContentProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            insertedRows += uri to ContentValues(values ?: ContentValues())
            return Uri.withAppendedPath(uri, insertedRows.size.toString())
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            val insertedRows = CopyOnWriteArrayList<Pair<Uri, ContentValues>>()
        }
    }

    private fun build3gppUcs2SmsDeliverPdu(
        internationalDigits: String,
        messageText: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // SMSC information length = 0
        out.write(0x00)
        // First octet: SMS-DELIVER (TP-MTI = 0x00, TP-MMS = 0x04)
        out.write(0x04)
        // TP-OA length in semi-octets (digits)
        out.write(internationalDigits.length)
        // TP-OA Type-of-Address: 0x91 = International E.164
        out.write(0x91)
        out.write(encodeSwappedBcd(internationalDigits))
        // TP-PID = 0x00
        out.write(0x00)
        // TP-DCS = 0x08 (UCS-2 / UTF-16BE)
        out.write(0x08)
        // TP-SCTS (7 bytes: YY MM DD HH mm ss TZ)
        out.write(byteArrayOf(0x62, 0x21, 0x70, 0x01, 0x51, 0x03, 0x00))
        val bodyBytes = messageText.toByteArray(Charsets.UTF_16BE)
        out.write(bodyBytes.size)
        out.write(bodyBytes)
        return out.toByteArray()
    }

    private fun encodeSwappedBcd(digits: String): ByteArray {
        val padded = if (digits.length % 2 == 0) digits else "${digits}F"
        return ByteArray(padded.length / 2) { index ->
            val low = Character.digit(padded[index * 2], 16)
            val high = if (padded[index * 2 + 1] == 'F') 0x0F else Character.digit(padded[index * 2 + 1], 16)
            ((high shl 4) or low).toByte()
        }
    }

    class SimpleCountProvider : ContentProvider() {
        private var nextId = 1L
        private val rows = ArrayList<ContentValues>()

        fun rowCount(): Int = rows.size

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextId++
            rows += ContentValues(values ?: ContentValues()).apply {
                put(BaseColumns._ID, id)
            }
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            for (row in rows) {
                cursor.addRow(cols.map { row.get(it) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private class FakeRoleController(var roleHeld: Boolean) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34
        override fun isSmsRoleAvailable(): Boolean = true
        override fun isSmsRoleHeld(): Boolean = roleHeld
        override fun isNotificationsPermissionGranted(): Boolean = true
        override fun createRequestSmsRoleIntent() = Intent("TEST_ROLE")
        override fun createAppInfoSettingsIntent() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
