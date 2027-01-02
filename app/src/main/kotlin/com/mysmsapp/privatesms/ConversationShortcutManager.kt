package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.ConversationBubbleSupport
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import java.security.MessageDigest
import java.util.Locale

internal const val MAX_DYNAMIC_CONVERSATION_SHORTCUTS = 4
internal const val LAUNCHER_CONVERSATION_SHORTCUT_PREFIX = "chat_"
internal const val DIRECT_SHARE_SHORTCUT_CATEGORY = "com.mysmsapp.privatesms.category.DIRECT_SHARE_TARGET"
private const val NOTIFICATION_CONVERSATION_SHORTCUT_PREFIX = "conv_"
private const val SHORTCUT_HASH_HEX_LENGTH = 16

internal data class ConversationShortcutCandidate(
    val shortcutId: String,
    val threadId: Long,
    val senderAddress: String,
    val displayTitle: String,
    val isPinned: Boolean,
    val timestampEpochMs: Long,
)

internal enum class PinConversationShortcutResult {
    PINNED,
    UNSUPPORTED_LAUNCHER,
    SUPPRESSED,
    INELIGIBLE,
}

internal data class ShortcutSuppressionPolicy(
    val isAuthStateHydrated: Boolean,
    val isAppLockEnabled: Boolean,
    val hasPinStorageReadError: Boolean = false,
    val isDisguisedLauncherAliasActive: Boolean = false,
    val isDecoyVaultActive: Boolean = false,
) {
    val isSuppressed: Boolean
        get() =
            !isAuthStateHydrated ||
                isAppLockEnabled ||
                hasPinStorageReadError ||
                isDisguisedLauncherAliasActive ||
                isDecoyVaultActive
}

private fun areShortcutsSuppressed(
    isAppLockEnabled: Boolean,
    isAuthStateHydrated: Boolean,
    hasPinStorageReadError: Boolean,
    isDisguisedLauncherAliasActive: Boolean = false,
    isDecoyVaultActive: Boolean = false,
): Boolean =
    ShortcutSuppressionPolicy(
        isAuthStateHydrated = isAuthStateHydrated,
        isAppLockEnabled = isAppLockEnabled,
        hasPinStorageReadError = hasPinStorageReadError,
        isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
        isDecoyVaultActive = isDecoyVaultActive,
    ).isSuppressed

/**
 * Manages Android dynamic and pinned launcher conversation shortcuts via [ShortcutManagerCompat]
 * without any new permissions or dependencies.
 *
 * Enforces Vault/Trash/Blocked exclusion and suppresses/clears dynamic shortcuts whenever
 * Whole-App Lock is enabled or auth state is not yet hydrated so private conversation names
 * are never leaked on the home screen or launcher.
 */
internal object ConversationShortcutManager {
    private val sha256DigestThreadLocal: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    fun shortcutIdForConversation(
        threadId: Long,
        senderAddress: String,
    ): String? {
        val canonicalKey =
            if (threadId > 0L) {
                "thread:$threadId"
            } else {
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(senderAddress)
                val fallback = senderAddress.trim().lowercase(Locale.ROOT)
                val key = normalized.ifEmpty { fallback }
                if (key.isEmpty()) return null else "sender:$key"
            }
        val messageDigest = sha256DigestThreadLocal.get() ?: MessageDigest.getInstance("SHA-256")
        messageDigest.reset()
        val digest = messageDigest.digest(canonicalKey.toByteArray(Charsets.UTF_8))
        val hex = digest.toHexString(startIndex = 0, endIndex = SHORTCUT_HASH_HEX_LENGTH / 2)
        return "$LAUNCHER_CONVERSATION_SHORTCUT_PREFIX$hex"
    }

    fun areShortcutsSuppressed(policy: ShortcutSuppressionPolicy): Boolean = policy.isSuppressed

