package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAp2SettingsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `eraseAllAppManagedData clears passbook overrides budgets keyword rules legacy prefs and notifies listeners`() =
        runBlocking {
            seedWaveAp2Tables()
            val legacyPrefs =
                context.getSharedPreferences(
                    SettingsDataMaintenanceController.LEGACY_PASSBOOK_CATEGORY_OVERRIDES_PREFS,
                    Context.MODE_PRIVATE,
                )
            legacyPrefs.edit().putString("txn-legacy", "TRAVEL").commit()
            assertEquals("TRAVEL", legacyPrefs.getString("txn-legacy", null))

            val notifierHits = AtomicInteger(0)
            val listener: () -> Unit = { notifierHits.incrementAndGet() }
            DatabaseDataErasureNotifier.registerListener(listener)
            try {
                val controller =
                    SettingsDataMaintenanceController(
                        context = context,
                        database = database,
                        contactsResolver = NoOpContactsResolver(),
                        scopedMoveRuleDao = database.scopedMoveRuleDao(),
                        customFolderDao = database.customFolderDao(),
                    )

                controller.eraseAllAppManagedData()

                assertTrue(database.passbookCategoryOverrideDao().getAllSnapshot().isEmpty())
                assertTrue(database.passbookMonthlyBudgetDao().getAllSnapshot().isEmpty())
                assertTrue(database.keywordSortingRuleDao().getAllSnapshot().isEmpty())
                assertNull(
                    context
                        .getSharedPreferences(
                            SettingsDataMaintenanceController.LEGACY_PASSBOOK_CATEGORY_OVERRIDES_PREFS,
                            Context.MODE_PRIVATE,
                        ).getString("txn-legacy", null),
                )
                assertEquals(1, notifierHits.get())
            } finally {
                DatabaseDataErasureNotifier.unregisterListener(listener)
            }
        }

    private suspend fun seedWaveAp2Tables() {
        database.passbookCategoryOverrideDao().upsert(
            PassbookCategoryOverrideEntity(
                transactionId = "txn-1",
                categoryName = "DINING",
                updatedAtEpochMillis = 1_000L,
            ),
        )
        database.passbookMonthlyBudgetDao().upsert(
            PassbookMonthlyBudgetEntity(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 2_000_000L,
                dismissedAlertLevel = null,
                updatedAtEpochMillis = 1_000L,
            ),
        )
        database.keywordSortingRuleDao().upsert(
            KeywordSortingRuleEntity(
                ruleId = "kw-1",
                keyword = "invoice",
                targetCategory = SmsCategory.TRANSACTIONS.name,
                customFolderName = null,
                matchMode = KeywordMatchMode.CONTAINS.name,
                isEnabled = true,
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L,
            ),
        )
    }

    @Test
    fun `clearSelectiveData for saved move rules also clears keyword sorting rules`() =
        runBlocking {
            database.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-clear",
                    keyword = "coupon",
                    targetCategory = SmsCategory.PROMOTIONS.name,
                    customFolderName = null,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    createdAtEpochMs = 1_000L,
                    updatedAtEpochMs = 1_000L,
                ),
            )
            val controller =
                SettingsDataMaintenanceController(
                    context = context,
                    database = database,
                    contactsResolver = NoOpContactsResolver(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    customFolderDao = database.customFolderDao(),
                )

            controller.clearSelectiveData(setOf(SelectiveClearTarget.SAVED_MOVE_RULES))

            assertTrue(database.keywordSortingRuleDao().getAllSnapshot().isEmpty())
        }

    @Test
    fun `KeywordSortingRulesStore migrates legacy metadata JSON into Room and supports toggle CRUD`() =
        runBlocking {
            val legacyRules =
                listOf(
                    SavedKeywordRuleSummary(
                        ruleId = "kw-legacy",
                        keyword = "receipt",
                        matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                        destinationCategory = SmsCategory.TRANSACTIONS,
                        customFolderName = "Bills",
                        isEnabled = true,
                    ),
                )
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = KeywordSortingRulesStore.KEY_KEYWORD_SORTING_RULES,
                    metadataValue = KeywordSortingRulesStore.encodeRules(legacyRules),
                    createdAtEpochMillis = 500L,
                    updatedAtEpochMillis = 600L,
                ),
            )

            val store =
                KeywordSortingRulesStore(
                    appMetadataDao = database.appMetadataDao(),
                    keywordSortingRuleDao = database.keywordSortingRuleDao(),
                )

            val migrated = store.observeRules().first()
            assertEquals(1, migrated.size)
            assertEquals("kw-legacy", migrated.first().ruleId)
            assertEquals("receipt", migrated.first().keyword)
            assertEquals(KeywordRuleMatchStrategy.WHOLE_WORD, migrated.first().matchStrategy)
            assertNull(database.appMetadataDao().getByKey(KeywordSortingRulesStore.KEY_KEYWORD_SORTING_RULES))

            // Toggle disabled
            val paused = store.setRuleEnabled("kw-legacy", isEnabled = false, nowMillis = 2_000L)
            assertFalse(paused.first().isEnabled)
            assertFalse(database.keywordSortingRuleDao().getById("kw-legacy")!!.isEnabled)

            // Upsert new rule
            val added =
                store.upsertRule(
                    SavedKeywordRuleSummary(
                        ruleId = "kw-new",
                        keyword = "flight",
                        matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                        destinationCategory = SmsCategory.PERSONAL,
                        customFolderName = null,
                        isEnabled = true,
                    ),
                    nowMillis = 3_000L,
                )
            assertEquals(2, added.size)

            // Delete rule
            val remaining = store.deleteRule("kw-legacy", nowMillis = 4_000L)
            assertEquals(1, remaining.size)
            assertEquals("kw-new", remaining.first().ruleId)
        }

    @Test
    fun `SettingsSmartSortingCard renders keyword rule toggle switch and invokes callback`() {
        val toggledEvents = mutableListOf<Pair<String, Boolean>>()
        val activeRule =
            SavedKeywordRuleSummary(
                ruleId = "kw-active",
                keyword = "invoice",
                matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                destinationCategory = SmsCategory.TRANSACTIONS,
                isEnabled = true,
            )
        val pausedRule =
            SavedKeywordRuleSummary(
                ruleId = "kw-paused",
                keyword = "coupon",
                matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                destinationCategory = SmsCategory.PROMOTIONS,
                isEnabled = false,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = emptyList(),
                    customFolders = emptyList(),
                    onDeleteMoveRule = {},
                    onDeleteCustomFolder = { _, _ -> },
                    onRenameCustomFolder = { _, _ -> },
                    onResortAllMessages = {},
                    savedKeywordRules = listOf(activeRule, pausedRule),
                    onToggleKeywordRuleEnabled = { ruleId, enabled ->
                        toggledEvents.add(ruleId to enabled)
                    },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).performClick()

        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch("kw-active"))
            .assertIsDisplayed()
            .assertIsOn()
            .performClick()

        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.toggleKeywordRuleSwitch("kw-paused"))
            .assertIsDisplayed()
            .assertIsOff()

        composeRule
            .onNodeWithText("Whole word · Paused")
            .assertIsDisplayed()

        assertEquals(listOf("kw-active" to false), toggledEvents)
    }

    private class NoOpContactsResolver : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = false

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() = Unit
    }
}
