package com.mysmsapp.privatesms.feature.inbox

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
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_DEFAULT_ICON_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ICON_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class CustomFolderPickerStyleParityTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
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
    fun liveConversationViewModel_exposesCustomFolderOptionsWithIconAndAccentKeys() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                val now = 1_770_000_000_000L
                db.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "f-work",
                        displayName = "Work",
                        normalizedName = "work",
                        iconKey = "work",
                        accentColorKey = "blue",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                db.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "f-plain",
                        displayName = "Plain",
                        normalizedName = "plain",
                        iconKey = null,
                        accentColorKey = null,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )

                val repo = ScopedInboxRepository(db, ioDispatcher = dispatcher)
                val vm =
                    LiveConversationViewModel(
                        scopedInboxRepository = repo,
                        telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList()),
                        outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                        customFolderDao = db.customFolderDao(),
                        ioDispatcher = dispatcher,
                        appContext = context,
                    )
                advanceUntilIdle()

                val expected =
                    listOf(
                        CustomFolderPresentation("Plain", iconKey = null, accentColorKey = null),
                        CustomFolderPresentation("Work", iconKey = "work", accentColorKey = "blue"),
                    )
                assertEquals(expected, vm.uiState.value.customFolderOptions)
                assertEquals(listOf("Plain", "Work"), vm.uiState.value.customFolders)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun customFolderPickerOverlay_rendersStyledAndFallbackRowsWithAccessibleSemantics() {
        var selected = ""
        composeRule.setContent {
            MySmsTheme {
                CustomFolderPickerOverlay(
                    existingFolders = listOf("VIP", "Legacy"),
                    existingFolderOptions =
                        listOf(
                            CustomFolderPresentation("VIP", iconKey = "star", accentColorKey = "rose"),
                            CustomFolderPresentation("Legacy", iconKey = "invalid", accentColorKey = "invalid"),
                        ),
                    selectedFolderName = "VIP",
                    onSelectFolder = { selected = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val vipNode = composeRule.onNodeWithTag("custom_folder_option_VIP", useUnmergedTree = true)
        vipNode
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
        val vipBounds = vipNode.getUnclippedBoundsInRoot()
        assertTrue((vipBounds.bottom - vipBounds.top) >= 48.dp)

        val legacyNode = composeRule.onNodeWithTag("custom_folder_option_Legacy", useUnmergedTree = true)
        legacyNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_DEFAULT_ICON_TAG)))
            .performClick()
        assertEquals("Legacy", selected)
    }
}
