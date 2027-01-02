package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.UnavailableSystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.blocking.BatchBlockSendersResult
import com.mysmsapp.privatesms.feature.blocking.BlockRuleItem
import com.mysmsapp.privatesms.feature.blocking.BlockingRepository
import com.mysmsapp.privatesms.feature.blocking.BlockingRuleKind
import dagger.Lazy
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w360dp-h800dp-xxhdpi")
class WaveN855InboxBulkBlockActionTest {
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

    private fun thread(
        id: Long,
        senderAddress: String,
        displayTitle: String = senderAddress,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:$id",
            threadId = id,
            senderAddress = senderAddress,
            displayTitle = displayTitle,
            avatarInitials = displayTitle.take(1).ifBlank { "?" },
            snippet = "Sample message $id",
            timestampEpochMs = 1_750_000_000_000L - id * 1_000L,
            formattedTimestamp = "${id}m",
            category = SmsCategory.PROMOTIONS,
            unreadCount = 1,
            isMms = false,
        )

    private fun buildInMemoryBlockingRepository(db: PrivateSmsDatabase): BlockingRepository {
        val blockRuleDao = db.blockRuleDao()
        return BlockingRepository(
            blockRuleDao = blockRuleDao,
            passbookDao = db.passbookDao(),
            singleMessageOverrideDao = db.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(blockRuleDao, db.trustedSenderDao()),
            appMetadataDao = db.appMetadataDao(),
            vaultTrashDao = db.vaultTrashDao(),
            vaultTrashStateMachine = mockk<VaultTrashStateMachine>(relaxed = true),
            contactsResolver = EmptyContactsResolver,
            trustedSenderDao = db.trustedSenderDao(),
            telephonySyncReconciler = Lazy { mockk<TelephonySyncReconciler>(relaxed = true) },
            database = db,
            activeSimProvider = EmptyActiveSimProvider,
            systemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
            systemBlocklistSyncCoordinator =
                SystemBlocklistSyncCoordinator(
                    systemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
                    appMetadataDao = db.appMetadataDao(),
                    blockRuleDao = blockRuleDao,
                ),
        )
    }

