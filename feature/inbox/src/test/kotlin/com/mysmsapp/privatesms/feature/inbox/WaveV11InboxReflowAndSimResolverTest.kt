package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveV11InboxReflowAndSimResolverTest {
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

    private fun SemanticsNodeInteraction.assertNoVisualTextOverflow(label: String) {
        val node = fetchSemanticsNode()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        assertTrue("Expected text layout result for $label", results.isNotEmpty())
        val hasActualClipping =
            results.any { r ->
                r.didOverflowHeight ||
                    (0 until r.lineCount).any { line ->
                        r.isLineEllipsized(line) || r.getLineRight(line) > r.size.width + 1f
                    }
            }
        val overflowSummary =
            results.joinToString { r ->
                val maxLineRight = (0 until r.lineCount).maxOfOrNull { r.getLineRight(it) } ?: 0f
                "lines=${r.lineCount}, size=${r.size.width}x${r.size.height}, " +
                    "maxLineRight=$maxLineRight, hOverflow=${r.didOverflowHeight}, " +
                    "ellipsized=${(0 until r.lineCount).any { r.isLineEllipsized(it) }}"
            }
        assertFalse(
            "$label must not clip or ellipsize text at 200% fontScale / 320dp width ($overflowSummary)",
            hasActualClipping,
        )
    }

    @Test
    fun unansweredNudgeBadgeAndBanner_reflowWithoutClippingAt200FontScale320dp() {
        val nudge =
            UnansweredNudgeResult(
                threadKey = "thread-1",
                latestMessageId = "msg-1",
                type = UnansweredNudgeType.REPLY,
                ageMillis = 3L * 24L * 60L * 60L * 1000L,
                overdueDays = 3,
                label = "Received 3 days ago · Reply?",
                contentDescription = "Reply nudge: received 3 days ago",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Column(modifier = Modifier.width(320.dp)) {
                        UnansweredNudgeBadge(nudge = nudge)
                        UnansweredNudgeBanner(
                            nudge = nudge,
                            onDismiss = {},
                            onSnooze = {},
                        )
                    }
                }
            }
        }

        val badgeNode = composeRule.onNodeWithTag("unanswered_nudge_badge_thread-1")
        badgeNode.assertIsDisplayed()
        badgeNode.assertNoVisualTextOverflow("UnansweredNudgeBadge")
        assertTrue(badgeNode.getUnclippedBoundsInRoot().right <= 320.dp)

        val snoozeNode = composeRule.onNodeWithTag("conversation_nudge_snooze_button")
        val dismissNode = composeRule.onNodeWithTag("conversation_nudge_dismiss_button")
        snoozeNode.assertIsDisplayed()
        dismissNode.assertIsDisplayed()
        assertTrue(snoozeNode.getUnclippedBoundsInRoot().right <= 320.dp)
        assertTrue(dismissNode.getUnclippedBoundsInRoot().right <= 320.dp)
    }

    @Test
    fun conversationReplyBar_wrapsMetadataChipsAndLiveStatusAt200FontScale320dp() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationMoveRuleScreen(
                            state =
                                ConversationMoveUiState(
                                    threadHeader = TraiHeaderParser.parse("+919876543210"),
                                    contactDisplayName = "Aarav",
                                    messages = emptyList(),
                                    selectedMessageId = null,
                                    activeSheetMode = ActiveSheetMode.NONE,
                                    replyDraft = "Checking 200 percent font scale reflow with live segment status",
                                    availableSims =
                                        listOf(
                                            ActiveSimSlot(
                                                subscriptionId = 1,
                                                simSlotIndex = 0,
                                                carrierName = "Airtel",
                                                displayName = "Airtel",
                                                isDefaultSms = true,
                                            ),
                                            ActiveSimSlot(
                                                subscriptionId = 2,
                                                simSlotIndex = 1,
                                                carrierName = "Jio",
                                                displayName = "Jio",
                                                isDefaultSms = false,
                                            ),
                                        ),
                                    hasReadPhoneStatePermission = true,
                                    isSmsRoleHeld = true,
                                    quickReplyTemplates = listOf("On my way"),
                                ),
                        )
                    }
                }
            }
        }

        val simChip = composeRule.onNodeWithTag("conversation_sim_chip")
        val scheduleChip = composeRule.onNodeWithTag("conversation_schedule_button")
        val statusCounter = composeRule.onNodeWithTag("conversation_segment_counter")

        simChip.assertIsDisplayed()
        scheduleChip.assertIsDisplayed()
        statusCounter.assertIsDisplayed()

        assertTrue(simChip.getUnclippedBoundsInRoot().right <= 320.dp)
        assertTrue(scheduleChip.getUnclippedBoundsInRoot().right <= 320.dp)
        assertTrue(statusCounter.getUnclippedBoundsInRoot().right <= 320.dp)
        scheduleChip.assertNoVisualTextOverflow("ConversationScheduleMetadataChip")
        statusCounter.assertNoVisualTextOverflow("ConversationReplyBar live status")
    }

    @Test
    fun groupParticipantsSheet_wrapsHeaderAndParticipantLabelsAt200FontScale320dp() {
        val longGroupName = "Weekend Family Road Trip Planning"
        val longMemberName = "Aarav Chandrasekhar Subramanian"
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationMoveRuleScreen(
                            state =
                                ConversationMoveUiState(
                                    threadHeader = TraiHeaderParser.parse("Family Group"),
                                    isGroupMmsThread = true,
                                    customGroupName = longGroupName,
                                    groupParticipants =
                                        listOf(
                                            GroupParticipantUiModel(
                                                address = "+919876543210",
                                                displayName = longMemberName,
                                            ),
                                        ),
                                    messages = emptyList(),
                                    selectedMessageId = null,
                                    activeSheetMode = ActiveSheetMode.GROUP_PARTICIPANTS,
                                    actionBridge =
                                        ConversationActionBridge(
                                            onToggleMuteChat = {},
                                            onSelectNotificationMode = {},
                                            onSnoozeChat = {},
                                            onClearChatSnooze = {},
                                            onScheduleRemindMe = { _, _ -> },
                                            onReportNotSpam = {},
                                            onEmptySpam = {},
                                            onSetCustomScheduleEpochMillis = {},
                                            onEditScheduledMessage = { _, _, _ -> },
                                            onSendScheduledMessageNow = {},
                                            onCancelScheduledMessage = {},
                                            onSelectChatThemeColor = {},
                                            onRenameGroup = {},
                                        ),
                                ),
                        )
                    }
                }
            }
        }

        val titleNode = composeRule.onNodeWithTag("group_participants_sheet_title")
        val renameButton = composeRule.onNodeWithTag("group_participants_rename_button")
        val memberNode = composeRule.onNodeWithText(longMemberName)

        titleNode.assertIsDisplayed()
        titleNode.assertNoVisualTextOverflow("GroupParticipantsSheet title")
        renameButton.assertIsDisplayed()
        memberNode.assertIsDisplayed()
        memberNode.assertNoVisualTextOverflow("GroupParticipantRow primary label")
    }

    @Test
    fun inboxSimColorResolver_resolveColorsForSimDelegatesToSimColorResolverAndMeetsWcagContrast() {
        val sim =
            ActiveSimSlot(
                subscriptionId = 7,
                simSlotIndex = 1,
                carrierName = "Jio",
                displayName = "Jio",
                isDefaultSms = false,
                iconTintArgb = 0xFF3949AB.toInt(),
            )
        val overrideTint = 0xFFFFFF00.toInt() // Extreme bright yellow to verify WCAG adjustment

        for (isDark in listOf(false, true)) {
            val expectedSurface = if (isDark) Color(0xFF121413) else Color(0xFFFCFBF8)
            val resolved =
                InboxSimColorResolver.resolveColorsForSim(
                    sim = sim,
                    subscriptionTints = mapOf(7 to overrideTint),
                    surfaceColor = expectedSurface,
                    isDarkTheme = isDark,
                )
            val direct =
                SimColorResolver.resolveColors(
                    iconTint = overrideTint,
                    slotIndex = sim.simSlotIndex,
                    surfaceColor = expectedSurface,
                    isDarkTheme = isDark,
                )
            assertEquals(direct, resolved)
            val textContrast = SimColorResolver.contrastRatio(resolved.contentColor, resolved.containerColor)
            val borderContrast = SimColorResolver.contrastRatio(resolved.borderColor, expectedSurface)
            assertTrue("Expected >= 4.5:1 text contrast (got $textContrast)", textContrast >= 4.5f)
            assertTrue("Expected >= 3.0:1 border contrast (got $borderContrast)", borderContrast >= 3.0f)
        }
    }

    @Test
    fun inboxSimColorResolver_readSubscriptionTintMapGuardsPermissionAndRethrowsCancellation() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()

        // Without READ_PHONE_STATE permission, returns emptyMap without touching SubscriptionManager
        val deniedContext =
            object : ContextWrapper(baseContext) {
                override fun checkPermission(
                    permission: String,
                    pid: Int,
                    uid: Int,
                ): Int = PackageManager.PERMISSION_DENIED
            }
        assertEquals(emptyMap<Int, Int>(), InboxSimColorResolver.readSubscriptionTintMap(deniedContext))

        // When SubscriptionManager throws CancellationException, it must be rethrown (not swallowed)
        val cancellingContext =
            object : ContextWrapper(baseContext) {
                override fun checkPermission(
                    permission: String,
                    pid: Int,
                    uid: Int,
                ): Int =
                    if (permission == Manifest.permission.READ_PHONE_STATE) {
                        PackageManager.PERMISSION_GRANTED
                    } else {
                        super.checkPermission(permission, pid, uid)
                    }

                override fun getSystemService(name: String): Any? {
                    if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) {
                        throw CancellationException("coroutine cancelled")
                    }
                    return super.getSystemService(name)
                }
            }
        var caughtCancellation = false
        try {
            InboxSimColorResolver.readSubscriptionTintMap(cancellingContext)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must be rethrown by readSubscriptionTintMap", caughtCancellation)

        // With permission granted, filters out subscriptionId < 0 and iconTint == 0
        val grantedContext =
            object : ContextWrapper(baseContext) {
                override fun checkPermission(
                    permission: String,
                    pid: Int,
                    uid: Int,
                ): Int =
                    if (permission == Manifest.permission.READ_PHONE_STATE) {
                        PackageManager.PERMISSION_GRANTED
                    } else {
                        super.checkPermission(permission, pid, uid)
                    }
            }
        val manager = baseContext.getSystemService(SubscriptionManager::class.java)
        val shadowManager = Shadows.shadowOf(manager)
        val validInfo: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setIconTint(0xFF00796B.toInt())
                .buildSubscriptionInfo()
        val zeroTintInfo: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(12)
                .setIconTint(0)
                .buildSubscriptionInfo()
        val invalidIdInfo: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(-1)
                .setIconTint(0xFF3949AB.toInt())
                .buildSubscriptionInfo()
        shadowManager.setActiveSubscriptionInfos(validInfo, zeroTintInfo, invalidIdInfo)

        assertEquals(
            mapOf(11 to 0xFF00796B.toInt()),
            InboxSimColorResolver.readSubscriptionTintMap(grantedContext),
        )
    }

    @Test
    fun inboxSimColorResolver_parseSimSlotIndexAndToSelectorOptionsHandleEdgeCases() {
        assertEquals(0, InboxSimColorResolver.parseSimSlotIndex("SIM 1"))
        assertEquals(1, InboxSimColorResolver.parseSimSlotIndex("  sim 2 · Jio  "))
        assertNull(InboxSimColorResolver.parseSimSlotIndex("SIM 0"))
        assertNull(InboxSimColorResolver.parseSimSlotIndex("Work"))

        val sim1 =
            ActiveSimSlot(
                subscriptionId = 1,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                isDefaultSms = true,
                iconTintArgb = 0xFF00796B.toInt(),
            )
        val sim2 =
            ActiveSimSlot(
                subscriptionId = 2,
                simSlotIndex = 1,
                carrierName = "Jio",
                displayName = "Jio",
                isDefaultSms = false,
                iconTintArgb = null,
            )
        val options =
            InboxSimColorResolver.toSelectorOptions(
                availableSims = listOf(sim1, sim2),
                subscriptionTints = mapOf(2 to 0xFF3949AB.toInt()),
            )
        assertEquals(2, options.size)
        assertEquals(0xFF00796B.toInt(), options[0].iconTint)
        assertEquals(0xFF3949AB.toInt(), options[1].iconTint)
    }

    @Test
    fun inboxSimColorResolver_guardsNegativeSubscriptionIdAndZeroTint() {
        val negativeSubSim =
            ActiveSimSlot(
                subscriptionId = -1,
                simSlotIndex = 0,
                carrierName = "Carrier",
                displayName = "SIM 1",
                iconTintArgb = 0,
            )
        val guardedOptions =
            InboxSimColorResolver.toSelectorOptions(
                availableSims = listOf(negativeSubSim),
                subscriptionTints = mapOf(-1 to 0xFFFF0000.toInt()),
            )
        assertNull(guardedOptions.single().iconTint)
        val lightSurface = Color(0xFFFCFBF8)
        assertEquals(
            SimColorResolver.resolveColors(
                iconTint = null,
                slotIndex = 0,
                surfaceColor = lightSurface,
                isDarkTheme = false,
            ),
            InboxSimColorResolver.resolveColorsForSim(
                sim = negativeSubSim,
                subscriptionTints = mapOf(-1 to 0xFFFF0000.toInt()),
                surfaceColor = lightSurface,
                isDarkTheme = false,
            ),
        )
    }

    @Test
    fun inboxSimColorResolver_disambiguatesCollidingOemTintsIdenticallyToSimColorResolverAcrossThemes() {
        val collidingTint = 0xFF1976D2.toInt()
        val sim1 =
            ActiveSimSlot(
                subscriptionId = 1,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                iconTintArgb = collidingTint,
            )
        val sim2 =
            ActiveSimSlot(
                subscriptionId = 2,
                simSlotIndex = 1,
                carrierName = "Jio",
                displayName = "Jio",
                iconTintArgb = collidingTint,
            )
        val sims = listOf(sim1, sim2)
        val themeSurfaces =
            listOf(
                Triple("Light", Color(0xFFFCFBF8), false),
                Triple("Dark", Color(0xFF121413), true),
                Triple("AMOLED", Color(0xFF000000), true),
            )
        for ((themeName, surface, isDark) in themeSurfaces) {
            val expected =
                SimColorResolver.resolveColorsForOptions(
                    options = InboxSimColorResolver.toSelectorOptions(sims),
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            val resolved =
                InboxSimColorResolver.resolveColorsForSims(
                    availableSims = sims,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            assertEquals("$themeName: InboxSimColorResolver must match SimColorResolver", expected, resolved)
            val sim1Colors = requireNotNull(resolved[1])
            val sim2Colors = requireNotNull(resolved[2])
            assertTrue("$themeName: colliding SIMs must have distinct containers", sim1Colors.containerColor != sim2Colors.containerColor)
            assertTrue(
                "$themeName SIM 1 text contrast >= 4.5",
                SimColorResolver.contrastRatio(sim1Colors.contentColor, sim1Colors.containerColor) >=
                    SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
            )
            assertTrue(
                "$themeName SIM 2 border contrast >= 3.0",
                SimColorResolver.contrastRatio(sim2Colors.borderColor, surface) >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            )
        }
    }

    @Test
    fun inboxSimColorResolver_resolveColorsForSimBadgeLabelDisambiguatesCollidingTintsAndHandlesFallbacks() {
        val collidingTint = 0xFF1976D2.toInt()
        val sim1 = ActiveSimSlot(1, 0, "Airtel", "Airtel", iconTintArgb = collidingTint)
        val sim2 = ActiveSimSlot(2, 1, "Jio", "Jio", iconTintArgb = collidingTint)
        val sims = listOf(sim1, sim2)
        val themeSurfaces =
            listOf(
                Triple("Light", Color(0xFFFCFBF8), false),
                Triple("Dark", Color(0xFF121413), true),
                Triple("AMOLED", Color(0xFF000000), true),
            )
        for ((themeName, surface, isDark) in themeSurfaces) {
            val expectedMap = InboxSimColorResolver.resolveColorsForSims(sims, surfaceColor = surface, isDarkTheme = isDark)
            val badge1 =
                InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                    simBadgeLabel = "SIM 1",
                    availableSims = sims,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            val badge2 =
                InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                    simBadgeLabel = "SIM 2",
                    availableSims = sims,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            assertEquals("$themeName: SIM 1 badge must match disambiguated map", expectedMap[1], badge1)
            assertEquals("$themeName: SIM 2 badge must match disambiguated map", expectedMap[2], badge2)
            assertTrue("$themeName: colliding SIMs must produce distinct containers", badge1!!.containerColor != badge2!!.containerColor)
            assertTrue(
                "$themeName SIM 1 text contrast >= 4.5",
                SimColorResolver.contrastRatio(badge1.contentColor, badge1.containerColor) >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
            )
            assertTrue(
                "$themeName SIM 2 border contrast >= 3.0",
                SimColorResolver.contrastRatio(badge2.borderColor, surface) >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            )
        }
        val lightSurface = Color(0xFFFCFBF8)
        assertNull(InboxSimColorResolver.resolveColorsForSimBadgeLabel("", sims, surfaceColor = lightSurface))
        assertNull(InboxSimColorResolver.resolveColorsForSimBadgeLabel("Work", sims, surfaceColor = lightSurface))
        assertEquals(
            SimColorResolver.resolveColors(iconTint = null, slotIndex = 1, surfaceColor = lightSurface, isDarkTheme = false),
            InboxSimColorResolver.resolveColorsForSimBadgeLabel("SIM 2", surfaceColor = lightSurface, isDarkTheme = false),
        )
    }
}
