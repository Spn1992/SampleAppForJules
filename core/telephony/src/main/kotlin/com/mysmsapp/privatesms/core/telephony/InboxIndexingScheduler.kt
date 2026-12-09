package com.mysmsapp.privatesms.core.telephony

/**
 * Schedules and cancels the persistent, checkpointed WorkManager indexing pipeline.
 * Production binds this to `WorkManagerInboxIndexingScheduler` in `:app`.
 */
interface InboxIndexingScheduler {
    fun enqueueOrResumeIndexing()
    fun triggerTargetedReindex()
    fun cancelIndexing()
}

object NoOpInboxIndexingScheduler : InboxIndexingScheduler {
    override fun enqueueOrResumeIndexing() = Unit
    override fun triggerTargetedReindex() = Unit
    override fun cancelIndexing() = Unit
}