    @Test
    fun selectionMode_showsBlockButtonWith48dpTargetAndDeduplicatesUniqueSendersInDialog() {
        val blockedBatches = mutableListOf<List<InboxThreadSummary>>()
        val threads =
            listOf(
                thread(1L, "+91 98201 44110", "Promo A"),
                thread(2L, "+919820144110", "Promo A Duplicate"),
                thread(3L, "AD-DEALS-P", "Mega Deals"),
            )
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    onOpenSettingsClick = {},
                    onBlockThreads = { blockedBatches += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Block 2 senders?").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Existing and future messages from these 2 unique senders will move to Blocked & Spam quarantine and be hidden from your inbox. No SMS messages will be deleted.",
            ).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CANCEL_BUTTON).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithText("3 selected").assertIsDisplayed()
        assertEquals(0, blockedBatches.size)

        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CONFIRM_BUTTON).assertHeightIsAtLeast(48.dp).performClick()

        assertEquals(1, blockedBatches.size)
        assertEquals(3, blockedBatches.single().size)
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    @Test
    fun selectionMode_disablesBlockButtonWhenOnlyBlankOrGroupMmsSelected() {
        val threads =
            listOf(
                thread(1L, "   ", "Blank Sender"),
                thread(2L, "+919820100001, +919820100002", "Family Group"),
                thread(3L, "+919820100003;+919820100004", "Work Group"),
            )
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    @Test
    fun selectionMode_mixedSelectionFiltersGroupAndBlankAndShowsExactSingleSenderCount() {
        val threads =
            listOf(
                thread(1L, "AD-SPAM-P", "Spammer"),
                thread(2L, "+919820100001, +919820100002", "Group MMS"),
                thread(3L, "", "Unknown"),
            )
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
            .assertIsEnabled()
            .performClick()

        composeRule.onNodeWithText("Block 1 sender?").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Existing and future messages from this sender will move to Blocked & Spam quarantine and be hidden from your inbox. No SMS messages will be deleted. 2 group chats cannot be blocked and will be skipped.",
            ).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h900dp-xxhdpi")
    fun selectionMode_wrapsBulkActionsAt320dpAnd200PercentFontScaleWithoutHorizontalScroll() {
        val threads =
            listOf(
                thread(1L, "+91 98201 44110", "Promo A"),
                thread(2L, "AD-DEALS-P", "Mega Deals"),
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(threads.size),
                        threads = threads,
                        onOpenSettingsClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.waitForIdle()

        val topBarBounds = composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).getUnclippedBoundsInRoot()
        val moreNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON)
        val moreBounds = moreNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected More button to stay within 320dp viewport without horizontal clipping",
            moreBounds.right <= topBarBounds.right + 1.dp,
        )

        moreNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val blockNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
        blockNode
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG).assertIsDisplayed()
    }

    @Test
    fun extractBlockableSenders_filtersBlankGroupAndPunctuationAndDeduplicatesNormalized() {
        val selection =
            InboxBulkBlockHelper.extractBlockableSenders(
                listOf(
                    thread(1L, "+91 98201-44110"),
                    thread(2L, "+919820144110"),
                    thread(3L, "ad-deals-p"),
                    thread(4L, "AD-DEALS-P"),
                    thread(5L, "   "),
                    thread(6L, "+919820100001, +919820100002"),
                    thread(7L, "+919820100003;+919820100004"),
                    thread(8L, "---"),
                ),
            )

        assertEquals(listOf("+91 98201-44110", "ad-deals-p"), selection.uniqueSenderAddresses)
        assertEquals(4, selection.skippedNonBlockableCount)
    }

    @Test
    fun bulkBlockExecutionAndUndoRollback_blocksNewSendersAndRevertsViaBlockingRepository() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val repo = buildInMemoryBlockingRepository(db)
                val disabledRuleId = "disabled-rule-1"
                db.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = disabledRuleId,
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "AD-OLD-P",
                        normalizedPattern = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, "AD-OLD-P"),
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                        isEnabled = false,
                    ),
                )

                val blockResult =
                    InboxBulkBlockHelper
                        .blockSenders(
                            senderAddresses = listOf("+919820144110", "AD-OLD-P"),
                            blockAction = { addresses -> repo.blockQuarantinedSenders(addresses) },
                            ioDispatcher = Dispatchers.Unconfined,
                        ).getOrThrow()

                assertEquals(1, blockResult.blockedCount)
                assertEquals(1, blockResult.reEnabledCount)
                assertEquals(2, blockResult.newlyActiveCount)
                assertEquals(0, blockResult.alreadyBlockedCount)

                val banner = InboxBulkBlockHelper.formatBlockResultBanner(context.resources, blockResult)
                assertEquals(
                    "Blocked 2 senders. Hidden from inbox and moved to quarantine; no messages deleted.",
                    banner.message,
                )
                assertFalse(banner.isError)
                assertTrue(banner.offerUndo)

                val rollback =
                    InboxBulkBlockHelper
                        .rollbackSenders(
                            createdRuleIds = blockResult.createdRuleIds,
                            reEnabledRuleIds = blockResult.reEnabledRuleIds,
                            removedTrustedSenders = blockResult.removedTrustedSenders,
                            rollbackAction = { created, reEnabled, removedTrusted ->
                                repo.rollbackBlockedSenders(created, reEnabled, removedTrusted)
                            },
                            ioDispatcher = Dispatchers.Unconfined,
                        ).getOrThrow()

                assertEquals(2, rollback.revertedCount)
                assertNull(db.blockRuleDao().getRuleById(blockResult.createdRuleIds.single()))
                val reDisabledRule = db.blockRuleDao().getRuleById(disabledRuleId)
                assertNotNull(reDisabledRule)
                assertFalse(reDisabledRule!!.isEnabled)
            } finally {
                db.close()
            }
        }

    @Test
    fun bulkBlockExecution_alreadyBlockedSkipsUndoAndMixedReportsAccurateCounts() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val repo = buildInMemoryBlockingRepository(db)
                repo.blockQuarantinedSenders(listOf("+919820144110"))

                val alreadyOnly = repo.blockQuarantinedSenders(listOf("+919820144110"))
                val alreadyBanner = InboxBulkBlockHelper.formatBlockResultBanner(context.resources, alreadyOnly)
                assertEquals(0, alreadyOnly.newlyActiveCount)
                assertEquals(1, alreadyOnly.alreadyBlockedCount)
                assertEquals("1 selected sender is already blocked.", alreadyBanner.message)
                assertFalse(alreadyBanner.isError)
                assertFalse(alreadyBanner.offerUndo)

                val mixed = repo.blockQuarantinedSenders(listOf("+919820144110", "AD-DEALS-P"))
                val mixedBanner =
                    InboxBulkBlockHelper.formatBlockResultBanner(
                        resources = context.resources,
                        result = mixed,
                        skippedNonBlockableCount = 2,
                    )
                assertEquals(1, mixed.newlyActiveCount)
                assertEquals(1, mixed.alreadyBlockedCount)
                assertEquals(
                    "Blocked 1 sender (1 already blocked). Hidden from inbox and moved to quarantine; no messages deleted. Skipped 2 group chats.",
                    mixedBanner.message,
                )
                assertFalse(mixedBanner.isError)
                assertTrue(mixedBanner.offerUndo)

                val noneBlockable =
                    InboxBulkBlockHelper.formatBlockResultBanner(
                        context.resources,
                        BatchBlockSendersResult(0, 0, 0, skippedInvalidCount = 2),
                    )
                assertEquals("No blockable single-sender addresses selected.", noneBlockable.message)
                assertTrue(noneBlockable.isError)
                assertFalse(noneBlockable.offerUndo)
            } finally {
                db.close()
            }
        }

    @Test
    fun selectionMode_trustedSenderAndGroupSelection_warnsInDialogAndReportsUntrustedAndSkippedInBanner() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val threads =
            listOf(
                thread(1L, "AD-HDFCBK", "HDFC Bank"),
                thread(2L, "+919820100001, +919820100002", "Family Group"),
            )
        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    trustedSenders = listOf("HDFCBK"),
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).performTouchInput { longClick() }
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON).performClick()

        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Existing and future messages from this sender will move to Blocked & Spam quarantine and be hidden from your inbox. No SMS messages will be deleted. 1 selected sender is in Trusted Senders and will be removed from Trusted Senders. 1 group chat cannot be blocked and will be skipped.",
            ).assertIsDisplayed()

        val banner =
            InboxBulkBlockHelper.formatBlockResultBanner(
                resources = context.resources,
                result =
                    BatchBlockSendersResult(
                        blockedCount = 1,
                        reEnabledCount = 0,
                        alreadyBlockedCount = 0,
                        skippedInvalidCount = 0,
                        createdRuleIds = listOf("rule-1"),
                        removedTrustedSenders = listOf("HDFCBK"),
                    ),
                skippedNonBlockableCount = 1,
            )
        assertEquals(
            "Blocked 1 sender. Hidden from inbox and moved to quarantine; no messages deleted. Removed 1 sender from Trusted Senders. Skipped 1 group chat.",
            banner.message,
        )
        assertTrue(banner.offerUndo)
    }

    private fun senderRuleItem(
        ruleId: String,
        pattern: String,
    ): BlockRuleItem =
        BlockRuleItem(
            ruleId = ruleId,
            type = BlockRuleType.SENDER,
            pattern = pattern,
            createdAtEpochMillis = 1_000L,
            kind = BlockingRuleKind.SENDER,
            isEnabled = true,
        )

    private fun searchMessageRecord(
        id: Long,
        address: String,
        title: String,
        summary: String,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = id,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = 100L + id,
            storageState = MessageStorageState.PROVIDER_BACKED,
            originBeforeTrash = null,
            timestampMillis = id * 1_000L,
            isRead = false,
            displayTitle = title,
            previewSummary = summary,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    @Test
    fun inboxBlockedSenderFilter_hidesBlockedSingleSendersUpdatesUnreadAndArchivedAndRestoresOnUndo() {
        val threads =
            listOf(
                thread(1L, "+91 98201 44110", "Spammer One").copy(unreadCount = 2),
                thread(2L, "AD-BANK-P", "Trusted Bank").copy(unreadCount = 1),
                thread(3L, "+919820100001, +919820100002", "Family Group").copy(unreadCount = 1),
                thread(4L, "AD-ARCHIVED", "Archived Spam").copy(isArchived = true, unreadCount = 1),
            )
        var activeFilter by mutableStateOf(InboxBlockedSenderFilter.EMPTY)

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(threads.size),
                    threads = threads,
                    blockedSenderFilter = activeFilter,
                    onOpenSettingsClick = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).assertIsDisplayed()

        composeRule.runOnUiThread {
            activeFilter =
                InboxBlockedSenderFilter.compile(
                    rules =
                        listOf(
                            senderRuleItem("r1", "+919820144110"),
                            senderRuleItem("r2", "AD-BANK-P"),
                            senderRuleItem("r3", "AD-ARCHIVED"),
                        ),
                    trustedSenders = listOf("AD-BANK-P"),
                )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:2")).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:3")).assertIsDisplayed()
        composeRule.onNodeWithText("Unread (2)").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ARCHIVED)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:4")).assertDoesNotExist()

        composeRule.runOnUiThread {
            activeFilter = InboxBlockedSenderFilter.EMPTY
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:4")).assertIsDisplayed()
        composeRule
            .onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:1")).assertIsDisplayed()
        composeRule.onNodeWithText("Unread (4)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun inboxBlockedSenderFilter_filtersSearchMessagesAndRespectsTrustedSenders() {
        val activeFilter =
            InboxBlockedSenderFilter.compile(
                rules =
                    listOf(
                        senderRuleItem("r1", "+919820144110"),
                        senderRuleItem("r2", "AD-BANK-P"),
                    ),
                trustedSenders = listOf("AD-BANK-P"),
            )
        val searchMessages =
            listOf(
                searchMessageRecord(1L, "+91 98201 44110", "Spammer One", "Promo"),
                searchMessageRecord(2L, "AD-BANK-P", "Trusted Bank", "Statement"),
            )
        assertEquals(listOf(2L), activeFilter.filterVisibleSearchMessages(searchMessages).map { it.messageMetaId })
        assertEquals(
            listOf(1L, 2L),
            InboxBlockedSenderFilter.EMPTY.filterVisibleSearchMessages(searchMessages).map { it.messageMetaId },
        )
    }
}
