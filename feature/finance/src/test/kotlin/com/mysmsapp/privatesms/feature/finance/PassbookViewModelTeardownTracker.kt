package com.mysmsapp.privatesms.feature.finance

import android.os.Looper
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.robolectric.shadows.ShadowLooper
import java.util.Collections
import java.util.concurrent.TimeUnit

private const val DEFAULT_VIEW_MODEL_TEARDOWN_TIMEOUT_MILLIS = 5_000L
private const val TEARDOWN_POLL_INTERVAL_MILLIS = 5L

internal class PassbookViewModelTeardownTracker(
    private val timeoutMillis: Long = DEFAULT_VIEW_MODEL_TEARDOWN_TIMEOUT_MILLIS,
) {
    private val trackedViewModels = Collections.synchronizedList(mutableListOf<PassbookViewModel>())

    fun track(viewModel: PassbookViewModel): PassbookViewModel {
        trackedViewModels.add(viewModel)
        return viewModel
    }

    fun cancelAndJoinAll(onPoll: () -> Unit = {}) {
        val snapshot =
            synchronized(trackedViewModels) {
                val copy = trackedViewModels.toList()
                trackedViewModels.clear()
                copy
            }
        if (snapshot.isEmpty()) return
        snapshot.forEach { vm -> vm.viewModelScope.cancel() }
        val jobs = snapshot.mapNotNull { vm -> vm.viewModelScope.coroutineContext[Job] }
        awaitJobsCompleted(jobs = jobs, timeoutMillis = timeoutMillis, onPoll = onPoll)
    }
}

private fun awaitJobsCompleted(
    jobs: List<Job>,
    timeoutMillis: Long,
    onPoll: () -> Unit = {},
) {
    if (jobs.isEmpty() || jobs.all { it.isCompleted }) return
    onPoll()
    if (jobs.all { it.isCompleted }) return
    val isOnMainLooper =
        runCatching { Looper.myLooper() != null && Looper.myLooper() == Looper.getMainLooper() }
            .getOrDefault(false)
    if (!isOnMainLooper) {
        runBlocking {
            withTimeout(timeoutMillis) {
                jobs.forEach { it.join() }
            }
        }
        return
    }
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (jobs.any { !it.isCompleted }) {
        onPoll()
        ShadowLooper.idleMainLooper()
        if (jobs.all { it.isCompleted }) return
        if (System.nanoTime() >= deadlineNanos) {
            error("Timed out after ${timeoutMillis}ms waiting for PassbookViewModel.viewModelScope cancellation")
        }
        Thread.sleep(TEARDOWN_POLL_INTERVAL_MILLIS)
    }
}
