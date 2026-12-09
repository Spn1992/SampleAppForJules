package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class LivePipelineAcceptanceTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var smsProvider: LiveFakeSmsProvider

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
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(1)

        smsProvider = Robolectric.setupContentProvider(LiveFakeSmsProvider::class.java, "sms")
        Robolectric.setupContentProvider(ComposeAndInboxAcceptanceTest.AppFakeMmsProvider::class.java, "mms")
    }

    @Test
    fun `empty inbox has zero Nov 2026 fixture data in Finance and Reminders`() {
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("All Messages").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            // Navigate to Finance tab and verify zero Nov 2026 fixtures
            composeRule.onNodeWithTag("nav_tab_FINANCE").performClick()
            composeRule.waitForIdle()
            assertTrue(
                "Production Finance Passbook must not display hardcoded Nov 2026 fixtures",
                composeRule.onAllNodesWithText("Nov 2026", substring = true)
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )
            assertTrue(
                composeRule.onAllNodesWithText("Annual Gym Plan", substring = true)
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )

            // Navigate to Reminders tab and verify empty state
            composeRule.onNodeWithTag("nav_tab_REMINDERS").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("No upcoming reminders").assertIsDisplayed()
        }
    }

    @Test
    fun `live Telephony messages populate Recent OTPs with sensitive copy, smart tags, phishing link dialog, Reminders, and FTS search`() {
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }
        val nowMs = System.currentTimeMillis()

        // 1. Recent OTP (last 10 min)
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.THREAD_ID, 201L)
            put(Telephony.Sms.ADDRESS, "AX-HDFCBK-S")
            put(Telephony.Sms.BODY, "482910 is your OTP for HDFC Bank NetBanking login. Valid for 10 mins.")
            put(Telephony.Sms.DATE, nowMs - 60_000L)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SUBSCRIPTION_ID, 1)
        })

        // 2. UPI Debit -> Passbook tag + FTS RRN
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.THREAD_ID, 202L)
            put(Telephony.Sms.ADDRESS, "VM-HDFCBK-T")
            put(Telephony.Sms.BODY, "Rs. 1,450.00 debited from A/c XX4821 via UPI to Metro Mart. RRN 412345678901. Avl Bal Rs. 48,910.00.")
            put(Telephony.Sms.DATE, nowMs - 180_000L)
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SUBSCRIPTION_ID, 1)
        })

        // 3. Train PNR -> Reminder tag
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.THREAD_ID, 203L)
            put(Telephony.Sms.ADDRESS, "AD-IRCTCI-S")
            put(Telephony.Sms.BODY, "PNR: 4829104829 Train 12951 Mumbai Rajdhani DOJ 20-12-2026 Coach B2 Seat 34 Confirmed.")
            put(Telephony.Sms.DATE, nowMs - 300_000L)
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SUBSCRIPTION_ID, 1)
        })

        // 4. Utility Bill -> Bill tag
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.THREAD_ID, 204L)
            put(Telephony.Sms.ADDRESS, "AD-BESCOM-S")
            put(Telephony.Sms.BODY, "BESCOM Electricity Bill of Rs. 2,340.00 is due by 18 Dec 2026.")
            put(Telephony.Sms.DATE, nowMs - 420_000L)
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SUBSCRIPTION_ID, 1)
        })

        // 5. Phishing SMS from personal number with shortened link (recent so visible above fold)
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.THREAD_ID, 205L)
            put(Telephony.Sms.ADDRESS, "+919820144120")
            put(Telephony.Sms.BODY, "Dear SBI customer, your YONO KYC expired. Account will be blocked today. Update immediately: http://bit.ly/sbi-kyc-now")
            put(Telephony.Sms.DATE, nowMs - 240_000L)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SUBSCRIPTION_ID, 1)
        })

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            composeRule.waitUntil(timeoutMillis = 8_000L) {
                composeRule.onAllNodesWithTag(InboxTestTags.RECENT_OTPS_SECTION)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.waitForIdle()

            // Verify Recent OTP strip rendered and did NOT auto-copy to clipboard
            composeRule.onNodeWithText("Recent OTPs").assertIsDisplayed()
            composeRule.onNodeWithText("482 910").assertIsDisplayed()
            assertNull("OTP must NEVER be auto-copied before explicit tap", clipboard.primaryClip)

            // Verify smart tags & inline phishing banner in Inbox
            composeRule.onNodeWithText("Passbook").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST)
                .performScrollToNode(hasTestTag(InboxTestTags.threadRow("thread:205")))
            composeRule.onNodeWithTag(InboxTestTags.inboxPhishingWhyButton("thread:205")).assertIsDisplayed()
            saveScreenshot(scenario, "/tmp/live_inbox_with_otps_and_phishing.png")

            composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST)
                .performScrollToNode(hasTestTag(InboxTestTags.threadRow("thread:203")))
            composeRule.onNodeWithText("Reminder").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST)
                .performScrollToNode(hasTestTag(InboxTestTags.threadRow("thread:204")))
            composeRule.onNodeWithText("Bill").assertIsDisplayed()

            // Explicit tap on Copy -> sets sensitive clipboard flag (API 33+)
            composeRule.onNodeWithTag(InboxTestTags.otpCopyButton("sms_1")).performClick()
            composeRule.waitUntil(timeoutMillis = 3_000L) { clipboard.primaryClip != null }
            val clip = clipboard.primaryClip!!
            assertEquals("482910", clip.getItemAt(0).text.toString())
            assertTrue(
                "Copied OTP must set ClipDescription.EXTRA_IS_SENSITIVE",
                clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
            )

            // Open live phishing thread -> NOT hardcoded AX-HDFCBK-S!
            composeRule.onNodeWithTag(InboxTestTags.THREADS_LIST)
                .performScrollToNode(hasTestTag(InboxTestTags.threadRow("thread:205")))
            composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:205")).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("phishing_warning_banner").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("phishing_warning_banner").assertIsDisplayed()
            composeRule.onNodeWithTag("gated_link_sms_5").assertIsDisplayed()

            // Tap gated link -> opens Link Confirmation Dialog
            composeRule.onNodeWithTag("gated_link_sms_5").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("link_confirmation_dialog").assertIsDisplayed()
            saveScreenshot(scenario, "/tmp/live_conversation_phishing_link_dialog.png")
            composeRule.onNodeWithTag("link_confirmation_cancel_button").performClick()
            composeRule.waitForIdle()

            // Navigate back to Inbox
            composeRule.onNodeWithText("Back", useUnmergedTree = true)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("nav_tab_REMINDERS").fetchSemanticsNodes().isNotEmpty()
            }

            // Verify live Reminders tab shows Train PNR & BESCOM Bill
            composeRule.onNodeWithTag("nav_tab_REMINDERS").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("PNR 4829104829", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onNodeWithText("PNR 4829104829", substring = true).assertIsDisplayed()

            // Verify SQLCipher FTS Search tab finds RRN
            composeRule.onNodeWithTag("nav_tab_SEARCH").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.OFFLINE_SEARCH_INPUT).performTextInput("412345678901")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Metro Mart", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onNodeWithText("Metro Mart", substring = true).assertIsDisplayed()
            assertFalse(
                "Search for Metro Mart RRN should not return unrelated IRCTC SMS",
                composeRule.onAllNodesWithText("Rajdhani", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty(),
            )
        }
    }

    private fun saveScreenshot(scenario: ActivityScenario<out ComponentActivity>, outputPath: String) {
        val outFile = File(outputPath)
        scenario.onActivity { activity ->
            val decorView = activity.window.decorView
            val width = decorView.width.coerceAtLeast(1)
            val height = decorView.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            decorView.draw(canvas)
            FileOutputStream(outFile).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bitmap.recycle()
        }
        assertNotNull(outFile)
        assertTrue("Expected screenshot file at $outputPath", outFile.exists() && outFile.length() > 1024L)
    }

    class LiveFakeSmsProvider : ContentProvider() {
        private var nextId = 1L
        val rows = LinkedHashMap<Long, ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextId++
            val copy = ContentValues(values ?: ContentValues()).apply {
                put(BaseColumns._ID, id)
            }
            rows[id] = copy
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(
                BaseColumns._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.READ,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
            val cursor = MatrixCursor(cols)
            for (row in rows.values) {
                cursor.addRow(cols.map { row.get(it) }.toTypedArray())
            }
            return cursor
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            return if (rows.remove(id) != null) 1 else 0
        }

        override fun getType(uri: Uri): String? = null
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
