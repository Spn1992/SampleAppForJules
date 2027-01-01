package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class WaveN1150PassbookCategoryGroupsAndIconsTest {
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
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun builtInCategories_haveValidDefaultGroupsIconsColorsAndUnchangedKeys() {
        val validGroupIds = PassbookDefaultCategoryGroups.ALL.map { it.id }.toSet()
        val validIconKeys = PassbookCategoryVisualPalette.iconOptions.map { it.key }.toSet()
        val validColorTokens = PassbookCategoryVisualPalette.colorOptions.map { it.token }.toSet()

        assertEquals(4, PassbookDefaultCategoryGroups.ALL.size)
        PassbookExpenseCategory.entries.forEach { category ->
            assertTrue(
                "Built-in category ${category.name} has invalid defaultGroupId=${category.defaultGroupId}",
                category.defaultGroupId in validGroupIds,
            )
            assertTrue(
                "Built-in category ${category.name} has invalid defaultIconKey=${category.defaultIconKey}",
                category.defaultIconKey in validIconKeys,
            )
            assertTrue(
                "Built-in category ${category.name} has invalid defaultColorToken=${category.defaultColorToken}",
                category.defaultColorToken in validColorTokens,
            )
            val key = PassbookCategoryKey.of(category)
            assertEquals(category.name, key.rawKey)
            val resolved = PassbookResolvedCategory.ofBuiltIn(category)
            assertEquals(category.defaultGroupId, resolved.groupId)
            assertEquals(category.defaultIconKey, resolved.iconKey)
            assertEquals(category.defaultColorToken, resolved.colorToken)
        }
    }

    @Test
    fun resolveIcon_receiptLongUsesAutoMirroredOutlinedReceiptLong() {
        val resolvedIcon = PassbookCategoryVisualPalette.resolveIcon("receipt_long")
        assertEquals(Icons.AutoMirrored.Outlined.ReceiptLong, resolvedIcon)
        assertTrue(resolvedIcon.autoMirror)
    }

    @Test
    fun codec_decodesV1PayloadWithSafeDefaultsAndRoundTripsV2GroupsAndVisuals() {
        val legacyV1Json =
            """
            {
              "version": 1,
              "categories": [
                {
                  "id": "pets_1",
                  "label": "Pets",
                  "createdAtEpochMillis": 1000,
                  "updatedAtEpochMillis": 2000
                }
              ]
            }
            """.trimIndent()

        val decodedV1 = PassbookCustomCategoryCodec.decodeCustomCategoriesWithGroups(legacyV1Json)
        assertTrue(decodedV1.groups.isEmpty())
        assertEquals(1, decodedV1.categories.size)
        val v1Cat = decodedV1.categories.single()
        assertEquals("pets_1", v1Cat.id)
        assertEquals("Pets", v1Cat.label)
        assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, v1Cat.groupId)
        assertEquals(DEFAULT_CUSTOM_CATEGORY_ICON_KEY, v1Cat.iconKey)
        assertEquals(DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN, v1Cat.colorToken)

        val customGroup =
            PassbookCategoryGroup(
                id = "grp_family_1",
                label = "Family",
                iconKey = "home",
                colorToken = "emerald",
                sortOrder = 4,
                isBuiltIn = false,
                createdAtEpochMillis = 3000L,
                updatedAtEpochMillis = 3000L,
            )
        val v2Category =
            PassbookCustomCategory(
                id = "pet_care_1",
                label = "Pet Care",
                createdAtEpochMillis = 4000L,
                updatedAtEpochMillis = 4500L,
                groupId = customGroup.id,
                iconKey = "pets",
                colorToken = "amber",
                sortOrder = 2,
            )

        val encodedV2 =
            PassbookCustomCategoryCodec.encodeCustomCategories(
                categories = listOf(v2Category),
                groups = listOf(customGroup),
            )
        assertTrue(encodedV2.contains("\"version\":2"))

        val decodedV2 = PassbookCustomCategoryCodec.decodeCustomCategoriesWithGroups(encodedV2)
        assertEquals(listOf(customGroup), decodedV2.groups)
        assertEquals(listOf(v2Category), decodedV2.categories)

        val corruptDecoded = PassbookCustomCategoryCodec.decodeCustomCategoriesWithGroups("{not-valid")
        assertTrue(corruptDecoded.groups.isEmpty())
        assertTrue(corruptDecoded.categories.isEmpty())
    }

    @Suppress("LongMethod")
    @Test
    fun roomStore_crudCustomGroupsAndReassignsChildrenToOtherOnDelete() =
        runBlocking {
            val store =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )

            // Built-in groups are immutable
            assertEquals(
                PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.BUILT_IN_IMMUTABLE),
                store.renameCategoryGroup(PassbookDefaultCategoryGroups.ESSENTIALS_ID, "Renamed"),
            )
            assertFalse(store.deleteCategoryGroup(PassbookDefaultCategoryGroups.ESSENTIALS_ID))

            // Create custom group
            val createdGroupResult =
                store.addCategoryGroup(
                    rawLabel = "Household",
                    iconKey = "home",
                    colorToken = "teal",
                )
            assertTrue(createdGroupResult is PassbookCategoryGroupSaveResult.Saved)
            val createdGroup = (createdGroupResult as PassbookCategoryGroupSaveResult.Saved).group
            assertEquals("Household", createdGroup.label)
            assertEquals("home", createdGroup.iconKey)
            assertEquals("teal", createdGroup.colorToken)
            assertFalse(createdGroup.isBuiltIn)

            // Duplicate group rejected
            assertEquals(
                PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.DUPLICATE),
                store.addCategoryGroup("  household "),
            )

            // Add custom category under custom group with explicit icon & color
            val createdCatResult =
                store.addCustomCategory(
                    rawLabel = "Pets",
                    groupId = createdGroup.id,
                    iconKey = "pets",
                    colorToken = "coral",
                )
            assertTrue(createdCatResult is PassbookCustomCategoryCreateResult.Created)
            val createdCat = (createdCatResult as PassbookCustomCategoryCreateResult.Created).category
            assertEquals(createdGroup.id, createdCat.groupId)
            assertEquals("pets", createdCat.iconKey)
            assertEquals("coral", createdCat.colorToken)

            // Rename custom group
            val renamedResult =
                store.renameCategoryGroup(
                    groupId = createdGroup.id,
                    rawLabel = "Family & Pets",
                    iconKey = "pets",
                    colorToken = "indigo",
                )
            assertTrue(renamedResult is PassbookCategoryGroupSaveResult.Saved)
            val renamedGroup = (renamedResult as PassbookCategoryGroupSaveResult.Saved).group
            assertEquals("Family & Pets", renamedGroup.label)
            assertEquals("pets", renamedGroup.iconKey)
            assertEquals("indigo", renamedGroup.colorToken)

            store.awaitPendingWrites()

            // Reload from Room and verify v2 persistence
            val reloaded =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(1, reloaded.customCategoryGroups.value.size)
            assertEquals(
                "Family & Pets",
                reloaded.customCategoryGroups.value
                    .single()
                    .label,
            )
            assertEquals(1, reloaded.customCategories.value.size)
            assertEquals(
                createdGroup.id,
                reloaded.customCategories.value
                    .single()
                    .groupId,
            )
            assertEquals(
                "pets",
                reloaded.customCategories.value
                    .single()
                    .iconKey,
            )
            assertEquals(
                "coral",
                reloaded.customCategories.value
                    .single()
                    .colorToken,
            )

            // Delete custom group -> child category preserved and safely reassigned to Other
            assertTrue(reloaded.deleteCategoryGroup(createdGroup.id))
            reloaded.awaitPendingWrites()
            assertTrue(reloaded.customCategoryGroups.value.isEmpty())
            assertEquals(1, reloaded.customCategories.value.size)
            val reassignedCat = reloaded.customCategories.value.single()
            assertEquals(createdCat.id, reassignedCat.id)
            assertEquals("Pets", reassignedCat.label)
            assertEquals(PassbookDefaultCategoryGroups.OTHER_ID, reassignedCat.groupId)
            assertEquals("pets", reassignedCat.iconKey)
            assertEquals("coral", reassignedCat.colorToken)

            // Verify persisted reassignment after fresh reload
            val reloadedAfterDelete =
                RoomPassbookCustomCategoryStore(
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertTrue(reloadedAfterDelete.customCategoryGroups.value.isEmpty())
            assertEquals(
                PassbookDefaultCategoryGroups.OTHER_ID,
                reloadedAfterDelete.customCategories.value
                    .single()
                    .groupId,
            )
        }

    @Suppress("LongMethod")
    @Test
    fun analyticsGroupRollups_matchChildSumsWithZeroDoubleCountingAndFallbackUnknownGroup() {
        val customGroup =
            PassbookCategoryGroup(
                id = "grp_family",
                label = "Family",
                iconKey = "home",
                colorToken = "emerald",
                sortOrder = 4,
            )
        val breakdown =
            listOf(
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    amountPaise = 250_000L,
                    shareFraction = 0.25f,
                    sharePercent = 25,
                    transactionCount = 4,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                    groupId = PassbookDefaultCategoryGroups.ESSENTIALS_ID,
                    iconKey = PassbookExpenseCategory.FOOD_AND_DINING.defaultIconKey,
                    colorToken = PassbookExpenseCategory.FOOD_AND_DINING.defaultColorToken,
                ),
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
                    amountPaise = 150_000L,
                    shareFraction = 0.15f,
                    sharePercent = 15,
                    transactionCount = 2,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES),
                    groupId = PassbookDefaultCategoryGroups.ESSENTIALS_ID,
                    iconKey = PassbookExpenseCategory.BILLS_AND_UTILITIES.defaultIconKey,
                    colorToken = PassbookExpenseCategory.BILLS_AND_UTILITIES.defaultColorToken,
                ),
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.OTHER,
                    amountPaise = 400_000L,
                    shareFraction = 0.40f,
                    sharePercent = 40,
                    transactionCount = 3,
                    categoryKey = PassbookCategoryKey.custom("pets"),
                    categoryLabel = "Pets",
                    groupId = customGroup.id,
                    iconKey = "pets",
                    colorToken = "amber",
                ),
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.OTHER,
                    amountPaise = 200_000L,
                    shareFraction = 0.20f,
                    sharePercent = 20,
                    transactionCount = 1,
                    categoryKey = PassbookCategoryKey.custom("orphaned"),
                    categoryLabel = "Orphaned",
                    groupId = "grp_deleted_missing",
                    iconKey = "category",
                    colorToken = "slate",
                ),
            )

        val rollups =
            PassbookAnalyticsCalculator.computeCategoryGroupRollups(
                breakdown = breakdown,
                customGroups = listOf(customGroup),
            )

        assertEquals(3, rollups.size)
        val totalFromRollups = rollups.sumOf { it.totalAmountPaise }
        val totalFromChildren = breakdown.sumOf { it.amountPaise }
        assertEquals(totalFromChildren, totalFromRollups)
        assertEquals(breakdown.sumOf { it.transactionCount }, rollups.sumOf { it.transactionCount })

        // Sorted descending by total spend: Essentials (400k) and Family (400k), then Other (200k)
        val essentialsRollup = rollups.firstOrNull { it.group.id == PassbookDefaultCategoryGroups.ESSENTIALS_ID }
        assertNotNull(essentialsRollup)
        assertEquals(400_000L, essentialsRollup!!.totalAmountPaise)
        assertEquals(6, essentialsRollup.transactionCount)
        assertEquals(2, essentialsRollup.children.size)

        val familyRollup = rollups.firstOrNull { it.group.id == customGroup.id }
        assertNotNull(familyRollup)
        assertEquals(400_000L, familyRollup!!.totalAmountPaise)
        assertEquals(1, familyRollup.children.size)

        val otherRollup = rollups.firstOrNull { it.group.id == PassbookDefaultCategoryGroups.OTHER_ID }
        assertNotNull(otherRollup)
        assertEquals(200_000L, otherRollup!!.totalAmountPaise)
        assertEquals("Orphaned", otherRollup.children.single().categoryLabel)
    }

    @Test
    fun analyticsBreakdownCard_collapsesAndExpandsParentGroupsAndMasksAmountsWhenHidden() {
        val items =
            listOf(
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    amountPaise = 300_000L,
                    shareFraction = 0.60f,
                    sharePercent = 60,
                    transactionCount = 2,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                    groupId = PassbookDefaultCategoryGroups.ESSENTIALS_ID,
                    iconKey = PassbookExpenseCategory.FOOD_AND_DINING.defaultIconKey,
                    colorToken = PassbookExpenseCategory.FOOD_AND_DINING.defaultColorToken,
                ),
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.SHOPPING,
                    amountPaise = 200_000L,
                    shareFraction = 0.40f,
                    sharePercent = 40,
                    transactionCount = 1,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                    groupId = PassbookDefaultCategoryGroups.LIFESTYLE_ID,
                    iconKey = PassbookExpenseCategory.SHOPPING.defaultIconKey,
                    colorToken = PassbookExpenseCategory.SHOPPING.defaultColorToken,
                ),
            )
        var hideBalances by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                PassbookCategorySpendBreakdownCard(
                    items = items,
                    hideBalances = hideBalances,
                    onSelectCategory = {},
                )
            }
        }

        val essentialsTag = PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID)
        val foodTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)

        // Collapsed by default: group header visible, child row hidden
        composeRule.onNodeWithTag(essentialsTag).assertIsDisplayed()
        composeRule.onNodeWithTag(foodTag).assertDoesNotExist()

        // Expand Essentials group -> child row visible
        composeRule.onNodeWithTag(essentialsTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(foodTag).assertIsDisplayed()

        // Collapse Essentials group -> child row hidden again
        composeRule.onNodeWithTag(essentialsTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(foodTag).assertDoesNotExist()

        // Re-expand Essentials group before privacy masking check
        composeRule.onNodeWithTag(essentialsTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(foodTag).assertIsDisplayed()

        // Privacy masking hides rupee amounts on both parent group header and child rows
        hideBalances = true
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("3,000", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("2,000", substring = true).assertCountEquals(0)
    }

    @Test
    fun radioSelector_rendersGroupedSectionHeadersAndSelectsCustomCategory() {
        val customGroup =
            PassbookCategoryGroup(
                id = "grp_family",
                label = "Family",
                iconKey = "home",
                colorToken = "emerald",
                sortOrder = 4,
            )
        val customCategory =
            PassbookCustomCategory(
                id = "pets",
                label = "Pets",
                createdAtEpochMillis = 1000L,
                updatedAtEpochMillis = 1000L,
                groupId = customGroup.id,
                iconKey = "pets",
                colorToken = "amber",
            )
        var selectedKey by mutableStateOf<PassbookCategoryKey?>(null)

        composeRule.setContent {
            MySmsTheme {
                PassbookCategoryRadioSelector(
                    sectionTitle = "Category",
                    nullOptionLabel = "Auto",
                    selectedCategoryKey = selectedKey,
                    onSelectCategoryKey = { selectedKey = it },
                    customCategories = listOf(customCategory),
                    customCategoryGroups = listOf(customGroup),
                    nullOptionTestTag = "cat_auto",
                    builtInCategoryTestTag = { "cat_${it.name}" },
                    customCategoryTestTag = { "cat_${it.rawKey}" },
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupHeader(PassbookDefaultCategoryGroups.ESSENTIALS_ID))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupHeader(customGroup.id))
            .performScrollTo()
            .assertIsDisplayed()

        val petsTag = "cat_${customCategory.key.rawKey}"
        composeRule.onNodeWithTag(petsTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(customCategory.key, selectedKey)
        composeRule.onNodeWithTag(petsTag).assertIsSelected()
    }

    @Suppress("LongMethod")
    @Test
    fun customCategoryCreatorAndGroupManager_createRenameAndDeleteFlows() {
        val store = InMemoryPassbookCustomCategoryStore()
        var createdCategory: PassbookCustomCategory? = null

        composeRule.setContent {
            MySmsTheme {
                var customGroups by remember { mutableStateOf(store.customCategoryGroups.value) }
                var name by remember { mutableStateOf("") }
                var groupId by remember { mutableStateOf(PassbookDefaultCategoryGroups.OTHER_ID) }
                var iconKey by remember { mutableStateOf(DEFAULT_CUSTOM_CATEGORY_ICON_KEY) }
                var colorToken by remember { mutableStateOf(DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN) }
                var error by remember { mutableStateOf<PassbookCustomCategoryValidationError?>(null) }

                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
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
                    PassbookCustomCategoryCreatorPanel(
                        name = name,
                        onNameChange = {
                            name = it
                            error = null
                        },
                        selectedGroupId = groupId,
                        onSelectGroupId = { groupId = it },
                        selectedIconKey = iconKey,
                        onSelectIconKey = { iconKey = it },
                        selectedColorToken = colorToken,
                        onSelectColorToken = { colorToken = it },
                        availableGroups = PassbookDefaultCategoryGroups.ALL + customGroups,
                        error = error,
                        onCreateClick = {
                            when (val result = store.addCustomCategory(name, groupId, iconKey, colorToken)) {
                                is PassbookCustomCategoryCreateResult.Created -> {
                                    createdCategory = result.category
                                    name = ""
                                    error = null
                                }

                                is PassbookCustomCategoryCreateResult.Invalid -> {
                                    error = result.error
                                }
                            }
                        },
                    )
                }
            }
        }

        // 1. Add custom group "Pets & Care"
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_NAME_INPUT)
            .performScrollTo()
            .performTextInput("Pets & Care")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_ADD_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        val addedGroup = store.customCategoryGroups.value.single()
        assertEquals("Pets & Care", addedGroup.label)

        // 2. Rename custom group inline to "Pet Care"
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameButton(addedGroup.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(addedGroup.id))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameInput(addedGroup.id))
            .performTextInput("Pet Care")
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupRenameSaveButton(addedGroup.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(
            "Pet Care",
            store.customCategoryGroups.value
                .single()
                .label,
        )

        // 3. Create custom category under the custom group with explicit icon & color
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupPickerChip(addedGroup.id))
            .performScrollTo()
            .performClick()
        composeRule
            .onAllNodesWithTag(PassbookCategoryVisualTestTags.colorPickerOption("amber"))[1]
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.iconPickerOption("pets"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag("custom_category_name_input")
            .performScrollTo()
            .performTextInput("Vet Visits")
        composeRule
            .onNodeWithTag("custom_category_create_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val savedCategory = createdCategory
        assertNotNull(savedCategory)
        assertEquals("Vet Visits", savedCategory!!.label)
        assertEquals(addedGroup.id, savedCategory.groupId)
        assertEquals("pets", savedCategory.iconKey)
        assertEquals("amber", savedCategory.colorToken)

        // 4. Delete custom group via confirmation dialog -> child category reassigned to Other
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.groupDeleteButton(addedGroup.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookCategoryVisualTestTags.GROUP_DELETE_CONFIRM_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(store.customCategoryGroups.value.isEmpty())
        assertEquals(
            PassbookDefaultCategoryGroups.OTHER_ID,
            store.customCategories.value
                .single()
                .groupId,
        )
    }
}
