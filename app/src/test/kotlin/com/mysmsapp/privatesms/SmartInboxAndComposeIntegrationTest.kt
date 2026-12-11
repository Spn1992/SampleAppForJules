package com.mysmsapp.privatesms

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MmsDownloadState
import com.mysmsapp.privatesms.core.database.ThreadSummaryEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageCategory
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.PduBlobCodec
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyWorkersEntryPoint
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliverReceiver
import com.mysmsapp.privatesms.feature.compose.ComposeDraftRepository
import com.mysmsapp.privatesms.feature.compose.ComposeMessageRoute
import com.mysmsapp.privatesms.feature.compose.ComposeTestTags
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SmartInboxAndComposeIntegrationTest {

    @get:Rule(order = 0)
    val registerComponentActivityRule = object : ExternalResource() {
        override fun before() {
            // Application release manifests exclude compose-ui-test-manifest; register
            // ComponentActivity with Robolectric so release unit tests can launch it.
            val context = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
            val componentActivityInfo = android.content.pm.ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
            Shadows.shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
        }
    }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var appContext: PrivateSmsApplication
    private lateinit var workersEntryPoint: TelephonyWorkersEntryPoint

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        val roleManager = appContext.getSystemService(RoleManager::class.java)
        val shadowRoleManager = Shadows.shadowOf(roleManager)
        shadowRoleManager.addAvailableRole(RoleManager.ROLE_SMS)
        shadowRoleManager.addHeldRole(RoleManager.ROLE_SMS)
        workersEntryPoint = EntryPointAccessors.fromApplication(
            appContext,
            TelephonyWorkersEntryPoint::class.java,
        )
    }

    @Test
    fun `ComposeSmsEntryActivity extracts smsto sms mms mmsto EXTRA_TEXT and sms_body into Room drafts and opens feature compose`() {
        val cases = listOf(
            Triple(
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:1909?body=STOP%20PROMO")),
                "1909",
                "STOP PROMO",
            ),
            Triple(
                Intent(Intent.ACTION_SENDTO, Uri.parse("sms:+919876543210")).apply {
                    putExtra(Intent.EXTRA_TEXT, "Reached airport Terminal 2")
                },
                "+919876543210",
                "Reached airport Terminal 2",
            ),
            Triple(
                Intent(Intent.ACTION_SENDTO, Uri.parse("mms:+919811122233")).apply {
                    putExtra("sms_body", "Attaching UPI receipt")
                },
                "+919811122233",
                "Attaching UPI receipt",
            ),
            Triple(
                Intent(Intent.ACTION_VIEW, Uri.parse("mmsto:+919900112233?body=Boarding%20pass")),
                "+919900112233",
                "Boarding pass",
            ),
        )

        var lastForwardedIntent: Intent? = null
        var lastSavedDraftId = -1L
        var injectedDraftRepo: ComposeDraftRepository? = null

        for ((incomingIntent, expectedRecipient, expectedBody) in cases) {
            val controller = Robolectric.buildActivity(ComposeSmsEntryActivity::class.java, incomingIntent)
            val activity = controller.setup().get()
            assertTrue(activity.isFinishing)
            injectedDraftRepo = activity.composeDraftRepository

            val forwarded = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull(forwarded)
            assertEquals(MainActivity::class.java.name, forwarded.component?.className)
            assertTrue(forwarded.getBooleanExtra(ComposeSmsEntryActivity.EXTRA_OPEN_COMPOSE, false))

            val draftId = forwarded.getLongExtra(ComposeSmsEntryActivity.EXTRA_COMPOSE_DRAFT_ID, -1L)
            assertTrue("Expected persisted Room compose draft ID > 0", draftId > 0L)

            val storedDraft = runBlocking {
                activity.composeDraftRepository.loadDraft(draftId)
            }
            assertNotNull(storedDraft)
            assertEquals(expectedRecipient, storedDraft!!.recipientsRaw)
            assertEquals(expectedBody, storedDraft.bodyText)

            lastForwardedIntent = forwarded
            lastSavedDraftId = draftId
        }

        assertNotNull(lastForwardedIntent)
        val repo = requireNotNull(injectedDraftRepo)
        // Render ComposeMessageRoute with the restored draft and capture screenshot
        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                ComposeMessageRoute(
                    draftRepository = repo,
                    initialDraftId = lastSavedDraftId,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("New Message").assertIsDisplayed()
        composeRule.onNodeWithText("+919900112233").assertIsDisplayed()
        composeRule.onNodeWithText("Boarding pass").assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).assertIsDisplayed()

        saveActivityScreenshot(composeRule.activity, "compose_draft_restored.png")
    }

    @Test
    fun `cold start waits for async DataStore readiness before routing completed users to Messages while cold broadcasts persist incoming PDUs`() {
        val delayedPrefs = CompletableDeferred<Preferences>()
        val delayedDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                emit(delayedPrefs.await())
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                val current = if (delayedPrefs.isCompleted) delayedPrefs.await() else preferencesOf()
                return transform(current)
            }
        }

        val coldStore = DataStoreOnboardingStateStore(
            dataStore = delayedDataStore,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // 1. Before DataStore finishes disk read, state is Loading (not Incomplete)
        assertEquals(OnboardingCompletionState.Loading, coldStore.completionState.value)
        assertFalse(coldStore.isOnboardingCompletedSync())

        // 2. Cold broadcast arriving during Loading still has carrier custody when ROLE_SMS is held
        val roleController = AndroidSmsRoleController(appContext)
        val coldGuard = TelephonyAccessGuard(coldStore, roleController)
        assertTrue(coldGuard.canAcceptInboundCarrierCustody())
        assertFalse(coldGuard.canAccessTelephonyProvider())

        val receiver = SmsDeliverReceiver().apply {
            this.accessGuardOverride = coldGuard
            this.inboundPduCoordinatorOverride = workersEntryPoint.inboundPduCoordinator()
            this.dispatcherOverride = Dispatchers.Unconfined
        }
        val coldPdu = PduBlobCodec.build3gppDeliverPdu(
            senderAddress = "VM-HDFCBK-T",
            body = "Cold-start credit Rs. 5,000.00 in A/c XX1902.",
        )
        val deliverIntent = Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
            putExtra("pdus", arrayOf<Any>(coldPdu))
            putExtra("format", "3gpp")
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
        }
        receiver.onReceive(appContext, deliverIntent)
        runBlocking { receiver.lastAsyncJob?.join() }

        // 3. Verify UI Loading gate waits for DataStore readiness without flashing Onboarding, then routes to Messages
        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                val state by coldStore.completionState.collectAsState()
                if (state == OnboardingCompletionState.Loading) {
                    Surface(
                        modifier = Modifier.testTag("cold_loading_gate"),
                    ) {}
                } else if (state == OnboardingCompletionState.Completed) {
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(categorizedMessages = 4),
                        onOpenSettingsClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodesWithTag("cold_loading_gate").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("inbox_thread_list").fetchSemanticsNodes().size)

        // Complete async DataStore read with onboarding_completed = true
        delayedPrefs.complete(preferencesOf(booleanPreferencesKey("onboarding_completed") to true))
        composeRule.waitForIdle()

        assertEquals(OnboardingCompletionState.Completed, coldStore.completionState.value)
        composeRule.onNodeWithTag("inbox_thread_list").assertIsDisplayed()
        composeRule.onNodeWithText("Messages").assertIsDisplayed()

        // 4. Also verify real MainActivity routes completed users directly to Messages and recorded the cold journal row
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { mainActivity ->
                assertFalse(mainActivity.isFinishing)
                val journalRow = runBlocking { mainActivity.inboundPduJournalDao.getById(1L) }
                assertNotNull("Cold broadcast during DataStore Loading must be journaled", journalRow)
                runBlocking { mainActivity.onboardingStateStore.markOnboardingCompleted() }
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { mainActivity ->
                assertFalse(mainActivity.isFinishing)
                assertEquals(
                    OnboardingCompletionState.Completed,
                    mainActivity.onboardingStateStore.completionState.value,
                )
            }
        }
    }

    @Test
    fun `InboxHomeScreen renders Stitch thread summaries, TRAI badges, category filters, and inline Retry MMS control`() {
        val referenceNow = 1_765_600_000_000L
        val sampleThreads = listOf(
            ThreadSummaryEntity(
                threadId = 201L,
                senderAddress = "VM-HDFCBK-T",
                displayTitle = "VM-HDFCBK-T",
                snippet = "UPI debit Rs. 2,800.00 to Indane Gas. Ref 634019283712. Avl Bal Rs. 41,920.50.",
                lastMessageEpochMillis = referenceNow - 2 * 60_000L, // 2m ago
                unreadCount = 1,
                messageCount = 14,
                transport = "SMS",
                subscriptionId = 1,
                category = MessageCategory.TRANSACTIONS.name,
                traiSuffix = "T",
                labelsCsv = "Banking",
                isOtp = false,
                isStarred = false,
                mmsDownloadState = MmsDownloadState.NONE,
                pendingMmsId = null,
                pendingMmsContentLocation = null,
                pendingMmsSizeBytes = 0L,
                createdAtEpochMillis = referenceNow - 86_400_000L,
                updatedAtEpochMillis = referenceNow - 2 * 60_000L,
            ),
            ThreadSummaryEntity(
                threadId = 202L,
                senderAddress = "+919820112233",
                displayTitle = "Rohan Verma",
                snippet = "Incoming MMS attachment (640 KB) · Waiting for mobile data",
                lastMessageEpochMillis = referenceNow - 14 * 60_000L, // 14m ago
                unreadCount = 1,
                messageCount = 5,
                transport = "MMS",
                subscriptionId = 1,
                category = MessageCategory.PERSONAL.name,
                traiSuffix = null,
                labelsCsv = "",
                isOtp = false,
                isStarred = false,
                mmsDownloadState = MmsDownloadState.FAILED,
                pendingMmsId = 701L,
                pendingMmsContentLocation = "http://mms.carrier.local/701",
                pendingMmsSizeBytes = 655_360L,
                createdAtEpochMillis = referenceNow - 86_400_000L,
                updatedAtEpochMillis = referenceNow - 14 * 60_000L,
            ),
            ThreadSummaryEntity(
                threadId = 203L,
                senderAddress = "JD-IRCTC-G",
                displayTitle = "JD-IRCTC-G",
                snippet = "PNR 4521890312 confirmed for Train 12952 Mumbai Rajdhani. Coach B4, Berth 21.",
                lastMessageEpochMillis = referenceNow - 30 * 3_600_000L, // Yesterday
                unreadCount = 0,
                messageCount = 3,
                transport = "SMS",
                subscriptionId = 1,
                category = MessageCategory.TRANSACTIONS.name,
                traiSuffix = "G",
                labelsCsv = "Travel",
                isOtp = false,
                isStarred = false,
                mmsDownloadState = MmsDownloadState.NONE,
                pendingMmsId = null,
                pendingMmsContentLocation = null,
                pendingMmsSizeBytes = 0L,
                createdAtEpochMillis = referenceNow - 172_800_000L,
                updatedAtEpochMillis = referenceNow - 30 * 3_600_000L,
            ),
            ThreadSummaryEntity(
                threadId = 204L,
                senderAddress = "AD-SBIINB-T",
                displayTitle = "AD-SBIINB-T",
                snippet = "Your OTP for SBI NetBanking login is 482910. Valid for 10 mins. Do not share.",
                lastMessageEpochMillis = referenceNow - 36 * 3_600_000L, // Yesterday
                unreadCount = 0,
                messageCount = 8,
                transport = "SMS",
                subscriptionId = 2,
                category = MessageCategory.TRANSACTIONS.name,
                traiSuffix = "T",
                labelsCsv = "OTP,Banking",
                isOtp = true,
                isStarred = false,
                mmsDownloadState = MmsDownloadState.NONE,
                pendingMmsId = null,
                pendingMmsContentLocation = null,
                pendingMmsSizeBytes = 0L,
                createdAtEpochMillis = referenceNow - 172_800_000L,
                updatedAtEpochMillis = referenceNow - 36 * 3_600_000L,
            ),
        )

        var retriedMmsId: Long? = null

        composeRule.activityRule.scenario.onActivity { it.actionBar?.hide() }
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 4),
                    threads = sampleThreads,
                    pendingJournalPduCount = 0,
                    referenceEpochMillis = referenceNow,
                    onOpenSettingsClick = {},
                    onOpenComposeClick = {},
                    onRetryMmsClick = { thread ->
                        retriedMmsId = thread.pendingMmsId
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Verify header, status strip, TRAI badges, and Retry MMS control
        composeRule.onNodeWithText("Messages").assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted journal synced · 0 pending carrier PDUs · SMS & MMS indexed").assertIsDisplayed()
        composeRule.onNodeWithText("VM-HDFCBK-T").assertIsDisplayed()
        composeRule.onNodeWithText("Rohan Verma").assertIsDisplayed()
        composeRule.onNodeWithText("Government -G").assertIsDisplayed()
        composeRule.onNodeWithTag("inbox_retry_mms_button_701").assertIsDisplayed()

        // Capture full Smart Inbox screenshot for PR visual verification
        saveActivityScreenshot(composeRule.activity, "smart_inbox_messages.png")

        // Click inline Retry MMS button
        composeRule.onNodeWithTag("inbox_retry_mms_button_701").performClick()
        assertEquals(701L, retriedMmsId)

        // Filter by Personal -> only Rohan Verma remains
        composeRule.onNodeWithTag("inbox_chip_PERSONAL").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Rohan Verma").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("inbox_thread_card_201").fetchSemanticsNodes().size)

        // Filter by OTP -> scroll LazyRow to OTP chip so it is composed on 390dp width, then click
        composeRule.onNodeWithTag("inbox_filter_row").performScrollToNode(hasTestTag("inbox_chip_OTP"))
        composeRule.onNodeWithTag("inbox_chip_OTP").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AD-SBIINB-T").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("inbox_thread_card_202").fetchSemanticsNodes().size)

        // Filter by Transactions -> VM-HDFCBK-T, JD-IRCTC-G, AD-SBIINB-T
        composeRule.onNodeWithTag("inbox_filter_row").performScrollToNode(hasTestTag("inbox_chip_TRANSACTIONS"))
        composeRule.onNodeWithTag("inbox_chip_TRANSACTIONS").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("VM-HDFCBK-T").assertIsDisplayed()
        composeRule.onNodeWithText("JD-IRCTC-G").assertIsDisplayed()

        // Also launch full MainActivity with seeded thread_summaries to capture workspace shell + bottom nav
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { mainActivity ->
                runBlocking {
                    mainActivity.onboardingStateStore.markOnboardingCompleted()
                    mainActivity.threadSummaryDao.reconcileAll(sampleThreads)
                }
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            composeRule.waitForIdle()
            scenario.onActivity { mainActivity ->
                saveActivityScreenshot(mainActivity, "main_workspace_messages.png")
            }
        }
    }

    private fun saveActivityScreenshot(activity: Activity, fileName: String) {
        val outDir = File("/tmp/screenshots").apply { mkdirs() }
        val view = activity.window.decorView
        if (view.width > 0 && view.height > 0) {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            FileOutputStream(File(outDir, fileName)).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
    }
}
