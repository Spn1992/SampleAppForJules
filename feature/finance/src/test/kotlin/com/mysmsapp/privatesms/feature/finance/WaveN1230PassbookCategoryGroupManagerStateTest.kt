package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN1230PassbookCategoryGroupManagerStateTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun paletteOptions_resolveAllColorAndIconLabelsFromAndroidStringResources() {
        assertEquals(8, PassbookCategoryVisualPalette.colorOptions.size)
        PassbookCategoryVisualPalette.colorOptions.forEach { option ->
            val resolved = context.getString(option.labelResId)
            assertTrue("Color option ${option.token} must resolve to a non-blank string resource", resolved.isNotBlank())
        }

        assertEquals(20, PassbookCategoryVisualPalette.iconOptions.size)
        PassbookCategoryVisualPalette.iconOptions.forEach { option ->
            val resolved = context.getString(option.labelResId)
            assertTrue("Icon option ${option.key} must resolve to a non-blank string resource", resolved.isNotBlank())
        }
    }

    @Test
    fun pickers_announceLocalizedContentDescriptionsForAllColorsAndIcons() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryColorPicker(
                        selectedColorToken = "teal",
                        onSelectColorToken = {},
                    )
                    PassbookCategoryIconPicker(
                        selectedIconKey = "restaurant",
                        colorToken = "teal",
                        onSelectIconKey = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        PassbookCategoryVisualPalette.colorOptions.forEach { option ->
            val expectedCd =
                context.getString(
                    R.string.passbook_category_color_option_cd,
                    context.getString(option.labelResId),
                )
            val node =
                composeRule
                    .onNodeWithTag(PassbookCategoryVisualTestTags.colorPickerOption(option.token))
                    .performScrollTo()
                    .fetchSemanticsNode()
            assertEquals(listOf(expectedCd), node.config.getOrNull(SemanticsProperties.ContentDescription))
        }

        PassbookCategoryVisualPalette.iconOptions.forEach { option ->
            val expectedCd =
                context.getString(
                    R.string.passbook_category_icon_option_cd,
                    context.getString(option.labelResId),
                )
            val node =
                composeRule
                    .onNodeWithTag(PassbookCategoryVisualTestTags.iconPickerOption(option.key))
                    .performScrollTo()
                    .fetchSemanticsNode()
            assertEquals(listOf(expectedCd), node.config.getOrNull(SemanticsProperties.ContentDescription))
        }
    }

    @Suppress("LongMethod")
    @Test
    fun inlineEdit_cancelButtonHas48dpTargetAndDiscardsDraftWithoutCallingRename() {
        val group =
            PassbookCategoryGroup(
                id = "grp_family",
                label = "Family",
                iconKey = "home",
                colorToken = "indigo",
                sortOrder = 4,
            )
        var renameCallCount = 0

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryGroupManagerSection(
                        customGroups = listOf(group),
                        onAddCategoryGroup = { _, _, _ ->
                            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
                        },
                        onRenameCategoryGroup = { _, _, _, _ ->
                            renameCallCount += 1
                            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
                        },
                        onDeleteCategoryGroup = { false },
                    )
                }
            }
        }

        // Enter edit mode
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(group.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // Cancel button must be visible with at least 48dp height
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameCancelButton(group.id))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Modify draft label, color, and icon without saving
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(group.id))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(group.id))
            .performTextInput("Accidental Edit")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameColorPickerOption(group.id, "rose"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameIconPickerOption(group.id, "pets"))
            .performScrollTo()
            .performClick()

        // Tap Cancel -> exits edit mode without calling onRenameCategoryGroup
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameCancelButton(group.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(0, renameCallCount)
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(group.id))
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(group.id))
            .performScrollTo()
            .assertIsDisplayed()

        // Re-entering edit mode restores original label, icon, and color
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(group.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(group.id))
            .performScrollTo()
            .assertTextContains("Family")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameColorPickerOption(group.id, "indigo"))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameIconPickerOption(group.id, "home"))
            .performScrollTo()
            .assertIsSelected()
    }

    @Suppress("LongMethod")
    @Test
    fun customGroupCreateAndInlineEdit_persistSelectedIconAndColorAndResetDefaultsOnCreate() {
        val store = InMemoryPassbookCustomCategoryStore()

        composeRule.setContent {
            MySmsTheme {
                var customGroups by remember { mutableStateOf(store.customCategoryGroups.value) }
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryGroupManagerSection(
                        customGroups = customGroups,
                        onAddCategoryGroup = { label, icon, color ->
                            val result = store.addCategoryGroup(label, icon, color)
                            customGroups = store.customCategoryGroups.value
                            result
                        },
                        onRenameCategoryGroup = { id, label, icon, color ->
                            val result = store.renameCategoryGroup(id, label, icon, color)
                            customGroups = store.customCategoryGroups.value
                            result
                        },
                        onDeleteCategoryGroup = { id ->
                            val deleted = store.deleteCategoryGroup(id)
                            customGroups = store.customCategoryGroups.value
                            deleted
                        },
                    )
                }
            }
        }

        // 1. Create custom group with custom icon & color
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_NAME_INPUT)
            .performScrollTo()
            .performTextInput("Household")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.colorPickerOption("indigo"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupIconPickerOption("home"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_ADD_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val created = store.customCategoryGroups.value.single()
        assertEquals("Household", created.label)
        assertEquals("home", created.iconKey)
        assertEquals("indigo", created.colorToken)

        // Creation pickers reset back to defaults after clean save
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.colorPickerOption("teal"))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupIconPickerOption(DEFAULT_CUSTOM_CATEGORY_ICON_KEY))
            .performScrollTo()
            .assertIsSelected()

        // 2. Edit custom group inline and update label, color, and icon
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(created.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(created.id))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(created.id))
            .performTextInput("Family Hub")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameColorPickerOption(created.id, "rose"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameIconPickerOption(created.id, "pets"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameSaveButton(created.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val updated = store.customCategoryGroups.value.single()
        assertEquals("Family Hub", updated.label)
        assertEquals("pets", updated.iconKey)
        assertEquals("rose", updated.colorToken)
    }

    @Suppress("LongMethod")
    @Test
    fun groupManagerSection_restoresDraftsEditStateAndDeleteDialogAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val groupA =
            PassbookCategoryGroup(
                id = "grp_alpha",
                label = "Alpha",
                iconKey = "home",
                colorToken = "blue",
                sortOrder = 4,
            )
        val groupB =
            PassbookCategoryGroup(
                id = "grp_beta",
                label = "Beta",
                iconKey = "pets",
                colorToken = "amber",
                sortOrder = 5,
            )

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategoryGroupManagerSection(
                        customGroups = listOf(groupA, groupB),
                        onAddCategoryGroup = { _, _, _ ->
                            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
                        },
                        onRenameCategoryGroup = { _, _, _, _ ->
                            PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.DUPLICATE)
                        },
                        onDeleteCategoryGroup = { false },
                    )
                }
            }
        }

        // Populate new group draft + visuals
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_NAME_INPUT)
            .performScrollTo()
            .performTextInput("Draft Group")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.colorPickerOption("purple"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupIconPickerOption("flight"))
            .performScrollTo()
            .performClick()

        // Start inline editing groupA with draft name, color, and icon
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(groupA.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(groupA.id))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(groupA.id))
            .performTextInput("Alpha Draft")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameColorPickerOption(groupA.id, "green"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameIconPickerOption(groupA.id, "savings"))
            .performScrollTo()
            .performClick()

        // Open delete confirmation dialog for groupB
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupDeleteButton(groupB.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_DELETE_CONFIRM_DIALOG)
            .assertIsDisplayed()

        // Simulate activity recreation / configuration change
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        // Delete dialog survives restoration
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_DELETE_CONFIRM_DIALOG)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_DELETE_CANCEL_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        // New group draft & selected color/icon survive restoration
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_NAME_INPUT)
            .performScrollTo()
            .assertTextContains("Draft Group")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.colorPickerOption("purple"))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupIconPickerOption("flight"))
            .performScrollTo()
            .assertIsSelected()

        // Inline edit draft & selected color/icon survive restoration
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(groupA.id))
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Alpha Draft")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameColorPickerOption(groupA.id, "green"))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameIconPickerOption(groupA.id, "savings"))
            .performScrollTo()
            .assertIsSelected()
    }

    @Suppress("LongMethod")
    @Test
    fun categoryOverrideSelector_restoresPanelsDraftsAndConfirmDialogsAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        val transaction = sampleTransaction()
        val customCategory =
            PassbookCustomCategory(
                id = "pet_care",
                label = "Pet Care",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
                groupId = PassbookDefaultCategoryGroups.LIFESTYLE_ID,
                iconKey = "pets",
                colorToken = "amber",
            )

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    CategoryOverrideSelector(
                        transaction = transaction,
                        currentCategoryKeyOverride = null,
                        customCategories = listOf(customCategory),
                        merchantRuleKey = "pet_store",
                        merchantDisplayName = "Pet Store",
                        activeMerchantRuleKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                        applyToMerchant = false,
                        onToggleApplyToMerchant = {},
                        onSelectCategoryKeyOverride = {},
                        onClearMerchantRule = {},
                        onAddCustomCategory = {
                            PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.EMPTY)
                        },
                        onDeleteCustomCategory = {},
                        onAddCustomCategoryWithVisuals = { _, _, _, _ ->
                            PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.DUPLICATE)
                        },
                    )
                }
            }
        }

        // Expand creator panel and fill draft fields inside custom category creator
        composeRule.onNodeWithTag("category_add_custom_chip").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_category_name_input").performScrollTo().performTextInput("Grooming")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupPickerChip(PassbookDefaultCategoryGroups.LIFESTYLE_ID))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.colorPickerOption("amber"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.iconPickerOption("pets"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("custom_category_create_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("custom_category_name_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Also expand group manager panel
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_MANAGER_TOGGLE_CHIP)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // Open custom category delete confirmation dialog
        composeRule.onNodeWithTag("category_delete_${customCategory.id}").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.DIALOG).assertIsDisplayed()

        // Emulate configuration change / activity recreation
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        // Custom category delete dialog survives restoration
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookCustomCategoryDeleteTestTags.CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()

        // Expanded creator, group manager, draft text, selected group/color/icon, and error all survive
        composeRule.onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_MANAGER_SECTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("custom_category_name_input").performScrollTo().assertTextContains("Grooming")
        composeRule
            .onNodeWithTag("custom_category_name_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupPickerChip(PassbookDefaultCategoryGroups.LIFESTYLE_ID))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onAllNodesWithTag(PassbookCategoryVisualTestTags.colorPickerOption("amber"))[0]
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.iconPickerOption("pets"))
            .performScrollTo()
            .assertIsSelected()

        // Open clear merchant rule confirmation dialog and verify it also survives restoration
        composeRule.onNodeWithTag("merchant_rule_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookMerchantRuleClearTestTags.DIALOG).assertIsDisplayed()
    }

    private fun sampleTransaction(): FinancialTransaction =
        FinancialTransaction(
            id = "txn-state-restore-1",
            sourceSmsId = "sms-state-restore-1",
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            direction = TransactionDirection.DEBIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            amountPaise = 49_900L,
            merchantRaw = "Pet Store",
            merchantNormalized = "pet store",
            merchantDisplayName = "Pet Store",
            paymentRail = PaymentRail.UPI,
            occurredAtEpochMillis = 1_770_000_000_000L,
        )
}
