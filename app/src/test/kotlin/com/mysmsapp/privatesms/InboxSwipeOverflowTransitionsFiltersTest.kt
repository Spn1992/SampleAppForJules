package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w360dp-h800dp-xxhdpi")
class InboxSwipeOverflowTransitionsFiltersTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun computeInboxSwipeThresholdPx_uses30PercentAndCapsAt96dpOnWideDisplays() {
        val max96dpAtXxhdpi = 96f * 3f // 288px
        // On a 300dp (900px) row: 30% = 270px (< 288px cap)
        assertEquals(270f, computeInboxSwipeThresholdPx(totalDistancePx = 900f, maxThresholdPx = max96dpAtXxhdpi), 0.01f)
        // On a 600dp (1800px) tablet row: 30% = 540px -> capped at 288px (96dp)
        assertEquals(
            max96dpAtXxhdpi,
            computeInboxSwipeThresholdPx(totalDistancePx = 1800f, maxThresholdPx = max96dpAtXxhdpi),
            0.01f,
        )
        // Negative/zero guard
        assertEquals(0f, computeInboxSwipeThresholdPx(totalDistancePx = 0f, maxThresholdPx = max96dpAtXxhdpi), 0.01f)
    }

    @Test
    fun inboxSwipeableThreadRow_triggersAt30PercentThresholdAndEmitsSingleTextHandleMoveHaptic() {
        val thread = sampleThread(threadId = 501L, title = "Neha", unreadCount = 1)
        val triggered = mutableListOf<InboxSwipeAction>()
        val haptics = mutableListOf<HapticFeedbackType>()
        val fakeHaptic =
            object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    haptics += hapticFeedbackType
                }
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides fakeHaptic) {
                MySmsTheme {
                    InboxSwipeableThreadRow(
                        thread = thread,
                        isSelectionMode = false,
                        isSmsRoleHeld = true,
                        leftSwipeAction = InboxSwipeAction.ARCHIVE,
                        rightSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                        onTriggerSwipeAction = { _, action -> triggered += action },
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                                    .testTag("swipe_row_30pct"),
                        ) {
                            Text(thread.displayTitle)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Drag ~36% of 360dp (~130dp, well below old 50%=180dp threshold, above capped 96dp threshold)
        composeRule.onNodeWithTag("swipe_row_30pct").performTouchInput {
            val startX = width * 0.85f
            val y = height / 2f
            down(Offset(startX, y))
            // Move incrementally past 30% threshold
            moveBy(Offset(-(width * 0.18f), 0f), delayMillis = 32L)
            moveBy(Offset(-(width * 0.18f), 0f), delayMillis = 32L)
            moveBy(Offset(-(width * 0.04f), 0f), delayMillis = 32L)
            up()
        }
        composeRule.waitForIdle()

        assertEquals(listOf(InboxSwipeAction.ARCHIVE), triggered)
        assertEquals(listOf(HapticFeedbackType.TextHandleMove), haptics)
    }

    @Test
    fun inboxSwipeActionBackground_rendersAndResetsCleanlyWhenThresholdToggles() {
        val thread = sampleThread(threadId = 502L, title = "Aarav", unreadCount = 1)
        var thresholdReached by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxWidth().height(72.dp)) {
                    InboxSwipeActionBackground(
                        direction = SwipeToDismissBoxValue.EndToStart,
                        thread = thread,
                        leftSwipeAction = InboxSwipeAction.ARCHIVE,
                        rightSwipeAction = InboxSwipeAction.MARK_READ_UNREAD,
                        isThresholdReached = thresholdReached,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Archive").assertIsDisplayed()

        composeRule.runOnIdle { thresholdReached = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Archive").assertIsDisplayed()

        composeRule.runOnIdle { thresholdReached = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Archive").assertIsDisplayed()
    }

    @Test
    fun selectionTopBar_keepsPrimaryActionsOnOneRowAt360dpAndExposesSecondaryActionsInMoreMenu() {
        val draftThread =
            sampleThread(
                threadId = 601L,
                title = "Draft Contact",
                unreadCount = 1,
                draftPreview = "Unsent draft",
            )
        val groupThread =
            sampleThread(
                threadId = 602L,
                title = "Family Group",
                senderAddress = "+15550001, +15550002",
            )
        var hideVault by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    threads = listOf(draftThread, groupThread),
                    hideVaultEntryPoints = hideVault,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow(draftThread.threadKey)).performTouchInput { longClick() }
        composeRule.waitForIdle()

        assertPrimarySelectionRowLayoutAt360dp()

        composeRule.runOnIdle { hideVault = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON).assertDoesNotExist()

        assertOverflowMenuSecondaryActionsEnabled()

        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()

        composeRule.onNodeWithTag(InboxTestTags.threadRow(groupThread.threadKey)).performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertGroupThreadBlockDisabledWithStateDescription()
    }

    @Test
    fun appNavigationTransitions_honorsNormalReducedMotionModalAndSecuritySpecs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Settings.Global.putFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
        assertFalse(isReducedMotionEnabled(context))

        val normalDefault = AppNavigationTransitions.defaultSpecs(reducedMotion = false)
        assertNotEquals(EnterTransition.None, normalDefault.enter)
        assertNotEquals(ExitTransition.None, normalDefault.exit)
        assertNotEquals(EnterTransition.None, normalDefault.popEnter)
        assertNotEquals(ExitTransition.None, normalDefault.popExit)

        val normalModal = AppNavigationTransitions.modalSpecs(reducedMotion = false)
        assertNotEquals(EnterTransition.None, normalModal.enter)
        assertNotEquals(ExitTransition.None, normalModal.popExit)
        assertNotEquals(EnterTransition.None, AppNavigationTransitions.onboardingSpecs(reducedMotion = false).enter)

        val security = AppNavigationTransitions.securitySpecs()
        assertEquals(EnterTransition.None, security.enter)
        assertEquals(ExitTransition.None, security.exit)

        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertTrue(isReducedMotionEnabled(context))
        val reducedDefault = AppNavigationTransitions.defaultSpecs(reducedMotion = true)
        assertEquals(EnterTransition.None, reducedDefault.enter)
        assertEquals(ExitTransition.None, reducedDefault.exit)
        assertEquals(EnterTransition.None, AppNavigationTransitions.modalSpecs(reducedMotion = true).enter)
        assertEquals(ExitTransition.None, AppNavigationTransitions.modalSpecs(reducedMotion = true).popExit)
        assertEquals(EnterTransition.None, AppNavigationTransitions.onboardingSpecs(reducedMotion = true).enter)
    }

    @Test
    fun shouldResetInboxFiltersForSecurityTransition_triggersOnAppLockVaultLockAndDecoyOnly() {
        val unlockedNormal = SecuritySessionSnapshot(isAppLocked = false, isVaultUnlocked = false, isDecoyMode = false)
        val appLocked = SecuritySessionSnapshot(isAppLocked = true, isVaultUnlocked = false, isDecoyMode = false)
        val vaultUnlocked = SecuritySessionSnapshot(isAppLocked = false, isVaultUnlocked = true, isDecoyMode = false)
        val decoyActive = SecuritySessionSnapshot(isAppLocked = false, isVaultUnlocked = true, isDecoyMode = true)

        assertFalse(shouldResetInboxFiltersForSecurityTransition(unlockedNormal, unlockedNormal))
        assertTrue(shouldResetInboxFiltersForSecurityTransition(unlockedNormal, appLocked))
        assertTrue(shouldResetInboxFiltersForSecurityTransition(vaultUnlocked, unlockedNormal))
        assertTrue(shouldResetInboxFiltersForSecurityTransition(unlockedNormal, decoyActive))
        assertFalse(shouldResetInboxFiltersForSecurityTransition(unlockedNormal, vaultUnlocked))
    }

    @Test
    fun navHostRoundTrip_preservesInboxFiltersAndSearchQueryAndResetsOnSecurityTokenIncrement() {
        val sim1UnreadDraft =
            sampleThread(
                threadId = 701L,
                title = "Asha",
                unreadCount = 1,
                draftPreview = "Pending reply",
            ).copy(simBadgeLabel = "SIM 1")
        val sim2Read =
            sampleThread(threadId = 702L, title = "Vikram").copy(simBadgeLabel = "SIM 2")
        val searchMessages = MutableStateFlow(sampleSearchMetaRecords())
        var activeSection by mutableStateOf(PrimarySectionTab.MESSAGES)
        var filterResetToken by mutableIntStateOf(0)

        composeRule.setContent {
            TestRoundTripNavHost(
                activeSection = activeSection,
                onSelectSection = { activeSection = it },
                searchMessages = searchMessages,
                threads = listOf(sim1UnreadDraft, sim2Read),
                filterResetToken = filterResetToken,
            )
        }
        composeRule.waitForIdle()

        verifyInboxFiltersSurviveNavigationRoundTrip(sim1UnreadDraft, sim2Read)
        verifySearchQuerySurvivesNavigationRoundTrip(onSelectSection = { activeSection = it })
        verifySecurityResetClearsSearchAndInboxFilters(
            sim1UnreadDraft = sim1UnreadDraft,
            sim2Read = sim2Read,
            onTriggerSecurityReset = { filterResetToken += 1 },
            onSelectSection = { activeSection = it },
        )
    }

    @androidx.compose.runtime.Composable
    private fun TestRoundTripNavHost(
        activeSection: PrimarySectionTab,
        onSelectSection: (PrimarySectionTab) -> Unit,
        searchMessages: MutableStateFlow<List<MessageMetaRecord>>,
        threads: List<InboxThreadSummary>,
        filterResetToken: Int,
    ) {
        val navController = rememberNavController()
        val transitions = AppNavigationTransitions.defaultSpecs(reducedMotion = true)
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2"),
            )
        MySmsTheme {
            NavHost(
                navController = navController,
                startDestination = "inbox",
                enterTransition = { transitions.enter },
                exitTransition = { transitions.exit },
                popEnterTransition = { transitions.popEnter },
                popExitTransition = { transitions.popExit },
            ) {
                composable("inbox") {
                    MainWorkspaceShell(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(threads.size),
                        activeSection = activeSection,
                        onSelectSection = onSelectSection,
                        visibleInboxMessagesFlow = searchMessages,
                        threads = threads,
                        availableSims = sims,
                        onOpenSettingsClick = {},
                        onOpenThreadClick = { navController.navigate("conversation") },
                        onOpenSearchConversation = { _, _, _ -> navController.navigate("conversation") },
                        filterResetToken = filterResetToken,
                    )
                }
                composable("conversation") {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Button(
                            onClick = { navController.popBackStack() },
                            modifier = Modifier.testTag("mock_conversation_back"),
                        ) {
                            Text("Back to Inbox")
                        }
                    }
                }
            }
        }
    }

    private fun assertPrimarySelectionRowLayoutAt360dp() {
        val archiveNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_ARCHIVE_BUTTON)
        val markReadNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_MARK_READ_BUTTON)
        val trashNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_MOVE_TO_TRASH_BUTTON)
        val lockVaultNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON)
        val moreNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON)

        listOf(archiveNode, markReadNode, trashNode, lockVaultNode, moreNode).forEach { node ->
            node.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        assertEquals(
            "Expected primary actions and More button to remain on one single row at 360dp",
            archiveNode.getUnclippedBoundsInRoot().top.value,
            moreNode.getUnclippedBoundsInRoot().top.value,
            2f,
        )
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_PIN_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON).assertDoesNotExist()
    }

    private fun assertOverflowMenuSecondaryActionsEnabled() {
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_MENU).assertIsDisplayed()
        listOf(
            InboxTestTags.SELECTION_PIN_BUTTON,
            InboxTestTags.SELECTION_STAR_BUTTON,
            InboxTestTags.SELECTION_MOVE_TO_BUTTON,
            InboxTestTags.SELECTION_MUTE_BUTTON,
            InboxTestTags.SELECTION_SNOOZE_BUTTON,
            InboxTestTags.SELECTION_DISCARD_DRAFT_BUTTON,
            InboxTestTags.SELECTION_BLOCK_BUTTON,
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON).assertIsEnabled()
    }

    private fun assertGroupThreadBlockDisabledWithStateDescription() {
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "No blockable single-sender conversations selected",
                ),
            )
    }

    private fun verifyInboxFiltersSurviveNavigationRoundTrip(
        sim1UnreadDraft: InboxThreadSummary,
        sim2Read: InboxThreadSummary,
    ) {
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).performScrollTo().performClick()
        composeRule.onNodeWithTag(InboxTestTags.simFilterChip(1)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim1UnreadDraft.threadKey)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mock_conversation_back").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).assertIsOn()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).assertIsOn()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim1UnreadDraft.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim2Read.threadKey)).assertDoesNotExist()
    }

    private fun verifySearchQuerySurvivesNavigationRoundTrip(onSelectSection: (PrimarySectionTab) -> Unit) {
        composeRule.runOnIdle { onSelectSection(PrimarySectionTab.SEARCH) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_search_input").performTextInput("Invoice")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Asha").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mock_conversation_back").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Invoice").assertIsDisplayed()
        composeRule.onNodeWithText("Asha").assertIsDisplayed()
        composeRule.onNodeWithText("Vikram").assertDoesNotExist()
    }

    private fun verifySecurityResetClearsSearchAndInboxFilters(
        sim1UnreadDraft: InboxThreadSummary,
        sim2Read: InboxThreadSummary,
        onTriggerSecurityReset: () -> Unit,
        onSelectSection: (PrimarySectionTab) -> Unit,
    ) {
        composeRule.runOnIdle { onTriggerSecurityReset() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Invoice").assertDoesNotExist()
        composeRule.onNodeWithTag("offline_search_results").assertDoesNotExist()

        composeRule.runOnIdle { onSelectSection(PrimarySectionTab.MESSAGES) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP).assertIsOff()
        composeRule.onNodeWithTag(InboxTestTags.DRAFTS_FILTER_CHIP).assertIsOff()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim1UnreadDraft.threadKey)).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow(sim2Read.threadKey)).assertIsDisplayed()
    }

    private fun sampleSearchMetaRecords(): List<MessageMetaRecord> =
        listOf(
            MessageMetaRecord(
                messageMetaId = 701L,
                threadId = 701L,
                address = "+1555000701",
                protocol = MessageProtocol.SMS,
                providerMessageId = 701L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_700_000_000_701L,
                isRead = false,
                displayTitle = "Asha",
                previewSummary = "Invoice payment link",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            ),
            MessageMetaRecord(
                messageMetaId = 702L,
                threadId = 702L,
                address = "+1555000702",
                protocol = MessageProtocol.SMS,
                providerMessageId = 702L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
                timestampMillis = 1_700_000_000_702L,
                isRead = true,
                displayTitle = "Vikram",
                previewSummary = "Weekend dinner",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            ),
        )

    private fun sampleThread(
        threadId: Long,
        title: String,
        unreadCount: Int = 0,
        draftPreview: String? = null,
        senderAddress: String = "+1555000$threadId",
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$threadId",
            threadId = threadId,
            senderAddress = senderAddress,
            displayTitle = title,
            avatarInitials = title.take(1),
            snippet = "Latest message from $title",
            timestampEpochMs = 1_700_000_000_000L + threadId * 1_000L,
            formattedTimestamp = "10:00 AM",
            unreadCount = unreadCount,
            isMms = false,
            category = SmsCategory.PERSONAL,
            draftPreview = draftPreview,
            hasDraft = draftPreview != null,
        )
}
