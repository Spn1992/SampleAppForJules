package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ContactsResolver

internal data class DirectShareResolutionPolicy(
    val isAuthStateHydrated: Boolean,
    val isAppLocked: Boolean,
    val isAppLockEnabled: Boolean,
    val hasPinStorageReadError: Boolean = false,
    val isDecoyVaultActive: Boolean = false,
    val isDisguisedLauncherAliasActive: Boolean = false,
) {
    val isSuppressed: Boolean
        get() =
            !isAuthStateHydrated ||
                isAppLocked ||
                isAppLockEnabled ||
                hasPinStorageReadError ||
                isDecoyVaultActive ||
                isDisguisedLauncherAliasActive
}

internal data class DirectShareLookupSources(
    val inboxThreadSummaryDaoProvider: () -> InboxThreadSummaryDao,
    val vaultTrashDaoProvider: () -> VaultTrashDao,
    val blockRuleMatcherProvider: () -> BlockRuleMatcher,
    val vaultMembershipResolverProvider: (() -> VaultMembershipResolver)? = null,
    val contactsResolverProvider: (() -> ContactsResolver)? = null,
    val threadParticipantsLoader: (suspend (Long) -> List<String>)? = null,
    val selfNumbersProvider: (() -> Collection<String>)? = null,
)

/**
 * Resolves an opaque `chat_*` Direct Share shortcut ID to eligible non-vaulted, non-trashed,
 * non-blocked recipient address(es) strictly after auth hydration and App Lock checks succeed.
 *
 * For MMS threads with a valid `threadId`, resolves all non-self thread participants and joins
 * them with `", "` so Compose creates chips for every group member.
 *
 * Fails closed (returns `""`) whenever shortcuts are suppressed, metadata/database/participant
 * lookups fail, any resolved group member is hidden/blocked, or the shortcut ID is unknown,
 * malformed, or maps to a hidden/blocked conversation.
 */
internal suspend fun resolveDirectShareShortcutRecipient(
    shortcutId: String,
    policy: DirectShareResolutionPolicy,
    sources: DirectShareLookupSources,
): String {
    val trimmedId = shortcutId.trim()
    if (policy.isSuppressed || !trimmedId.startsWith(LAUNCHER_CONVERSATION_SHORTCUT_PREFIX)) {
        return ""
    }
    val inputs =
        loadShortcutFilterInputs(
            vaultTrashDaoProvider = sources.vaultTrashDaoProvider,
            blockRuleMatcherProvider = sources.blockRuleMatcherProvider,
            vaultMembershipResolverProvider = sources.vaultMembershipResolverProvider,
            contactsResolverProvider = sources.contactsResolverProvider,
        ) ?: return ""
    val threads =
        runCatchingNonCancellation {
            sources.inboxThreadSummaryDaoProvider().getAll()
        }.getOrNull() ?: return ""
    val savedStatusBySender = inputs.resolveSavedContactsForBodyRules(threads.map { it.senderAddress })
    val match =
        threads.firstOrNull { thread ->
            isThreadEntityEligibleForDirectShare(thread, inputs, savedStatusBySender) &&
                ConversationShortcutManager.shortcutIdForConversation(thread.threadId, thread.senderAddress) == trimmedId
        } ?: return ""
    if (!match.latestMessageIsMms || match.threadId <= 0L) {
        return match.senderAddress.trim()
    }
    return resolveMmsThreadParticipantsForDirectShare(match, inputs, sources)
}

private suspend fun resolveMmsThreadParticipantsForDirectShare(
    thread: InboxThreadSummaryEntity,
    inputs: ShortcutFilterInputs,
    sources: DirectShareLookupSources,
): String {
    val participantLoader = sources.threadParticipantsLoader ?: return ""
    val rawParticipants =
        runCatchingNonCancellation {
            participantLoader(thread.threadId)
        }.getOrNull() ?: return ""
    val selfNumbers =
        runCatchingNonCancellation {
            sources.selfNumbersProvider?.invoke().orEmpty()
        }.getOrDefault(emptyList())
    val filteredParticipants = ActiveSimProvider.filterOutSelfNumbers(rawParticipants, selfNumbers)
    if (filteredParticipants.isEmpty()) {
        return ""
    }
    val participantSavedStatus = inputs.resolveSavedContactsForBodyRules(filteredParticipants)
    if (
        filteredParticipants.any { participant ->
            !isRecipientEligibleForDirectShare(participant, thread.snippet, inputs, participantSavedStatus)
        }
    ) {
        return ""
    }
    return filteredParticipants.joinToString(", ")
}

private fun isThreadEntityEligibleForDirectShare(
    thread: InboxThreadSummaryEntity,
    inputs: ShortcutFilterInputs,
    savedStatusBySender: Map<String, Boolean>,
): Boolean {
    if (thread.threadId > 0L && (thread.threadId in inputs.vaultedIds || thread.threadId in inputs.trashedIds)) {
        return false
    }
    return isRecipientEligibleForDirectShare(thread.senderAddress, thread.snippet, inputs, savedStatusBySender)
}

private fun isRecipientEligibleForDirectShare(
    address: String,
    snippet: String,
    inputs: ShortcutFilterInputs,
    savedStatusBySender: Map<String, Boolean>,
): Boolean {
    val trimmedAddress = address.trim()
    if (trimmedAddress.isEmpty()) return false
    val normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(trimmedAddress)
    if (
        normalizedAddress.isNotEmpty() &&
        (normalizedAddress in inputs.vaultedAddresses || normalizedAddress in inputs.trashedAddresses)
    ) {
        return false
    }
    return !inputs.matcher.isBlocked(
        snapshot = inputs.blockSnapshot,
        senderAddress = trimmedAddress,
        messageBody = snippet,
        isSavedContact = savedStatusBySender[trimmedAddress] == true,
    )
}
