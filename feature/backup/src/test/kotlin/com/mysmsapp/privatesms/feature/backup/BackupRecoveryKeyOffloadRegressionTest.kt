package com.mysmsapp.privatesms.feature.backup

import androidx.lifecycle.ViewModelStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class BackupRecoveryKeyOffloadRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private fun createViewModel(
        viewModelStore: ViewModelStore,
        repo: FakeBackupConfigRepository,
        ioDispatcher: CoroutineDispatcher,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val safDir = tempFolder.newFolder()
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                        driveSyncClient = NoOpDriveSyncClient,
                        logger = logger,
                        argon2Config = fastArgon2Config,
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options = BackupSettingsViewModelOptions(ioDispatcher = ioDispatcher),
            ),
        )
    }

    private fun TestScope.drainHydration(ioExecutor: ExecutorService) {
        repeat(3) {
            runCurrent()
            ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
            advanceUntilIdle()
        }
    }

    @Test
    fun onRecoveryKeyAuthenticated_dispatchesLookupToIoDispatcher_andNeverBlocksMainThread() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioThreadName = "recovery-key-io-worker"
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, ioThreadName).apply { isDaemon = true }
                }
            val viewModelStore = ViewModelStore()
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            Dispatchers.setMain(mainDispatcher)
            try {
                val callingThreadName = Thread.currentThread().name
                val trackLookup = AtomicBoolean(false)
                val observedThreadName = AtomicReference<String?>(null)
                val lookupCompleted = CountDownLatch(1)
                val lookupCallCount = AtomicInteger(0)
                val expectedKey = "ABCD-EFGH-JKLM-NPQR"
                val repo =
                    object : FakeBackupConfigRepository(recoveryKey = expectedKey) {
                        override fun getPrintableRecoveryKey(): String {
                            if (trackLookup.get()) {
                                lookupCallCount.incrementAndGet()
                                observedThreadName.set(Thread.currentThread().name)
                                return super.getPrintableRecoveryKey().also { lookupCompleted.countDown() }
                            }
                            return super.getPrintableRecoveryKey()
                        }
                    }
                val viewModel = createViewModel(viewModelStore = viewModelStore, repo = repo, ioDispatcher = ioDispatcher)
                drainHydration(ioExecutor)

                trackLookup.set(true)
                viewModel.onRecoveryKeyAuthenticated()

                // Must not execute synchronously on the calling/main thread.
                assertEquals(0, lookupCallCount.get())
                assertEquals("", viewModel.uiState.value.printableRecoveryKey)
                assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)

                runCurrent()
                assertTrue(
                    "Expected recovery key lookup to execute on IO dispatcher",
                    lookupCompleted.await(5, TimeUnit.SECONDS),
                )
                ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
                advanceUntilIdle()

                assertEquals(1, lookupCallCount.get())
                assertTrue(
                    "Expected lookup on $ioThreadName but ran on ${observedThreadName.get()}",
                    observedThreadName.get().orEmpty().startsWith(ioThreadName),
                )
                assertNotEquals(callingThreadName, observedThreadName.get())
                assertEquals(expectedKey, viewModel.uiState.value.printableRecoveryKey)
                assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    ioExecutor,
                    beforeResetMain = {
                        ioDispatcher.close()
                        advanceUntilIdle()
                    },
                )
            }
        }

    @Test
    fun onRevokeBackupAuthState_duringInFlightRecoveryKeyLookup_cancelsAndPreventsDialogReveal() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "recovery-key-revoke-io").apply { isDaemon = true }
                }
            val viewModelStore = ViewModelStore()
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val allowLookupReturn = CountDownLatch(1)
            Dispatchers.setMain(mainDispatcher)
            try {
                val interceptLookup = AtomicBoolean(false)
                val lookupStarted = CountDownLatch(1)
                val lookupReturned = CountDownLatch(1)
                val repo =
                    object : FakeBackupConfigRepository(recoveryKey = "REVK-1111-2222-3333") {
                        override fun getPrintableRecoveryKey(): String {
                            if (interceptLookup.get()) {
                                lookupStarted.countDown()
                                allowLookupReturn.await(5, TimeUnit.SECONDS)
                                return super.getPrintableRecoveryKey().also { lookupReturned.countDown() }
                            }
                            return super.getPrintableRecoveryKey()
                        }
                    }
                val viewModel = createViewModel(viewModelStore = viewModelStore, repo = repo, ioDispatcher = ioDispatcher)
                drainHydration(ioExecutor)

                interceptLookup.set(true)
                viewModel.onRecoveryKeyAuthenticated()
                runCurrent()
                assertTrue("Expected IO lookup to start", lookupStarted.await(5, TimeUnit.SECONDS))

                // Revoke auth while Keystore/file I/O is still blocked on the IO thread.
                viewModel.onRevokeBackupAuthState()
                allowLookupReturn.countDown()
                assertTrue("Expected blocked IO lookup to unwind", lookupReturned.await(5, TimeUnit.SECONDS))
                ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
                assertEquals("", viewModel.uiState.value.printableRecoveryKey)
            } finally {
                allowLookupReturn.countDown()
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    ioExecutor,
                    beforeResetMain = {
                        ioDispatcher.close()
                        advanceUntilIdle()
                    },
                )
            }
        }

    @Test
    fun onDismissRecoveryKeyDialog_duringInFlightRecoveryKeyLookup_cancelsAndPreventsDialogReveal() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioExecutor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "recovery-key-dismiss-io").apply { isDaemon = true }
                }
            val viewModelStore = ViewModelStore()
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val allowLookupReturn = CountDownLatch(1)
            Dispatchers.setMain(mainDispatcher)
            try {
                val interceptLookup = AtomicBoolean(false)
                val lookupStarted = CountDownLatch(1)
                val lookupReturned = CountDownLatch(1)
                val repo =
                    object : FakeBackupConfigRepository(recoveryKey = "DSMS-4444-5555-6666") {
                        override fun getPrintableRecoveryKey(): String {
                            if (interceptLookup.get()) {
                                lookupStarted.countDown()
                                allowLookupReturn.await(5, TimeUnit.SECONDS)
                                return super.getPrintableRecoveryKey().also { lookupReturned.countDown() }
                            }
                            return super.getPrintableRecoveryKey()
                        }
                    }
                val viewModel = createViewModel(viewModelStore = viewModelStore, repo = repo, ioDispatcher = ioDispatcher)
                drainHydration(ioExecutor)

                interceptLookup.set(true)
                viewModel.onRecoveryKeyAuthenticated()
                runCurrent()
                assertTrue("Expected IO lookup to start", lookupStarted.await(5, TimeUnit.SECONDS))

                // Dismiss dialog while lookup is still in flight.
                viewModel.onDismissRecoveryKeyDialog()
                allowLookupReturn.countDown()
                assertTrue("Expected blocked IO lookup to unwind", lookupReturned.await(5, TimeUnit.SECONDS))
                ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
                advanceUntilIdle()

                assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
                assertEquals("", viewModel.uiState.value.printableRecoveryKey)
            } finally {
                allowLookupReturn.countDown()
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    ioExecutor,
                    beforeResetMain = {
                        ioDispatcher.close()
                        advanceUntilIdle()
                    },
                )
            }
        }

    @Test
    fun duplicateRecoveryKeyAuthentications_cancelPreviousLookup_andApplyOnlyLatestResult() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioExecutor =
                Executors.newFixedThreadPool(2) { runnable ->
                    Thread(runnable, "recovery-key-dup-io").apply { isDaemon = true }
                }
            val viewModelStore = ViewModelStore()
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val allowFirstReturn = CountDownLatch(1)
            Dispatchers.setMain(mainDispatcher)
            try {
                val interceptLookup = AtomicBoolean(false)
                val callCounter = AtomicInteger(0)
                val firstStarted = CountDownLatch(1)
                val firstReturned = CountDownLatch(1)
                val secondReturned = CountDownLatch(1)
                val repo =
                    object : FakeBackupConfigRepository() {
                        override fun getPrintableRecoveryKey(): String {
                            if (!interceptLookup.get()) return super.getPrintableRecoveryKey()
                            return if (callCounter.incrementAndGet() == 1) {
                                firstStarted.countDown()
                                allowFirstReturn.await(5, TimeUnit.SECONDS)
                                "STALE-KEY-1111-2222".also { firstReturned.countDown() }
                            } else {
                                "FRESH-KEY-3333-4444".also { secondReturned.countDown() }
                            }
                        }
                    }
                val viewModel = createViewModel(viewModelStore = viewModelStore, repo = repo, ioDispatcher = ioDispatcher)
                drainHydration(ioExecutor)

                interceptLookup.set(true)
                viewModel.onRecoveryKeyAuthenticated()
                runCurrent()
                assertTrue("Expected first lookup to start", firstStarted.await(5, TimeUnit.SECONDS))

                // Trigger a duplicate authentication while the first lookup is still blocked.
                viewModel.onRecoveryKeyAuthenticated()
                runCurrent()
                assertTrue("Expected second lookup to complete", secondReturned.await(5, TimeUnit.SECONDS))
                ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
                advanceUntilIdle()

                assertEquals("FRESH-KEY-3333-4444", viewModel.uiState.value.printableRecoveryKey)
                assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)

                // Now let the first blocked IO call finish; its stale result must be ignored.
                allowFirstReturn.countDown()
                assertTrue("Expected first lookup to unwind", firstReturned.await(5, TimeUnit.SECONDS))
                ioExecutor.submit {}.get(5, TimeUnit.SECONDS)
                advanceUntilIdle()

                assertEquals("FRESH-KEY-3333-4444", viewModel.uiState.value.printableRecoveryKey)
                assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)
            } finally {
                allowFirstReturn.countDown()
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    ioExecutor,
                    beforeResetMain = {
                        ioDispatcher.close()
                        advanceUntilIdle()
                    },
                )
            }
        }

    @Test
    fun recoveryKeyLookupFailure_keepsDialogClosedAndSurfacesSanitizedErrorStatus() =
        runTest {
            val viewModelStore = ViewModelStore()
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(mainDispatcher)
            try {
                val failLookup = AtomicBoolean(false)
                val repo =
                    object : FakeBackupConfigRepository() {
                        override fun getPrintableRecoveryKey(): String {
                            if (failLookup.get()) {
                                throw IOException("Keystore stream read failed for /data/user/0/secret")
                            }
                            return super.getPrintableRecoveryKey()
                        }
                    }
                val viewModel = createViewModel(viewModelStore = viewModelStore, repo = repo, ioDispatcher = ioDispatcher)
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.statusMessage)

                failLookup.set(true)
                viewModel.onRecoveryKeyAuthenticated()
                advanceUntilIdle()

                val state = viewModel.uiState.value
                assertFalse(state.showRecoveryKeyDialog)
                assertEquals("", state.printableRecoveryKey)
                assertEquals(BackupStatusKind.ERROR, state.statusKind)
                assertNotNull(state.statusMessage)
                assertEquals("Local backup credentials could not be loaded", state.statusMessage)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }
}
