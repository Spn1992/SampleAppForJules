package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveR5AppUxPolishA11yL10nTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val activityInfo =
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = context.packageName
            }
        shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
    }

    @Test
    fun inboxUnreadFilterAndCategoryChips_exposeAccurateRolesAndToggleableSemantics() {
        val threads = listOf(sampleThread(unreadCount = 2))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(1),
                                    threads = threads,
                                    onOpenSettingsClick = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            val unreadChip = composeRule.onNodeWithTag(InboxTestTags.UNREAD_FILTER_CHIP)
            unreadChip.performScrollTo()
            unreadChip.assertHeightIsAtLeast(48.dp)
            unreadChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            unreadChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            unreadChip.performClick()
            composeRule.waitForIdle()
            unreadChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

            val allTab = composeRule.onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES))
            allTab.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            allTab.assertIsSelected()
        }
    }

    @Test
    fun inboxErrorBannerAndSortingProgress_exposeLiveRegionAndActionableRetry() {
        var retryTapped = false
        val threads =
            listOf(
                sampleThread(
                    threadKey = "mms_err",
                    displayTitle = "Alex Rivera",
                    isMms = true,
                    mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
                ),
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var rootView: View? = null
            scenario.onActivity { activity ->
                val view =
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.SortingInBackground(processedMessages = 50, totalMessages = 200),
                                    threads = threads,
                                    statusBannerMessage = "Could not retry MMS download. Try again.",
                                    statusBannerIsError = true,
                                    statusBannerActionLabel = "Retry",
                                    onStatusBannerAction = { retryTapped = true },
                                    onOpenSettingsClick = {},
                                )
                            }
                        }
                    }
                rootView = view
                activity.setContentView(view)
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(InboxTestTags.VAULT_STATUS_BANNER)
                .assertIsDisplayed()
            composeRule
                .onNode(
                    hasAnyAncestor(hasTestTag(InboxTestTags.VAULT_STATUS_BANNER)) and
                        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
                ).assertIsDisplayed()
            composeRule
                .onNodeWithContentDescription("Sorting messages in the background")
                .assertIsDisplayed()
            captureScreenshot(scenario, rootView, "/tmp/wave_r5_inbox_error_banner.png")

            composeRule.onNodeWithTag("inbox_status_banner_action").assertHeightIsAtLeast(48.dp).performClick()
            assertTrue(retryTapped)
        }
    }

    @Test
    fun inboxSelectionMode_backHandlerExitsSelectionCleanly() {
        val thread = sampleThread(threadKey = "sel_1", displayTitle = "Jordan Lee")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(1),
                                    threads = listOf(thread),
                                    onOpenSettingsClick = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(InboxTestTags.threadRow(thread.threadKey)).performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
        }
    }

    @Test
    fun inboxEmptyState_usesPlainLanguageHeadingAndButtonRole() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var rootView: View? = null
            scenario.onActivity { activity ->
                val view =
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                InboxHomeScreen(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(0),
                                    defaultInboxTab = InboxFilterTab.TRANSACTIONS,
                                    threads = emptyList(),
                                    onOpenSettingsClick = {},
                                )
                            }
                        }
                    }
                rootView = view
                activity.setContentView(view)
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithText("No conversations in Transactions")
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            composeRule
                .onNodeWithText("Incoming SMS and MMS messages on this device appear here automatically.")
                .assertIsDisplayed()
            composeRule
                .onNodeWithText("View All Messages")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            captureScreenshot(scenario, rootView, "/tmp/wave_r5_empty_state.png")
        }
    }

    @Test
    fun moveToBottomSheet_at200PercentFontScale_scrollsAndExposesRadioRoles() {
        var confirmedCategory: SmsCategory? = null
        var confirmedScope: RuleScope? = null
        val thread = sampleThread(threadKey = "move_1", displayTitle = "HDFC Bank")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                val base = LocalDensity.current
                                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                                    InboxMoveToBottomSheet(
                                        targetThreads = listOf(thread),
                                        onDismiss = {},
                                        onConfirmMove = { cat, scope ->
                                            confirmedCategory = cat
                                            confirmedScope = scope
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Move HDFC Bank").assertIsDisplayed()
            composeRule.onNodeWithText("Apply to").assertIsDisplayed()
            val transactionsOption = composeRule.onNodeWithTag(InboxTestTags.moveToCategoryOption(SmsCategory.TRANSACTIONS))
            transactionsOption.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            transactionsOption.performScrollTo().performClick()
            composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_SCOPE_SIMILAR).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
            )

            composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performScrollTo().performClick()
            assertEquals(SmsCategory.TRANSACTIONS, confirmedCategory)
            assertEquals(RuleScope.SIMILAR_MESSAGES, confirmedScope)
        }
    }

    @Test
    fun retryMmsBadge_invokesCallbackAndDisablesWhenDownloading() {
        var retriedKey: String? = null
        val thread =
            sampleThread(
                threadKey = "mms_retry_1",
                isMms = true,
                mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
            )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                MainWorkspaceShell(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(1),
                                    activeSection = PrimarySectionTab.MESSAGES,
                                    onSelectSection = {},
                                    onOpenSettingsClick = {},
                                    threads = listOf(thread),
                                    retryingMmsThreadKeys = emptySet(),
                                    onRetryMmsClick = { retriedKey = it.threadKey },
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.retryMmsBadge(thread.threadKey)).performClick()
            assertEquals("mms_retry_1", retriedKey)

            scenario.onActivity { activity ->
                activity.setContentView(
                    ComposeView(activity).apply {
                        setContent {
                            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                                MainWorkspaceShell(
                                    appName = "PrivateSMS",
                                    isSmsRoleHeld = true,
                                    sortingState = InboxSortingState.UpToDate(1),
                                    activeSection = PrimarySectionTab.MESSAGES,
                                    onSelectSection = {},
                                    onOpenSettingsClick = {},
                                    threads = listOf(thread),
                                    retryingMmsThreadKeys = setOf(thread.threadKey),
                                    onRetryMmsClick = {},
                                )
                            }
                        }
                    },
                )
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(InboxTestTags.retryMmsBadge(thread.threadKey)).assertIsNotEnabled()
            composeRule.onNodeWithText("Downloading…").assertIsDisplayed()
        }
    }

    @Test
    fun localizedPluralsAndFinanceMessages_resolveProperGrammarWithoutJargon() {
        val res = context.resources
        assertEquals("Pinned 1 conversation.", res.getQuantityString(R.plurals.inbox_feedback_pinned_conversations, 1, 1))
        assertEquals("Pinned 3 conversations.", res.getQuantityString(R.plurals.inbox_feedback_pinned_conversations, 3, 3))
        assertEquals("1 unread message", res.getQuantityString(R.plurals.inbox_unread_messages_cd, 1, 1))
        assertEquals("5 unread messages", res.getQuantityString(R.plurals.inbox_unread_messages_cd, 5, 5))
        assertEquals(
            "Moved 1 conversation to Banking and saved rule.",
            res.getQuantityString(R.plurals.inbox_feedback_moved_category, 1, 1, "Banking"),
        )
        assertEquals(
            "Moved 2 conversations to Banking and saved rule.",
            res.getQuantityString(R.plurals.inbox_feedback_moved_category, 2, 2, "Banking"),
        )

        val biometricMessages = PassbookBiometricMessages.from(context)
        assertEquals("Device lock verification cancelled. Try again.", biometricMessages.recoverCancelled)
        assertEquals("Biometrics failed. Set a Finance PIN instead.", biometricMessages.enableFailed)
        assertFalse(context.getString(R.string.inbox_empty_default_subtitle).contains("Android Telephony"))
    }

    private fun sampleThread(
        threadKey: String = "thread_1",
        displayTitle: String = "Taylor Morgan",
        unreadCount: Int = 0,
        isMms: Boolean = false,
        mmsDownloadState: MmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = threadKey,
            threadId = 101L,
            senderAddress = "+15551234567",
            displayTitle = displayTitle,
            avatarInitials = "TM",
            snippet = "See you at 5pm for coffee",
            formattedTimestamp = "2:30 PM",
            timestampEpochMs = 1_796_405_000_000L,
            category = SmsCategory.PERSONAL,
            unreadCount = unreadCount,
            isMms = isMms,
            mmsDownloadState = mmsDownloadState,
        )

    private fun captureScreenshot(
        scenario: ActivityScenario<ComponentActivity>,
        view: View?,
        outputPath: String,
    ) {
        if (view == null) return
        scenario.onActivity {
            val width = view.width.coerceAtLeast(1)
            val height = view.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            FileOutputStream(File(outputPath)).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bitmap.recycle()
        }
    }
}
