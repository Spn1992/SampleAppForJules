package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInstaller
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PackageSourceKind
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    @Suppress("ktlint:standard:max-line-length")
    fun `BackgroundInboxSorter with real DataStoreOnboardingStateStore never queries Telephony while Loading or Incomplete and pauses on role loss`() =
        runTest {
            val queryCount = AtomicInteger(0)
            val prefsFile = File(tempFolder.newFolder("prefs_guard"), "mysms_onboarding_prefs.preferences_pb")
            val dsScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = dsScope,
                        produceFile = { prefsFile },
                    )
                val pausedCollectorDispatcher = StandardTestDispatcher(testScheduler)
                val realStore =
                    DataStoreOnboardingStateStore(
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

                val counter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int {
                            check(guard.canReadHistoricalTelephony())
                            return queryCount.incrementAndGet() * 42
                        }
                    }
                val sorter =
                    DefaultBackgroundInboxSorter(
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
    fun `real DataStoreOnboardingStateStore cold-start transitions Loading to Completed and counts both SMS and MMS rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val smsProvider = Robolectric.setupContentProvider(SimpleCountProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(SimpleCountProvider::class.java, "mms")

            context.contentResolver.insert(
                Telephony.Sms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, "AD-AIRTEL-S")
                    put(Telephony.Sms.BODY, "Your OTP is 849201")
                },
            )
            context.contentResolver.insert(
                Telephony.Sms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, "VM-HDFCBK-T")
                    put(Telephony.Sms.BODY, "Rs. 1,450.00 debited")
                },
            )
            context.contentResolver.insert(
                Telephony.Mms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Mms.DATE, 1_796_485_331L)
                    put(Telephony.Mms.SUBJECT, "Family photo")
                },
            )
            assertEquals(2, smsProvider.rowCount())
            assertEquals(1, mmsProvider.rowCount())

            val prefsFile = File(tempFolder.newFolder("prefs_cold"), "mysms_onboarding_prefs.preferences_pb")
            val firstSessionScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val firstDataStore =
                    PreferenceDataStoreFactory.create(
                        scope = firstSessionScope,
                        produceFile = { prefsFile },
                    )
                val firstSessionStore =
                    DataStoreOnboardingStateStore(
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
                val secondDataStore =
                    PreferenceDataStoreFactory.create(
                        scope = secondSessionScope,
                        produceFile = { prefsFile },
                    )
                val coldStartStore =
                    DataStoreOnboardingStateStore(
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

    class SimpleCountProvider : ContentProvider() {
        private var nextId = 1L
        private val rows = ArrayList<ContentValues>()

        fun rowCount(): Int = rows.size

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            rows +=
                ContentValues(values ?: ContentValues()).apply {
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

    private class FakeRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent() = android.content.Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent() = android.content.Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
