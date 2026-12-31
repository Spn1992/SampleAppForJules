package com.mysmsapp.privatesms.feature.blocking

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1252BlockingSafPickerGuardTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                appMetadataDao = database.appMetadataDao(),
                trustedSenderDao = database.trustedSenderDao(),
                database = database,
            )
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = testDispatcher,
            previewDebounceMillis = 0L,
        )

    @Test
    fun exportBlocklistPicker_activityNotFound_publishesLocalizedErrorBanner() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            val result =
                launchBlocklistDocumentPicker(
                    launch = { throw ActivityNotFoundException("No document picker") },
                    onFailure = { viewModel.onBlocklistDocumentPickerUnavailable() },
                )

            assertEquals(ActivityLaunchResult.Unavailable, result)
            val state = viewModel.uiState.value
            assertFalse(state.isBlocklistTransferInProgress)
            assertTrue(state.statusBannerIsError)
            assertNull(state.statusBannerTransfer)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_document_picker_unavailable),
                state.statusBannerRes,
            )
        }

    @Test
    fun importBlocklistPicker_securityDenied_publishesLocalizedErrorBanner() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            val result =
                launchBlocklistDocumentPicker(
                    launch = { throw SecurityException("Restricted profile") },
                    onFailure = { viewModel.onBlocklistDocumentPickerUnavailable() },
                )

            assertEquals(ActivityLaunchResult.SecurityDenied, result)
            val state = viewModel.uiState.value
            assertFalse(state.isBlocklistTransferInProgress)
            assertTrue(state.statusBannerIsError)
            assertNull(state.statusBannerTransfer)
            assertEquals(
                BlockingTextResource.Plain(R.string.blocking_document_picker_unavailable),
                state.statusBannerRes,
            )
        }

    @Test
    fun blocklistPicker_success_doesNotPublishErrorBanner() =
        runTest(testDispatcher) {
            val viewModel = createViewModel()
            advanceUntilIdle()

            val result =
                launchBlocklistDocumentPicker(
                    launch = { /* no-op happy path */ },
                    onFailure = { viewModel.onBlocklistDocumentPickerUnavailable() },
                )

            assertEquals(ActivityLaunchResult.LaunchedPrimary, result)
            assertTrue(result.isSuccess)
            assertNull(viewModel.uiState.value.statusBannerRes)
            assertFalse(viewModel.uiState.value.statusBannerIsError)
        }
}
