package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.CustomQuickRepliesStore
import com.mysmsapp.privatesms.core.database.CustomQuickReplyValidationError
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN643QuickReplyManagerSettingsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `reorderTemplate validates bounds and persists JSON array order`() =
        runTest {
            val dao = FakeQuickReplyMetadataDao()
            val store = CustomQuickRepliesStore(dao)
            dao.upsertValue(
                key = CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES,
                value = """["First","Second","Third"]""",
                nowMillis = 1L,
            )

            // Invalid bounds are rejected without mutating stored order
            val negativeFrom = store.reorderTemplate(fromIndex = -1, toIndex = 1)
            assertFalse(negativeFrom.isSuccess)
            assertEquals(CustomQuickReplyValidationError.INVALID_INDEX, negativeFrom.error)
            assertEquals(listOf("First", "Second", "Third"), negativeFrom.templates)

            val overflowTo = store.reorderTemplate(fromIndex = 0, toIndex = 3)
            assertFalse(overflowTo.isSuccess)
            assertEquals(CustomQuickReplyValidationError.INVALID_INDEX, overflowTo.error)
            assertEquals(listOf("First", "Second", "Third"), store.getTemplates())

            // Same-index reorder is a no-op success
            val sameIndex = store.reorderTemplate(fromIndex = 1, toIndex = 1)
            assertTrue(sameIndex.isSuccess)
            assertNull(sameIndex.error)
            assertEquals(listOf("First", "Second", "Third"), sameIndex.templates)

            // Move index 2 up to index 0 and verify persisted JSON array format
            val movedUp = store.reorderTemplate(fromIndex = 2, toIndex = 0, nowMillis = 42L)
            assertTrue(movedUp.isSuccess)
            assertEquals(listOf("Third", "First", "Second"), movedUp.templates)
            assertEquals(listOf("Third", "First", "Second"), store.observeTemplates().first())
            assertEquals(
                """["Third","First","Second"]""",
                dao.getByKey(CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES)?.metadataValue,
            )

            // Move index 0 down to index 1
            val movedDown = store.reorderTemplate(fromIndex = 0, toIndex = 1, nowMillis = 43L)
            assertTrue(movedDown.isSuccess)
            assertEquals(listOf("First", "Third", "Second"), movedDown.templates)
            assertEquals(listOf("First", "Third", "Second"), store.getTemplates())

            // Empty list rejects any reorder
            dao.upsertValue(CustomQuickRepliesStore.KEY_CUSTOM_QUICK_REPLIES, "[]", 44L)
            val emptyReorder = store.reorderTemplate(fromIndex = 0, toIndex = 0)
            assertFalse(emptyReorder.isSuccess)
            assertEquals(CustomQuickReplyValidationError.INVALID_INDEX, emptyReorder.error)
        }

    @Test
    fun `SettingsViewModel onReorderQuickReply persists order and updates state`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val dao = FakeQuickReplyMetadataDao()
                val store = CustomQuickRepliesStore(dao)
                val context = ApplicationProvider.getApplicationContext<Context>()
                val roleController = FakeQuickReplyRoleController()
                val onboardingStore = FakeQuickReplyOnboardingStore()
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = onboardingStore,
                        smsRoleController = roleController,
                        accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                        inboxCounter =
                            object : TelephonyInboxCounter {
                                override suspend fun countInboxMessagesReadOnly(): Int = 0
                            },
                        ioDispatcher = dispatcher,
                    )
                val detector =
                    object : InstallSourceDetector {
                        override fun classifyInstallSource(): InstallSourceClassification =
                            InstallSourceClassification.fromApi33InstallSource(34, 2)

                        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
                    }
                val viewModel =
                    SettingsViewModel(
                        context = context,
                        installSourceDetector = detector,
                        smsRoleController = roleController,
                        backgroundInboxSorter = sorter,
                        customQuickRepliesStore = store,
                        ioDispatcher = dispatcher,
                    )
                testScheduler.advanceUntilIdle()

                assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, viewModel.uiState.value.quickReplyTemplates)

                viewModel.onReorderQuickReply(fromIndex = 1, toIndex = 0)
                testScheduler.advanceUntilIdle()

                val expected =
                    listOf(
                        QuickReplyDefaults.DEFAULT_TEMPLATES[1],
                        QuickReplyDefaults.DEFAULT_TEMPLATES[0],
                    ) + QuickReplyDefaults.DEFAULT_TEMPLATES.drop(2)
                assertEquals(expected, viewModel.uiState.value.quickReplyTemplates)
                assertEquals(expected, store.getTemplates())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `SettingsCustomQuickRepliesCard shows move up and down controls with TalkBack labels and boundary disabling`() {
        val reorders = mutableListOf<Pair<Int, Int>>()
        val templates = listOf("On my way", "Call you back", "Sounds good")

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(
                    LocalSettingsQuickReplyReorderHandler provides { from, to -> reorders += from to to },
                ) {
                    SettingsCustomQuickRepliesCard(
                        templates = templates,
                        onAddQuickReply = {},
                        onEditQuickReply = { _, _ -> },
                        onDeleteQuickReply = {},
                        onResetQuickRepliesToDefaults = {},
                        initialExpanded = true,
                    )
                }
            }
        }

        // First item: move up disabled, move down enabled
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.quickReplyMoveUpButton(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply On my way up")
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.quickReplyMoveDownButton(0))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .assertContentDescriptionEquals("Move quick reply On my way down")
            .performClick()

        // Last item: move up enabled, move down disabled
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.quickReplyMoveUpButton(2))
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertContentDescriptionEquals("Move quick reply Sounds good up")
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.quickReplyMoveDownButton(2))
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Move quick reply Sounds good down")

        assertEquals(listOf(0 to 1, 2 to 1), reorders)
    }

    @Test
    fun `SettingsViewModel runs quick reply observation and mutations on ioDispatcher`() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDelegate = StandardTestDispatcher(testScheduler)
            val trackingIoDispatcher = TrackingDispatcher(ioDelegate)
            val ioOperations = CopyOnWriteArrayList<String>()
            val mainOperations = CopyOnWriteArrayList<String>()
            Dispatchers.setMain(mainDispatcher)
            try {
                val dao =
                    FakeQuickReplyMetadataDao { operation ->
                        if (trackingIoDispatcher.isExecutingOnIo.get()) {
                            ioOperations += operation
                        } else {
                            mainOperations += operation
                        }
                    }
                val viewModel = createQuickReplySettingsViewModel(dao = dao, ioDispatcher = trackingIoDispatcher)
                testScheduler.advanceUntilIdle()

                viewModel.onAddQuickReply("Running five minutes late")
                viewModel.onEditQuickReply(index = 0, newText = "Almost there")
                viewModel.onReorderQuickReply(fromIndex = 0, toIndex = 1)
                viewModel.onDeleteQuickReply(index = 0)
                viewModel.onResetQuickRepliesToDefaults()
                testScheduler.advanceUntilIdle()

                assertEquals(emptyList<String>(), mainOperations)
                assertTrue(ioOperations.contains("observeByKey"))
                assertTrue(ioOperations.contains("getByKey"))
                assertTrue(ioOperations.contains("upsert"))
                assertTrue(ioOperations.contains("deleteByKey"))
                assertEquals(QuickReplyDefaults.DEFAULT_TEMPLATES, viewModel.uiState.value.quickReplyTemplates)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun createQuickReplySettingsViewModel(
        dao: AppMetadataDao,
        ioDispatcher: CoroutineDispatcher,
    ): SettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = FakeQuickReplyRoleController()
        val onboardingStore = FakeQuickReplyOnboardingStore()
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = ioDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = context,
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            customQuickRepliesStore = CustomQuickRepliesStore(dao),
            ioDispatcher = ioDispatcher,
        )
    }

    private class TrackingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val isExecutingOnIo = AtomicBoolean(false)

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            delegate.dispatch(context) {
                isExecutingOnIo.set(true)
                try {
                    block.run()
                } finally {
                    isExecutingOnIo.set(false)
                }
            }
        }
    }

    private class FakeQuickReplyMetadataDao(
        private val onOperation: (String) -> Unit = {},
    ) : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
            entries
                .map { it[key] }
                .onStart { onOperation("observeByKey") }

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            onOperation("getByKey")
            return entries.value[key]
        }

        override suspend fun upsert(entity: AppMetadataEntity) {
            onOperation("upsert")
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            onOperation("deleteByKey")
            entries.value = entries.value - key
        }
    }

    private class FakeQuickReplyOnboardingStore : OnboardingStateStore {
        private val flow = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeQuickReplyRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