    @Suppress("LongParameterList")
    fun selectCandidates(
        threads: List<InboxThreadSummary>,
        isAppLockEnabled: Boolean,
        isAuthStateHydrated: Boolean,
        hasPinStorageReadError: Boolean = false,
        vaultedThreadIds: Set<Long> = emptySet(),
        vaultedNormalizedAddresses: Set<String> = emptySet(),
        trashedThreadIds: Set<Long> = emptySet(),
        isBlocked: (InboxThreadSummary) -> Boolean = { false },
        maxCount: Int = MAX_DYNAMIC_CONVERSATION_SHORTCUTS,
        isDisguisedLauncherAliasActive: Boolean = false,
        isDecoyVaultActive: Boolean = false,
        trashedNormalizedAddresses: Set<String> = emptySet(),
    ): List<ConversationShortcutCandidate> {
        val suppressed =
            areShortcutsSuppressed(
                isAppLockEnabled = isAppLockEnabled,
                isAuthStateHydrated = isAuthStateHydrated,
                hasPinStorageReadError = hasPinStorageReadError,
                isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
                isDecoyVaultActive = isDecoyVaultActive,
            )
        if (suppressed || maxCount <= 0) {
            return emptyList()
        }
        val seenIds = LinkedHashSet<String>()
        return threads
            .asSequence()
            .filter { !it.isArchived }
            .filter { it.senderAddress.isNotBlank() }
            .filter { thread ->
                isCheaplyEligibleForShortcut(
                    thread = thread,
                    vaultedThreadIds = vaultedThreadIds,
                    vaultedNormalizedAddresses = vaultedNormalizedAddresses,
                    trashedThreadIds = trashedThreadIds,
                    trashedNormalizedAddresses = trashedNormalizedAddresses,
                )
            }.sortedWith(
                compareByDescending<InboxThreadSummary> { it.isPinned }
                    .thenByDescending { it.timestampEpochMs },
            ).mapNotNull { thread ->
                val shortcutId = shortcutIdForConversation(thread.threadId, thread.senderAddress) ?: return@mapNotNull null
                if (shortcutId in seenIds) return@mapNotNull null
                if (isBlocked(thread)) return@mapNotNull null
                seenIds.add(shortcutId)
                val title = thread.displayTitle.trim().ifBlank { thread.senderAddress.trim() }
                ConversationShortcutCandidate(
                    shortcutId = shortcutId,
                    threadId = thread.threadId,
                    senderAddress = thread.senderAddress.trim(),
                    displayTitle = title,
                    isPinned = thread.isPinned,
                    timestampEpochMs = thread.timestampEpochMs,
                )
            }.take(maxCount)
            .toList()
    }

