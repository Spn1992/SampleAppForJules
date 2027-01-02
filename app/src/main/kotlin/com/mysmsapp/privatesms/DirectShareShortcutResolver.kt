package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSnapshot
import com.mysmsapp.privatesms.core.database.DirectShareThreadSummaryProjection
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver

internal data class DirectShareResolutionPolicy(
    val isAuthStateHydrated: Boolean,
    val isAppLocked: Boolean,
    val isAppLockEnabled: Boolean,
    val hasPinStorageReadError: Boolean = false,
    val isDecoyVaultActive: Boolean = false,
    val isDisguisedLauncherAliasActive: Boolean = false,
) {
    val suppressionPolicy: ShortcutSuppressionPolicy
        get() =
            ShortcutSuppressionPolicy(
                isAuthStateHydrated = isAuthStateHydrated,
                isAppLockEnabled = isAppLockEnabled,
                hasPinStorageReadError = hasPinStorageReadError,
                isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
                isDecoyVaultActive = isDecoyVaultActive,
            )

    val isSuppressed: Boolean
        get() = isAppLocked || ConversationShortcutManager.areShortcutsSuppressed(suppressionPolicy)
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

private class DirectShareMatchContext(
    val vaultTrashDao: VaultTrashDao,
    val vaultResolver: VaultMembershipResolver,
    val matcher: BlockRuleMatcher,
    val blockSnapshot: CompiledBlockRuleSnapshot,
    private val contactsResolver: ContactsResolver,
) {
    private val savedContactCache = HashMap<String, Boolean>()

    fun isSavedContact(trimmedAddress: String): Boolean {
        if (!blockSnapshot.hasBodyRules || trimmedAddress.isEmpty()) return false
        return savedContactCache.getOrPut(trimmedAddress) {
            runCatchingNonCancellation {
                contactsResolver.resolveSavedContactStatus(listOf(trimmedAddress))[trimmedAddress] == true
            }.getOrDefault(false)
        }
    }
}

/**
 * Resolves an opaque `chat_*` Direct Share shortcut ID to eligible non-vaulted, non-trashed,
 * non-blocked recipient address(es) strictly after auth hydration and App Lock checks succeed.
 *
 * Matches `shortcutIdForConversation` against a narrow 5-column inbox summary projection first
 * so unmatched shortcut IDs never touch `VaultTrashDao`, `BlockRuleMatcher`, or `ContactsResolver`,
 * and matched targets run targeted vault, trash, block-rule, and saved-contact checks only for the
 * matched row(s) and their non-self MMS participants.
 *
 * Fails closed (returns `""`) whenever shortcuts are suppressed, metadata/database/participant
 * lookups fail, any resolved group member is hidden/blocked, or the shortcut ID is unknown,
 * malformed, or maps to a hidden/blocked conversation.
 */
@Suppress("ReturnCount")
internal suspend fun resolveDirectShareShortcutRecipient(
    shortcutId: String,
    policy: DirectShareResolutionPolicy,
    sources: DirectShareLookupSources,
): String {
    val trimmedId = shortcutId.trim()
    if (policy.isSuppressed || !trimmedId.startsWith(LAUNCHER_CONVERSATION_SHORTCUT_PREFIX)) {
        return ""
    }
    val summaries =
        runCatchingNonCancellation {
            sources.inboxThreadSummaryDaoProvider().getDirectShareSummaries()
        }.getOrNull() ?: return ""
    val matchingThreads =
        summaries.filter { thread ->
            ConversationShortcutManager.shortcutIdForConversation(thread.threadId, thread.senderAddress) == trimmedId
        }
    if (matchingThreads.isEmpty()) {
        return ""
    }
    val context = loadDirectShareMatchContext(sources) ?: return ""
    val match = findEligibleDirectShareMatch(matchingThreads, context) ?: return ""
    if (!match.latestMessageIsMms || match.threadId <= 0L) {
        return match.senderAddress.trim()
    }
    return resolveMmsThreadParticipantsForDirectShare(match, context, sources)
}

@Suppress("ReturnCount")
private suspend fun loadDirectShareMatchContext(sources: DirectShareLookupSources): DirectShareMatchContext? {
    val vaultTrashDao = runCatchingNonCancellation { sources.vaultTrashDaoProvider() }.getOrNull() ?: return null
    val vaultResolver =
        sources.vaultMembershipResolverProvider?.let { provider ->
            runCatchingNonCancellation { provider() }.getOrNull() ?: return null
        } ?: VaultMembershipResolver(vaultTrashDao = vaultTrashDao, appMetadataDao = null)
    val matcher = runCatchingNonCancellation { sources.blockRuleMatcherProvider() }.getOrNull() ?: return null
    val blockSnapshot = runCatchingNonCancellation { matcher.loadCompiledSnapshot() }.getOrNull() ?: return null
    val contactsResolver =
        sources.contactsResolverProvider
            ?.let { provider -> runCatchingNonCancellation { provider() }.getOrNull() }
            ?: EmptyContactsResolver
    return DirectShareMatchContext(
        vaultTrashDao = vaultTrashDao,
        vaultResolver = vaultResolver,
        matcher = matcher,
        blockSnapshot = blockSnapshot,
        contactsResolver = contactsResolver,
    )
}

@Suppress("ReturnCount")
private suspend fun findEligibleDirectShareMatch(
    matchingThreads: List<DirectShareThreadSummaryProjection>,
    context: DirectShareMatchContext,
): DirectShareThreadSummaryProjection? {
    for (thread in matchingThreads) {
        val trimmedSender = thread.senderAddress.trim()
        if (trimmedSender.isEmpty()) continue
        val isVaulted =
            runCatchingNonCancellation {
                context.vaultResolver.isThreadOrAddressVaultedStrict(
                    threadId = thread.threadId,
                    address = trimmedSender,
                )
            }.getOrNull() ?: return null
        if (isVaulted) continue
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        val isTrashed =
            runCatchingNonCancellation {
                context.vaultTrashDao.isThreadOrNormalizedAddressesTrashed(
                    threadId = thread.threadId,
                    normalizedAddresses = listOfNotNull(normalizedSender.ifEmpty { null }),
                )
            }.getOrNull() ?: return null
        if (isTrashed) continue
        if (isBlockedForDirectShare(trimmedSender, thread.snippet, context)) continue
        return thread
    }
    return null
}

@Suppress("ReturnCount")
private suspend fun resolveMmsThreadParticipantsForDirectShare(
    thread: DirectShareThreadSummaryProjection,
    context: DirectShareMatchContext,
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
    val trimmedParticipants = filteredParticipants.map { it.trim() }
    if (trimmedParticipants.any { it.isEmpty() }) {
        return ""
    }
    val anyVaulted =
        runCatchingNonCancellation {
            context.vaultResolver.isThreadOrNormalizedAddressesVaultedStrict(
                threadId = null,
                normalizedAddressKeys = trimmedParticipants,
            )
        }.getOrNull() ?: return ""
    if (anyVaulted) {
        return ""
    }
    val normalizedParticipants =
        trimmedParticipants.mapNotNull { SenderAddressNormalizer.DEFAULT.normalize(it).ifEmpty { null } }
    if (normalizedParticipants.isNotEmpty()) {
        val anyTrashed =
            runCatchingNonCancellation {
                context.vaultTrashDao.isThreadOrNormalizedAddressesTrashed(
                    threadId = null,
                    normalizedAddresses = normalizedParticipants,
                )
            }.getOrNull() ?: return ""
        if (anyTrashed) {
            return ""
        }
    }
    if (trimmedParticipants.any { participant -> isBlockedForDirectShare(participant, thread.snippet, context) }) {
        return ""
    }
    return filteredParticipants.joinToString(", ")
}

private fun isBlockedForDirectShare(
    trimmedAddress: String,
    snippet: String,
    context: DirectShareMatchContext,
): Boolean =
    context.matcher.isBlocked(
        snapshot = context.blockSnapshot,
        senderAddress = trimmedAddress,
        messageBody = snippet,
        isSavedContact = context.isSavedContact(trimmedAddress),
    )
