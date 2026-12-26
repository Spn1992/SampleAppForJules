package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlocklistImportOffloadTest {
    private lateinit var ioExecutor: ExecutorService
    private lateinit var ioDispatcher: CoroutineDispatcher
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "test-blocking-saf-io")
            }
        ioDispatcher = ioExecutor.asCoroutineDispatcher()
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
        ioExecutor.shutdownNow()
        database.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(): BlockingViewModel =
        BlockingViewModel(
            repository = repository,
            report1909Dispatcher = Report1909Dispatcher { _, _ -> Report1909DispatchResult.Queued },
            ioDispatcher = ioDispatcher,
            previewDebounceMillis = 0L,
        )

    private fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", condition())
    }

    @Test
    fun prepareBlocklistImport_evaluatesResolveFileNameHintOnIoDispatcher() {
        val viewModel = createViewModel()
        val observedThread = AtomicReference<String?>()
        val csvContent =
            """
            number,type
            +15550001111,blacklist
            """.trimIndent()

        viewModel.prepareBlocklistImport(
            resolveFileNameHint = {
                observedThread.set(Thread.currentThread().name)
                "rules-export.csv"
            },
            openInputStream = { ByteArrayInputStream(csvContent.toByteArray(StandardCharsets.UTF_8)) },
        )

        awaitCondition {
            viewModel.uiState.value.activeOverlay is BlockingOverlayState.BlocklistImportPreview
        }
        assertTrue(
            "Expected IO dispatcher thread, got ${observedThread.get()}",
            observedThread.get()?.startsWith("test-blocking-saf-io") == true,
        )
        val preview = viewModel.uiState.value.activeOverlay as BlockingOverlayState.BlocklistImportPreview
        assertEquals(BlocklistImportFormat.CSV, preview.preview.parsed.format)
        assertEquals(1, preview.preview.parsed.rules.size)
    }

    @Test
    fun prepareBlocklistImport_preservesExplicitFileNameHintWithoutCallingResolver() {
        val viewModel = createViewModel()
        val resolverCalled = AtomicBoolean(false)
        val csvContent =
            """
            number,type
            +15550002222,blacklist
            """.trimIndent()

        viewModel.prepareBlocklistImport(
            fileNameHint = "explicit.csv",
            openInputStream = { ByteArrayInputStream(csvContent.toByteArray(StandardCharsets.UTF_8)) },
            resolveFileNameHint = {
                resolverCalled.set(true)
                "ignored.txt"
            },
        )

        awaitCondition {
            viewModel.uiState.value.activeOverlay is BlockingOverlayState.BlocklistImportPreview
        }
        assertFalse(resolverCalled.get())
        val preview = viewModel.uiState.value.activeOverlay as BlockingOverlayState.BlocklistImportPreview
        assertEquals(BlocklistImportFormat.CSV, preview.preview.parsed.format)
    }

    @Test
    fun prepareBlocklistImport_handlesResolverSecurityExceptionGracefully() {
        val viewModel = createViewModel()
        val txtContent = "+15550003333\n"

        viewModel.prepareBlocklistImport(
            resolveFileNameHint = { throw SecurityException("DocumentsProvider query denied") },
            openInputStream = { ByteArrayInputStream(txtContent.toByteArray(StandardCharsets.UTF_8)) },
        )

        awaitCondition {
            viewModel.uiState.value.activeOverlay is BlockingOverlayState.BlocklistImportPreview
        }
        val preview = viewModel.uiState.value.activeOverlay as BlockingOverlayState.BlocklistImportPreview
        assertEquals(1, preview.preview.parsed.rules.size)
    }
}
