package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertSelectableGroupChildrenAreSelectable
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN489SettingsSemanticsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun launcherIconDisguiseSection_exposesHeadingAndSelectableRadioGroup() {
        composeRule.setContent {
            MySmsTheme {
                AppIconDisguiseScreen(
                    selectedPreset = LauncherIconPreset.DEFAULT,
                    onBackClick = {},
                    onSelectPreset = { LauncherIconSwitchResult.Success(it) },
                )
            }
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val titleText = context.getString(R.string.vault_icon_disguise_title)

        composeRule
            .onAllNodes(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Text,
                    listOf(AnnotatedString(titleText)),
                ),
            ).fetchSemanticsNodes()
            .let { nodes ->
                assertTrue(
                    "Expected heading semantics on App Icon Disguise title",
                    nodes.any { SemanticsProperties.Heading in it.config },
                )
            }

        val groupNodes =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
        assertTrue("Expected a selectableGroup() container for launcher icon presets", groupNodes.isNotEmpty())

        LauncherIconPreset.entries.forEach { preset ->
            composeRule
                .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(preset))
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        }

        val root = composeRule.onRoot().fetchSemanticsNode()
        root.assertSelectableGroupChildrenAreSelectable()
        root.assertClickableNodesHaveRole()
    }

    @Test
    fun decoyPinSubsectionTitle_exposesHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                VaultStealthAndDecoyControlsCard(
                    hideVaultEntryPoints = false,
                    isPinConfigured = true,
                    isDecoyPinConfigured = false,
                    onToggleHideVaultEntryPoints = {},
                    onConfigureDecoyPinClick = {},
                    onRemoveDecoyPinClick = {},
                    selectedLauncherIconPreset = LauncherIconPreset.DEFAULT,
                    onOpenAppIconDisguiseClick = {},
                )
            }
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val decoyTitleText = context.getString(R.string.vault_decoy_pin_title)

        composeRule
            .onNodeWithText(decoyTitleText)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_NAV_ROW)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        composeRule.onRoot().fetchSemanticsNode().assertClickableNodesHaveRole()
    }

    @Test
    fun notificationActionSlotsSection_exposesHeadingSemanticsOnTitle() {
        composeRule.setContent {
            MySmsTheme {
                SettingsNotificationActionSlotsSection(
                    config = NotificationActionSlotsConfig.DEFAULT,
                    onSelectSlotAction = { _, _ -> },
                    onSelectShadeMuteDuration = {},
                    onResetToDefaults = {},
                )
            }
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val titleText = context.getString(R.string.settings_notification_actions_title)

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(titleText)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule.onRoot().fetchSemanticsNode().assertClickableNodesHaveRole()
    }
}
