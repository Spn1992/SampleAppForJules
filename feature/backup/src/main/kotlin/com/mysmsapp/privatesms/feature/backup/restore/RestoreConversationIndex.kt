package com.mysmsapp.privatesms.feature.backup.restore

import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord

/**
 * Deterministic conversation-key and display-label normalizer shared across `.psmsbak` Pass 1/2
 * streaming restore and SyncTech `.xml` Pass 1/2 streaming import.
 *
 * Ensures 1:1 SMS, 1:1 MMS, and Vault/Trash records for the same counterparty resolve to the
 * exact same [RestoreConversationSummary.conversationKey], and group MMS records resolve to a
 * deterministic sorted comma-joined normalized participant key.
 */
internal object RestoreConversationKeyNormalizer {
    private val addressNormalizer = SenderAddressNormalizer()
    private val whitespaceRegex = Regex("\\s+")

    const val UNKNOWN_CONVERSATION_KEY: String = "unknown"
    const val MAX_SNIPPET_LENGTH: Int = 80
    const val MAX_DISPLAY_LABEL_LENGTH: Int = 80
    const val MAX_CONVERSATION_SUMMARIES: Int = 5_000

    fun smsKey(address: String): String {
        val normalized = addressNormalizer.normalize(address)
        if (normalized.isNotEmpty()) return normalized
        return address.trim().ifEmpty { UNKNOWN_CONVERSATION_KEY }
    }

    fun smsDisplayLabel(
        address: String,
        contactName: String? = null,
    ): String {
        val cleanName = sanitizeDisplayLabel(contactName)
        if (cleanName != null) return cleanName
        return sanitizeDisplayLabel(address) ?: smsKey(address)
    }

    fun mmsKey(
        messageBox: Int,
        addresses: List<Pair<Int, String>>,
        fallbackAddress: String? = null,
    ): String {
        val normalizedEntries =
            addresses
                .mapNotNull { (type, raw) ->
                    val normalized = addressNormalizer.normalize(raw)
                    if (normalized.isEmpty()) null else type to normalized
                }.distinct()

        val hasRecipientRoles = normalizedEntries.any { (type, _) -> type != MmsAddressRole.TYPE_FROM }
        val effective =
            if (messageBox != Telephony.Mms.MESSAGE_BOX_INBOX && hasRecipientRoles) {
                normalizedEntries.filter { (type, _) -> type != MmsAddressRole.TYPE_FROM }
            } else {
                normalizedEntries
            }

        val sortedKeys = effective.map { it.second }.distinct().sorted()
        return when {
            sortedKeys.isNotEmpty() -> sortedKeys.joinToString(",")
            !fallbackAddress.isNullOrBlank() -> smsKey(fallbackAddress)
            else -> UNKNOWN_CONVERSATION_KEY
        }
    }

    fun mmsKey(record: MmsMessageRecord): String =
        mmsKey(
            messageBox = record.messageBox,
            addresses = record.addresses.map { it.type to it.address },
        )

    fun mmsDisplayLabel(
        messageBox: Int,
        addresses: List<Pair<Int, String>>,
        contactName: String? = null,
        fallbackAddress: String? = null,
    ): String {
        val cleanName = sanitizeDisplayLabel(contactName)
        if (cleanName != null) return cleanName

        val validEntries =
            addresses.filter { (_, raw) ->
                val trimmed = raw.trim()
                trimmed.isNotEmpty() && !trimmed.equals("insert-address-token", ignoreCase = true)
            }
        val hasRecipientRoles = validEntries.any { (type, _) -> type != MmsAddressRole.TYPE_FROM }
        val effective =
            if (messageBox != Telephony.Mms.MESSAGE_BOX_INBOX && hasRecipientRoles) {
                validEntries.filter { (type, _) -> type != MmsAddressRole.TYPE_FROM }
            } else {
                validEntries
            }
        val joined =
            effective
                .map { it.second.trim() }
                .distinct()
                .joinToString(", ")
                .take(MAX_DISPLAY_LABEL_LENGTH)
        return joined.ifEmpty {
            sanitizeDisplayLabel(fallbackAddress) ?: mmsKey(messageBox, addresses, fallbackAddress)
        }
    }

    fun mmsDisplayLabel(record: MmsMessageRecord): String =
        mmsDisplayLabel(
            messageBox = record.messageBox,
            addresses = record.addresses.map { it.type to it.address },
        )

    fun vaultTrashSmsKey(record: VaultTrashSmsRecord): String = smsKey(record.address)

