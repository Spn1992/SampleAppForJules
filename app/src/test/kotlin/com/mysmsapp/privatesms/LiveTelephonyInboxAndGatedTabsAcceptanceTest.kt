package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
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
import android.provider.Telephony
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.reminders.RemindersTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class LiveTelephonyInboxAndGatedTabsAcceptanceTest {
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
        Robolectric.setupContentProvider(LiveFakeMmsProvider::class.java, "mms")
    }

    @Test
    fun `production src main contains zero SamplePassbookCorpus references and PassbookViewModel never defaults to Nov 2026`() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")

        val mainDirs =
            listOf("app", "domain", "core", "intelligence", "feature")
                .map { File(repoRoot, it) }
                .filter { it.exists() }
                .flatMap { top ->
                    top
                        .walkTopDown()
                        .onEnter { it.name != "build" }
                        .filter { it.isDirectory && it.invariantSeparatorsPath.endsWith("/src/main") }
                        .toList()
                }

        val violations = mutableListOf<String>()
        for (dir in mainDirs) {
            dir
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val text = file.readText()
                    if ("SamplePassbookCorpus" in text) {
                        violations += file.relativeTo(repoRoot).path
                    }
                }
        }
        assertTrue(
            "SamplePassbookCorpus must not exist or be referenced in src/main: $violations",
            violations.isEmpty(),
        )

        val defaultVm = PassbookViewModel()
        val state = defaultVm.uiState.value
        assertTrue("Default PassbookViewModel must start with zero fake messages", state.messages.isEmpty())
        assertTrue("Default PassbookViewModel must start with zero fake transactions", state.summary.allTransactions.isEmpty())
        assertNotEquals("Nov 2026", state.summary.monthLabel)
    }

    @Test
    fun `MainActivity wires live Telephony SMS into Messages, Conversation, Finance, Reminders, and Search via SQLCipher`() {
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }

        val nowMs = System.currentTimeMillis()
        // 1. Live HDFC Bank UPI debit
        insertSms(
            threadId = 201L,
            sender = "AX-HDFCBK-S",
            body = "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
            timestampMs = nowMs - 60_000L,
            read = 0,
        )
        // 2. Live 24h RBI AutoPay pre-debit notice
        insertSms(
            threadId = 202L,
            sender = "AD-SBIINB-T",
            body =
                "Pre-debit notification: INR 649.00 will be debited on 14 Dec 2026 " +
                    "from SBI Bank A/c XX9012 towards Netflix AutoPay. Mandate Ref: UMN8822@oksbi.",
            timestampMs = nowMs - 180_000L,
            read = 0,
        )
        // 3. Live TRAI -P promotional phishing SMS
        insertSms(
            threadId = 203L,
            sender = "JD-FAKEBK-P",
            body = "URGENT: Your bank KYC expired! Your account will be blocked unless you verify at bit.ly/kyc-verify-now.",
            timestampMs = nowMs - 360_000L,
            read = 1,
        )
        // 4. Live standard promo SMS
        insertSms(
            threadId = 204L,
            sender = "JD-ZOMATO-P",
            body = "Flat 40% off on dinner orders tonight. T&C apply.",
            timestampMs = nowMs - 720_000L,
            read = 1,
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            composeRule.waitUntil(timeoutMillis = 8_000L) {
                composeRule.onAllNodesWithText("AX-HDFCBK-S").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            // Messages tab shows live threads and honest gated capability notice
            composeRule.onNodeWithText("AX-HDFCBK-S").assertIsDisplayed()
            composeRule.onNodeWithText("AD-SBIINB-T").assertIsDisplayed()
            composeRule.onNodeWithText("AutoPay").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.CAPABILITY_INFO_CARD).assertIsDisplayed()
            saveScreenshot(scenario, "/tmp/live_inbox_with_gated_notice.png")

            // Tapping -P phishing thread opens live SQLCipher conversation with phishing warning
            composeRule.onNodeWithText("JD-FAKEBK-P").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("JD-FAKEBK-P").fetchSemanticsNodes().isNotEmpty() &&
                    composeRule
                        .onAllNodesWithText("URGENT: Your bank KYC expired!", substring = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule
                .onNodeWithText(
                    "Suspicious bank or OTP text on Promotional (-P) sender",
                    substring = true,
                ).assertIsDisplayed()
            saveScreenshot(scenario, "/tmp/live_conversation_phishing_and_rules.png")

            // Return to Inbox
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("nav_tab_FINANCE").fetchSemanticsNodes().isNotEmpty()
            }

            // Finance tab shows live Passbook computed from live Telephony SMS (never Nov 2026)
            composeRule.onNodeWithTag("nav_tab_FINANCE").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Passbook").fetchSemanticsNodes().isNotEmpty() &&
                    composeRule.onAllNodesWithText("₹1,450").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("₹1,450").assertIsDisplayed()
            assertTrue(
                "Live Passbook must never display hardcoded Nov 2026",
                composeRule.onAllNodesWithText("Nov 2026", substring = true).fetchSemanticsNodes().isEmpty(),
            )
            saveScreenshot(scenario, "/tmp/live_finance_passbook.png")

            // Reminders tab shows live UPCOMING_MANDATE Netflix AutoPay reminder + scope notice
            composeRule.onNodeWithTag("nav_tab_REMINDERS").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("RBI AutoPay Notices (1)").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("₹649").assertIsDisplayed()
            composeRule.onNodeWithTag(RemindersTestTags.CAPABILITY_NOTICE).assertIsDisplayed()
            saveScreenshot(scenario, "/tmp/live_reminders_autopay.png")

            // Search tab queries SQLCipher directly
            composeRule.onNodeWithTag("nav_tab_SEARCH").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule
                    .onAllNodesWithText("Offline Search (RRN, UMN, Merchant, Sender)")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule
                .onNodeWithText("Offline Search (RRN, UMN, Merchant, Sender)")
                .performTextInput("Swiggy")
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("AX-HDFCBK-S").fetchSemanticsNodes().isNotEmpty() &&
                    composeRule.onAllNodesWithText("JD-ZOMATO-P").fetchSemanticsNodes().isEmpty()
            }
            assertFalse(
                composeRule.onAllNodesWithText("AX-HDFCBK-S").fetchSemanticsNodes().isEmpty(),
            )
        }
    }

    @Test
    fun `Reminders tab shows honest empty state when no AutoPay notices exist`() {
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }
        val nowMs = System.currentTimeMillis()
        insertSms(
            threadId = 301L,
            sender = "+919876543210",
            body = "See you at 6 PM near Indiranagar metro.",
            timestampMs = nowMs - 30_000L,
            read = 1,
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            composeRule.waitUntil(timeoutMillis = 8_000L) {
                composeRule.onAllNodesWithTag("nav_tab_REMINDERS").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("nav_tab_REMINDERS").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag(RemindersTestTags.EMPTY_STATE).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("No RBI AutoPay notices yet", substring = true).assertIsDisplayed()
            saveScreenshot(scenario, "/tmp/live_reminders_empty_state.png")
        }
    }

    private fun insertSms(
        threadId: Long,
        sender: String,
        body: String,
        timestampMs: Long,
        read: Int,
    ) {
        context.contentResolver.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, threadId)
                put(Telephony.Sms.ADDRESS, sender)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, timestampMs)
                put(Telephony.Sms.READ, read)
                put(Telephony.Sms.SUBSCRIPTION_ID, 1)
            },
        )
    }

    private fun saveScreenshot(
        scenario: ActivityScenario<MainActivity>,
        path: String,
    ) {
        val outputFile = File(path)
        scenario.onActivity { activity ->
            val rootView = activity.window.decorView.rootView
            val width = rootView.width.coerceAtLeast(1)
            val height = rootView.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            rootView.draw(canvas)
            FileOutputStream(outputFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }
}

class LiveFakeSmsProvider : ContentProvider() {
    private val rows = mutableListOf<ContentValues>()
    private var nextId = 1L

    override fun onCreate(): Boolean = true

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        val copy = ContentValues(values ?: ContentValues())
        val id = nextId++
        copy.put(Telephony.Sms._ID, id)
        rows += copy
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
            projection ?: arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        for (row in rows.sortedByDescending { it.getAsLong(Telephony.Sms.DATE) ?: 0L }) {
            val rowValues: Array<Any?> =
                Array(cols.size) { index ->
                    when (cols[index]) {
                        Telephony.Sms._ID -> row.getAsLong(Telephony.Sms._ID) ?: 0L
                        Telephony.Sms.THREAD_ID -> row.getAsLong(Telephony.Sms.THREAD_ID) ?: 0L
                        Telephony.Sms.ADDRESS -> row.getAsString(Telephony.Sms.ADDRESS).orEmpty()
                        Telephony.Sms.BODY -> row.getAsString(Telephony.Sms.BODY).orEmpty()
                        Telephony.Sms.DATE -> row.getAsLong(Telephony.Sms.DATE) ?: 0L
                        Telephony.Sms.DATE_SENT ->
                            row.getAsLong(Telephony.Sms.DATE_SENT)
                                ?: row.getAsLong(Telephony.Sms.DATE) ?: 0L
                        Telephony.Sms.READ -> row.getAsInteger(Telephony.Sms.READ) ?: 1
                        Telephony.Sms.TYPE ->
                            row.getAsInteger(Telephony.Sms.TYPE)
                                ?: Telephony.Sms.MESSAGE_TYPE_INBOX
                        Telephony.Sms.SUBSCRIPTION_ID -> row.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: 1
                        else -> null
                    }
                }
            cursor.addRow(rowValues)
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

class LiveFakeMmsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(projection ?: arrayOf("_id"))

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
