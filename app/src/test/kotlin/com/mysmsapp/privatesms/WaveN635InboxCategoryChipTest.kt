package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderStyle
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSortingState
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN635InboxCategoryChipTest {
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
    fun inboxCategoryChip_rendersIconAccentAndPreservesAccessibleUnreadLabel() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                Column {
                    InboxCategoryChip(
                        label = "VIP",
                        isSelected = true,
                        unreadCount = 3,
                        iconKey = "star",
                        accentColorKey = "amber",
                        onClick = {},
                        modifier = Modifier.testTag("chip_vip"),
                    )
                    InboxCategoryChip(
                        label = "LegacyUnknown",
                        isSelected = false,
                        unreadCount = 0,
                        iconKey = "nonexistent_icon_key",
                        accentColorKey = "nonexistent_color_key",
                        onClick = {},
                        modifier = Modifier.testTag("chip_unknown"),
                    )
                }
            }
        }

        val vipNode = composeRule.onNodeWithTag("chip_vip")
        vipNode
            .assertIsDisplayed()
            .assertContentDescriptionEquals("VIP, 3 unread conversations")
        val vipBounds = vipNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Chip touch target height must be >= 48dp",
            (vipBounds.bottom - vipBounds.top) >= 48.dp,
        )

        composeRule
            .onNodeWithTag("chip_unknown")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("LegacyUnknown")
    }

    @Test
    fun inboxHomeScreen_rendersCustomFoldersInCustomOrderWithStyles() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(0),
                    onOpenSettingsClick = {},
                    customFolders = listOf("Zeta", "Alpha"),
                    customFolderStyles =
                        mapOf(
                            "zeta" to CustomFolderStyle(iconKey = "star", accentColorKey = "rose"),
                            "alpha" to CustomFolderStyle(iconKey = "work", accentColorKey = "blue"),
                        ),
                )
            }
        }

        val zetaBounds =
            composeRule
                .onNodeWithTag(InboxTestTags.customFolderChip("Zeta"))
                .assertExists()
                .getUnclippedBoundsInRoot()
        val alphaBounds =
            composeRule
                .onNodeWithTag(InboxTestTags.customFolderChip("Alpha"))
                .assertExists()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Zeta (sort_order 0) must appear before Alpha (sort_order 1)",
            zetaBounds.left < alphaBounds.left,
        )
    }
}
