package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w360dp-h800dp-xxhdpi")
class InboxHeaderSelectAllAndVaultConfirmTest {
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

    private fun sampleThreads(): List<InboxThreadSummary> =
        listOf(
            InboxThreadSummary(
                threadKey = "thread:1",
                threadId = 1L,
                senderAddress = "+919820144110",
                displayTitle = "Asha",
                avatarInitials = "A",
                snippet = "See you at 6pm",
                timestampEpochMs = 1_750_000_000_000L,
                formattedTimestamp = "1m",
                category = SmsCategory.PERSONAL,
                unreadCount = 1,
                isMms = false,
            ),
            InboxThreadSummary(
                threadKey = "thread:2",
                threadId = 2L,
                senderAddress = "AD-DEALS-P",
                displayTitle = "Mega Deals",
                avatarInitials = "MD",
                snippet = "Flat 30% off today",
                timestampEpochMs = 1_749_999_940_000L,
                formattedTimestamp = "2m",
                category = SmsCategory.PROMOTIONS,
                unreadCount = 1,
                isMms = false,
            ),
            InboxThreadSummary(
                threadKey = "thread:3",
                threadId = 3L,
                senderAddress = "+919820144111",
                displayTitle = "Rohan",
                avatarInitials = "R",
                snippet = "Sent the invoice",
                timestampEpochMs = 1_749_999_880_000L,
                formattedTimestamp = "3m",
                category = SmsCategory.PERSONAL,
                unreadCount = 0,
                isMms = false,
            ),
        )

    @Test
    fun normalTopBar_at360dpAndHighFontScale_keepsControlsOnSingleRowWithOfflineBadgeBelowTitle() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.5f),
            ) {
                MySmsTheme {
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(3),
                        threads = sampleThreads(),
                        defaultInboxTab = InboxFilterTab.PROMOTIONS,
                        onOpenSettingsClick = {},
                        onOpenVaultAndRecycleBinClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.OPEN_SETTINGS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.PROMOTIONS_OFFERS_BUTTON).assertDoesNotExist()

        val rootRight =
            composeRule
                .onRoot()
                .fetchSemanticsNode()
                .boundsInRoot.right
        val titleNode = composeRule.onNodeWithTag(InboxTestTags.TOP_BAR_TITLE).assertIsDisplayed().fetchSemanticsNode()
        val markAllReadNode =
            composeRule
                .onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val moreMenuNode =
            composeRule
                .onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val offlineBadgeNode =
            composeRule.onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE).assertIsDisplayed().fetchSemanticsNode()

        assertTrue(
            "Expected Mark all read and More menu on the same row",
            abs(markAllReadNode.boundsInRoot.center.y - moreMenuNode.boundsInRoot.center.y) <= 4f,
        )
        assertTrue(
            "Expected title and More menu on the same row",
            abs(titleNode.boundsInRoot.center.y - moreMenuNode.boundsInRoot.center.y) <= 12f,
        )
        assertTrue("Expected More menu within root bounds", moreMenuNode.boundsInRoot.right <= rootRight + 1f)
        assertTrue(
            "Expected OfflinePrivateBadge below title row",
            offlineBadgeNode.boundsInRoot.top >= titleNode.boundsInRoot.bottom - 2f,
        )
    }

    @Test
    fun overflowMenu_onPromotionsTab_exposesAllConsolidatedDestinationsWith48dpTargets() {
        var schedulerClicks = 0
        var blockingClicks = 0
        var offersClicks = 0
        var vaultClicks = 0
        var settingsClicks = 0

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = sampleThreads(),
                    defaultInboxTab = InboxFilterTab.PROMOTIONS,
                    onOpenSettingsClick = { settingsClicks += 1 },
                    onOpenVaultAndRecycleBinClick = { vaultClicks += 1 },
                    onOpenOffersClick = { offersClicks += 1 },
                    onOpenSchedulerClick = { schedulerClicks += 1 },
                    onOpenBlockingClick = { blockingClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        clickOverflowItemAndVerify(InboxTestTags.MORE_MENU_SCHEDULED, "Open Scheduled Messages queue")
        clickOverflowItemAndVerify(InboxTestTags.MORE_MENU_BLOCKED, "Open Blocked & Spam")
        clickOverflowItemAndVerify(InboxTestTags.PROMOTIONS_OFFERS_BUTTON, "Open Offers")
        clickOverflowItemAndVerify(InboxTestTags.OPEN_VAULT_BUTTON, "Vault & Recycle Bin")
        clickOverflowItemAndVerify(InboxTestTags.OPEN_SETTINGS_BUTTON, "Open Settings")

        assertEquals(1, schedulerClicks)
        assertEquals(1, blockingClicks)
        assertEquals(1, offersClicks)
        assertEquals(1, vaultClicks)
        assertEquals(1, settingsClicks)
    }

    @Test
    fun overflowMenu_hidesOffersOffPromotionsTabAndHidesVaultInStealthMode() {
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = sampleThreads(),
                    defaultInboxTab = InboxFilterTab.ALL_MESSAGES,
                    onOpenSettingsClick = {},
                    onOpenVaultAndRecycleBinClick = {},
                    hideVaultEntryPoints = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_SCHEDULED).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BLOCKED).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_SETTINGS_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.PROMOTIONS_OFFERS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.OPEN_VAULT_BUTTON).assertDoesNotExist()
    }

    @Test
    fun selectionMode_selectAllTogglesAllDisplayedThreadsAndClearsWhenAlreadyAllSelected() {
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = sampleThreads(),
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Select all")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("3 selected").assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON)
            .assertContentDescriptionEquals("Deselect all")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    @Test
    fun bulkVaultLock_withConfiguredPin_keepsSelectionOnDismissAndLocksOnlyOnConfirm() {
        val lockedBatches = mutableListOf<List<InboxThreadSummary>>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = sampleThreads(),
                    onOpenSettingsClick = {},
                    isVaultPinConfigured = { true },
                    onLockThreadsToVault = { lockedBatches += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
        composeRule.waitForIdle()

        // Open dialog and dismiss -> selection stays intact and no threads are locked
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.VAULT_LOCK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Lock 3 conversations to Vault?").assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.VAULT_LOCK_CANCEL_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.VAULT_LOCK_CONFIRM_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithText("3 selected").assertIsDisplayed()
        assertEquals(0, lockedBatches.size)

        // Open dialog and confirm -> threads are locked and selection clears
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(InboxTestTags.VAULT_LOCK_CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, lockedBatches.size)
        assertEquals(setOf("thread:1", "thread:2", "thread:3"), lockedBatches.single().map { it.threadKey }.toSet())
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    @Test
    fun bulkVaultLock_whenNoPinConfigured_bypassesConfirmationDialogToTriggerPinSetupFlow() {
        val lockedBatches = mutableListOf<List<InboxThreadSummary>>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(3),
                    threads = sampleThreads(),
                    onOpenSettingsClick = {},
                    isVaultPinConfigured = { false },
                    onLockThreadsToVault = { lockedBatches += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.VAULT_LOCK_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(1, lockedBatches.size)
        assertEquals(listOf("thread:1"), lockedBatches.single().map { it.threadKey })
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    private fun clickOverflowItemAndVerify(
        tag: String,
        expectedContentDescription: String,
    ) {
        composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(tag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(expectedContentDescription)
            .performClick()
        composeRule.waitForIdle()
    }
}
