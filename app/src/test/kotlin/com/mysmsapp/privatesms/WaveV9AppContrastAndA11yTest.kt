package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.feature.inbox.InboxSimColorResolver
import org.junit.Assert.assertEquals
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
class WaveV9AppContrastAndA11yTest {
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
    fun `InboxSimColorResolver guarantees WCAG 2_2 AA contrast across Light Dark and AMOLED for slots 1-4 and extreme tints`() {
        val capturedSchemes = LinkedHashMap<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
                MySmsTheme(themePreference = pref, dynamicColor = false) {
                    capturedSchemes[pref] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        val themes =
            listOf(
                Triple("Light", capturedSchemes.getValue(ThemePreference.LIGHT).first.surface, false),
                Triple("Dark", capturedSchemes.getValue(ThemePreference.DARK).first.surface, true),
                Triple("AMOLED", capturedSchemes.getValue(ThemePreference.AMOLED).first.surface, true),
            )
        val extremeTints =
            listOf<Int?>(
                null,
                0xFFFFFFFF.toInt(), // Pure white
                0xFF000000.toInt(), // Pure black
                0xFFFFFF00.toInt(), // Neon yellow
                0xFF80DEEA.toInt(), // Pastel cyan
                0xFF9E9E9E.toInt(), // Low-contrast mid gray
                0xFF1E88E5.toInt(), // Material blue
            )

        for ((themeName, surface, isDark) in themes) {
            for (slotIdx in 0..3) {
                for (tint in extremeTints) {
                    val sim =
                        ActiveSimSlot(
                            subscriptionId = 100 + slotIdx,
                            simSlotIndex = slotIdx,
                            displayName = "Carrier ${slotIdx + 1}",
                            carrierName = "Carrier ${slotIdx + 1}",
                            iconTintArgb = tint,
                        )
                    val resolved =
                        InboxSimColorResolver.resolveColorsForSim(
                            sim = sim,
                            isDarkTheme = isDark,
                            surfaceColor = surface,
                        )
                    assertSimColorsMeetContrast("$themeName slot ${slotIdx + 1} tint=$tint", resolved, surface)
                }

                val labelResolved =
                    InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                        simBadgeLabel = "SIM ${slotIdx + 1}",
                        isDarkTheme = isDark,
                        surfaceColor = surface,
                    )
                assertNotNull(labelResolved)
                assertSimColorsMeetContrast("$themeName label SIM ${slotIdx + 1}", labelResolved!!, surface)
            }
        }
    }

    private fun assertSimColorsMeetContrast(
        label: String,
        resolved: SimChipColors,
        surface: androidx.compose.ui.graphics.Color,
    ) {
        val textRatio = SimColorResolver.contrastRatio(resolved.contentColor, resolved.containerColor)
        val borderRatio = SimColorResolver.contrastRatio(resolved.borderColor, surface)
        assertTrue("$label text contrast $textRatio < 4.5", textRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO)
        assertTrue("$label border contrast $borderRatio < 3.0", borderRatio >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO)
    }

