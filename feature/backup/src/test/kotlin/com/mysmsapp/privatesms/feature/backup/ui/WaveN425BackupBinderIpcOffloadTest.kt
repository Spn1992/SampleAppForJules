package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN425BackupBinderIpcOffloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainThreadName = "backup-test-main"
    private val ioThreadName = "backup-test-io"

    private lateinit var viewModelStore: ViewModelStore
    private lateinit var mainExecutor: ExecutorService
    private lateinit var ioExecutor: ExecutorService
    private lateinit var mainDispatcher: CoroutineDispatcher
    private lateinit var ioDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        mainExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, mainThreadName) }
        ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadName) }
        mainDispatcher = mainExecutor.asCoroutineDispatcher()
        ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            ioExecutor,
            mainExecutor,
        )
    }

    @Test
    fun onBackupSettingsResumedAndXmlImportTrigger_invokeCanWriteSmsExclusivelyOnIoDispatcher() {
        val observedThreads = CopyOnWriteArrayList<String>()
        val roleHeld = AtomicBoolean(false)
        val store =
            RecordingRoleRestoreStore {
                observedThreads.add(Thread.currentThread().name)
                roleHeld.get()
            }
        val viewModel = createViewModel(restoreStore = store, ioDispatcher = ioDispatcher)

        // 1. XML import click when role is missing -> error banner set asynchronously on IO
        runOnMainBlocking { viewModel.onRequestXmlImport() }
        awaitCondition { viewModel.uiState.value.failedOperation == BackupRetryOperation.RequestDefaultSmsRole }
        assertFalse(viewModel.uiState.value.pendingXmlImportPickerLaunch)
        assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)

        // 2. Grant role and resume -> role check runs on IO and clears banner
        roleHeld.set(true)
        runOnMainBlocking { viewModel.onBackupSettingsResumed() }
        awaitCondition { viewModel.uiState.value.failedOperation == null }
        assertNull(viewModel.uiState.value.statusMessage)

        // 3. XML import click when role is held -> sets pendingXmlImportPickerLaunch on IO
        runOnMainBlocking { viewModel.onRequestXmlImport() }
        awaitCondition { viewModel.uiState.value.pendingXmlImportPickerLaunch }
        runOnMainBlocking { viewModel.onXmlImportPickerLaunched() }
        assertFalse(viewModel.uiState.value.pendingXmlImportPickerLaunch)

        // 4. onPreviewXmlStream does not call canWriteSmsToDevice synchronously on main thread
        roleHeld.set(false)
        runOnMainBlocking {
            viewModel.onPreviewXmlStream(
                openInputStream = { ByteArrayInputStream("<smses/>".toByteArray(StandardCharsets.UTF_8)) },
            )
        }
        awaitCondition { viewModel.uiState.value.failedOperation == BackupRetryOperation.RequestDefaultSmsRole }

        assertEquals(4, observedThreads.size)
        assertTrue(
            "Zero canWriteSmsToDevice() calls may execute on main thread, found: $observedThreads",
            observedThreads.none { it.startsWith(mainThreadName) },
        )
        assertTrue(
            "All canWriteSmsToDevice() calls must execute on effectiveIoDispatcher, found: $observedThreads",
            observedThreads.all { it.startsWith(ioThreadName) },
        )
    }

    @Test
    fun onRequestXmlImport_doubleTapWhileInFlight_onlyChecksRoleOnceAndOpensPickerOnce() {
        val checkStarted = CountDownLatch(1)
        val releaseCheck = CountDownLatch(1)
        val checkCount = AtomicInteger(0)
        val store =
            RecordingRoleRestoreStore {
                checkCount.incrementAndGet()
                checkStarted.countDown()
                releaseCheck.await(2, TimeUnit.SECONDS)
                true
            }
        val viewModel = createViewModel(restoreStore = store, ioDispatcher = ioDispatcher)

        try {
            // First tap starts async role check on IO
            runOnMainBlocking { viewModel.onRequestXmlImport() }
            assertTrue(checkStarted.await(2, TimeUnit.SECONDS))

            // Rapid double-tap while first check is still in flight must be ignored
            runOnMainBlocking { viewModel.onRequestXmlImport() }
            runOnMainBlocking { viewModel.onRequestXmlImport() }
        } finally {
            releaseCheck.countDown()
        }
        awaitCondition { viewModel.uiState.value.pendingXmlImportPickerLaunch }

        // Additional tap before picker consumes pendingXmlImportPickerLaunch is also ignored
        runOnMainBlocking { viewModel.onRequestXmlImport() }
        assertEquals(1, checkCount.get())
    }

    @Test
    fun simulatedBinderLatencyBenchmark_keepsXmlImportClickAndResumeNonBlockingOnMainThread() {
        val simulatedIpcLatencyMs = 50L
        val store =
            RecordingRoleRestoreStore {
                Thread.sleep(simulatedIpcLatencyMs)
                false
            }
        val viewModel = createViewModel(restoreStore = store, ioDispatcher = ioDispatcher)

        val syncBaselineMs =
            TimeUnit.NANOSECONDS.toMillis(
                measureNanoTime {
                    store.canWriteSmsToDevice()
                },
            )
        assertTrue("Expected sync baseline >= ${simulatedIpcLatencyMs}ms, was ${syncBaselineMs}ms", syncBaselineMs >= simulatedIpcLatencyMs)

        var clickDispatchMs = 0L
        runOnMainBlocking {
            clickDispatchMs =
                TimeUnit.NANOSECONDS.toMillis(
                    measureNanoTime {
                        viewModel.onRequestXmlImport()
                    },
                )
        }
        assertTrue(
            "Main-thread XML import click dispatch (${clickDispatchMs}ms) must stay far below IPC latency (${syncBaselineMs}ms)",
            clickDispatchMs < simulatedIpcLatencyMs,
        )
        awaitCondition { viewModel.uiState.value.failedOperation == BackupRetryOperation.RequestDefaultSmsRole }

        var resumeDispatchMs = 0L
        runOnMainBlocking {
            resumeDispatchMs =
                TimeUnit.NANOSECONDS.toMillis(
                    measureNanoTime {
                        viewModel.onBackupSettingsResumed()
                    },
                )
        }
        assertTrue(
            "Main-thread resume dispatch (${resumeDispatchMs}ms) must stay far below IPC latency (${syncBaselineMs}ms)",
            resumeDispatchMs < simulatedIpcLatencyMs,
        )
    }

    private fun createViewModel(
        restoreStore: SmsRestoreStore,
        ioDispatcher: CoroutineDispatcher,
    ): BackupSettingsViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val logger = PrivacySafeLogger()
        val configRepo = FakeBackupConfigRepository()
        val dispatchers =
            object : DispatcherProvider {
                override val io = ioDispatcher
                override val default = ioDispatcher
                override val main = mainDispatcher
            }
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = configRepo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger),
                        driveSyncClient = NoOpDriveSyncClient,
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = restoreStore,
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                dispatcherProvider = dispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = false,
                        ioDispatcher = ioDispatcher,
                        appName = "Private SMS",
                    ),
                resources = app.resources,
            ),
        )
    }

    private fun runOnMainBlocking(block: () -> Unit) {
        val future = mainExecutor.submit(block)
        future.get(5, TimeUnit.SECONDS)
    }

    private fun awaitCondition(
        timeoutMs: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            Thread.sleep(5L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    private class RecordingRoleRestoreStore(
        private val canWriteProvider: () -> Boolean,
    ) : SmsRestoreStore by InMemorySmsRestoreStore() {
        override fun canWriteSmsToDevice(): Boolean = canWriteProvider()
    }
}
