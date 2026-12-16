package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Single-writer background actor that performs initial [readFromStore] hydration before
 * processing coalesced [writeToStore] snapshots via a [Channel.CONFLATED] channel on
 * [ioDispatcher].
 *
 * Neither [readFromStore] nor [writeToStore] is ever invoked while holding the caller's state lock.
 */
internal class SerializedPinStoreActor<T : Any>(
    ioDispatcher: CoroutineDispatcher,
    private val readFromStore: () -> T,
    private val writeToStore: (T) -> Unit,
    private val onHydrated: (Result<T>) -> Boolean,
    private val nextSnapshotToPersist: (persistedGeneration: Long) -> Pair<Long, T>?,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val writeChannel = Channel<Unit>(Channel.CONFLATED)
    private val hydrationComplete = CompletableDeferred<Unit>()
    private val _isHydrated = MutableStateFlow(false)
    val isHydrated: StateFlow<Boolean> = _isHydrated.asStateFlow()

    private val ioLock = Any()
    private val persistedGeneration = MutableStateFlow(0L)

    init {
        scope.launch {
            val readResult = runCatching { readFromStore() }
            val needsPostHydrationWrite = onHydrated(readResult)
            _isHydrated.value = true
            hydrationComplete.complete(Unit)
            if (needsPostHydrationWrite) {
                drainPendingWrites()
            }
            writeChannel.consumeEach {
                drainPendingWrites()
            }
        }
    }

    fun enqueueWrite() {
        writeChannel.trySend(Unit)
    }

    fun <R> withSerializedWriteLock(block: () -> R): R = synchronized(ioLock) { block() }

    fun markPersistedUpTo(generation: Long) {
        if (generation > persistedGeneration.value) {
            persistedGeneration.value = generation
        }
    }

    suspend fun awaitHydration() {
        hydrationComplete.await()
    }

    suspend fun awaitPersistedGeneration(targetGeneration: Long) {
        awaitHydration()
        if (targetGeneration <= 0L) return
        persistedGeneration.first { it >= targetGeneration }
    }

    private fun drainPendingWrites() {
        while (true) {
            synchronized(ioLock) {
                val next = nextSnapshotToPersist(persistedGeneration.value) ?: return
                val (targetGeneration, snapshot) = next
                runCatching { writeToStore(snapshot) }
                markPersistedUpTo(targetGeneration)
            }
        }
    }
}
