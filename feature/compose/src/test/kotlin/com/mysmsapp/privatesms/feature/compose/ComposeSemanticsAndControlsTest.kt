package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeSemanticsAndControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recipientInputChip_removableExposesSingleRemoveActionWithoutNestedInteractiveNodes() {
        var removedPhone: String? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientChipsField(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567", displayName = "Priya Verma")),
                    queryText = "",
                    isEditingScheduledSms = false,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = { removedPhone = it },
                    onPickContactClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()

        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChip(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))

        val removeButton = composeRule.onNodeWithTag(ComposeTestTags.recipientChipRemove(0))
        removeButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals("+15551234567", removedPhone)
    }

    @Test
    fun recipientInputChip_lockedIsNotExposedAsClickableControl() {
        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientChipsField(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567", displayName = "Priya Verma")),
                    queryText = "",
                    isEditingScheduledSms = true,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = {},
                    onPickContactClick = {},
                    isLocked = true,
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()

        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChip(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
        composeRule.onNodeWithTag(ComposeTestTags.recipientChipRemove(0)).assertDoesNotExist()
    }

    @Test
    fun recipientInputChip_preservesTouchTargetsInAmoledTheme() {
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                ComposeRecipientChipsField(
                    selectedRecipients = listOf(SelectedRecipientChip(phoneNumber = "+15551234567", displayName = "Priya Verma")),
                    queryText = "",
                    isEditingScheduledSms = false,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = {},
                    onPickContactClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertTreeSemanticsClean()
        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChip(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeTestTags.recipientChipRemove(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun sendSimPickerOptionRow_declaresButtonRoleAndPreservesSlotBadgeAndCarrierText() {
        var selectedSubId: Int? = null
        composeRule.setContent {
            MySmsTheme {
                ComposeSendSimPickerSheet(
                    availableSims = sampleSims(),
                    simHighlightColors = emptyMap(),
                    onSelectSim = { selectedSubId = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertNodesSemanticsClean(
            ComposeTestTags.sendSimPickerOption(101),
            ComposeTestTags.sendSimPickerOption(202),
            ComposeTestTags.SEND_SIM_PICKER_CANCEL_BUTTON,
        )

        val sim1Node = composeRule.onNodeWithTag(ComposeTestTags.sendSimPickerOption(101))
        sim1Node
            .assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))

        val sim1Semantics = sim1Node.fetchSemanticsNode()
        sim1Semantics.assertVoiceLabelAndToggleSemantics()
        val mergedTexts =
            sim1Semantics.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertTrue("Expected slotBadge 'SIM 1' in merged text, got $mergedTexts", mergedTexts.contains("SIM 1"))
        assertTrue("Expected carrierText 'Jio' in merged text, got $mergedTexts", mergedTexts.contains("Jio"))
        assertTrue(
            "Expected onClickLabel to describe sending with SIM, got ${sim1Semantics.config[SemanticsActions.OnClick].label}",
            sim1Semantics.config[SemanticsActions.OnClick]
                .label
                .orEmpty()
                .contains("SIM 1"),
        )

        sim1Node.performClick()
        assertEquals(101, selectedSubId)
    }

    @Test
    fun recipientChipAvatar_hidesFallbackInitialsFromAccessibility() {
        composeRule.setContent {
            MySmsTheme {
                ComposeRecipientChipsField(
                    selectedRecipients =
                        listOf(
                            SelectedRecipientChip(
                                phoneNumber = "+15551234567",
                                displayName = "Priya Verma",
                            ),
                        ),
                    queryText = "",
                    isEditingScheduledSms = false,
                    isError = false,
                    onQueryChange = {},
                    onCommitQuery = {},
                    onRemoveRecipient = {},
                    onPickContactClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Fallback initials "PV" must not appear in the accessibility tree
        composeRule.onAllNodesWithText("PV", useUnmergedTree = false).assertCountEquals(0)
        // Recipient label appears once and is not duplicated as an avatar contentDescription
        composeRule.onNodeWithText("Priya Verma").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("Priya Verma", useUnmergedTree = false).assertCountEquals(0)
        assertHiddenAvatarNodeHasNoTextOrDescription()
    }

    @Test
    fun recipientChipAvatar_hidesLoadedPhotoWithoutDuplicatingRecipientLabel() {
        val tempPhoto = File.createTempFile("recipient_avatar_test", ".png")
        try {
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            FileOutputStream(tempPhoto).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bitmap.recycle()
            val photoUri = Uri.fromFile(tempPhoto).toString()

            composeRule.setContent {
                MySmsTheme {
                    ComposeRecipientChipsField(
                        selectedRecipients =
                            listOf(
                                SelectedRecipientChip(
                                    phoneNumber = "+15551234567",
                                    displayName = "Priya Verma",
                                    photoThumbnailUri = photoUri,
                                ),
                            ),
                        queryText = "",
                        isEditingScheduledSms = false,
                        isError = false,
                        onQueryChange = {},
                        onCommitQuery = {},
                        onRemoveRecipient = {},
                        onPickContactClick = {},
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onAllNodesWithText("PV", useUnmergedTree = false).assertCountEquals(0)
            composeRule.onNodeWithText("Priya Verma").assertIsDisplayed()
            composeRule.onAllNodesWithContentDescription("Priya Verma", useUnmergedTree = false).assertCountEquals(0)
            composeRule.onAllNodesWithContentDescription("Priya Verma", useUnmergedTree = true).assertCountEquals(0)
            assertHiddenAvatarNodeHasNoTextOrDescription()
        } finally {
            tempPhoto.delete()
        }
    }

    @Test
    fun contactSuggestionAvatar_hidesFallbackInitialsFromAccessibility() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            hasReadContactsPermission = true,
                            recipients = "Aditi",
                            contactSuggestions =
                                listOf(
                                    ContactSummary(
                                        displayName = "Aditi Sharma",
                                        phoneNumber = "+919876543210",
                                        phoneTypeLabel = "Mobile",
                                    ),
                                ),
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val suggestionRow = composeRule.onNodeWithTag(ComposeTestTags.contactSuggestionRow(0))
        suggestionRow.assertIsDisplayed()

        // Fallback initials "AS" must not appear in the accessibility tree or row merged text
        composeRule.onAllNodesWithText("AS", useUnmergedTree = false).assertCountEquals(0)
        val mergedTexts =
            suggestionRow
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertTrue("Expected contact display name in merged row text, got $mergedTexts", mergedTexts.contains("Aditi Sharma"))
        assertTrue("Expected fallback initials 'AS' to be excluded from merged row text, got $mergedTexts", !mergedTexts.contains("AS"))
        // Contact name appears once and is not duplicated as an avatar contentDescription
        composeRule.onNodeWithText("Aditi Sharma").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("Aditi Sharma", useUnmergedTree = false).assertCountEquals(0)
        assertHiddenAvatarNodeHasNoTextOrDescription(
            rootTag = ComposeTestTags.contactSuggestionRow(0),
            useUnmergedTree = true,
        )
    }

    @Test
    fun composeScreen_focusesRecipientsOnEntryAndMovesFocusToBodyOnContactSelect() {
        var showKeyboardCount = 0
        var selectedContact: ContactSummary? = null
        val fakeKeyboardController =
            object : SoftwareKeyboardController {
                override fun show() {
                    showKeyboardCount += 1
                }

                override fun hide() = Unit
            }

        composeRule.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides fakeKeyboardController) {
                MySmsTheme {
                    ComposeScreen(
                        uiState =
                            ComposeUiState(
                                hasReadContactsPermission = true,
                                recipients = "Aditi",
                                contactSuggestions =
                                    listOf(
                                        ContactSummary(
                                            displayName = "Aditi Sharma",
                                            phoneNumber = "+919876543210",
                                            phoneTypeLabel = "Mobile",
                                        ),
                                    ),
                            ),
                        onRecipientsChanged = {},
                        onBodyChanged = {},
                        onSendClick = {},
                        onBackClick = {},
                        onSelectContactSuggestion = { selectedContact = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).assertIsFocused()
        assertEquals(1, showKeyboardCount)

        composeRule.onNodeWithTag(ComposeTestTags.contactSuggestionRow(0)).performClick()
        composeRule.waitForIdle()

        assertEquals("+919876543210", selectedContact?.phoneNumber)
        composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT).assertIsFocused()
        assertEquals(2, showKeyboardCount)
    }

    @Test
    fun composeScreen_movesFocusToBodyOnRecipientChipCommitAndSkipsEntryFocusWhenEditingScheduled() {
        var committed = false
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipientQuery = "+919876543210",
                        ),
                    onRecipientsChanged = {},
                    onRecipientQueryChanged = {},
                    onCommitRecipientQuery = { committed = true },
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).assertIsFocused().performImeAction()
        composeRule.waitForIdle()

        assertTrue(committed)
        composeRule.onNodeWithTag(ComposeTestTags.BODY_INPUT).assertIsFocused()
    }

    @Test
    fun composeScreen_doesNotFocusRecipientsWhenEditingScheduledSmsAndSkipsKeyboardWithTalkBack() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessibilityManager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val shadowA11y = shadowOf(accessibilityManager)
        shadowA11y.setEnabled(true)
        shadowA11y.setTouchExplorationEnabled(true)
        try {
            var showKeyboardCount = 0
            val fakeKeyboardController =
                object : SoftwareKeyboardController {
                    override fun show() {
                        showKeyboardCount += 1
                    }

                    override fun hide() = Unit
                }

            composeRule.setContent {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides fakeKeyboardController) {
                    MySmsTheme {
                        ComposeScreen(
                            uiState =
                                ComposeUiState(
                                    editingScheduleUuid = "sched-1",
                                    selectedRecipients =
                                        listOf(SelectedRecipientChip(phoneNumber = "+919876543210")),
                                ),
                            onRecipientsChanged = {},
                            onBodyChanged = {},
                            onSendClick = {},
                            onBackClick = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT).assertIsNotFocused()
            assertEquals(0, showKeyboardCount)
        } finally {
            shadowA11y.setTouchExplorationEnabled(false)
            shadowA11y.setEnabled(false)
        }
    }

    private fun assertHiddenAvatarNodeHasNoTextOrDescription(
        rootTag: String? = null,
        useUnmergedTree: Boolean = false,
    ) {
        val hiddenNodes = mutableListOf<SemanticsNode>()

        fun walk(node: SemanticsNode) {
            if (SemanticsProperties.HideFromAccessibility in node.config) {
                hiddenNodes += node
            }
            node.children.forEach { walk(it) }
        }

        val roots =
            if (rootTag != null) {
                listOf(composeRule.onNodeWithTag(rootTag, useUnmergedTree = useUnmergedTree).fetchSemanticsNode())
            } else {
                composeRule.onAllNodes(isRoot(), useUnmergedTree = useUnmergedTree).fetchSemanticsNodes()
            }
        roots.forEach { walk(it) }
        assertTrue("Expected ComposeContactAvatar to expose HideFromAccessibility", hiddenNodes.isNotEmpty())
        hiddenNodes.forEach { node ->
            assertNull(node.config.getOrNull(SemanticsProperties.Text))
            assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
        }
    }

    private fun sampleSims(): List<ActiveSimSlot> =
        listOf(
            ActiveSimSlot(
                subscriptionId = 101,
                simSlotIndex = 0,
                carrierName = "Jio",
                displayName = "Jio 4G",
                iconTintArgb = 0xFF00796B.toInt(),
            ),
            ActiveSimSlot(
                subscriptionId = 202,
                simSlotIndex = 1,
                carrierName = "Airtel",
                displayName = "Airtel",
                iconTintArgb = 0xFFAD1457.toInt(),
            ),
        )

    private fun assertNodesSemanticsClean(vararg tags: String) {
        tags.forEach { tag ->
            composeRule.onNodeWithTag(tag, useUnmergedTree = false).fetchSemanticsNode().apply {
                assertNoNestedInteractiveNodes()
                assertClickableNodesHaveRole()
            }
            composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().apply {
                assertNoNestedInteractiveNodes()
                assertClickableNodesHaveRole()
            }
        }
    }

    private fun assertTreeSemanticsClean() {
        composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertClickableNodesHaveRole()
        }
        composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            root.assertClickableNodesHaveRole()
        }
    }
}
