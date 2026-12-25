package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
@Config(sdk = [34], qualifiers = "w420dp-h844dp-xxhdpi")
class WaveN606RecycleBinTopBarReflowTest {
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

    private val now = 1_730_000_000_000L

    private val sampleMessages =
        listOf(
            MessageMetaRecord(
                messageMetaId = 201L,
                threadId = 1L,
                address = "+15550001111",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = now,
                isRead = true,
                displayTitle = "Alice Bank",
                previewSummary = "Wire receipt confirmed",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = now,
                purgeEligibleAtMillis = now + 30L * 86_400_000L,
            ),
            MessageMetaRecord(
                messageMetaId = 202L,
                threadId = 2L,
                address = "+15550002222",
                protocol = MessageProtocol.MMS,
                providerMessageId = null,
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = now,
                isRead = true,
                displayTitle = "Bob Photos",
                previewSummary = "Vacation album",
                attachmentCount = 1,
                mmsPhotoCount = 1,
                trashedAtMillis = now,
                purgeEligibleAtMillis = now + 30L * 86_400_000L,
            ),
        )

    @Test
    fun recycleBinTopBar_preservesTitleAndActionsAt320dpAnd360dpAcrossFontScales() {
        var screenWidthDp by mutableStateOf(360.dp)
        var activeFontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(screenWidthDp).testTag(CONTAINER_TAG)) {
                        RecycleBinReviewScreen(
                            trashedMessages = sampleMessages,
                            nowMillis = now,
                            onNavigateBack = {},
                            onRestoreToInbox = {},
                            onRestoreToVault = {},
                            onEmptyBinClick = {},
                            isVaultUnlocked = true,
                        )
                    }
                }
            }
        }

        val configs =
            listOf(
                360.dp to 1.0f,
                360.dp to 2.0f,
                320.dp to 1.0f,
                320.dp to 2.0f,
            )

        for ((widthDp, fontScale) in configs) {
            screenWidthDp = widthDp
            activeFontScale = fontScale
            composeRule.waitForIdle()
            assertTopBarLayout(
                caseLabel = "${widthDp.value.toInt()}dp/${fontScale}f (Restore All)",
                expectedRestoreLabel = "Restore All",
            )
        }

        screenWidthDp = 360.dp
        activeFontScale = 1.0f
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_filter_sms").performClick()
        composeRule.waitForIdle()

        for ((widthDp, fontScale) in configs) {
            screenWidthDp = widthDp
            activeFontScale = fontScale
            composeRule.waitForIdle()
            assertTopBarLayout(
                caseLabel = "${widthDp.value.toInt()}dp/${fontScale}f (Restore Matching)",
                expectedRestoreLabel = "Restore Matching",
            )
        }
    }

    @Test
    fun recycleBinTopBar_hidesActionBarWhenBinIsEmpty() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp).testTag(CONTAINER_TAG)) {
                    RecycleBinReviewScreen(
                        trashedMessages = emptyList(),
                        nowMillis = now,
                        onNavigateBack = {},
                        onRestoreToInbox = {},
                        onRestoreToVault = {},
                        onEmptyBinClick = {},
                        isVaultUnlocked = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Recycle Bin")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("recycle_bin_select_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("bin_review_empty_all_btn").assertDoesNotExist()
    }

    private fun assertTopBarLayout(
        caseLabel: String,
        expectedRestoreLabel: String,
    ) {
        val container = composeRule.onNodeWithTag(CONTAINER_TAG).fetchSemanticsNode().boundsInRoot
        val titleNode = composeRule.onNodeWithText("Recycle Bin")
        titleNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val titleBounds = titleNode.fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected Recycle Bin title within container at $caseLabel (title=$titleBounds, container=$container)",
            titleBounds.left >= container.left - 1f && titleBounds.right <= container.right + 1f,
        )
        assertTrue(
            "Expected Recycle Bin title to keep non-trivial width at $caseLabel (title=$titleBounds, container=$container)",
            titleBounds.width >= container.width * 0.30f,
        )

        composeRule
            .onNodeWithTag("recycle_bin_restore_all_btn")
            .assertTextEquals(expectedRestoreLabel)

        val actionTags =
            listOf(
                "recycle_bin_select_btn",
                "recycle_bin_restore_all_btn",
                "bin_review_empty_all_btn",
            )
        for (tag in actionTags) {
            val actionNode = composeRule.onNodeWithTag(tag)
            actionNode
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val actionBounds = actionNode.fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected $tag within container at $caseLabel (action=$actionBounds, container=$container)",
                actionBounds.left >= container.left - 1f && actionBounds.right <= container.right + 1f,
            )
            assertTrue(
                "Expected $tag below Recycle Bin heading without overlap at $caseLabel (title=$titleBounds, action=$actionBounds)",
                actionBounds.top >= titleBounds.bottom - 1f,
            )
        }
    }

    private companion object {
        const val CONTAINER_TAG = "recycle_bin_reflow_container"
    }
}
