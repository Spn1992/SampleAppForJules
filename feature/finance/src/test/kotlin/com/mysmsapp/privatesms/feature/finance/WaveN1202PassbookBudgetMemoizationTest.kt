package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN1202PassbookBudgetMemoizationTest {
    @Test
    fun resolvePassbookCategoryGroup_mapOverload_matchesListOverloadAcrossAllEdgeCases() {
        val customGroups = sampleEdgeCaseCustomGroups()
        val indexedGroups = indexPassbookCategoryGroupsById(customGroups)
        val probeIds =
            listOf(
                null,
                "",
                "   ",
                "essentials",
                " ESSENTIALS ",
                "Lifestyle",
                "FINANCIAL",
                "other",
                "travel_trips",
                "  TRAVEL_TRIPS  ",
                "pets",
                " PETS ",
                "unknown_group",
            )

        for (probeId in probeIds) {
            val expected = resolvePassbookCategoryGroup(probeId, customGroups)
            val actual = resolvePassbookCategoryGroup(probeId, indexedGroups)
            assertEquals("Mismatch for groupId='$probeId'", expected, actual)
        }

        assertEquals(PassbookDefaultCategoryGroups.ESSENTIALS, resolvePassbookCategoryGroup(" ESSENTIALS ", indexedGroups))
        assertEquals("Travel First", resolvePassbookCategoryGroup("TRAVEL_TRIPS", indexedGroups).label)
        assertEquals("Pets", resolvePassbookCategoryGroup("pets", indexedGroups).label)
        assertEquals(PassbookDefaultCategoryGroups.OTHER, resolvePassbookCategoryGroup(null, indexedGroups))
        assertEquals(PassbookDefaultCategoryGroups.OTHER, resolvePassbookCategoryGroup("   ", indexedGroups))
        assertEquals(PassbookDefaultCategoryGroups.OTHER, resolvePassbookCategoryGroup("does_not_exist", indexedGroups))
    }

    @Test
    fun indexPassbookCustomCategoriesById_preservesFirstMatchPrecedence() {
        val first =
            PassbookCustomCategory(
                id = "coffee",
                label = "Coffee First",
                groupId = "lifestyle",
                iconKey = "local_cafe",
                colorToken = "amber",
            )
        val duplicate =
            PassbookCustomCategory(
                id = "coffee",
                label = "Coffee Duplicate",
                groupId = "essentials",
                iconKey = "home",
                colorToken = "teal",
            )
        val customCategories = listOf(first, duplicate)
        val indexed = indexPassbookCustomCategoriesById(customCategories)
        val key = PassbookCategoryKey.custom("coffee")

        assertEquals(resolvePassbookCategory(key, customCategories), resolvePassbookCategory(key, indexed))
        assertEquals("Coffee First", resolvePassbookCategory(key, indexed).label)
    }

    @Test
    fun buildPassbookCategoryBudgetRows_sortsByGroupSortOrderThenGroupLabelPreservingTieOrder() {
        val customGroups =
            listOf(
                PassbookCategoryGroup(id = "beta", label = "Beta", sortOrder = 10),
                PassbookCategoryGroup(id = "alpha", label = "Alpha", sortOrder = 10),
                PassbookCategoryGroup(id = "early", label = "Early", sortOrder = 0),
            )
        val customCategories =
            listOf(
                PassbookCustomCategory(id = "c_beta_1", label = "Beta One", groupId = "beta"),
                PassbookCustomCategory(id = "c_alpha_1", label = "Alpha One", groupId = "alpha"),
                PassbookCustomCategory(id = "c_alpha_2", label = "Alpha Two", groupId = "alpha"),
                PassbookCustomCategory(id = "c_early_1", label = "Early One", groupId = "early"),
                PassbookCustomCategory(id = "c_unknown", label = "Fallback Group", groupId = "nonexistent"),
            )
        val progresses =
            listOf(
                categoryProgress(PassbookCategoryKey.custom("c_beta_1"), "Beta One"),
                categoryProgress(PassbookCategoryKey.custom("c_unknown"), "Fallback Group"),
                categoryProgress(PassbookCategoryKey.custom("c_alpha_2"), "Alpha Two"),
                categoryProgress(PassbookCategoryKey.custom("c_alpha_1"), "Alpha One"),
                categoryProgress(PassbookCategoryKey.custom("c_early_1"), "Early One"),
                builtInCategoryProgress(PassbookExpenseCategory.FOOD_AND_DINING),
            )

        val rows =
            buildPassbookCategoryBudgetRows(
                categoryProgresses = progresses,
                customCategoriesById = indexPassbookCustomCategoriesById(customCategories),
                customGroupsById = indexPassbookCategoryGroupsById(customGroups),
                onClickCategory = { _, _ -> },
            )

        assertEquals(
            listOf(
                "Early One",
                PassbookExpenseCategory.FOOD_AND_DINING.label,
                "Fallback Group",
                "Alpha Two",
                "Alpha One",
                "Beta One",
            ),
            rows.map { it.label },
        )
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING.labelResId, rows[1].labelResId)
        assertEquals(PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING), rows[1].rowTestTag)
        assertEquals(PassbookBudgetTestTags.categoryRowByKey(PassbookCategoryKey.custom("c_early_1")), rows[0].rowTestTag)
    }

    @Test
    fun buildPassbookMerchantBudgetRows_formatsFallbackDisplayNameAndPreservesOrder() {
        val progresses =
            listOf(
                merchantProgress(merchantKey = "swiggy", merchantLabel = "  Swiggy  "),
                merchantProgress(merchantKey = "blue_tokai", merchantLabel = "   "),
                merchantProgress(merchantKey = "uber", merchantLabel = null),
            )

        val clicked = mutableListOf<Pair<String, String>>()
        val rows =
            buildPassbookMerchantBudgetRows(
                merchantProgresses = progresses,
                onClickMerchant = { key, label -> clicked += key to label },
            )

        assertEquals(3, rows.size)
        assertEquals("Swiggy", rows[0].label)
        assertEquals(PassbookBudgetCalculator.formatFallbackMerchantDisplayName("blue_tokai"), rows[1].label)
        assertEquals(PassbookBudgetCalculator.formatFallbackMerchantDisplayName("uber"), rows[2].label)

        rows[1].onClick()
        assertEquals(listOf("blue_tokai" to rows[1].label), clicked)
    }

    @Test
    fun benchmark_indexedMapLookupVsLinearListLookup_parityAndSpeedup() {
        val dataset = scaledBudgetDataset()
        val customCategoriesById = indexPassbookCustomCategoriesById(dataset.customCategories)
        val customGroupsById = indexPassbookCategoryGroupsById(dataset.customGroups)

        val baselineResult = baselineLinearCategoryRows(dataset)
        val indexedResult =
            buildPassbookCategoryBudgetRows(
                categoryProgresses = dataset.categoryProgresses,
                customCategoriesById = customCategoriesById,
                customGroupsById = customGroupsById,
                onClickCategory = { _, _ -> },
            )

        assertEquals(baselineResult.size, indexedResult.size)
        assertEquals(
            baselineResult.map { listOf(it.label, it.rowTestTag, it.iconKey, it.colorToken, it.group?.id) },
            indexedResult.map { listOf(it.label, it.rowTestTag, it.iconKey, it.colorToken, it.group?.id) },
        )

        repeat(100) {
            baselineLinearCategoryRows(dataset)
            buildPassbookCategoryBudgetRows(dataset.categoryProgresses, customCategoriesById, customGroupsById) { _, _ -> }
        }

        val iterations = 500
        val baselineStartNs = System.nanoTime()
        var baselineSink = 0
        repeat(iterations) { baselineSink += baselineLinearCategoryRows(dataset).size }
        val baselineElapsedNs = System.nanoTime() - baselineStartNs

        val indexedStartNs = System.nanoTime()
        var indexedSink = 0
        repeat(iterations) {
            indexedSink +=
                buildPassbookCategoryBudgetRows(dataset.categoryProgresses, customCategoriesById, customGroupsById) { _, _ -> }.size
        }
        val indexedElapsedNs = System.nanoTime() - indexedStartNs

        assertEquals(baselineSink, indexedSink)
        assertTrue(
            "Expected indexed map lookup (${indexedElapsedNs / 1_000_000.0} ms) to be faster than linear list scan " +
                "(${baselineElapsedNs / 1_000_000.0} ms)",
            indexedElapsedNs < baselineElapsedNs,
        )
    }

    private data class ScaledBudgetDataset(
        val customGroups: List<PassbookCategoryGroup>,
        val customCategories: List<PassbookCustomCategory>,
        val categoryProgresses: List<PassbookBudgetProgress>,
    )

    private fun scaledBudgetDataset(): ScaledBudgetDataset {
        val customGroups =
            (1..MAX_CUSTOM_CATEGORY_GROUPS).map { idx ->
                PassbookCategoryGroup(
                    id = "custom_group_$idx",
                    label = "Group ${idx.toString().padStart(2, '0')}",
                    iconKey = "category",
                    colorToken = "teal",
                    sortOrder = 10 + (idx % 5),
                )
            }
        val customCategories =
            (1..MAX_CUSTOM_CATEGORIES).map { idx ->
                PassbookCustomCategory(
                    id = "custom_cat_$idx",
                    label = "Custom Category $idx",
                    groupId = "custom_group_${((idx - 1) % MAX_CUSTOM_CATEGORY_GROUPS) + 1}",
                    iconKey = "shopping",
                    colorToken = "purple",
                )
            }
        val categoryProgresses =
            customCategories.mapIndexed { idx, custom ->
                categoryProgress(
                    key = custom.key,
                    label = custom.label,
                    spentPaise = (idx + 1) * 10_000L,
                    limitPaise = 100_000L,
                )
            }
        return ScaledBudgetDataset(customGroups, customCategories, categoryProgresses)
    }

    private fun baselineLinearCategoryRows(dataset: ScaledBudgetDataset): List<PassbookBudgetCardRow> =
        dataset.categoryProgresses
            .mapNotNull { progress ->
                val categoryKey = progress.categoryKey ?: progress.category?.let(PassbookCategoryKey::of) ?: return@mapNotNull null
                val builtIn = progress.category
                val resolvedCategory = resolvePassbookCategory(categoryKey, dataset.customCategories)
                val resolvedGroup = resolvePassbookCategoryGroup(resolvedCategory.groupId, dataset.customGroups)
                val categoryLabel = builtIn?.label ?: progress.categoryLabel ?: return@mapNotNull null
                val rowTag =
                    if (builtIn != null) {
                        PassbookBudgetTestTags.categoryRow(builtIn)
                    } else {
                        PassbookBudgetTestTags.categoryRowByKey(categoryKey)
                    }
                PassbookBudgetCardRow(
                    progress = progress,
                    label = categoryLabel,
                    rowTestTag = rowTag,
                    rolloverTestTag = PassbookBudgetTestTags.categoryRolloverBreakdown(progress.scopeKey),
                    onClick = {},
                    iconKey = resolvedCategory.iconKey,
                    colorToken = resolvedCategory.colorToken,
                    group = resolvedGroup,
                    labelResId = builtIn?.labelResId,
                )
            }.sortedWith(
                compareBy<PassbookBudgetCardRow> { it.group?.sortOrder ?: Int.MAX_VALUE }
                    .thenBy { it.group?.label.orEmpty() },
            )

    private fun sampleEdgeCaseCustomGroups(): List<PassbookCategoryGroup> =
        listOf(
            PassbookCategoryGroup(
                id = "  Travel_Trips ",
                label = "Travel First",
                iconKey = "flight",
                colorToken = "blue",
                sortOrder = 10,
            ),
            PassbookCategoryGroup(
                id = "travel_trips",
                label = "Travel Duplicate Shadowed",
                iconKey = "train",
                colorToken = "red",
                sortOrder = 99,
            ),
            PassbookCategoryGroup(
                id = "essentials",
                label = "Shadow BuiltIn Attempt",
                sortOrder = 50,
            ),
            PassbookCategoryGroup(
                id = "   ",
                label = "Blank Id Ignored",
                sortOrder = 1,
            ),
            PassbookCategoryGroup(
                id = "pets",
                label = "Pets",
                iconKey = "pets",
                colorToken = "teal",
                sortOrder = 5,
            ),
        )

    private fun categoryProgress(
        key: PassbookCategoryKey,
        label: String,
        spentPaise: Long = 25_000L,
        limitPaise: Long = 100_000L,
    ): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(key.rawKey),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = null,
            limitPaise = limitPaise,
            spentPaise = spentPaise,
            remainingPaise = (limitPaise - spentPaise).coerceAtLeast(0L),
            overspentPaise = (spentPaise - limitPaise).coerceAtLeast(0L),
            utilizationRatio = spentPaise.toFloat() / limitPaise.toFloat(),
            utilizationPercent = ((spentPaise * 100) / limitPaise).toInt(),
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
            categoryKey = key,
            categoryLabel = label,
        )

    private fun builtInCategoryProgress(category: PassbookExpenseCategory): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(category.name),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = category,
            limitPaise = 100_000L,
            spentPaise = 40_000L,
            remainingPaise = 60_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.4f,
            utilizationPercent = 40,
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
            categoryKey = PassbookCategoryKey.of(category),
            categoryLabel = category.label,
        )

    private fun merchantProgress(
        merchantKey: String,
        merchantLabel: String?,
    ): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey(merchantKey),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = null,
            limitPaise = 100_000L,
            spentPaise = 50_000L,
            remainingPaise = 50_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.5f,
            utilizationPercent = 50,
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
            merchantKey = merchantKey,
            merchantLabel = merchantLabel,
        )
}