    fun vaultTrashMmsKey(record: VaultTrashMmsRecord): String =
        mmsKey(
            messageBox = record.pdu.msgBox,
            addresses = record.addresses.map { it.addrType to it.address },
            fallbackAddress = record.address,
        )

    fun vaultedThreadKey(record: VaultedThreadRecord): String = smsKey(record.normalizedAddressKey)

    fun truncateSnippet(
        raw: String?,
        maxLength: Int = MAX_SNIPPET_LENGTH,
    ): String {
        if (raw.isNullOrBlank()) return ""
        val collapsed = raw.trim().replace(whitespaceRegex, " ")
        if (collapsed.length <= maxLength) return collapsed
        return collapsed.take((maxLength - 1).coerceAtLeast(1)).trimEnd() + "…"
    }
}

/**
 * Resolves canonical conversation keys for thread-scoped and scheduled-message backup metadata
 * records so selective restore filtering matches the exact keys produced by
 * [RestoreConversationKeyNormalizer].
 */
internal object RestoreMetadataKeyNormalizer {
    private val addressNormalizer = SenderAddressNormalizer()

    private const val THREAD_KEY_PREFIX: String = "thread:"
    private const val ADDR_KEY_PREFIX: String = "addr:"
    private const val SENDER_KEY_PREFIX: String = "sender:"
    private const val INSERT_ADDRESS_TOKEN: String = "insert-address-token"

    /**
     * Normalizes a single address or comma-separated group MMS address key into the same
     * canonical conversation key format produced by [RestoreConversationKeyNormalizer.smsKey]
     * and [RestoreConversationKeyNormalizer.mmsKey].
     *
     * Returns `null` when the input is blank, placeholder-only, or unresolvable (fail-closed).
     */
    fun normalizeAddressOrGroupKeyOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() ||
            trimmed.equals(RestoreConversationKeyNormalizer.UNKNOWN_CONVERSATION_KEY, ignoreCase = true) ||
            trimmed.equals(INSERT_ADDRESS_TOKEN, ignoreCase = true)
        ) {
            return null
        }
        if (trimmed.contains(',')) {
            val participants =
                trimmed
                    .split(',')
                    .mapNotNull { token ->
                        val cleaned = token.trim()
                        if (cleaned.isEmpty() || cleaned.equals(INSERT_ADDRESS_TOKEN, ignoreCase = true)) {
                            null
                        } else {
                            addressNormalizer.normalize(cleaned).takeIf { it.isNotEmpty() }
                        }
                    }.distinct()
                    .sorted()
            return participants.takeIf { it.isNotEmpty() }?.joinToString(",")
        }
        val normalized = addressNormalizer.normalize(trimmed)
        return normalized.ifEmpty { trimmed }
    }

    /**
     * Resolves the canonical conversation key for thread-scoped backup metadata records
     * (`ThreadTriageState`, `ConversationNotificationPreference`, `ThreadCustomization`,
     * `ThreadAutoDeleteTimer`).
     *
     * - `addr:<address>` keys normalize the address payload after `addr:`.
     * - `thread:<id>` keys require a resolvable [normalizedAddressKey].
     * - Unresolvable or unknown key formats return `null` so selective restores fail closed.
     */
    fun threadRecordKeyOrNull(
        threadKey: String,
        normalizedAddressKey: String?,
    ): String? {
        val trimmedKey = threadKey.trim()
        if (trimmedKey.isEmpty()) return null
        return when {
            trimmedKey.startsWith(ADDR_KEY_PREFIX, ignoreCase = true) ->
                normalizeAddressOrGroupKeyOrNull(trimmedKey.substring(ADDR_KEY_PREFIX.length))
            trimmedKey.startsWith(SENDER_KEY_PREFIX, ignoreCase = true) ->
                normalizeAddressOrGroupKeyOrNull(trimmedKey.substring(SENDER_KEY_PREFIX.length))
                    ?: normalizeAddressOrGroupKeyOrNull(normalizedAddressKey)
            trimmedKey.startsWith(THREAD_KEY_PREFIX, ignoreCase = true) ->
                normalizeAddressOrGroupKeyOrNull(normalizedAddressKey)
            else -> null
        }
    }

    /**
     * Returns `true` when [conversationKey] matches any key in [blockedVaultKeys], either
     * directly or via any individual normalized participant in a comma-separated group key.
     */
    fun isBlockedByVaultKeys(
        conversationKey: String,
        blockedVaultKeys: Set<String>,
    ): Boolean {
        if (blockedVaultKeys.isEmpty()) return false
        if (conversationKey in blockedVaultKeys) return true
        if (',' in conversationKey) {
            return conversationKey
                .split(',')
                .any { participant ->
                    val trimmed = participant.trim()
                    trimmed.isNotEmpty() && trimmed in blockedVaultKeys
                }
        }
        return false
    }

    /**
     * Resolves the canonical conversation key for a [PendingScheduledSmsBackupRecord],
     * matching 1:1 SMS/MMS keys and sorted comma-joined group MMS keys.
     *
     * Returns `null` when no recipient address can be resolved (fail-closed).
     */
    fun pendingScheduledSmsKeyOrNull(record: PendingScheduledSmsBackupRecord): String? {
        val groupRecipients = record.groupRecipients.map { it.trim() }.filter { it.isNotEmpty() }
        if (groupRecipients.size > 1) {
            return normalizeAddressOrGroupKeyOrNull(groupRecipients.joinToString(","))
        }
        return normalizeAddressOrGroupKeyOrNull(record.normalizedRecipientAddress)
            ?: normalizeAddressOrGroupKeyOrNull(record.recipientAddress)
            ?: normalizeAddressOrGroupKeyOrNull(groupRecipients.firstOrNull())
    }
}

