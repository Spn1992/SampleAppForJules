package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.PinnedMessageDao
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import kotlinx.coroutines.CancellationException

/**
 * Shared deletion cleanup coordinator invoked across external sync reconciliation
 * (`TelephonySyncReconciler`, `SqlCipherTelephonySmsBatchIngestor`) and internal Vault / Trash /
 * Recycle Bin purge transitions (`VaultTrashStateMachine`, `TrashPurgeWorker`).
 *
 * Guarantees:
 * 1. Accepts canonical message IDs (`sms:<id>`, `mms:<id>`) and safely derives numeric SMS row IDs
 *    without failing on MMS IDs or malformed entries.
 * 2. Executes each derived store cleanup independently so a failure in one store never blocks
 *    cleanup in the remaining stores, rethrowing the first failure with any additional failures
 *    attached as suppressed exceptions.
 * 3. Preserves Direct Boot safety by skipping alarm and reminder purges while the user is locked,
 *    keeping retries idempotent after unlock.
 * 4. Never reads or writes `TelephonyProvider` so `TrashPurgeWorker` preserves its read-only guard.
 */
@Suppress("LongParameterList")
class MessageDeletionCleanupCoordinator(
    private val pinnedMessageDao: PinnedMessageDao? = null,
    private val starredMessageDao: StarredMessageDao? = null,
    private val reminderPurger: (suspend (smsRowIds: List<Long>) -> Unit)? = null,
    private val passbookPurger: (suspend (canonicalIds: List<String>) -> Unit)? = null,
    private val offerPurger: (suspend (canonicalIds: List<String>) -> Unit)? = null,
    private val isUserUnlocked: () -> Boolean = { true },
    private val threadReminderPurger: (suspend (threadIds: List<Long>) -> Unit)? = null,
) {
    /**
     * Cleans up thread-bound derived reminders for deleted [threadIds].
     */
    suspend fun cleanupDeletedThreads(threadIds: Collection<Long>) {
        if (threadIds.isEmpty()) return
        val normalizedThreadIds =
            threadIds
                .asSequence()
                .filter { it > 0L }
                .distinct()
                .toList()
        if (normalizedThreadIds.isEmpty()) return
        if (threadReminderPurger != null && isUserUnlocked()) {
            threadReminderPurger.invoke(normalizedThreadIds)
        }
    }

    /**
     * Cleans up derived message state for the supplied [canonicalMessageIds] (`sms:<id>`, `mms:<id>`).
     *
     * When [includePassbook] or [includeOffers] is `true`, the corresponding optional store purgers
     * are also executed independently alongside reminders, pins, and stars.
     */
    suspend fun cleanupDeletedMessages(
        canonicalMessageIds: Collection<String>,
        includePassbook: Boolean = false,
        includeOffers: Boolean = false,
    ) {
        if (canonicalMessageIds.isEmpty()) return
        val normalizedIds =
            canonicalMessageIds
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        if (normalizedIds.isEmpty()) return

        val smsRowIds = extractNumericSmsRowIds(normalizedIds)

        runStepsIndependently(
            {
                if (includePassbook && passbookPurger != null) {
                    passbookPurger.invoke(normalizedIds)
                }
            },
            {
                if (includeOffers && offerPurger != null) {
                    offerPurger.invoke(normalizedIds)
                }
            },
            {
                if (smsRowIds.isNotEmpty() && reminderPurger != null && isUserUnlocked()) {
                    reminderPurger.invoke(smsRowIds)
                }
            },
            {
                pinnedMessageDao?.unpinByMessageIds(normalizedIds)
            },
            {
                starredMessageDao?.unstarAll(normalizedIds)
            },
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runStepsIndependently(vararg steps: suspend () -> Unit) {
        var firstFailure: Throwable? = null
        for (step in steps) {
            try {
                step()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (firstFailure == null) {
                    firstFailure = t
                } else {
                    firstFailure.addSuppressed(t)
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure
        }
    }

    companion object {
        private const val SMS_ID_PREFIX = "sms:"
        private const val MMS_ID_PREFIX = "mms:"

        fun formatCanonicalMessageId(
            protocol: MessageProtocol,
            providerId: Long,
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "$SMS_ID_PREFIX$providerId"
                MessageProtocol.MMS -> "$MMS_ID_PREFIX$providerId"
            }

        fun extractNumericSmsRowIds(canonicalMessageIds: Collection<String>): List<Long> =
            canonicalMessageIds
                .mapNotNull { id ->
                    if (id.startsWith(SMS_ID_PREFIX)) {
                        id.substring(SMS_ID_PREFIX.length).toLongOrNull()?.takeIf { it > 0L }
                    } else {
                        null
                    }
                }.distinct()
    }
}
