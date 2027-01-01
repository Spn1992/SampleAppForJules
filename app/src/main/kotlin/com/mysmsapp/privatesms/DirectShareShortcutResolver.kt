package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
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
)

/**
 * Resolves an opaque `chat_*` Direct Share shortcut ID to an eligible non-vaulted, non-trashed,
 * non-blocked recipient address strictly after auth hydration and App Lock checks succeed.
 *
 * Fails closed (returns `""`) whenever shortcuts are suppressed, metadata/database lookups fail,
 * or the shortcut ID is unknown, malformed, or maps to a hidden/blocked conversation.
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
        }
    return match?.senderAddress?.trim().orEmpty()
}

private fun isThreadEntityEligibleForDirectShare(
    thread: InboxThreadSummaryEntity,
    inputs: ShortcutFilterInputs,
    savedStatusBySender: Map<String, Boolean>,
): Boolean {
    val trimmedSender = thread.senderAddress.trim()
    if (trimmedSender.isEmpty()) return false
    if (thread.threadId > 0L && (thread.threadId in inputs.vaultedIds || thread.threadId in inputs.trashedIds)) {
        return false
    }
    val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
    if (
        normalizedSender.isNotEmpty() &&
        (normalizedSender in inputs.vaultedAddresses || normalizedSender in inputs.trashedAddresses)
    ) {
        return false
    }
    return !inputs.matcher.isBlocked(
        snapshot = inputs.blockSnapshot,
        senderAddress = trimmedSender,
        messageBody = thread.snippet,
        isSavedContact = savedStatusBySender[trimmedSender] == true,
    )
}