    fun buildConversationShortcutIntent(
        context: Context,
        threadId: Long,
        senderAddress: String,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, threadId)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, senderAddress)
        }

    @Suppress("LongParameterList")
    fun syncDynamicShortcuts(
        context: Context,
        candidates: List<ConversationShortcutCandidate>,
        isAppLockEnabled: Boolean,
        isAuthStateHydrated: Boolean,
        hasPinStorageReadError: Boolean = false,
        revokedThreadIds: Collection<Long> = emptyList(),
        revokedSenderAddresses: Collection<String> = emptyList(),
        isDisguisedLauncherAliasActive: Boolean = false,
        isDecoyVaultActive: Boolean = false,
    ): Boolean {
        val suppressed =
            areShortcutsSuppressed(
                isAppLockEnabled = isAppLockEnabled,
                isAuthStateHydrated = isAuthStateHydrated,
                hasPinStorageReadError = hasPinStorageReadError,
                isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
                isDecoyVaultActive = isDecoyVaultActive,
            )
        if (suppressed || candidates.isEmpty()) {
            clearAllShortcuts(context)
            return false
        }
        val maxAllowed =
            runCatching { ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) }
                .getOrDefault(MAX_DYNAMIC_CONVERSATION_SHORTCUTS)
                .coerceIn(1, MAX_DYNAMIC_CONVERSATION_SHORTCUTS)
        val shortcuts =
            candidates
                .take(maxAllowed)
                .mapIndexed { rank, candidate ->
                    buildShortcutInfo(context, candidate, rank)
                }
        val synced =
            runCatching {
                ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
            }.getOrDefault(false)
        if (revokedThreadIds.isNotEmpty() || revokedSenderAddresses.isNotEmpty()) {
            revokeConversationShortcuts(
                context = context,
                threadIds = revokedThreadIds,
                senderAddresses = revokedSenderAddresses,
            )
        }
        return synced
    }

    fun canRequestPinShortcut(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
            .getOrDefault(false)

    @Suppress("LongParameterList", "ReturnCount")
    fun requestPinConversationShortcut(
        context: Context,
        threadId: Long,
        senderAddress: String,
        displayTitle: String,
        isAppLockEnabled: Boolean,
        isAuthStateHydrated: Boolean,
        hasPinStorageReadError: Boolean = false,
        isVaultOwnedThread: Boolean = false,
        vaultedThreadIds: Set<Long> = emptySet(),
        vaultedNormalizedAddresses: Set<String> = emptySet(),
        trashedThreadIds: Set<Long> = emptySet(),
        isBlocked: Boolean = false,
        trashedNormalizedAddresses: Set<String> = emptySet(),
        isDisguisedLauncherAliasActive: Boolean = false,
        isDecoyVaultActive: Boolean = false,
    ): PinConversationShortcutResult {
        val suppressed =
            areShortcutsSuppressed(
                isAppLockEnabled = isAppLockEnabled,
                isAuthStateHydrated = isAuthStateHydrated,
                hasPinStorageReadError = hasPinStorageReadError,
                isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
                isDecoyVaultActive = isDecoyVaultActive,
            )
        if (suppressed) {
            return PinConversationShortcutResult.SUPPRESSED
        }
        val trimmedSender = senderAddress.trim()
        val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
        val isThreadIneligible =
            isVaultOwnedThread ||
                trimmedSender.isEmpty() ||
                isBlocked ||
                (threadId > 0L && (threadId in vaultedThreadIds || threadId in trashedThreadIds)) ||
                (
                    normalizedSender.isNotEmpty() &&
                        (normalizedSender in vaultedNormalizedAddresses || normalizedSender in trashedNormalizedAddresses)
                )
        if (isThreadIneligible) {
            return PinConversationShortcutResult.INELIGIBLE
        }
        val shortcutId =
            shortcutIdForConversation(threadId, trimmedSender)
                ?: return PinConversationShortcutResult.INELIGIBLE
        if (!canRequestPinShortcut(context)) {
            return PinConversationShortcutResult.UNSUPPORTED_LAUNCHER
        }
        val candidate =
            ConversationShortcutCandidate(
                shortcutId = shortcutId,
                threadId = threadId,
                senderAddress = trimmedSender,
                displayTitle = displayTitle.trim().ifBlank { trimmedSender },
                isPinned = false,
                timestampEpochMs = 0L,
            )
        val shortcutInfo = buildShortcutInfo(context = context, candidate = candidate, rank = 0)
        val requested =
            runCatching {
                ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
            }.getOrDefault(false)
        return if (requested) {
            PinConversationShortcutResult.PINNED
        } else {
            PinConversationShortcutResult.UNSUPPORTED_LAUNCHER
        }
    }

    /**
     * Revokes long-lived `conv_*` Bubble shortcuts and disables pinned `chat_*` / `conv_*`
     * launcher shortcuts for hidden (vaulted or trashed) conversations using a neutral locked
     * label with zero PII.
     */
    fun revokeConversationShortcuts(
        context: Context,
        threadIds: Collection<Long> = emptyList(),
        senderAddresses: Collection<String> = emptyList(),
    ) {
        val targetIds = collectConversationShortcutIds(threadIds, senderAddresses)
        if (targetIds.isEmpty()) return
        val idList = targetIds.toList()
        runCatching {
            ShortcutManagerCompat.removeLongLivedShortcuts(context, idList)
        }
        runCatching {
            ShortcutManagerCompat.removeDynamicShortcuts(context, idList)
        }
        runCatching {
            val matchingPinnedIds =
                ShortcutManagerCompat
                    .getShortcuts(
                        context,
                        ShortcutManagerCompat.FLAG_MATCH_PINNED,
                    ).map { it.id }
                    .filter { it in targetIds }
            if (matchingPinnedIds.isNotEmpty()) {
                ShortcutManagerCompat.disableShortcuts(
                    context,
                    matchingPinnedIds,
                    context.getString(R.string.widget_locked_title),
                )
            }
        }
    }

    private fun collectConversationShortcutIds(
        threadIds: Collection<Long>,
        senderAddresses: Collection<String>,
    ): Set<String> {
        val targetIds = LinkedHashSet<String>()
        for (threadId in threadIds) {
            if (threadId <= 0L) continue
            ConversationBubbleSupport
                .shortcutIdForConversation(threadId = threadId, sender = null)
                ?.let(targetIds::add)
            shortcutIdForConversation(threadId = threadId, senderAddress = "")
                ?.let(targetIds::add)
        }
        for (sender in senderAddresses) {
            val trimmed = sender.trim()
            if (trimmed.isEmpty()) continue
            ConversationBubbleSupport
                .shortcutIdForConversation(threadId = null, sender = trimmed)
                ?.let(targetIds::add)
            shortcutIdForConversation(threadId = -1L, senderAddress = trimmed)
                ?.let(targetIds::add)
        }
        return targetIds
    }

    fun clearAllShortcuts(context: Context) {
        val isConversationShortcutId: (String) -> Boolean = { id ->
            id.startsWith(LAUNCHER_CONVERSATION_SHORTCUT_PREFIX) ||
                id.startsWith(NOTIFICATION_CONVERSATION_SHORTCUT_PREFIX)
        }
        runCatching {
            val launcherIds =
                ShortcutManagerCompat
                    .getShortcuts(
                        context,
                        ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED,
                    ).map { it.id }
                    .filter(isConversationShortcutId)
            if (launcherIds.isNotEmpty()) {
                ShortcutManagerCompat.removeLongLivedShortcuts(context, launcherIds)
            }
        }
        runCatching {
            val pinnedIds =
                ShortcutManagerCompat
                    .getShortcuts(
                        context,
                        ShortcutManagerCompat.FLAG_MATCH_PINNED,
                    ).map { it.id }
                    .filter(isConversationShortcutId)
            if (pinnedIds.isNotEmpty()) {
                ShortcutManagerCompat.disableShortcuts(
                    context,
                    pinnedIds,
                    context.getString(R.string.widget_locked_title),
                )
            }
        }
        runCatching {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        }
    }
}

