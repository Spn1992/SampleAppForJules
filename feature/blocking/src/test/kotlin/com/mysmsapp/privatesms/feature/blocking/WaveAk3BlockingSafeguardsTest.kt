package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk3BlockingSafeguardsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun restoreQuarantinedMessage_preservesBroadKeywordRuleAndExcludesMessageFromQuarantine() =
        runBlocking {
            val now = 1_700_000_000_000L
            repository.addRule(BlockRuleType.KEYWORD, "lottery")
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms-kw-1",
                        senderAddress = "+919876543210",
                        previewBody = "You won a lottery prize!",
                        timestampEpochMillis = now,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )

            val initialQuarantined = repository.observeQuarantinedMessages().first()
            assertEquals(1, initialQuarantined.size)

            repository.restoreQuarantinedMessage(initialQuarantined.first())
            val remainingRules = repository.observeRules().first()
            assertEquals(1, remainingRules.size)
            assertEquals(BlockRuleType.KEYWORD, remainingRules.first().type)

            val afterRestore = repository.observeQuarantinedMessages().first()
            assertTrue("Restored message should be excluded from quarantine", afterRestore.isEmpty())
            val override =
                database
                    .singleMessageOverrideDao()
                    .getAllOverrides()
                    .firstOrNull { it.messageId == "sms-kw-1" }
            assertEquals(SmsCategory.PERSONAL.name, override?.targetCategory)
        }

    @Test
    fun report1909_blankDraftDisablesSendButton_andShowsErrorBannerInsideModal() {
        var sendClicked = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft =
                                        Report1909Draft(
                                            senderAddress = "   ",
                                            messageExcerpt = "",
                                        ),
                                    errorMessage = "Enter both the spam sender and complaint description before reporting to 1909.",
                                ),
                        ),
                    onConfirmSendReport1909 = { sendClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("report_1909_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_confirm_send_button").assertIsNotEnabled()
        assertFalse(sendClicked)
    }

    @Test
    fun report1909_validDraftEnablesSendButton() {
        var sendClicked = false
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft =
                                        Report1909Draft(
                                            senderAddress = "VM-SPAMCO-P",
                                            messageExcerpt = "Unsolicited loan offer",
                                        ),
                                ),
                        ),
                    onConfirmSendReport1909 = { sendClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("report_1909_confirm_send_button").assertIsEnabled().performClick()
        assertTrue(sendClicked)
    }

    @Test
    fun destructiveDeleteDialogs_cancelLeavesRuleAndMessageIntact() {
        val sampleRule =
            BlockRuleItem(
                ruleId = "r-cancel",
                type = BlockRuleType.SENDER,
                pattern = "+919999999999",
                createdAtEpochMillis = 1_700_000_000_000L,
            )
        var removedRuleId: String? = null
        var uiState by mutableStateOf(
            BlockingUiState(
                selectedTab = BlockingTab.BLOCK_RULES,
                contentState = BlockingContentState.Populated(listOf(sampleRule)),
            ),
        )
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state = uiState,
                    onRequestRemoveRule = { rule ->
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.ConfirmDeleteRule(rule))
                    },
                    onDismissRemoveRule = {
                        uiState = uiState.copy(activeOverlay = BlockingOverlayState.None)
                    },
                    onRemoveRule = { removedRuleId = it },
                )
            }
        }

        composeRule.onNodeWithTag("remove_block_rule_r-cancel").performClick()
        composeRule.onNodeWithTag("blocking_confirm_delete_rule_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_confirm_delete_rule_cancel").performClick()
        assertNull(removedRuleId)
    }

    @Test
    fun unknownSenderQuarantineCard_exposesRowLevelSwitchSemantics() {
        var selectedMode: UnknownSenderQuarantineMode? = null
        composeRule.setContent {
            MySmsTheme {
                UnknownSenderQuarantineCard(
                    mode = UnknownSenderQuarantineMode.OFF,
                    onSelectMode = { selectedMode = it },
                )
            }
        }

        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_OFF")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("blocking_unknown_sender_mode_LINKS_ONLY")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()
        assertEquals(UnknownSenderQuarantineMode.LINKS_ONLY, selectedMode)
    }
}
