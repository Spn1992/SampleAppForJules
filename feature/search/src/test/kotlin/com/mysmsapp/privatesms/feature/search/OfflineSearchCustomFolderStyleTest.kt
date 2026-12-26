package com.mysmsapp.privatesms.feature.search

import android.content.Context
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ICON_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class OfflineSearchCustomFolderStyleTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun offlineSearchViewModel_exposesAvailableCustomFolderOptionsWithStyles() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val now = 1_796_000_000_000L
                db.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "f-work",
                        displayName = "Work",
                        normalizedName = "work",
                        iconKey = "work",
                        accentColorKey = "indigo",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                db.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "f-bills",
                        displayName = "Bills",
                        normalizedName = "bills",
                        iconKey = null,
                        accentColorKey = "green",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                val repo =
                    MessageSearchRepository(
                        dao = db.vaultTrashDao(),
                        boundedQueryDao = db.boundedMessageQueryDao(),
                        recentSearchQueryDao = db.recentSearchQueryDao(),
                        classificationAuditDao = db.classificationAuditDao(),
                        activeSimProvider = EmptyActiveSimProvider,
                    )
                val viewModel =
                    OfflineSearchViewModel(
                        repository = repo,
                        activeSimProvider = EmptyActiveSimProvider,
                        ioDispatcher = dispatcher,
                        debounceMillis = 0L,
                        customFolderDao = db.customFolderDao(),
                    )
                advanceUntilIdle()

                val expected =
                    listOf(
                        CustomFolderPresentation("Bills", iconKey = null, accentColorKey = "green"),
                        CustomFolderPresentation("Work", iconKey = "work", accentColorKey = "indigo"),
                    )
                assertEquals(expected, viewModel.uiState.value.availableCustomFolderOptions)
                assertEquals(listOf("Bills", "Work"), viewModel.uiState.value.availableCustomFolders)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun destinationFilterSection_rendersStyledAndFallbackCustomFolderChips() {
        var selectedFolder: String? = "Work"
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchFiltersBottomSheet(
                    filters = SearchFilterCriteria(customFolderName = selectedFolder),
                    isDualSimAvailable = false,
                    isContactsPermissionGranted = false,
                    availableCustomFolderOptions =
                        listOf(
                            CustomFolderPresentation("Work", iconKey = "work", accentColorKey = "indigo"),
                            CustomFolderPresentation("Bills", iconKey = null, accentColorKey = "teal"),
                            CustomFolderPresentation("Legacy", iconKey = "unknown", accentColorKey = "unknown"),
                        ),
                    callbacks =
                        OfflineSearchFilterCallbacks(
                            onSetCustomFolderFilter = { selectedFolder = it },
                        ),
                    onDismissRequest = {},
                )
            }
        }
        composeRule.waitForIdle()

        val workNode = composeRule.onNodeWithTag("search_filter_custom_folder_work", useUnmergedTree = true)
        workNode
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
        val workBounds = workNode.getUnclippedBoundsInRoot()
        assertTrue((workBounds.bottom - workBounds.top) >= 48.dp)

        val billsNode = composeRule.onNodeWithTag("search_filter_custom_folder_bills", useUnmergedTree = true)
        billsNode
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))
            .performClick()
        assertEquals("Bills", selectedFolder)

        val legacyNode = composeRule.onNodeWithTag("search_filter_custom_folder_legacy", useUnmergedTree = true)
        legacyNode
            .performScrollTo()
            .assertIsDisplayed()
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))
    }
}
