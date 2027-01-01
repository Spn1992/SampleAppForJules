package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsTimestampStore
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeTestTags
import com.mysmsapp.privatesms.feature.search.MessageSearchRepository
import com.mysmsapp.privatesms.feature.search.OfflineSearchTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeAndInboxAcceptanceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var smsProvider: AppFakeSmsProvider
    private lateinit var mmsProvider: AppFakeMmsProvider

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

        smsProvider = Robolectric.setupContentProvider(AppFakeSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(AppFakeMmsProvider::class.java, "mms")

        // Application release manifests exclude compose-ui-test-manifest; register ComponentActivity
        // with Robolectric so release unit tests can launch ActivityScenario<ComponentActivity>.
        val componentActivityInfo =
            android.content.pm.ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
        shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
    }

    @Test
    fun `ComposeSmsEntryActivity forwards smsto 1909 recipient and EXTRA_TEXT body into ComposeScreen without auto-sending`() {
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }

        val spamReportBody = "Unsolicited pre-approved loan spam, +919900112233, 07/12/2026"
        val externalIntent =
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:1909")).apply {
                putExtra(Intent.EXTRA_TEXT, spamReportBody)
            }

        lateinit var forwardedMainIntent: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(externalIntent).use {
            val shadowApp = shadowOf(context as Application)
            forwardedMainIntent =
                requireNotNull(shadowApp.nextStartedActivity) {
                    "Expected ComposeSmsEntryActivity to launch MainActivity"
                }
        }

        assertEquals(MainActivity::class.java.name, forwardedMainIntent.component?.className)
        assertTrue(forwardedMainIntent.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false))
        assertEquals("1909", forwardedMainIntent.getStringExtra(ComposeDestination.EXTRA_RECIPIENTS))
        assertEquals(spamReportBody, forwardedMainIntent.getStringExtra(ComposeDestination.EXTRA_BODY))

        // Verify sms_body, mms:, and mmsto: schemes parse cleanly as well
        val mmstoIntent =
            Intent(Intent.ACTION_SENDTO, Uri.parse("mmsto:+919876543210")).apply {
                putExtra("sms_body", "Sharing receipt text via sms_body")
            }
        ActivityScenario.launch<ComposeSmsEntryActivity>(mmstoIntent).use {
            val next = requireNotNull(shadowOf(context as Application).nextStartedActivity)
            assertEquals("+919876543210", next.getStringExtra(ComposeDestination.EXTRA_RECIPIENTS))
            assertEquals("Sharing receipt text via sms_body", next.getStringExtra(ComposeDestination.EXTRA_BODY))
        }

        // Launch MainActivity with the forwarded smsto:1909 intent and verify user-confirmed ComposeScreen
        val activeSmsManager =
            context
                .getSystemService(SmsManager::class.java)!!
                .createForSubscriptionId(1)
        val shadowActiveSms = shadowOf(activeSmsManager)

        ActivityScenario.launch<MainActivity>(forwardedMainIntent).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Send SMS").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT)
                .assertIsDisplayed()
                .assertTextContains("1909")
            composeRule
                .onNodeWithTag(ComposeTestTags.BODY_INPUT)
                .assertIsDisplayed()
                .assertTextContains(spamReportBody)

            // Constraint 5: Zero messages auto-sent before explicit user tap!
            assertNull(
                "ComposeSmsEntryActivity must never auto-send without user confirmation",
                shadowActiveSms.lastSentTextMessageParams,
            )
            assertTrue(
                "No Sent SMS rows may be persisted before explicit user tap",
                smsProvider.rows.isEmpty(),
            )

            val sendBtnBounds =
                composeRule
                    .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
                    .getUnclippedBoundsInRoot()
            assertTrue(
                "Send button touch target (${sendBtnBounds.height}) must be >= 48.dp",
                sendBtnBounds.height >= 47.5.dp,
            )

            saveActivityScreenshot(scenario, "compose_smsto_1909_prefilled.png")

            // Explicit user tap sends via SmsManager and persists Sent row
            composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                shadowActiveSms.lastSentTextMessageParams != null && smsProvider.rows.isNotEmpty()
            }
            assertEquals("1909", shadowActiveSms.lastSentTextMessageParams.destinationAddress)
            assertEquals(spamReportBody, shadowActiveSms.lastSentTextMessageParams.text)
            assertEquals(1, smsProvider.rows.size)
        }
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `MainActivity cold-start waits for real DataStoreOnboardingStateStore Completed state and opens populated Inbox with SMS and MMS threads`() {
        // Persist onboarding completion in real DataStore on disk prior to MainActivity launch
        runBlocking {
            DataStoreOnboardingStateStore(context).markOnboardingCompleted()
        }

        val nowMs = System.currentTimeMillis()

        // Seed Android Telephony SMS and MMS providers
        context.contentResolver.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, 101L)
                put(Telephony.Sms.ADDRESS, "AD-AIRTEL-S")
                put(Telephony.Sms.BODY, "Your OTP is 849201 for Airtel account login. Valid for 10 mins.")
                put(Telephony.Sms.DATE, nowMs - 120_000L)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.SUBSCRIPTION_ID, 1)
            },
        )
        val mmsUri =
            context.contentResolver.insert(
                Telephony.Mms.CONTENT_URI,
                MmsTimestampStore
                    .buildMmsContentValues(
                        date = EpochMillis(nowMs - 840_000L),
                        messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                        threadId = 102L,
                        transactionId = "tx-dinner-photo",
                    ).apply {
                        put(Telephony.Mms.READ, 0)
                        put(Telephony.Mms.MESSAGE_SIZE, 319_488L)
                        put(Telephony.Mms.SUBSCRIPTION_ID, 1)
                    },
            )!!
        val mmsId = ContentUris.parseId(mmsUri)
        context.contentResolver.insert(
            MmsUris.addrUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Addr.TYPE, 137)
                put(Telephony.Mms.Addr.ADDRESS, "Aarav Sharma")
            },
        )
        context.contentResolver.insert(
            MmsUris.partUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Part.SEQ, 0)
                put(Telephony.Mms.Part.CONTENT_TYPE, "image/jpeg")
            },
        )
        context.contentResolver.insert(
            MmsUris.partUriForMessage(mmsId),
            ContentValues().apply {
                put(Telephony.Mms.Part.SEQ, 1)
                put(Telephony.Mms.Part.CONTENT_TYPE, "text/plain")
                put(Telephony.Mms.Part.TEXT, "Family dinner photo attached")
            },
        )

        context.contentResolver.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, 103L)
                put(Telephony.Sms.ADDRESS, "VM-HDFCBK-T")
                put(Telephony.Sms.BODY, "Rs. 1,450.00 debited via UPI to Metro Mart. Avl Bal Rs. 48,910.00.")
                put(Telephony.Sms.DATE, nowMs - 7_200_000L)
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.SUBSCRIPTION_ID, 2)
            },
        )

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.actionBar?.hide() }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("All Messages").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("AD-AIRTEL-S").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()

            // Verify MainActivity opened AppRoutes.INBOX directly (NOT Step 5 notifications onboarding)
            assertTrue(
                composeRule
                    .onAllNodesWithText("Instant OTP & personal alerts")
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )
            composeRule.onNodeWithText("All Messages").assertIsDisplayed()
            composeRule.onNodeWithText("AD-AIRTEL-S").assertIsDisplayed()
            composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
            composeRule.onNodeWithText("VM-HDFCBK-T").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
        }
    }

    @Test
    fun `InboxHomeScreen renders Stitch-aligned SMS and MMS threads, All Messages filter, SIM badges, and captures screenshot`() {
        val sampleThreads =
            listOf(
                InboxThreadSummary(
                    threadKey = "thread:1",
                    threadId = 1L,
                    senderAddress = "AD-AIRTEL-S",
                    displayTitle = "AD-AIRTEL-S",
                    avatarInitials = "AD",
                    snippet = "Your OTP is 849201 for Airtel account login. Valid for 10 mins.",
                    isMms = false,
                    timestampEpochMs = 1_796_485_800_000L,
                    formattedTimestamp = "2m",
                    unreadCount = 1,
                    simBadgeLabel = "SIM 1",
                    isOtp = true,
                    category = SmsCategory.TRANSACTIONS,
                ),
                InboxThreadSummary(
                    threadKey = "thread:2",
                    threadId = 2L,
                    senderAddress = "Aarav Sharma",
                    displayTitle = "Aarav Sharma",
                    avatarInitials = "AS",
                    snippet = "MMS photo · Family dinner photo attached (312 KB)",
                    isMms = true,
                    mmsDownloadState = MmsDownloadState.DOWNLOADED,
                    timestampEpochMs = 1_796_485_000_000L,
                    formattedTimestamp = "14m",
                    unreadCount = 1,
                    simBadgeLabel = "SIM 1",
                    isOtp = false,
                    category = SmsCategory.PERSONAL,
                ),
                InboxThreadSummary(
                    threadKey = "thread:3",
                    threadId = 3L,
                    senderAddress = "VM-HDFCBK-T",
                    displayTitle = "VM-HDFCBK-T",
                    avatarInitials = "VM",
                    snippet = "Rs. 1,450.00 debited via UPI to Metro Mart. Avl Bal Rs. 48,910.00.",
                    isMms = false,
                    timestampEpochMs = 1_796_470_000_000L,
                    formattedTimestamp = "11:20 AM",
                    unreadCount = 0,
                    simBadgeLabel = "SIM 2",
                    isOtp = false,
                    category = SmsCategory.TRANSACTIONS,
                ),
                InboxThreadSummary(
                    threadKey = "thread:4",
                    threadId = 4L,
                    senderAddress = "Priya Nair",
                    displayTitle = "Priya Nair",
                    avatarInitials = "PN",
                    snippet = "Reached the station safely, call when free.",
                    isMms = false,
                    timestampEpochMs = 1_796_395_000_000L,
                    formattedTimestamp = "Yesterday",
                    unreadCount = 0,
                    simBadgeLabel = null,
                    isOtp = false,
                    category = SmsCategory.PERSONAL,
                ),
            )

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.actionBar?.hide()
                activity.setContentView(
                    androidx.compose.ui.platform.ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(darkTheme = false) {
                                InboxHomeScreen(
                                    appName = "MySMSApp",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 148),
                                    threads = sampleThreads,
                                    onOpenSettingsClick = {},
                                    onOpenComposeClick = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            // Verify All Messages chip, no idle sorting banner, SMS + MMS threads, badges, and >= 48dp touch targets
            composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES)).assertIsDisplayed()
            composeRule
                .onNodeWithTag(InboxTestTags.SORTING_STATUS_CARD)
                .assertDoesNotExist()
            composeRule.onNodeWithText("AD-AIRTEL-S").assertIsDisplayed()
            composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
            composeRule.onNodeWithText("MMS photo · Family dinner photo attached (312 KB)").assertIsDisplayed()
            composeRule.onNodeWithText("VM-HDFCBK-T").assertIsDisplayed()
            composeRule.onNodeWithText("Priya Nair").assertIsDisplayed()
            composeRule.onNodeWithText("OTP").assertIsDisplayed()
            composeRule.onNodeWithText("SIM 2").assertIsDisplayed()

            val allChipBounds =
                composeRule
                    .onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES))
                    .getUnclippedBoundsInRoot()
            val fabBounds =
                composeRule
                    .onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB)
                    .getUnclippedBoundsInRoot()
            assertTrue("Filter chip height must be >= 48.dp", allChipBounds.height >= 47.5.dp)
            assertTrue("Compose FAB height must be >= 48.dp", fabBounds.height >= 47.5.dp)

            // Save Stitch comparison screenshot
            saveActivityScreenshot(scenario, "inbox_direct_telephony_threads.png")

            // Verify switching filter chips filters Personal vs All Messages
            composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.PERSONAL)).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
            composeRule.onNodeWithText("Priya Nair").assertIsDisplayed()
            assertTrue(composeRule.onAllNodesWithText("AD-AIRTEL-S").fetchSemanticsNodes().isEmpty())

            composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES)).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("AD-AIRTEL-S").assertIsDisplayed()
        }
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `InboxHomeScreen long-press multi-select displays contextual bar, DefaultSmsRoleBanner, invokes Vault and Trash actions, and captures screenshot`() {
        val sampleThreads =
            listOf(
                InboxThreadSummary(
                    threadKey = "thread:1",
                    threadId = 1L,
                    senderAddress = "AD-HDFCBK-T",
                    displayTitle = "AD-HDFCBK-T",
                    avatarInitials = "HD",
                    snippet = "Rs 14,500.00 debited from A/c XX4812 on 10-Dec. Avl Bal Rs 82,190.40.",
                    isMms = false,
                    timestampEpochMs = 1_796_480_000_000L,
                    formattedTimestamp = "10:42 AM",
                    unreadCount = 1,
                    simBadgeLabel = "SIM 1",
                    isOtp = false,
                    category = SmsCategory.TRANSACTIONS,
                ),
                InboxThreadSummary(
                    threadKey = "thread:2",
                    threadId = 2L,
                    senderAddress = "Aarav Sharma",
                    displayTitle = "Aarav Sharma",
                    avatarInitials = "AS",
                    snippet = "Sent you the tax receipts and apartment lease PDF for review.",
                    isMms = false,
                    timestampEpochMs = 1_796_476_000_000L,
                    formattedTimestamp = "9:15 AM",
                    unreadCount = 0,
                    simBadgeLabel = null,
                    isOtp = false,
                    category = SmsCategory.PERSONAL,
                ),
                InboxThreadSummary(
                    threadKey = "thread:3",
                    threadId = 3L,
                    senderAddress = "VM-AIRTEL-S",
                    displayTitle = "VM-AIRTEL-S",
                    avatarInitials = "AT",
                    snippet = "482910 is your Airtel Thanks verification OTP. Valid for 10 mins.",
                    isMms = false,
                    timestampEpochMs = 1_796_470_000_000L,
                    formattedTimestamp = "Yesterday",
                    unreadCount = 0,
                    simBadgeLabel = "SIM 2",
                    isOtp = true,
                    category = SmsCategory.TRANSACTIONS,
                ),
                InboxThreadSummary(
                    threadKey = "thread:4",
                    threadId = 4L,
                    senderAddress = "Priya Nair",
                    displayTitle = "Priya Nair",
                    avatarInitials = "PN",
                    snippet = "Dinner tonight at 8? Let me know if you are bringing dessert.",
                    isMms = false,
                    timestampEpochMs = 1_796_395_000_000L,
                    formattedTimestamp = "Mon",
                    unreadCount = 0,
                    simBadgeLabel = null,
                    isOtp = false,
                    category = SmsCategory.PERSONAL,
                ),
            )

        var lockedBatches = emptyList<List<InboxThreadSummary>>()
        var trashedBatches = emptyList<List<InboxThreadSummary>>()
        var vaultOpenedCount = 0

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.actionBar?.hide()
                activity.setContentView(
                    androidx.compose.ui.platform.ComposeView(activity).apply {
                        setContent {
                            var feedbackBanner by remember { mutableStateOf<String?>(null) }
                            MySmsTheme(darkTheme = false) {
                                InboxHomeScreen(
                                    appName = "MySMSApp",
                                    isSmsRoleHeld = false,
                                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 148),
                                    threads = sampleThreads,
                                    vaultTrashInventory =
                                        VaultTrashInventory(
                                            vaultConversationCount = 1,
                                            vaultMessageCount = 2,
                                            vaultMmsPhotoCount = 0,
                                            isVaultBiometricLocked = true,
                                            recycleBinMessageCount = 1,
                                            recycleBinMmsCount = 0,
                                            recycleBinLeadItemTitle = "Deleted SMS",
                                            hiddenThreads = emptyList(),
                                        ),
                                    statusBannerMessage = feedbackBanner,
                                    onDismissStatusBanner = { feedbackBanner = null },
                                    onOpenSettingsClick = {},
                                    onOpenComposeClick = {},
                                    onOpenVaultAndRecycleBinClick = { vaultOpenedCount++ },
                                    onLockThreadsToVault = { selected ->
                                        lockedBatches = lockedBatches + listOf(selected)
                                        feedbackBanner = "${selected.size} conversations locked to Vault"
                                    },
                                    onMoveThreadsToTrash = { selected ->
                                        trashedBatches = trashedBatches + listOf(selected)
                                        feedbackBanner = "${selected.size} conversation moved to Trash"
                                    },
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            // DefaultSmsRoleBanner is displayed when hidden Vault/Trash items exist and app is not default SMS
            composeRule.onNodeWithTag("role_banner_not_default").assertIsDisplayed()

            // Long-press first thread, then tap second thread to enter multi-select with 2 selected
            composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:2")).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
            composeRule.onNodeWithText("2 selected").assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON).assertIsDisplayed()
            composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_TRASH_BUTTON).assertIsDisplayed()

            // Capture verification screenshot of multi-select contextual action bar + DefaultSmsRoleBanner
            saveActivityScreenshotToFile(scenario, File("/tmp/inbox_multiselect_verification.png"))
            assertTrue(File("/tmp/inbox_multiselect_verification.png").length() > 0L)

            // Tap Lock to Vault and confirm in bulk Vault lock confirmation dialog
            composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.VAULT_LOCK_CONFIRM_DIALOG).assertIsDisplayed()
            composeRule.onNodeWithText("Lock 2 conversations to Vault?").assertIsDisplayed()
            assertEquals(0, lockedBatches.size)
            composeRule.onNodeWithTag(InboxTestTags.VAULT_LOCK_CONFIRM_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(1, lockedBatches.size)
            assertEquals(listOf("thread:1", "thread:2"), lockedBatches.single().map { it.threadKey })
            composeRule.onNodeWithText("2 conversations locked to Vault").assertIsDisplayed()

            // Long-press third thread and tap Move to Trash
            composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:3")).performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_TRASH_BUTTON).performClick()
            composeRule.waitForIdle()
            assertEquals(1, trashedBatches.size)
            assertEquals(listOf("thread:3"), trashedBatches.single().map { it.threadKey })
            composeRule.onNodeWithText("1 conversation moved to Trash").assertIsDisplayed()
        }
    }

    @Test
    fun `OfflineSearchTab routes through MessageSearchRepository and excludes VAULT_OWNED and TRASH_OWNED messages`() {
        val db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        try {
            val dao = db.vaultTrashDao()
            runBlocking {
                val activeId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 10L,
                            address = "AD-ACME-T",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = 101L,
                            storageState = MessageStorageState.PROVIDER_BACKED,
                            timestampMillis = 1_796_480_000_000L,
                            isRead = true,
                            displayTitle = "AD-ACME-T",
                            previewSummary = "Your monthly invoice #4401 is ready",
                            createdAtMillis = 1_796_480_000_000L,
                            updatedAtMillis = 1_796_480_000_000L,
                        ),
                    )
                dao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = activeId,
                        senderAddress = "AD-ACME-T",
                        displayTitle = "AD-ACME-T",
                        searchableBody = "Your monthly invoice #4401 is ready",
                    ),
                )
                val vaultId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 11L,
                            address = "VAULT-SECRET",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = null,
                            storageState = MessageStorageState.VAULT_OWNED,
                            timestampMillis = 1_796_481_000_000L,
                            isRead = true,
                            displayTitle = "VAULT-SECRET",
                            previewSummary = "Confidential invoice #9999 in vault",
                            createdAtMillis = 1_796_481_000_000L,
                            updatedAtMillis = 1_796_481_000_000L,
                        ),
                    )
                dao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = vaultId,
                        senderAddress = "VAULT-SECRET",
                        displayTitle = "VAULT-SECRET",
                        searchableBody = "Confidential invoice #9999 in vault",
                    ),
                )
                val trashId =
                    dao.insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 12L,
                            address = "TRASH-OLD",
                            protocol = MessageProtocol.SMS,
                            providerMessageId = null,
                            storageState = MessageStorageState.TRASH_OWNED,
                            timestampMillis = 1_796_482_000_000L,
                            isRead = true,
                            displayTitle = "TRASH-OLD",
                            previewSummary = "Deleted invoice #1111 in trash",
                            createdAtMillis = 1_796_482_000_000L,
                            updatedAtMillis = 1_796_482_000_000L,
                        ),
                    )
                dao.upsertFtsEntry(
                    MessageSearchFtsEntity(
                        rowId = trashId,
                        senderAddress = "TRASH-OLD",
                        displayTitle = "TRASH-OLD",
                        searchableBody = "Deleted invoice #1111 in trash",
                    ),
                )
            }

            val searchRepository = MessageSearchRepository(dao)

            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.actionBar?.hide()
                    activity.setContentView(
                        androidx.compose.ui.platform.ComposeView(activity).apply {
                            setContent {
                                var query by remember { mutableStateOf("") }
                                var results by remember { mutableStateOf<List<MessageMetaRecord>>(emptyList()) }
                                LaunchedEffect(query) {
                                    results = searchRepository.searchFilteredInboxMessagesWithMetadata(query).records
                                }
                                MySmsTheme(darkTheme = false) {
                                    OfflineSearchTab(
                                        results = results,
                                        query = query,
                                        onQueryChange = { query = it },
                                        onOpenConversation = {},
                                    )
                                }
                            }
                        },
                    )
                }
                composeRule.waitForIdle()

                composeRule.onNodeWithTag("offline_search_input").performTextInput("invoice")
                composeRule.waitForIdle()
                composeRule.waitUntil(timeoutMillis = 3_000L) {
                    composeRule.onAllNodesWithText("AD-ACME-T").fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.waitForIdle()

                composeRule.onNodeWithText("AD-ACME-T").assertIsDisplayed()
                composeRule.onNodeWithText("Your monthly invoice #4401 is ready").assertIsDisplayed()
                assertTrue(
                    "VAULT_OWNED message must never appear in OfflineSearchTab",
                    composeRule.onAllNodesWithText("VAULT-SECRET").fetchSemanticsNodes().isEmpty(),
                )
                assertTrue(
                    "TRASH_OWNED message must never appear in OfflineSearchTab",
                    composeRule.onAllNodesWithText("TRASH-OLD").fetchSemanticsNodes().isEmpty(),
                )
            }
        } finally {
            db.close()
        }
    }

    private fun <A : ComponentActivity> saveActivityScreenshotToFile(
        scenario: ActivityScenario<A>,
        targetFile: File,
    ) {
        targetFile.parentFile?.mkdirs()
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                FileOutputStream(targetFile).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }

    private fun <A : ComponentActivity> saveActivityScreenshot(
        scenario: ActivityScenario<A>,
        fileName: String,
    ) {
        val dirPath = System.getProperty("mysms.screenshotsDir") ?: "/tmp/screenshots"
        val outDir = File(dirPath).apply { mkdirs() }
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            if (view.width > 0 && view.height > 0) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                FileOutputStream(File(outDir, fileName)).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
    }

    class AppFakeSmsProvider : ContentProvider() {
        private var nextId = 1L
        val rows = ArrayList<ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val row =
                ContentValues(values ?: ContentValues()).apply {
                    put(Telephony.Sms._ID, id)
                }
            rows += row
            return ContentUris.withAppendedId(uri, id)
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

    class AppFakeMmsProvider : ContentProvider() {
        private var nextId = 1L
        private var nextChildId = 100L
        private val mmsRows = LinkedHashMap<Long, ContentValues>()
        private val addrRows = LinkedHashMap<Long, MutableList<ContentValues>>()
        private val partRows = LinkedHashMap<Long, MutableList<ContentValues>>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val segs = uri.pathSegments
            return when {
                segs.size == 2 && segs[1] == "addr" -> {
                    val mmsId = segs[0].toLong()
                    val childId = nextChildId++
                    addrRows.getOrPut(mmsId) { ArrayList() }.add(ContentValues(values ?: ContentValues()))
                    ContentUris.withAppendedId(uri, childId)
                }
                segs.size == 2 && segs[1] == "part" -> {
                    val mmsId = segs[0].toLong()
                    val childId = nextChildId++
                    partRows.getOrPut(mmsId) { ArrayList() }.add(
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, childId)
                        },
                    )
                    ContentUris.withAppendedId(uri, childId)
                }
                else -> {
                    val mmsId = nextId++
                    mmsRows[mmsId] =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, mmsId)
                        }
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
                }
            }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segs = uri.pathSegments
            val rows: List<ContentValues>
            val cols: Array<out String>
            when {
                segs.size == 2 && segs[1] == "addr" -> {
                    cols = projection ?: arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS)
                    rows = addrRows[segs[0].toLong()].orEmpty()
                }
                segs.size == 2 && segs[1] == "part" -> {
                    cols = projection ?: arrayOf(
                        BaseColumns._ID,
                        Telephony.Mms.Part.SEQ,
                        Telephony.Mms.Part.CONTENT_TYPE,
                        Telephony.Mms.Part.TEXT,
                    )
                    rows = partRows[segs[0].toLong()].orEmpty()
                }
                else -> {
                    cols = projection ?: arrayOf(
                        BaseColumns._ID,
                        Telephony.Mms.THREAD_ID,
                        Telephony.Mms.DATE,
                        Telephony.Mms.DATE_SENT,
                        Telephony.Mms.READ,
                        Telephony.Mms.MESSAGE_BOX,
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.SUBJECT,
                        Telephony.Mms.MESSAGE_SIZE,
                        Telephony.Mms.STATUS,
                        Telephony.Mms.SUBSCRIPTION_ID,
                    )
                    rows = mmsRows.values.toList()
                }
            }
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
}
