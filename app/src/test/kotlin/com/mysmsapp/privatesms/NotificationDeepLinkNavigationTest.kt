package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionEntryPoint
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeTestTags
import com.mysmsapp.privatesms.feature.onboarding.OnboardingTestTags
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class NotificationDeepLinkNavigationTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var smsProvider: DeepLinkFakeSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        val roleManager = context.getSystemService(RoleManager::class.java)!!
        shadowOf(roleManager).addAvailableRole(RoleManager.ROLE_SMS)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        smsProvider = Robolectric.setupContentProvider(DeepLinkFakeSmsProvider::class.java, "sms")
    }

    @Test
    fun `merged manifest registers NotificationActionReceiver as non-exported for Reply, Mark as read, and Copy OTP`() {
        val pm = context.packageManager
        val actions =
            listOf(
                NotificationActionContract.ACTION_REPLY,
                NotificationActionContract.ACTION_MARK_AS_READ,
                NotificationActionContract.ACTION_DELETE,
                NotificationActionContract.ACTION_COPY_OTP,
                NotificationActionContract.ACTION_COPY_AND_DELETE_OTP,
                NotificationActionContract.ACTION_BLOCK_SENDER,
                NotificationActionContract.ACTION_SNOOZE_CONVERSATION,
                NotificationActionContract.ACTION_SNOOZE_REMINDER,
                NotificationActionContract.ACTION_MARK_REMINDER_DONE,
                NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS,
            )
        for (action in actions) {
            val receivers =
                pm.queryBroadcastReceivers(
                    Intent(action).setPackage(context.packageName),
                    0,
                )
            val match =
                receivers.firstOrNull {
                    it.activityInfo.name == NotificationActionContract.ACTION_RECEIVER_CLASS_NAME
                }
            assertTrue("Expected NotificationActionReceiver to handle $action", match != null)
            assertFalse(
                "NotificationActionReceiver must be android:exported=\"false\"",
                match!!.activityInfo.exported,
            )
        }
    }

    @Test
    fun `MainActivity routes cold-start notification intent directly to conversation and clears extras to prevent replay`() {
        prepareStartupState(onboardingCompleted = true)

        val coldIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+919876543210")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 42L)
            }

        ActivityScenario.launch<MainActivity>(coldIntent).use { scenario ->
            waitForText("+919876543210")
            composeRule.onNodeWithText("+919876543210").assertIsDisplayed()

            // Verify consumed extras were cleared from activity.intent
            scenario.onActivity { activity ->
                assertFalse(
                    "EXTRA_OPEN_CONVERSATION must be cleared after consumption",
                    activity.intent.hasExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION),
                )
                assertFalse(
                    "EXTRA_CONVERSATION_SENDER must be cleared after consumption",
                    activity.intent.hasExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER),
                )
                assertFalse(
                    "EXTRA_CONVERSATION_THREAD_ID must be cleared after consumption",
                    activity.intent.hasExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID),
                )
            }

            // Recreate activity (simulating config change) and verify cleared extras remain absent
            scenario.recreate()
            scenario.onActivity { activity ->
                assertFalse(activity.intent.hasExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION))
            }
        }
    }

    @Test
    fun `MainActivity routes warm-start onNewIntent notification directly to conversation and clears extras`() {
        prepareStartupState(onboardingCompleted = true)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            waitForText("Messages")

            val warmIntent =
                Intent(context, MainActivity::class.java).apply {
                    putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                    putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+919988776655")
                    putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 99L)
                }

            controller.newIntent(warmIntent)

            waitForText("+919988776655")
            composeRule.onNodeWithText("+919988776655").assertIsDisplayed()

            assertFalse(
                "Warm-start intent extras must be cleared after consumption",
                warmIntent.hasExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION),
            )
            assertEquals(
                false,
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `cold-start compose deep link waits on onboarding until completed then opens ComposeScreen with draft intact`() {
        val onboardingStore = prepareStartupState(onboardingCompleted = false)
        val coldComposeIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, "1909")
                putExtra(ComposeDestination.EXTRA_BODY, "Draft waiting for onboarding")
            }

        ActivityScenario.launch<MainActivity>(coldComposeIntent).use { scenario ->
            waitForTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON)
            assertEquals(0, composeRule.onAllNodesWithTag(ComposeTestTags.RECIPIENTS_INPUT).fetchSemanticsNodes().size)
            scenario.onActivity { activity ->
                assertTrue(
                    "Cold-start compose extras must stay intact until onboarding completes",
                    activity.intent.hasExtra(ComposeDestination.EXTRA_OPEN_COMPOSE),
                )
            }

            runBlocking { onboardingStore.markOnboardingCompleted() }
            waitForTag(ComposeTestTags.RECIPIENTS_INPUT)
            composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).assertIsDisplayed().assertTextContains("1909")
            composeRule
                .onNodeWithTag(ComposeTestTags.BODY_INPUT)
                .assertIsDisplayed()
                .assertTextContains("Draft waiting for onboarding")

            scenario.onActivity { activity ->
                assertFalse(activity.intent.hasExtra(ComposeDestination.EXTRA_OPEN_COMPOSE))
            }
        }
    }

    @Test
    fun `warm-start compose deep link waits on onboarding until completed and clears warm intent extras`() {
        val onboardingStore = prepareStartupState(onboardingCompleted = false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            waitForTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON)
            val warmCompose =
                Intent(context, MainActivity::class.java).apply {
                    putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                    putExtra(ComposeDestination.EXTRA_RECIPIENTS, "+919876543210")
                    putExtra(ComposeDestination.EXTRA_BODY, "Warm draft during onboarding")
                }
            controller.newIntent(warmCompose)
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()

            assertFalse(warmCompose.hasExtra(ComposeDestination.EXTRA_OPEN_COMPOSE))
            assertEquals(0, composeRule.onAllNodesWithTag(ComposeTestTags.RECIPIENTS_INPUT).fetchSemanticsNodes().size)

            runBlocking { onboardingStore.markOnboardingCompleted() }
            waitForTag(ComposeTestTags.RECIPIENTS_INPUT)
            composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).assertTextContains("+919876543210")
            composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT).assertTextContains("Warm draft during onboarding")
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `conversation deep link waits behind AppLockGateOverlay without marking thread read then opens and marks read on unlock`() {
        prepareStartupState(onboardingCompleted = true)
        seedUnreadSms(threadId = 42L, address = "+919876543210", body = "Secret locked alert")
        val auth = enableAndLockWholeApp()
        val coldIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+919876543210")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 42L)
            }

        try {
            ActivityScenario.launch<MainActivity>(coldIntent).use { scenario ->
                waitForTag(AppLockTestTags.GATE_OVERLAY)
                assertEquals(0, composeRule.onAllNodesWithText("+919876543210").fetchSemanticsNodes().size)
                assertEquals(0, smsProvider.readStateForThread(42L))

                auth.unlockAppWithBiometricSuccess()
                waitForText("+919876543210")
                waitUntilMainIdle { smsProvider.readStateForThread(42L) == 1 }
                assertEquals(1, smsProvider.readStateForThread(42L))
                scenario.onActivity { activity ->
                    assertFalse(activity.intent.hasExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION))
                }
            }
        } finally {
            auth.unlockAppWithBiometricSuccess()
            auth.setAppLockEnabled(false)
            runBlocking { auth.flushPendingPersistence() }
        }
    }

    @Test
    fun `returning to an open conversation while locked defers markThreadAsRead until unlock`() {
        prepareStartupState(onboardingCompleted = true)
        seedUnreadSms(threadId = 77L, address = "+919800112233", body = "Initial thread message")
        val auth = vaultAuthSessionManager()
        val openIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+919800112233")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 77L)
            }

        try {
            ActivityScenario.launch<MainActivity>(openIntent).use {
                waitForText("+919800112233")
                waitUntilMainIdle { smsProvider.readStateForThread(77L) == 1 }

                // Lock app while conversation route remains active and seed a new unread message
                auth.setAppLockEnabled(true)
                auth.lockSession()
                waitForTag(AppLockTestTags.GATE_OVERLAY)
                seedUnreadSms(threadId = 77L, address = "+919800112233", body = "Arrived while locked")
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.waitForIdle()
                assertEquals(0, smsProvider.minReadStateForThread(77L))

                // Unlocking active conversation triggers markBoundThreadAsRead
                auth.unlockAppWithBiometricSuccess()
                waitUntilMainIdle { smsProvider.minReadStateForThread(77L) == 1 }
                assertEquals(1, smsProvider.minReadStateForThread(77L))
            }
        } finally {
            auth.unlockAppWithBiometricSuccess()
            auth.setAppLockEnabled(false)
            runBlocking { auth.flushPendingPersistence() }
        }
    }

    @Test
    fun `tapping failed-message notification routes MainActivity directly to recipient conversation`() {
        prepareStartupState(onboardingCompleted = true)
        registerLauncherActivity()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        try {
            val dispatcher = AndroidSmsNotificationDispatcher(context, MessageNotificationPrivacyFilter(db.vaultTrashDao()))
            dispatcher.notifyFailedMessage(
                messageUri = Uri.parse("content://sms/failed/555"),
                recipient = "+919822334455",
                threadId = 55L,
            )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val failedNotif = manager.activeNotifications.single { it.notification.channelId == "failed_messages" }.notification
            val launchIntent = shadowOf(failedNotif.contentIntent).savedIntent

            ActivityScenario.launch<MainActivity>(launchIntent).use {
                waitForText("+919822334455")
                composeRule.onNodeWithText("+919822334455").assertIsDisplayed()
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `cold-start scheduler notification waits behind AppLockGateOverlay then opens Scheduler on unlock`() {
        prepareStartupState(onboardingCompleted = true)
        val auth = enableAndLockWholeApp()
        val coldIntent =
            Intent(context, MainActivity::class.java).apply {
                putExtra(
                    NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                    NotificationActionContract.DESTINATION_SCHEDULER,
                )
            }

        try {
            ActivityScenario.launch<MainActivity>(coldIntent).use { scenario ->
                waitForTag(AppLockTestTags.GATE_OVERLAY)
                scenario.onActivity { activity ->
                    assertTrue(
                        "Locked scheduler destination extra must remain intact before unlock",
                        activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                    )
                }

                auth.unlockAppWithBiometricSuccess()
                waitForText("Scheduled Messages")
                composeRule.onNodeWithText("Scheduled Messages").assertIsDisplayed()

                scenario.onActivity { activity ->
                    assertFalse(
                        "Scheduler destination extra must be cleared after consumption",
                        activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                    )
                }
            }
        } finally {
            auth.unlockAppWithBiometricSuccess()
            auth.setAppLockEnabled(false)
            runBlocking { auth.flushPendingPersistence() }
        }
    }

    @Test
    fun `warm-start reminders notification waits behind AppLockGateOverlay and navigates to Reminders on unlock`() {
        prepareStartupState(onboardingCompleted = true)
        val auth = enableAndLockWholeApp()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()

        try {
            waitForTag(AppLockTestTags.GATE_OVERLAY)

            val warmIntent =
                Intent(context, MainActivity::class.java).apply {
                    putExtra(
                        NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                        NotificationActionContract.DESTINATION_REMINDERS,
                    )
                }
            controller.newIntent(warmIntent)
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()

            // Still locked behind AppLockGateOverlay; destination extra is not prematurely dropped
            composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
            assertTrue(
                "Warm locked destination extra should remain until consumed after unlock",
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )

            // Unlock and verify navigation to Reminders hub section and cleanup of extras
            auth.unlockAppWithBiometricSuccess()
            waitForText("Reminders")
            assertFalse(
                "Warm reminders destination extra must be cleared once consumed",
                controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
            )
        } finally {
            controller.pause().stop().destroy()
            auth.unlockAppWithBiometricSuccess()
            auth.setAppLockEnabled(false)
            runBlocking { auth.flushPendingPersistence() }
        }
    }

    @Test
    fun `cold-start backup settings notification routes to Backup screen and clears extra to prevent replay`() =
        withRobolectricAndroidKeyStore {
            prepareStartupState(onboardingCompleted = true)
            val coldIntent =
                Intent(context, MainActivity::class.java).apply {
                    putExtra(
                        NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                        NotificationActionContract.DESTINATION_BACKUP_SETTINGS,
                    )
                }

            ActivityScenario.launch<MainActivity>(coldIntent).use { scenario ->
                waitForText("Backup & restore")
                composeRule.onNodeWithText("Backup & restore").assertIsDisplayed()

                scenario.onActivity { activity ->
                    assertFalse(
                        "Backup destination extra must be cleared after consumption",
                        activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                    )
                }

                scenario.recreate()
                scenario.onActivity { activity ->
                    assertFalse(
                        "Cleared backup destination extra must stay absent after recreate",
                        activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                    )
                }
            }
        }

    @Test
    fun `cold-start backup settings notification waits on onboarding then opens Backup screen and clears extra`() =
        withRobolectricAndroidKeyStore {
            val onboardingStore = prepareStartupState(onboardingCompleted = false)
            val coldIntent =
                Intent(context, MainActivity::class.java).apply {
                    putExtra(
                        NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                        NotificationActionContract.DESTINATION_BACKUP_SETTINGS,
                    )
                }

            ActivityScenario.launch<MainActivity>(coldIntent).use { scenario ->
                waitForTag(OnboardingTestTags.NOTIFICATIONS_PRIMARY_BUTTON)
                assertEquals(0, composeRule.onAllNodesWithText("Backup & restore").fetchSemanticsNodes().size)
                scenario.onActivity { activity ->
                    assertTrue(
                        "Backup destination extra must remain intact until onboarding completes",
                        activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                    )
                }

                runBlocking { onboardingStore.markOnboardingCompleted() }
                waitForText("Backup & restore")
                composeRule.onNodeWithText("Backup & restore").assertIsDisplayed()

                scenario.onActivity { activity ->
                    assertFalse(
                        "Backup destination extra must be cleared after onboarding completes",
                        activity.intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                    )
                }
            }
        }

    @Test
    fun `warm-start backup settings notification waits behind AppLockGateOverlay then opens Backup screen on unlock`() =
        withRobolectricAndroidKeyStore {
            prepareStartupState(onboardingCompleted = true)
            val auth = enableAndLockWholeApp()
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()

            try {
                waitForTag(AppLockTestTags.GATE_OVERLAY)

                val warmIntent =
                    Intent(context, MainActivity::class.java).apply {
                        putExtra(
                            NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                            NotificationActionContract.DESTINATION_BACKUP_SETTINGS,
                        )
                    }
                controller.newIntent(warmIntent)
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.waitForIdle()

                composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
                assertEquals(0, composeRule.onAllNodesWithText("Backup & restore").fetchSemanticsNodes().size)
                assertTrue(
                    "Warm locked backup destination extra must remain until consumed after unlock",
                    controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                )

                auth.unlockAppWithBiometricSuccess()
                waitForText("Backup & restore")
                composeRule.onNodeWithText("Backup & restore").assertIsDisplayed()
                assertFalse(
                    "Warm backup destination extra must be cleared once consumed",
                    controller.get().intent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
                )
            } finally {
                controller.pause().stop().destroy()
                auth.unlockAppWithBiometricSuccess()
                auth.setAppLockEnabled(false)
                runBlocking { auth.flushPendingPersistence() }
            }
        }

    private fun withRobolectricAndroidKeyStore(block: () -> Unit) {
        val providerName = "AndroidKeyStore"
        val existing = Security.getProvider(providerName)
        if (existing == null) {
            Security.addProvider(InMemoryAndroidKeyStoreProvider())
        }
        try {
            block()
        } finally {
            if (existing == null) {
                Security.removeProvider(providerName)
            }
        }
    }

    private fun vaultAuthSessionManager(): VaultAuthSessionManager =
        EntryPointAccessors
            .fromApplication(context.applicationContext, NotificationActionEntryPoint::class.java)
            .vaultAuthSessionManager()

    private fun prepareStartupState(onboardingCompleted: Boolean): OnboardingStateStore {
        val onboardingStore = (context.applicationContext as PrivateSmsApplication).onboardingStateStoreProvider.get()
        val auth = vaultAuthSessionManager()
        runBlocking {
            if (onboardingCompleted) {
                onboardingStore.markOnboardingCompleted()
            } else {
                val hydratedState = onboardingStore.completionState.first { it != OnboardingCompletionState.Loading }
                assertEquals(OnboardingCompletionState.Incomplete, hydratedState)
            }
            auth.awaitHydration()
        }
        return onboardingStore
    }

    private fun enableAndLockWholeApp(): VaultAuthSessionManager =
        vaultAuthSessionManager().apply {
            setAppLockEnabled(true)
            lockSession()
        }

    private fun seedUnreadSms(
        threadId: Long,
        address: String,
        body: String,
    ) {
        context.contentResolver.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, threadId)
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, System.currentTimeMillis())
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                put(Telephony.Sms.SUBSCRIPTION_ID, 1)
            },
        )
    }

    private fun registerLauncherActivity() {
        val pm = shadowOf(context.packageManager)
        val info =
            ActivityInfo().apply {
                packageName = context.packageName
                name = MainActivity::class.java.name
                exported = true
            }
        pm.addOrUpdateActivity(info)
        pm.addIntentFilterForActivity(
            android.content.ComponentName(context.packageName, MainActivity::class.java.name),
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
    }

    private fun waitForTag(tag: String) {
        waitUntilMainIdle {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun waitForText(text: String) {
        waitUntilMainIdle {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun waitUntilMainIdle(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = DEFAULT_WAIT_TIMEOUT_MILLIS) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private companion object {
        const val DEFAULT_WAIT_TIMEOUT_MILLIS = 30_000L
    }
}

class DeepLinkFakeSmsProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val type: Int,
        var read: Int,
        val subId: Int,
    )

    private val rows = mutableListOf<Row>()
    private var nextId = 1L

    fun readStateForThread(threadId: Long): Int = rows.last { it.threadId == threadId }.read

    fun minReadStateForThread(threadId: Long): Int = rows.filter { it.threadId == threadId }.minOf { it.read }

    override fun onCreate(): Boolean = true

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val id = nextId++
        val row =
            Row(
                id = id,
                threadId = values?.getAsLong(Telephony.Sms.THREAD_ID) ?: id,
                address = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                date = values?.getAsLong(Telephony.Sms.DATE) ?: System.currentTimeMillis(),
                type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = values?.getAsInteger(Telephony.Sms.READ) ?: 0,
                subId = values?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: 1,
            )
        rows.add(row)
        context?.contentResolver?.notifyChange(Telephony.Sms.CONTENT_URI, null)
        return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            projection?.toList()?.takeIf { it.isNotEmpty() }
                ?: listOf(
                    BaseColumns._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.READ,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
        val cursor = MatrixCursor(cols.toTypedArray())
        val threadFilter =
            if (selection?.contains(Telephony.Sms.THREAD_ID) == true) {
                selectionArgs?.firstOrNull()?.toLongOrNull()
            } else {
                null
            }
        val filtered =
            if (threadFilter != null) {
                rows.filter { it.threadId == threadFilter }
            } else {
                rows.toList()
            }
        for (row in filtered) {
            cursor.addRow(
                cols.map { col ->
                    when (col) {
                        BaseColumns._ID -> row.id
                        Telephony.Sms.THREAD_ID -> row.threadId
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.BODY -> row.body
                        Telephony.Sms.DATE -> row.date
                        Telephony.Sms.TYPE -> row.type
                        Telephony.Sms.READ -> row.read
                        Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                        else -> null
                    }
                },
            )
        }
        return cursor
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val newRead = values?.getAsInteger(Telephony.Sms.READ) ?: return 0
        val targetThreadId =
            if (selection?.contains(Telephony.Sms.THREAD_ID) == true) {
                selectionArgs?.firstOrNull()?.toLongOrNull()
            } else {
                null
            }
        var updated = 0
        for (row in rows) {
            if (targetThreadId == null || row.threadId == targetThreadId) {
                if (row.read != newRead) {
                    row.read = newRead
                    updated += 1
                }
            }
        }
        if (updated > 0) {
            context?.contentResolver?.notifyChange(Telephony.Sms.CONTENT_URI, null)
        }
        return updated
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
}

private class InMemoryAndroidKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "In-memory Robolectric KeyStore") {
    init {
        put("KeyStore.AndroidKeyStore", InMemoryAndroidKeyStoreSpi::class.java.name)
    }
}

class InMemoryAndroidKeyStoreSpi : KeyStoreSpi() {
    override fun engineGetKey(
        alias: String,
        password: CharArray?,
    ): Key =
        keys.computeIfAbsent(alias) {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }

    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null

    override fun engineGetCertificate(alias: String?): Certificate? = null

    override fun engineGetCreationDate(alias: String?): Date = Date(0L)

    override fun engineSetKeyEntry(
        alias: String,
        key: Key,
        password: CharArray?,
        chain: Array<out Certificate>?,
    ) {
        if (key is SecretKey) {
            keys[alias] = key
        }
    }

    override fun engineSetKeyEntry(
        alias: String?,
        key: ByteArray?,
        chain: Array<out Certificate>?,
    ) = Unit

    override fun engineSetCertificateEntry(
        alias: String?,
        cert: Certificate?,
    ) = Unit

    override fun engineDeleteEntry(alias: String?) {
        if (alias != null) {
            keys.remove(alias)
        }
    }

    override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)

    override fun engineContainsAlias(alias: String?): Boolean = alias != null && keys.containsKey(alias)

    override fun engineSize(): Int = keys.size

    override fun engineIsKeyEntry(alias: String?): Boolean = engineContainsAlias(alias)

    override fun engineIsCertificateEntry(alias: String?): Boolean = false

    override fun engineGetCertificateAlias(cert: Certificate?): String? = null

    override fun engineStore(
        stream: OutputStream?,
        password: CharArray?,
    ) = Unit

    override fun engineLoad(
        stream: InputStream?,
        password: CharArray?,
    ) = Unit

    private companion object {
        val keys = java.util.concurrent.ConcurrentHashMap<String, SecretKey>()
    }
}
