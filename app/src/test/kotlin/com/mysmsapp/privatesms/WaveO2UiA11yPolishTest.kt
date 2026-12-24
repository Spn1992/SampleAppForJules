package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.UnlockGuideTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveO2UiA11yPolishTest {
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
    fun mainWorkspaceShellBackHandlerReturnsToMessagesFromNonMessageTabs() {
        var activeSection by mutableStateOf(PrimarySectionTab.REMINDERS)

        val emptyMessagesFlow = MutableStateFlow(emptyList<MessageMetaRecord>())

        composeRule.setContent {
            MySmsTheme {
                MainWorkspaceShell(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    activeSection = activeSection,
                    onSelectSection = { activeSection = it },
                    visibleInboxMessagesFlow = emptyMessagesFlow,
                    remindersContent = {},
                    onOpenSettingsClick = {},
                )
            }
        }

        for (tab in listOf(PrimarySectionTab.REMINDERS, PrimarySectionTab.FINANCE, PrimarySectionTab.SEARCH)) {
            composeRule.runOnUiThread { activeSection = tab }
            composeRule.waitForIdle()
            composeRule.runOnUiThread {
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitForIdle()
            assertEquals("Back from $tab must return to MESSAGES", PrimarySectionTab.MESSAGES, activeSection)
        }
    }

    @Test
    fun recentOtpsStripSenderAndCodeMeet48dpTouchTargetAndExposeButtonRole() {
        val now = 1_760_000_000_000L
        val item =
            RecentOtpItem(
                threadKey = "otp_1",
                senderTitle = "Bank",
                code = "482910",
                receivedEpochMs = now - 60_000L,
                isExpired = false,
                isUnread = true,
                threadId = 10L,
                senderAddress = "VM-BANK",
            )

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsStrip(
                    items = listOf(item),
                    nowEpochMs = now,
                    onCopyOtp = {},
                    onOpenOtpThread = {},
                )
            }
        }

        val senderTag = RecentOtpsTestTags.senderTarget("otp_1")
        val codeTag = RecentOtpsTestTags.codeTarget("otp_1")

        composeRule.onNodeWithTag(senderTag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(codeTag).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        val senderRole = composeRule.onNodeWithTag(senderTag).fetchSemanticsNode().config[SemanticsProperties.Role]
        val codeRole = composeRule.onNodeWithTag(codeTag).fetchSemanticsNode().config[SemanticsProperties.Role]
        assertEquals(Role.Button, senderRole)
        assertEquals(Role.Button, codeRole)
    }

    @Test
    fun inboxDualSimFilterRowUsesConsistentRadioButtonRoleAcrossAllChips() {
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "SIM 1", carrierName = "Jio"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "SIM 2", carrierName = "Airtel"),
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    threads = emptyList(),
                    availableSims = sims,
                    onOpenSettingsClick = {},
                )
            }
        }

        val allRole = composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ALL).fetchSemanticsNode().config[SemanticsProperties.Role]
        val sim1Role = composeRule.onNodeWithTag(InboxTestTags.simFilterChip(1)).fetchSemanticsNode().config[SemanticsProperties.Role]
        val sim2Role = composeRule.onNodeWithTag(InboxTestTags.simFilterChip(2)).fetchSemanticsNode().config[SemanticsProperties.Role]
        assertEquals(Role.RadioButton, allRole)
        assertEquals(Role.RadioButton, sim1Role)
        assertEquals(Role.RadioButton, sim2Role)
    }

    @Test
    fun nonTextContrastMeets3To1AcrossLightDarkAndAmoledThemes() {
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        val captured = mutableMapOf<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()

        composeRule.setContent {
            for (pref in themes) {
                MySmsTheme(themePreference = pref) {
                    captured[pref] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        for (pref in themes) {
            val (scheme, extended) = captured.getValue(pref)
            // 1. InboxDualSimFilterRow unselected border (extended.controlBorder) vs surfaceContainerLow
            val simBorderRatio = contrastRatio(extended.controlBorder, scheme.surfaceContainerLow)
            assertTrue(
                "SIM chip unselected border contrast in $pref must be >= 3.0 (was $simBorderRatio)",
                simBorderRatio >= 3.0,
            )

            // 2. MoveToScopeOptionCard selected border (scheme.primary) vs selected container & outer surface
            val selectedContainer = scheme.secondaryContainer.copy(alpha = 0.65f).compositeOver(scheme.surface)
            val scopeBorderVsContainer = contrastRatio(scheme.primary, selectedContainer)
            val scopeBorderVsSurface = contrastRatio(scheme.primary, scheme.surface)
            assertTrue(
                "MoveToScopeOptionCard selected border vs container in $pref must be >= 3.0 (was $scopeBorderVsContainer)",
                scopeBorderVsContainer >= 3.0,
            )
            assertTrue(
                "MoveToScopeOptionCard selected border vs surface in $pref must be >= 3.0 (was $scopeBorderVsSurface)",
                scopeBorderVsSurface >= 3.0,
            )
        }
    }

    @Test
    fun inboxTopHeaderAt320dpAnd200PercentFontScaleDoesNotClipOrOverlap() {
        val promoUnread =
            InboxThreadSummary(
                threadKey = "thread:1",
                threadId = 1L,
                senderAddress = "SHOP",
                displayTitle = "Shop Deals",
                avatarInitials = "SD",
                snippet = "Save 20% today",
                timestampEpochMs = 1_760_000_000_000L,
                formattedTimestamp = "10:00 AM",
                category = SmsCategory.PROMOTIONS,
                unreadCount = 2,
                isMms = false,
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
                        sortingState = InboxSortingState.UpToDate(1),
                        threads = listOf(promoUnread),
                        defaultInboxTab = InboxFilterTab.PROMOTIONS,
                        onOpenSettingsClick = {},
                        onOpenVaultAndRecycleBinClick = {},
                    )
                }
            }
        }

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val maxRight = rootBounds.right

        val titleNode = composeRule.onNodeWithText("MySMSApp").assertIsDisplayed().fetchSemanticsNode()
        val offlineBadgeNode =
            composeRule.onNodeWithTag(UnlockGuideTestTags.OFFLINE_BADGE).assertIsDisplayed().fetchSemanticsNode()
        val markAllReadNode =
            composeRule.onNodeWithTag(InboxTestTags.MARK_ALL_READ_BUTTON).assertIsDisplayed().fetchSemanticsNode()
        val moreMenuNode =
            composeRule.onNodeWithTag(InboxTestTags.MORE_MENU_BUTTON).assertIsDisplayed().fetchSemanticsNode()

        val headerNodes = listOf(titleNode, offlineBadgeNode, markAllReadNode, moreMenuNode)

        for (node in headerNodes) {
            val b = node.boundsInRoot
            assertTrue("Node bounds must have positive width: $b", b.width > 0f)
            assertTrue("Node bounds must have positive height: $b", b.height > 0f)
            assertTrue("Node left must not clip past 0: $b", b.left >= -1f)
            assertTrue("Node right ($b) must not clip past root right ($maxRight)", b.right <= maxRight + 1f)
        }
        assertTrue(
            "Mark all read and More menu should remain on the same top bar row",
            kotlin.math.abs(markAllReadNode.boundsInRoot.center.y - moreMenuNode.boundsInRoot.center.y) <= 4f,
        )
        assertTrue(
            "OfflinePrivateBadge should sit below the title row",
            offlineBadgeNode.boundsInRoot.top >= titleNode.boundsInRoot.bottom - 2f,
        )
    }

    private fun contrastRatio(
        fg: Color,
        bg: Color,
    ): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
