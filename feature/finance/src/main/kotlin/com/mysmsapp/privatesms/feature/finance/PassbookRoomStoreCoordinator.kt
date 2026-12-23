package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Shared concurrency delegate for Room-backed Passbook stores that perform optimistic in-memory
 * `StateFlow` updates with serialized persistence, erasure-generation staleness guards, and
 * deferred snapshot reconciliation across one or more observed Room streams.
 *
 * Callers must instantiate this coordinator after initializing their `MutableStateFlow` properties
 * so [onEraseLocked] never observes uninitialized state if a [DatabaseDataErasureNotifier] event
 * fires immediately after listener registration.
 */
internal class PassbookRoomStoreCoordinator(
    private val ioDispatcher: CoroutineDispatcher,
    private val onEraseLocked: () -> Unit,
) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val persistMutex = Mutex()
    private val streams = ArrayList<ObservedStream<*, *>>()
    private var lastPersistJob: Job? = null
    private var pendingWriteCount: Int = 0
    private var writeGeneration: Long = 0L
    private var erasureGeneration: Long = 0L

    private val erasureListener: () -> Unit = {
        synchronized(lock) {
            erasureGeneration++
            writeGeneration++
            streams.forEach { it.hasDeferredSnapshot = false }
            onEraseLocked()
        }
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
    }

    fun <T> withLock(block: () -> T): T = synchronized(lock, block)

    suspend fun <T> withPersistLock(operation: suspend () -> T): T =
        withContext(ioDispatcher) {
            persistMutex.withLock {
                operation()
            }
        }

    fun enqueueStartupTask(operation: suspend () -> Unit): Job {
        val startupJob =
            scope.launch {
                persistMutex.withLock {
                    operation()
                }
            }
        synchronized(lock) {
            lastPersistJob = startupJob
        }
        return startupJob
    }

    fun <T, R> observeStream(
        flow: Flow<T>,
        fetchSnapshot: suspend () -> T,
        map: (T) -> R,
        applyLocked: (R) -> Unit,
        waitForJob: Job? = null,
    ) {
        val stream = ObservedStream(fetchSnapshot = fetchSnapshot, map = map, applyLocked = applyLocked)
        synchronized(lock) {
            streams.add(stream)
        }
        scope.launch {
            try {
                waitForJob?.join()
                flow.collect { rawSnapshot ->
                    collectSnapshot(stream, rawSnapshot)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Ignore non-cancellation stream errors (e.g., closed database during teardown).
            }
        }
    }

    fun enqueuePersistLocked(operation: suspend () -> Unit) {
        writeGeneration++
        pendingWriteCount++
        val enqueuedErasureGeneration = erasureGeneration
        val previousJob = lastPersistJob
        lastPersistJob =
            scope.launch {
                previousJob?.join()
                persistMutex.withLock {
                    try {
                        val isStaleAfterErasure =
                            synchronized(lock) { erasureGeneration != enqueuedErasureGeneration }
                        if (!isStaleAfterErasure) {
                            operation()
                        }
                    } finally {
                        refreshDeferredSnapshotsLocked()
                    }
                }
            }
    }

    suspend fun awaitPendingWrites() {
        while (true) {
            val job = synchronized(lock) { lastPersistJob } ?: return
            job.join()
            val currentJob = synchronized(lock) { lastPersistJob }
            if (currentJob === job) return
        }
    }

    private suspend fun <T, R> collectSnapshot(
        stream: ObservedStream<T, R>,
        rawSnapshot: T,
    ) {
        val observedGeneration =
            synchronized(lock) {
                if (pendingWriteCount > 0) {
                    stream.hasDeferredSnapshot = true
                    return
                }
                writeGeneration
            }
        if (observedGeneration == 0L) {
            val mapped = stream.map(rawSnapshot)
            synchronized(lock) {
                if (pendingWriteCount == 0 && writeGeneration == 0L) {
                    stream.applyLocked(mapped)
                }
            }
        } else {
            val freshRaw =
                try {
                    persistMutex.withLock { stream.fetchSnapshot() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    return
                }
            val mapped = stream.map(freshRaw)
            synchronized(lock) {
                if (pendingWriteCount == 0 && writeGeneration == observedGeneration) {
                    stream.applyLocked(mapped)
                }
            }
        }
    }

    private suspend fun refreshDeferredSnapshotsLocked() {
        var refreshGeneration = 0L
        val deferredStreams =
            synchronized(lock) {
                pendingWriteCount = (pendingWriteCount - 1).coerceAtLeast(0)
                if (pendingWriteCount == 0) {
                    val pending = streams.filter { it.hasDeferredSnapshot }
                    if (pending.isNotEmpty()) {
                        pending.forEach { it.hasDeferredSnapshot = false }
                        refreshGeneration = writeGeneration
                        pending
                    } else {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
            }
        for (stream in deferredStreams) {
            stream.refreshDeferred(refreshGeneration)
        }
    }

    private inner class ObservedStream<T, R>(
        val fetchSnapshot: suspend () -> T,
        val map: (T) -> R,
        val applyLocked: (R) -> Unit,
    ) {
        var hasDeferredSnapshot: Boolean = false

        suspend fun refreshDeferred(generation: Long) {
            val freshRaw =
                try {
                    fetchSnapshot()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    return
                }
            val mapped = map(freshRaw)
            synchronized(lock) {
                if (pendingWriteCount == 0 && writeGeneration == generation) {
                    applyLocked(mapped)
                }
            }
        }
    }
}