private fun sanitizeDisplayLabel(raw: String?): String? {
    val trimmed = raw?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    if (trimmed.equals("null", ignoreCase = true) || trimmed.equals("(Unknown)", ignoreCase = true)) {
        return null
    }
    return trimmed.take(RestoreConversationKeyNormalizer.MAX_DISPLAY_LABEL_LENGTH)
}

internal object RestoreSnippetFormatter {
    fun smsSnippet(record: SmsMessageRecord): String = RestoreConversationKeyNormalizer.truncateSnippet(record.body)

    fun mmsSnippet(record: MmsMessageRecord): String {
        val textPart =
            record.parts
                .firstOrNull { part ->
                    part.contentType.startsWith("text/plain", ignoreCase = true) && !part.inlineText.isNullOrBlank()
                }?.inlineText
        return RestoreConversationKeyNormalizer.truncateSnippet(textPart ?: record.subject.orEmpty())
    }

    fun vaultTrashSmsSnippet(record: VaultTrashSmsRecord): String =
        RestoreConversationKeyNormalizer.truncateSnippet(record.previewSummary.ifBlank { record.body })

    fun vaultTrashMmsSnippet(record: VaultTrashMmsRecord): String {
        val textPart =
            record.parts
                .firstOrNull { part ->
                    part.contentType.startsWith("text/plain", ignoreCase = true) && !part.textContent.isNullOrBlank()
                }?.textContent
        val raw = record.previewSummary.ifBlank { textPart ?: record.pdu.subject.orEmpty() }
        return RestoreConversationKeyNormalizer.truncateSnippet(raw)
    }
}

/**
 * Bounded streaming accumulator that builds per-conversation summaries and archive-wide date bounds
 * during Pass 1 scanning without retaining full message bodies or attachment payloads in RAM.
 */
