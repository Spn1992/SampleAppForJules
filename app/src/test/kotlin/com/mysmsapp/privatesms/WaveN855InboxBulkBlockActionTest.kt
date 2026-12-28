package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.UnavailableSystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.blocking.BatchBlockSendersResult
import com.mysmsapp.privatesms.feature.blocking.BlockingRepository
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
                "Future messages from these 2 unique senders will move to Blocked & Spam quarantine. No SMS messages will be deleted.",
            ).assertIsDisplayed()

        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CANCEL_BUTTON).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag(InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithText("3 selected").assertIsDisplayed()
        assertEquals(0, blockedBatches.size)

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
        composeRule
            .onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
            .assertIsEnabled()
            .performClick()

        composeRule.onNodeWithText("Block 1 sender?").assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Future messages from this sender will move to Blocked & Spam quarantine. No SMS messages will be deleted.",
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
        val pinBounds = composeRule.onNodeWithTag(InboxTestTags.SELECTION_PIN_BUTTON).getUnclippedBoundsInRoot()
        val blockNode = composeRule.onNodeWithTag(InboxTestTags.SELECTION_BLOCK_BUTTON)
        val blockBounds = blockNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected Block button to wrap below Pin button at 320dp and 200% font scale",
            blockBounds.top >= pinBounds.bottom,
        )
        assertTrue(
            "Expected Block button to stay within 320dp viewport without horizontal clipping",
            blockBounds.right <= topBarBounds.right + 1.dp,
        )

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
                assertEquals("Blocked 2 senders. Moved to quarantine; no messages deleted.", banner.message)
                assertFalse(banner.isError)
                assertTrue(banner.offerUndo)

                val rollback =
                    InboxBulkBlockHelper
                        .rollbackSenders(
                            createdRuleIds = blockResult.createdRuleIds,
                            reEnabledRuleIds = blockResult.reEnabledRuleIds,
                            rollbackAction = { created, reEnabled ->
                                repo.rollbackBlockedSenders(created, reEnabled)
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
                val mixedBanner = InboxBulkBlockHelper.formatBlockResultBanner(context.resources, mixed)
                assertEquals(1, mixed.newlyActiveCount)
                assertEquals(1, mixed.alreadyBlockedCount)
                assertEquals("Blocked 1 sender (1 already blocked).", mixedBanner.message)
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
}
