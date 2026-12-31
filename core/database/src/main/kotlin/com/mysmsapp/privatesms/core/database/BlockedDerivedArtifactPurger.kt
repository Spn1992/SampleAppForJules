package com.mysmsapp.privatesms.core.database

import kotlinx.coroutines.CancellationException

/**
 * Shared post-import / post-mutation derived artifact purger usable from both `:feature:blocking`
 * and `:feature:backup` without introducing cross-feature Gradle dependencies.
 *
 * Removes [ExtractedOfferEntity] rows and purges matching [ReminderScheduleEntity] rows (via the
 * caller-supplied reminder purgers backed by `DirectBootScheduleCoordinator`) for all currently
 * active block rules. Must be invoked outside Room transactions to keep DB transactions bounded.
 *
 * Strictly offline and privacy-safe: never logs sender addresses, patterns, or message bodies.
 */
object BlockedDerivedArtifactPurger {
    @Suppress("LongParameterList")
    suspend fun purgeForActiveBlockRules(
        blockRuleMatcher: BlockRuleMatcher,
        extractedOfferDao: ExtractedOfferDao? = null,
        reminderScheduleDao: ReminderScheduleDao? = null,
        passbookDao: PassbookDao? = null,
        purgeRemindersForSourceMessageIds: (suspend (Collection<Long>, Long) -> Int)? = null,
        purgeRemindersForNormalizedSenderKeys: (suspend (Collection<String>, Long) -> Int)? = null,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val hasWork =
            extractedOfferDao != null ||
                (reminderScheduleDao != null && passbookDao != null && purgeRemindersForSourceMessageIds != null) ||
                (reminderScheduleDao != null && purgeRemindersForNormalizedSenderKeys != null)
        if (!hasWork) return

        val snapshot = blockRuleMatcher.loadCompiledSnapshot()
        if (snapshot.isEmpty) return

        if (extractedOfferDao != null) {
            runQuietly {
                pruneBlockedOffers(
                    blockRuleMatcher = blockRuleMatcher,
                    offerDao = extractedOfferDao,
                    passbookDao = passbookDao,
                    snapshot = snapshot,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
        if (reminderScheduleDao != null && passbookDao != null && purgeRemindersForSourceMessageIds != null) {
            runQuietly {
                purgeBlockedReminders(
                    blockRuleMatcher = blockRuleMatcher,
                    reminderDao = reminderScheduleDao,
                    messageDao = passbookDao,
                    purger = purgeRemindersForSourceMessageIds,
                    snapshot = snapshot,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
        if (reminderScheduleDao != null && purgeRemindersForNormalizedSenderKeys != null) {
            runQuietly {
                purgeBlockedRemindersBySenderKey(
                    blockRuleMatcher = blockRuleMatcher,
                    reminderDao = reminderScheduleDao,
                    purger = purgeRemindersForNormalizedSenderKeys,
                    snapshot = snapshot,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runQuietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Privacy-safe: never log sender addresses, patterns, or message bodies.
        }
    }

    private suspend fun pruneBlockedOffers(
        blockRuleMatcher: BlockRuleMatcher,
        offerDao: ExtractedOfferDao,
        passbookDao: PassbookDao?,
        snapshot: CompiledBlockRuleSnapshot,
        nowEpochMillis: Long,
    ) {
        val candidates = offerDao.getOfferMatchCandidates(nowEpochMillis)
        if (candidates.isEmpty()) return
        val smsBodyById =
            passbookDao
                ?.getSmsByIds(candidates.map { it.sourceSmsId })
                ?.associate { it.smsId to it.previewBody }
                .orEmpty()
        val matchingSmsIds =
            candidates
                .asSequence()
                .filter { candidate ->
                    val body = smsBodyById[candidate.sourceSmsId] ?: candidate.sourceBodyPreview
                    blockRuleMatcher.isBlocked(snapshot, candidate.senderAddress, body)
                }.map { it.sourceSmsId }
                .distinct()
                .toList()
        if (matchingSmsIds.isNotEmpty()) {
            offerDao.deleteBySourceSmsIdsChunked(matchingSmsIds)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun purgeBlockedReminders(
        blockRuleMatcher: BlockRuleMatcher,
        reminderDao: ReminderScheduleDao,
        messageDao: PassbookDao,
        purger: suspend (Collection<Long>, Long) -> Int,
        snapshot: CompiledBlockRuleSnapshot,
        nowEpochMillis: Long,
    ) {
        val reminderSourceIds = reminderDao.getDistinctReminderSourceMessageIds()
        if (reminderSourceIds.isEmpty()) return
        val candidateSmsIds =
            reminderSourceIds.flatMap { id ->
                listOf("sms:$id", id.toString())
            }
        val smsById = messageDao.getSmsByIds(candidateSmsIds).associateBy { it.smsId }
        if (smsById.isEmpty()) return
        val matchingSourceIds =
            reminderSourceIds.filter { sourceId ->
                val sms = smsById["sms:$sourceId"] ?: smsById[sourceId.toString()] ?: return@filter false
                blockRuleMatcher.isBlocked(snapshot, sms.senderAddress, sms.previewBody)
            }
        if (matchingSourceIds.isNotEmpty()) {
            purger.invoke(matchingSourceIds, nowEpochMillis)
        }
    }

    private suspend fun purgeBlockedRemindersBySenderKey(
        blockRuleMatcher: BlockRuleMatcher,
        reminderDao: ReminderScheduleDao,
        purger: suspend (Collection<String>, Long) -> Int,
        snapshot: CompiledBlockRuleSnapshot,
        nowEpochMillis: Long,
    ) {
        val senderKeys = reminderDao.getDistinctReminderNormalizedSenderKeys()
        if (senderKeys.isEmpty()) return
        val matchingSenderKeys =
            senderKeys.filter { senderKey ->
                blockRuleMatcher.isBlocked(snapshot, senderKey, "")
            }
        if (matchingSenderKeys.isNotEmpty()) {
            purger.invoke(matchingSenderKeys, nowEpochMillis)
        }
    }
}