internal class RestoreConversationSummaryAccumulator(
    private val maxConversations: Int = RestoreConversationKeyNormalizer.MAX_CONVERSATION_SUMMARIES,
) {
    private class MutableConversationStats(
        val conversationKey: String,
        var displayLabel: String,
        var messageCount: Int,
        var earliestTimestampEpochMs: Long,
        var latestTimestampEpochMs: Long,
        var latestSnippet: String,
    ) {
        var newMessageCount: Int = 0
        var duplicateMessageCount: Int = 0
    }

    private val conversationsByKey = LinkedHashMap<String, MutableConversationStats>()
    var earliestTimestampEpochMs: Long? = null
        private set
    var latestTimestampEpochMs: Long? = null
        private set

    fun recordMessage(
        conversationKey: String,
        displayLabel: String,
        timestampEpochMs: Long,
        rawSnippet: String?,
        matchStatus: SmsPreviewMatchStatus? = null,
    ) {
        updateArchiveDateBounds(timestampEpochMs)
        val snippet = RestoreConversationKeyNormalizer.truncateSnippet(rawSnippet)
        val newDelta = if (matchStatus == SmsPreviewMatchStatus.NEW) 1 else 0
        val duplicateDelta = if (matchStatus == SmsPreviewMatchStatus.EXACT_DUPLICATE) 1 else 0
        val existing = conversationsByKey[conversationKey]
        if (existing != null) {
            updateExistingStats(existing, displayLabel, timestampEpochMs, snippet, newDelta, duplicateDelta)
        } else if (conversationsByKey.size < maxConversations) {
            conversationsByKey[conversationKey] =
                MutableConversationStats(
                    conversationKey = conversationKey,
                    displayLabel = displayLabel.ifBlank { conversationKey },
                    messageCount = 1,
                    earliestTimestampEpochMs = timestampEpochMs,
                    latestTimestampEpochMs = timestampEpochMs,
                    latestSnippet = snippet,
                ).apply {
                    newMessageCount = newDelta
                    duplicateMessageCount = duplicateDelta
                }
        }
    }

    private fun updateArchiveDateBounds(timestampEpochMs: Long) {
        if (timestampEpochMs <= 0L) return
        val currentMin = earliestTimestampEpochMs
        if (currentMin == null || timestampEpochMs < currentMin) {
            earliestTimestampEpochMs = timestampEpochMs
        }
        val currentMax = latestTimestampEpochMs
        if (currentMax == null || timestampEpochMs > currentMax) {
            latestTimestampEpochMs = timestampEpochMs
        }
    }

    @Suppress("LongParameterList")
    private fun updateExistingStats(
        existing: MutableConversationStats,
        displayLabel: String,
        timestampEpochMs: Long,
        snippet: String,
        newDelta: Int,
        duplicateDelta: Int,
    ) {
        existing.messageCount++
        existing.newMessageCount += newDelta
        existing.duplicateMessageCount += duplicateDelta
        if (timestampEpochMs > 0L &&
            (existing.earliestTimestampEpochMs <= 0L || timestampEpochMs < existing.earliestTimestampEpochMs)
        ) {
            existing.earliestTimestampEpochMs = timestampEpochMs
        }
        if (timestampEpochMs >= existing.latestTimestampEpochMs) {
            existing.latestTimestampEpochMs = timestampEpochMs
            if (snippet.isNotEmpty()) existing.latestSnippet = snippet
        } else if (existing.latestSnippet.isEmpty() && snippet.isNotEmpty()) {
            existing.latestSnippet = snippet
        }
        if (existing.displayLabel == existing.conversationKey &&
            displayLabel.isNotBlank() &&
            displayLabel != existing.conversationKey
        ) {
            existing.displayLabel = displayLabel
        }
    }

    fun buildSummaries(protectedKeys: Set<String> = emptySet()): List<RestoreConversationSummary> =
        conversationsByKey.values
            .map { stats ->
                RestoreConversationSummary(
                    conversationKey = stats.conversationKey,
                    displayLabel = stats.displayLabel,
                    messageCount = stats.messageCount,
                    earliestTimestampEpochMs = stats.earliestTimestampEpochMs,
                    latestTimestampEpochMs = stats.latestTimestampEpochMs,
                    latestSnippet = stats.latestSnippet,
                    isProtected = stats.conversationKey in protectedKeys,
                    newMessageCount = stats.newMessageCount,
                    duplicateMessageCount = stats.duplicateMessageCount,
                )
            }.sortedWith(
                compareByDescending<RestoreConversationSummary> { it.latestTimestampEpochMs }
                    .thenBy { it.displayLabel.lowercase() },
            )

    fun buildSummariesExcluding(excludedKeys: Set<String>): List<RestoreConversationSummary> {
        if (excludedKeys.isEmpty()) return buildSummaries()
        return conversationsByKey.values
            .asSequence()
            .filterNot { RestoreMetadataKeyNormalizer.isBlockedByVaultKeys(it.conversationKey, excludedKeys) }
            .map { stats ->
                RestoreConversationSummary(
                    conversationKey = stats.conversationKey,
                    displayLabel = stats.displayLabel,
                    messageCount = stats.messageCount,
                    earliestTimestampEpochMs = stats.earliestTimestampEpochMs,
                    latestTimestampEpochMs = stats.latestTimestampEpochMs,
                    latestSnippet = stats.latestSnippet,
                    isProtected = false,
                    newMessageCount = stats.newMessageCount,
                    duplicateMessageCount = stats.duplicateMessageCount,
                )
            }.sortedWith(
                compareByDescending<RestoreConversationSummary> { it.latestTimestampEpochMs }
                    .thenBy { it.displayLabel.lowercase() },
            ).toList()
    }
}