private fun isCheaplyEligibleForShortcut(
    thread: InboxThreadSummary,
    vaultedThreadIds: Set<Long>,
    vaultedNormalizedAddresses: Set<String>,
    trashedThreadIds: Set<Long>,
    trashedNormalizedAddresses: Set<String>,
): Boolean {
    if (thread.threadId > 0L && thread.threadId in vaultedThreadIds) return false
    if (thread.threadId > 0L && thread.threadId in trashedThreadIds) return false
    val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(thread.senderAddress)
    if (
        normalizedSender.isNotEmpty() &&
        (normalizedSender in vaultedNormalizedAddresses || normalizedSender in trashedNormalizedAddresses)
    ) {
        return false
    }
    return true
}

private fun buildShortcutInfo(
    context: Context,
    candidate: ConversationShortcutCandidate,
    rank: Int,
): ShortcutInfoCompat {
    val intent =
        ConversationShortcutManager.buildConversationShortcutIntent(
            context,
            candidate.threadId,
            candidate.senderAddress,
        )
    val icon = IconCompat.createWithResource(context, android.R.drawable.sym_action_chat)
    val person =
        Person
            .Builder()
            .setName(candidate.displayTitle)
            .setKey(candidate.shortcutId)
            .setIcon(icon)
            .build()
    return ShortcutInfoCompat
        .Builder(context, candidate.shortcutId)
        .setShortLabel(candidate.displayTitle)
        .setLongLabel(candidate.displayTitle)
        .setLongLived(true)
        .setPerson(person)
        .setCategories(setOf(DIRECT_SHARE_SHORTCUT_CATEGORY))
        .setIcon(icon)
        .setRank(rank)
        .setIntent(intent)
        .build()
}
