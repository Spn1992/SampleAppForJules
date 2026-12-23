package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN303NotificationActionHelpersTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `DEFAULT_REMINDER_SNOOZE_MILLIS aliases NotificationActionContract constant`() {
        assertEquals(
            NotificationActionContract.DEFAULT_REMINDER_SNOOZE_MILLIS,
            NotificationActionReceiver.DEFAULT_REMINDER_SNOOZE_MILLIS,
        )
    }

    @Test
    fun `ACTION_COPY_AND_DELETE_OTP copies OTP before delete and rethrows CancellationException from markThreadAsRead`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
            val cancellingRepo = buildCancellingThreadRepository(dispatcher)

            notifications.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/901"),
                sender = "AD-HDFCBK-S",
                body = "Your OTP is 731920",
                subId = 1,
                threadId = 901L,
            )
            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val childNotif =
                notifManager.activeNotifications.first {
                    it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID
                }

            val receiver =
                NotificationActionReceiver(
                    threadRepositoryOverride = cancellingRepo,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = VaultAuthSessionManager(InMemoryVaultPinStore()),
                    asyncDispatcher = dispatcher,
                    vaultTrashDaoOverride = db.vaultTrashDao(),
                    userUnlockedOverride = { true },
                    preferenceReaderOverride = TelephonyMetadataPreferenceReader.defaultDisabled(),
                )
            val intent =
                Intent(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP).apply {
                    putExtra(NotificationActionContract.EXTRA_OTP_CODE, "731920")
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 901L)
                    putExtra(NotificationActionContract.EXTRA_SENDER, "AD-HDFCBK-S")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, childNotif.id)
                }

            receiver.onReceive(context, intent)
            val job = receiver.lastAsyncJob
            job?.join()

            val clipboard = context.getSystemService(ClipboardManager::class.java)!!
            assertEquals(
                "731920",
                clipboard.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString(),
            )
            assertTrue("CancellationException from markThreadAsRead must cancel the job", job?.isCancelled == true)
            assertTrue(
                "Notification must not be cancelled after CancellationException aborts executeDeleteMessage",
                notifManager.activeNotifications.any { it.id == childNotif.id },
            )
        }

    private fun buildCancellingThreadRepository(dispatcher: kotlinx.coroutines.CoroutineDispatcher): TelephonyThreadRepository {
        val store = CompletedOnboardingStoreStub()
        val roleController = RoleHeldControllerStub()
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                ioDispatcher = dispatcher,
            )
        val baseRepo =
            AndroidTelephonyThreadRepository(
                context = context,
                accessGuard = guard,
                backgroundInboxSorter = sorter,
                ioDispatcher = dispatcher,
            )
        return object : TelephonyThreadRepository by baseRepo {
            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = throw CancellationException("simulated coroutine cancellation")
        }
    }

    private class CompletedOnboardingStoreStub : OnboardingStateStore {
        private val state = MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            state.value = OnboardingCompletionState.Incomplete
        }
    }

    private class RoleHeldControllerStub : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}