    @Test
    fun `InboxDualSimFilterRow unselected border and MoveToScopeOptionCard selected border meet 3_0 non-text contrast`() {
        val capturedSchemes = LinkedHashMap<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
                MySmsTheme(themePreference = pref, dynamicColor = false) {
                    capturedSchemes[pref] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        val (lightScheme, lightExt) = capturedSchemes.getValue(ThemePreference.LIGHT)
        val (darkScheme, darkExt) = capturedSchemes.getValue(ThemePreference.DARK)
        val (amoledScheme, amoledExt) = capturedSchemes.getValue(ThemePreference.AMOLED)
        val pairs =
            listOf(
                Triple("Light controlBorder", lightExt.controlBorder, lightScheme.surfaceContainerLow),
                Triple("Dark controlBorder", darkExt.controlBorder, darkScheme.surfaceContainerLow),
                Triple("AMOLED controlBorder", amoledExt.controlBorder, amoledScheme.surfaceContainerLow),
                Triple("Light primary", lightScheme.primary, lightScheme.surface),
                Triple("Dark primary", darkScheme.primary, darkScheme.surface),
                Triple("AMOLED primary", amoledScheme.primary, amoledScheme.surface),
            )
        for ((label, borderColor, bgColor) in pairs) {
            val ratio = SimColorResolver.contrastRatio(borderColor, bgColor)
            assertTrue(
                "$label contrast $ratio < 3.0",
                ratio >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            )
        }
    }

    @Test
    fun `RecentOtpCard enforces 48dp bounds Role Button and senderDescription when clickable`() {
        val nowMs = 1_770_000_000_000L
        val item =
            RecentOtpItem(
                threadKey = "otp_clickable",
                senderTitle = "HDFC Bank",
                code = "482910",
                receivedEpochMs = nowMs - 30_000L,
                isExpired = false,
                isUnread = true,
                threadId = 42L,
                senderAddress = "AX-HDFCBK",
            )
        var openClicks = 0

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsStrip(
                    items = listOf(item),
                    nowEpochMs = nowMs,
                    onCopyOtp = {},
                    onOpenOtpThread = { openClicks++ },
                )
            }
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedOpenLabel = context.getString(R.string.recent_otps_open_thread_label)
        val expectedSenderCd = context.getString(R.string.recent_otps_sender_cd, "HDFC Bank")

        val senderNode =
            composeRule
                .onNodeWithTag(RecentOtpsTestTags.senderTarget("otp_clickable"))
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(Role.Button, senderNode.config.getOrNull(SemanticsProperties.Role))
        val senderClickAction = senderNode.config.getOrNull(SemanticsActions.OnClick)
        assertNotNull("Sender target must expose OnClick action", senderClickAction)
        assertEquals(expectedOpenLabel, senderClickAction?.label)
        assertEquals(
            listOf(expectedSenderCd),
            senderNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val codeNode =
            composeRule
                .onNodeWithTag(RecentOtpsTestTags.codeTarget("otp_clickable"))
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(Role.Button, codeNode.config.getOrNull(SemanticsProperties.Role))
        val codeClickAction = codeNode.config.getOrNull(SemanticsActions.OnClick)
        assertNotNull("Code target must expose OnClick action", codeClickAction)
        assertEquals(expectedOpenLabel, codeClickAction?.label)

        composeRule.onNodeWithTag(RecentOtpsTestTags.senderTarget("otp_clickable")).performClick()
        composeRule.onNodeWithTag(RecentOtpsTestTags.codeTarget("otp_clickable")).performClick()
        assertEquals(2, openClicks)
    }

    @Test
    fun `RecentOtpCard keeps sender and code non-interactive when onOpenOtpThread is null`() {
        val nowMs = 1_770_000_000_000L
        val item =
            RecentOtpItem(
                threadKey = "otp_static",
                senderTitle = "Stripe",
                code = "739201",
                receivedEpochMs = nowMs - 60_000L,
                isExpired = true,
                isUnread = false,
                threadId = 43L,
                senderAddress = "STRIPE",
            )

        composeRule.setContent {
            MySmsTheme {
                RecentOtpsStrip(
                    items = listOf(item),
                    nowEpochMs = nowMs,
                    onCopyOtp = {},
                    onOpenOtpThread = null,
                )
            }
        }

        val senderNode =
            composeRule
                .onNodeWithTag(RecentOtpsTestTags.senderTarget("otp_static"))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(senderNode.config.getOrNull(SemanticsProperties.Role))
        assertNull(senderNode.config.getOrNull(SemanticsActions.OnClick))

        val codeNode =
            composeRule
                .onNodeWithTag(RecentOtpsTestTags.codeTarget("otp_static"))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(codeNode.config.getOrNull(SemanticsProperties.Role))
        assertNull(codeNode.config.getOrNull(SemanticsActions.OnClick))
    }

    @Test
    fun `InboxDualSimFilterRow exposes Role RadioButton on all chips with zero Role Tab while category tabs keep Role Tab`() {
        val sim1 = ActiveSimSlot(subscriptionId = 10, simSlotIndex = 0, displayName = "Work", carrierName = "Work")
        val sim2 = ActiveSimSlot(subscriptionId = 20, simSlotIndex = 1, displayName = "Personal", carrierName = "Personal")
        val threadSim1 =
            InboxThreadSummary(
                threadKey = "sim1_thread",
                threadId = 11L,
                senderAddress = "+15551110001",
                displayTitle = "Work Sender",
                avatarInitials = "WS",
                snippet = "Hello",
                timestampEpochMs = 1_770_000_000_000L,
                formattedTimestamp = "10:00 AM",
                category = SmsCategory.PERSONAL,
                unreadCount = 0,
                isMms = false,
                isOtp = false,
                simBadgeLabel = "SIM 1",
            )

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "PrivateSMS",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(categorizedMessages = 1),
                    onOpenSettingsClick = {},
                    threads = listOf(threadSim1),
                    availableSims = listOf(sim1, sim2),
                )
            }
        }

        val allSimNode = composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ALL).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Role.RadioButton, allSimNode.config.getOrNull(SemanticsProperties.Role))

        val sim1Node = composeRule.onNodeWithTag(InboxTestTags.simFilterChip(10)).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Role.RadioButton, sim1Node.config.getOrNull(SemanticsProperties.Role))

        val sim2Node = composeRule.onNodeWithTag(InboxTestTags.simFilterChip(20)).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Role.RadioButton, sim2Node.config.getOrNull(SemanticsProperties.Role))

        val simRowNode = composeRule.onNodeWithTag(InboxTestTags.SIM_FILTER_ROW).assertIsDisplayed().fetchSemanticsNode()
        val descendantRoles =
            buildList {
                fun collect(node: androidx.compose.ui.semantics.SemanticsNode) {
                    node.config.getOrNull(SemanticsProperties.Role)?.let(::add)
                    node.children.forEach(::collect)
                }
                collect(simRowNode)
            }
        assertTrue("Zero Role.Tab nodes allowed inside InboxDualSimFilterRow", Role.Tab !in descendantRoles)
        assertEquals(3, descendantRoles.count { it == Role.RadioButton })

        // Verify inbox category tabs retain Role.Tab without regression.
        val allMessagesTabNode =
            composeRule
                .onNodeWithTag(InboxTestTags.filterChip(InboxFilterTab.ALL_MESSAGES))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(Role.Tab, allMessagesTabNode.config.getOrNull(SemanticsProperties.Role))
    }
}
