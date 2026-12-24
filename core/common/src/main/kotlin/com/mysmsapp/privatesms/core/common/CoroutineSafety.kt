package com.mysmsapp.privatesms.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Executes [block] and wraps any non-cancellation [Exception] in [Result.failure].
 *
 * Always rethrows [CancellationException] so structured coroutine cancellation propagates cleanly,
 * and never catches [Error] subclasses (such as [OutOfMemoryError] or [AssertionError]).
 */
@Suppress("TooGenericExceptionCaught")
inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

/**
 * Launches a coroutine on this [CoroutineScope] that executes [block] inside [runSuspendCatching].
 *
 * Non-cancellation [Exception]s are routed to [onError] (or safely contained when [onError] is
 * null), while [CancellationException] and [Error] subclasses propagate without invoking [onError].
 */
fun CoroutineScope.launchGuarded(
    context: CoroutineContext = EmptyCoroutineContext,
    start: CoroutineStart = CoroutineStart.DEFAULT,
    onError: (suspend (Throwable) -> Unit)? = null,
    block: suspend CoroutineScope.() -> Unit,
): Job =
    launch(context = context, start = start) {
        runSuspendCatching {
            block()
        }.onFailure { error ->
            onError?.invoke(error)
        }
    }
