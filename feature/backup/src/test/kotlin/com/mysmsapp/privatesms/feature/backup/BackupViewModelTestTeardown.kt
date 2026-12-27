package com.mysmsapp.privatesms.feature.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private const val GRACEFUL_SHUTDOWN_TIMEOUT_SECONDS = 5L
private const val FORCED_SHUTDOWN_TIMEOUT_SECONDS = 2L

private val nextBackupViewModelKey = AtomicLong(0L)

internal fun registerBackupViewModelInStore(
    store: ViewModelStore,
    viewModel: BackupSettingsViewModel,
): BackupSettingsViewModel {
    val key = "backup_settings_vm_${nextBackupViewModelKey.incrementAndGet()}"
    return ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = viewModel as T
        },
    )[key, BackupSettingsViewModel::class.java]
}

internal fun shutdownAndAwaitExecutors(vararg executors: ExecutorService?) {
    val active = executors.filterNotNull()
    active.forEach { it.shutdown() }
    active.forEach { executor ->
        if (!executor.awaitTermination(GRACEFUL_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            executor.shutdownNow()
            executor.awaitTermination(FORCED_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun tearDownBackupViewModelTest(
    viewModelStore: ViewModelStore? = null,
    vararg executors: ExecutorService?,
    beforeResetMain: (() -> Unit)? = null,
) {
    try {
        try {
            viewModelStore?.clear()
        } finally {
            shutdownAndAwaitExecutors(*executors)
        }
        beforeResetMain?.invoke()
    } finally {
        Dispatchers.resetMain()
    }
}
