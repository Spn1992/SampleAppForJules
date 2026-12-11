package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability
import kotlinx.coroutines.runBlocking
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class NotificationDeepLinkNavigationTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        SmsPersistenceCapability.isEnabledOverride = true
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
    }

    @After
    fun tearDown() {
        SmsPersistenceCapability.isEnabledOverride = null
    }

    @Test
    fun `merged manifest registers NotificationActionReceiver as non-exported for Reply, Mark as read, and Copy OTP`() {
        val pm = context.packageManager
        val actions = listOf(
            NotificationActionContract.ACTION_REPLY,
            NotificationActionContract.ACTION_MARK_AS_READ,
            NotificationActionContract.ACTION_COPY_OTP,
        )
        for (action in actions) {
            val receivers = pm.queryBroadcastReceivers(
                Intent(action).setPackage(context.packageName),
                0,
            )
            val match = receivers.firstOrNull {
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
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }

        val coldIntent = Intent(context, MainActivity::class.java).apply {
            putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+919876543210")
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 42L)
        }

        ActivityScenario.launch<MainActivity>(coldIntent).use { scenario ->
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithText("+919876543210").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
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
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithText("Messages").fetchSemanticsNodes().isNotEmpty()
            }

            val warmIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+919988776655")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 99L)
            }

            controller.newIntent(warmIntent)

            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithText("+919988776655").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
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
}
