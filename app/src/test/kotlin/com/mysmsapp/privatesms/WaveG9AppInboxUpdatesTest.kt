package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.feature.inbox.InboxSimColorResolver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveG9AppInboxUpdatesTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `deriveRecentOtpItems propagates unread state threadId senderAddress and latestMessageId`() {
        val nowMs = 1_770_000_000_000L
        val threads =
            listOf(
                sampleThread("otp_unread", 42L, "AX-HDFCBK", "HDFC Bank").copy(
                    snippet = "Your OTP is 482910 for login.",
                    timestampEpochMs = nowMs - 60_000L,
                    unreadCount = 1,
                    isOtp = true,
                    latestMessageId = "sms:4201",
                ),
                sampleThread("otp_read", 43L, "VM-ICICIB", "ICICI Bank").copy(
                    snippet = "Your verification code is 991204.",
                    timestampEpochMs = nowMs - 120_000L,
                    unreadCount = 0,
                    isOtp = true,
                    latestMessageId = null,
                ),
            )

        val items = deriveRecentOtpItems(threads = threads, nowEpochMs = nowMs)
        assertEquals(2, items.size)
        assertEquals(42L, items[0].threadId)
        assertEquals("AX-HDFCBK", items[0].senderAddress)
        assertEquals("sms:4201", items[0].messageId)
        assertTrue(items[0].isUnread)
        assertEquals(43L, items[1].threadId)
        assertEquals("VM-ICICIB", items[1].senderAddress)
        assertNull(items[1].messageId)
        assertFalse(items[1].isUnread)
    }

    @Test
    fun `RecentOtpsStrip exposes mark read delete and open thread actions with accessible sizing`() {
        val nowMs = 1_770_000_000_000L
        val unreadItem =
            RecentOtpItem("otp_1", "HDFC Bank", "482910", nowMs - 30_000L, isUnread = true, threadId = 101L, senderAddress = "AX-HDFCBK")
        val readItem =
            RecentOtpItem("otp_2", "Stripe", "739201", nowMs - 60_000L, isUnread = false, threadId = 102L, senderAddress = "STRIPE")
        var copiedItem: RecentOtpItem? = null
        var markedReadItem: RecentOtpItem? = null
        var deletedItem: RecentOtpItem? = null
        var openedItem: RecentOtpItem? = null

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsStrip(
                    items = listOf(unreadItem, readItem),
                    nowEpochMs = nowMs,
                    onCopyOtp = { copiedItem = it },
                    onMarkOtpRead = { markedReadItem = it },
                    onDeleteOtp = { deletedItem = it },
                    onOpenOtpThread = { openedItem = it },
                )
            }
        }

        composeRule
            .onNodeWithTag(
                RecentOtpsTestTags.markReadButton("otp_1"),
            ).assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("otp_1", markedReadItem?.threadKey)
        composeRule.onNodeWithTag(RecentOtpsTestTags.markReadButton("otp_2")).assertDoesNotExist()
        composeRule
            .onNodeWithTag(RecentOtpsTestTags.deleteButton("otp_1"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("otp_1", deletedItem?.threadKey)
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_1")).performClick()
        assertEquals("otp_1", copiedItem?.threadKey)
        composeRule.onNodeWithText("482910", useUnmergedTree = true).performClick()
        assertEquals("otp_1", openedItem?.threadKey)
    }

    @Test
    fun `InboxHomeScreen routes RecentOtpsStrip actions to single-message delete read and open thread handlers`() {
        val nowMs = 1_770_000_000_000L
        val otpThread =
            sampleThread("otp_thread_1", 55L, "AX-HDFCBK", "HDFC Bank").copy(
                snippet = "Your OTP is 551199 for payment.",
                timestampEpochMs = nowMs - 30_000L,
                unreadCount = 1,
                isOtp = true,
                latestMessageId = "sms:5501",
            )

        val readRequests = mutableListOf<Pair<List<String>, Boolean>>()
        val deletedOtps = mutableListOf<RecentOtpItem>()
        val trashedThreadKeys = mutableListOf<String>()
        val openedKeys = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    onOpenSettingsClick = {},
                    threads = listOf(otpThread),
                    onToggleReadThreads = { targets, markRead ->
                        readRequests += targets.map { it.threadKey } to markRead
                    },
                    onMoveThreadsToTrash = { targets ->
                        trashedThreadKeys += targets.map { it.threadKey }
                    },
                    onDeleteRecentOtp = { otpItem ->
                        deletedOtps += otpItem
                    },
                    onOpenThreadClick = { thread -> openedKeys += thread.threadKey },
                    nowEpochMsProvider = { nowMs },
                )
            }
        }

        // Copying an unread OTP via fallback path also marks the source thread read.
        composeRule.onNodeWithTag(RecentOtpsTestTags.copyButton("otp_thread_1")).performClick()
        assertEquals(listOf(listOf("otp_thread_1") to true), readRequests)

        // Explicit mark-as-read button invokes onToggleReadThreads(..., true).
        composeRule.onNodeWithTag(RecentOtpsTestTags.markReadButton("otp_thread_1")).performClick()
        assertEquals(2, readRequests.size)

        // Delete button routes to single-OTP handler with latestMessageId and never calls onMoveThreadsToTrash.
        composeRule.onNodeWithTag(RecentOtpsTestTags.deleteButton("otp_thread_1")).performClick()
        assertEquals(1, deletedOtps.size)
        assertEquals("otp_thread_1", deletedOtps.single().threadKey)
        assertEquals("sms:5501", deletedOtps.single().messageId)
        assertTrue(trashedThreadKeys.isEmpty())

        // Tapping the OTP card opens the conversation thread.
        composeRule
            .onNodeWithText("551199", useUnmergedTree = true)
            .performClick()
        assertEquals(listOf("otp_thread_1"), openedKeys)
    }

    @Test
    fun `InboxHomeScreen hides Recent OTP delete button when onDeleteRecentOtp is null and never trashes thread`() {
        val nowMs = 1_770_000_000_000L
        val otpThread =
            sampleThread("otp_thread_no_delete", 56L, "AX-HDFCBK", "HDFC Bank").copy(
                snippet = "Your OTP is 662288 for login.",
                timestampEpochMs = nowMs - 30_000L,
                unreadCount = 0,
                isOtp = true,
                latestMessageId = "sms:5601",
            )
        val trashedThreadKeys = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    onOpenSettingsClick = {},
                    threads = listOf(otpThread),
                    onMoveThreadsToTrash = { targets ->
                        trashedThreadKeys += targets.map { it.threadKey }
                    },
                    onDeleteRecentOtp = null,
                    nowEpochMsProvider = { nowMs },
                )
            }
        }

        composeRule.onNodeWithTag(RecentOtpsTestTags.deleteButton("otp_thread_no_delete")).assertDoesNotExist()
        assertTrue(trashedThreadKeys.isEmpty())
    }

    @Test
    fun `single-message OTP trash resolution scopes to target OTP and fails safely on missing or unresolvable messageId`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.vaultTrashDao()
                val nonOtpMetaId =
                    dao.insertMessageMeta(
                        sampleProviderMessageMeta(
                            providerMessageId = 5500L,
                            timestampMillis = 1_000L,
                            isRead = true,
                            previewSummary = "Rs 1,250 debited from account XX1234",
                        ),
                    )
                val otpMetaId =
                    dao.insertMessageMeta(
                        sampleProviderMessageMeta(
                            providerMessageId = 5501L,
                            timestampMillis = 2_000L,
                            isRead = false,
                            previewSummary = "Your OTP is 551199 for payment.",
                        ),
                    )

                val resolvedOtp =
                    resolveBatchMessageMetaIdsForTrash(
                        messageIds = listOf("sms:5501"),
                        vaultTrashDao = dao,
                        reconcileSingleUri = {},
                    )
                assertEquals(mapOf("sms:5501" to otpMetaId), resolvedOtp)
                assertFalse(resolvedOtp.values.contains(nonOtpMetaId))

                // Blank, malformed, or nonexistent message IDs must resolve to empty rather than touching other messages.
                val resolvedInvalid =
                    resolveBatchMessageMetaIdsForTrash(
                        messageIds = listOf("", "   ", "invalid-id", "sms:999999"),
                        vaultTrashDao = dao,
                        reconcileSingleUri = {},
                    )
                assertTrue(resolvedInvalid.isEmpty())
            } finally {
                db.close()
            }
        }

    private fun sampleProviderMessageMeta(
        providerMessageId: Long,
        timestampMillis: Long,
        isRead: Boolean,
        previewSummary: String,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = 55L,
            address = "AX-HDFCBK",
            protocol = MessageProtocol.SMS,
            providerMessageId = providerMessageId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = timestampMillis,
            isRead = isRead,
            displayTitle = "HDFC Bank",
            previewSummary = previewSummary,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )

    @Test
    fun `InboxMoveToBottomSheet displays custom folders and confirms move with customFolderName`() {
        val targetThread =
            sampleThread("thread_bills", 71L, "BILLER", "Utility Co").copy(
                snippet = "Monthly statement ready",
            )
        var confirmedCategory: SmsCategory? = null
        var confirmedScope: RuleScope? = null
        var confirmedFolder: String? = null

        composeRule.setContent {
            MySmsTheme {
                InboxMoveToBottomSheet(
                    targetThreads = listOf(targetThread),
                    customFolders = listOf("Receipts", "Travel"),
                    onDismiss = {},
                    onConfirmMove = { _, _ -> },
                    onConfirmMoveToCustomFolder = { category, scope, folder ->
                        confirmedCategory = category
                        confirmedScope = scope
                        confirmedFolder = folder
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(InboxTestTags.moveToCustomFolderOption("Receipts"))
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON)
            .performClick()

        assertEquals(SmsCategory.CUSTOM_FOLDER, confirmedCategory)
        assertEquals(RuleScope.SIMILAR_MESSAGES, confirmedScope)
        assertEquals("Receipts", confirmedFolder)
    }

    @Test
    fun `InboxHomeScreen multi-select move passes customFolderName to onMoveThreadsToCustomFolder`() {
        val threadA = sampleThread(threadKey = "t_a", threadId = 1L, senderAddress = "+15550001111", displayTitle = "Alice")
        val threadB = sampleThread(threadKey = "t_b", threadId = 2L, senderAddress = "+15550002222", displayTitle = "Bob")

        var movedKeys: List<String> = emptyList()
        var movedFolder: String? = null

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 2),
                    onOpenSettingsClick = {},
                    threads = listOf(threadA, threadB),
                    customFolders = listOf("VIP"),
                    onMoveThreadsToCustomFolder = { targets, _, _, folderName ->
                        movedKeys = targets.map { it.threadKey }
                        movedFolder = folderName
                    },
                )
            }
        }

        composeRule.onNodeWithTag(InboxTestTags.threadSelectAvatar("t_a")).performClick()
        composeRule.onNodeWithTag(InboxTestTags.threadSelectAvatar("t_b")).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.moveToCustomFolderOption("VIP")).performClick()
        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performClick()

        assertEquals(listOf("t_a", "t_b"), movedKeys)
        assertEquals("VIP", movedFolder)
    }

    @Test
    fun `InboxSimColorResolver differentiates SIM slots and honors tint overrides`() {
        val sim1 = ActiveSimSlot(subscriptionId = 10, simSlotIndex = 0, displayName = "Carrier A", carrierName = "Carrier A")
        val sim2 = ActiveSimSlot(subscriptionId = 20, simSlotIndex = 1, displayName = "Carrier B", carrierName = "Carrier B")
        val lightSurface = Color(0xFFFCFBF8)
        val darkSurface = Color(0xFF121413)

        val lightSim1 = InboxSimColorResolver.resolveColorsForSim(sim = sim1, surfaceColor = lightSurface, isDarkTheme = false)
        val lightSim2 = InboxSimColorResolver.resolveColorsForSim(sim = sim2, surfaceColor = lightSurface, isDarkTheme = false)
        assertNotEquals(lightSim1.contentColor, lightSim2.contentColor)

        val darkSim1 = InboxSimColorResolver.resolveColorsForSim(sim = sim1, surfaceColor = darkSurface, isDarkTheme = true)
        assertNotEquals(lightSim1.contentColor, darkSim1.contentColor)

        val customTint = 0xFF1E88E5.toInt()
        val tinted =
            InboxSimColorResolver.resolveColorsForSim(
                sim = sim1,
                subscriptionTints = mapOf(10 to customTint),
                surfaceColor = lightSurface,
                isDarkTheme = false,
            )
        assertNotEquals(lightSim1.contentColor, tinted.contentColor)
        assertTrue(
            SimColorResolver.contrastRatio(tinted.contentColor, tinted.containerColor) >=
                SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
        assertTrue(
            SimColorResolver.contrastRatio(tinted.borderColor, lightSurface) >=
                SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
        )

        val badgeColors =
            InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                simBadgeLabel = "SIM 2",
                availableSims = listOf(sim1, sim2),
                surfaceColor = lightSurface,
                isDarkTheme = false,
            )
        assertNotNull(badgeColors)
        assertEquals(lightSim2.contentColor, badgeColors?.contentColor)
        assertNull(
            InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                simBadgeLabel = "",
                availableSims = listOf(sim1, sim2),
                surfaceColor = lightSurface,
                isDarkTheme = false,
            ),
        )
    }

    @Test
    fun `InboxHomeScreen shows dual-SIM filter chips and filters threads by selected SIM`() {
        val sim1 = ActiveSimSlot(subscriptionId = 10, simSlotIndex = 0, displayName = "Work", carrierName = "Work")
        val sim2 = ActiveSimSlot(subscriptionId = 20, simSlotIndex = 1, displayName = "Personal", carrierName = "Personal")
        val threadSim1 = sampleThread("sim1_thread", 11L, "+15551110001", "Work Sender").copy(simBadgeLabel = "SIM 1")
        val threadSim2 = sampleThread("sim2_thread", 12L, "+15552220002", "Personal Sender").copy(simBadgeLabel = "SIM 2")

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 2),
                    onOpenSettingsClick = {},
                    threads = listOf(threadSim1, threadSim2),
                    availableSims = listOf(sim1, sim2),
                )
            }
        }

        composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.simBadge("sim1_thread"), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.simBadge("sim2_thread"), useUnmergedTree = true).assertIsDisplayed()

        // Filter to SIM 1 only.
        composeRule.onNodeWithTag(InboxTestTags.simFilterChip(10)).performClick()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("sim1_thread")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("sim2_thread")).assertDoesNotExist()

        // Reset to All SIMs.
        composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ALL).performClick()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("sim1_thread")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("sim2_thread")).assertIsDisplayed()
    }

    @Test
    fun `cleanupOrphanedVaultedThreadRules deletes stale rules and keeps active vaulted rules`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.vaultTrashDao()

                // Active vaulted thread (still has a VAULT_OWNED message)
                dao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 100L,
                        normalizedAddressKey = "+15551112222",
                        lockedAtMillis = 1_000L,
                    ),
                )
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        address = "+1 555-111-2222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_000L,
                        isRead = true,
                        displayTitle = "Vault Sender",
                        previewSummary = "Still vaulted",
                        createdAtMillis = 1_000L,
                        updatedAtMillis = 1_000L,
                    ),
                )

                // Orphaned vaulted thread rule (no VAULT_OWNED messages remain after unvaulting)
                dao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 200L,
                        normalizedAddressKey = "+15559998888",
                        lockedAtMillis = 1_000L,
                    ),
                )

                val cleaned =
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = dao,
                        preRegisteredContactsStore = VaultPreRegisteredContactsStore(db.appMetadataDao()),
                    )
                assertEquals(1, cleaned)

                val remainingRules = dao.getAllVaultedThreads()
                assertEquals(1, remainingRules.size)
                assertEquals(100L, remainingRules.single().threadId)
            } finally {
                db.close()
            }
        }

    private fun sampleThread(
        threadKey: String,
        threadId: Long,
        senderAddress: String,
        displayTitle: String,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = threadId,
            senderAddress = senderAddress,
            displayTitle = displayTitle,
            avatarInitials = displayTitle.take(2).uppercase(),
            snippet = "Hello",
            timestampEpochMs = 1_770_000_000_000L,
            formattedTimestamp = "10:00 AM",
            category = SmsCategory.PERSONAL,
            unreadCount = 0,
            isMms = false,
            isOtp = false,
            simBadgeLabel = null,
        )
}
