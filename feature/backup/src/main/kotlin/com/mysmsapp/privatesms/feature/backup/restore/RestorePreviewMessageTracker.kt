package com.mysmsapp.privatesms.feature.backup.restore

private const val VAULT_OWNED_STORAGE_STATE = "VAULT_OWNED"

internal fun isProtectedVaultRecord(
    storageState: String,
    originBeforeTrash: String?,
): Boolean =
    storageState.equals(VAULT_OWNED_STORAGE_STATE, ignoreCase = true) ||
        originBeforeTrash.equals(VAULT_OWNED_STORAGE_STATE, ignoreCase = true)

internal data class RestorePreviewMessageSnapshot(
    val smsCount: Int,
    val mmsCount: Int,
    val vaultAndTrashCount: Int,
    val protectedVaultCount: Int,
    val includesProtectedVault: Boolean,
    val rawSmsCount: Int,
    val conversations: List<RestoreConversationSummary>,
    val earliestTimestampEpochMs: Long?,
    val latestTimestampEpochMs: Long?,
    val newMessageCount: Int = 0,
    val duplicateMessageCount: Int = 0,
)

/**
 * Shared streaming Pass 1 message tracker used by both [BackupRestoreManager] and
 * [com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer].
 *
 * Separates non-protected messages (public SMS/MMS and regular Recycle Bin items) from protected
 * Private Vault items (`VAULT_OWNED`, `originBeforeTrash == "VAULT_OWNED"`, and threads matching
 * `VaultedThread` records) so locked or Decoy restore previews never leak protected snippets,
 * display labels, timestamps, or counts.
 */
internal class RestorePreviewMessageTracker(
    private val includeProtectedVaultInPreview: Boolean,
) {
    private class PerConversationPublicCounts(
        var smsCount: Int = 0,
        var mmsCount: Int = 0,
        var trashCount: Int = 0,
        var newSmsCount: Int = 0,
        var duplicateSmsCount: Int = 0,
    )

    private val nonProtectedAccumulator = RestoreConversationSummaryAccumulator()
    private val allAccumulator =
        if (includeProtectedVaultInPreview) RestoreConversationSummaryAccumulator() else null
    private val perConversationPublicCounts = HashMap<String, PerConversationPublicCounts>()
    private val protectedConversationKeys = HashSet<String>()
    private val vaultedThreadKeys = LinkedHashSet<String>()

    private var rawSmsCount: Int = 0
    private var rawMmsCount: Int = 0
    private var rawTrashCount: Int = 0
    private var rawProtectedVaultRecordCount: Int = 0
    private var rawNewSmsCount: Int = 0
    private var rawDuplicateSmsCount: Int = 0

    fun recordSms(
        conversationKey: String,
        displayLabel: String,
        timestampEpochMs: Long,
        rawSnippet: String?,
        matchStatus: SmsPreviewMatchStatus? = null,
    ) {
        rawSmsCount++
        val perConversation = perConversationPublicCounts.getOrPut(conversationKey) { PerConversationPublicCounts() }
        perConversation.smsCount++
        when (matchStatus) {
            SmsPreviewMatchStatus.NEW -> {
                rawNewSmsCount++
                perConversation.newSmsCount++
            }
            SmsPreviewMatchStatus.EXACT_DUPLICATE -> {
                rawDuplicateSmsCount++
                perConversation.duplicateSmsCount++
            }
            SmsPreviewMatchStatus.SLOT_CONFLICT, null -> Unit
        }
        nonProtectedAccumulator.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet, matchStatus)
        allAccumulator?.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet, matchStatus)
    }

    fun recordMms(
        conversationKey: String,
        displayLabel: String,
        timestampEpochMs: Long,
        rawSnippet: String?,
    ) {
        rawMmsCount++
        perConversationPublicCounts.getOrPut(conversationKey) { PerConversationPublicCounts() }.mmsCount++
        nonProtectedAccumulator.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet)
        allAccumulator?.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet)
    }

    @Suppress("LongParameterList")
    fun recordVaultTrash(
        conversationKey: String,
        displayLabel: String,
        timestampEpochMs: Long,
        rawSnippet: String?,
        storageState: String,
        originBeforeTrash: String?,
    ): Boolean {
        val isProtected = isProtectedVaultRecord(storageState, originBeforeTrash)
        if (isProtected) {
            rawProtectedVaultRecordCount++
            protectedConversationKeys += conversationKey
            allAccumulator?.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet)
        } else {
            rawTrashCount++
            perConversationPublicCounts.getOrPut(conversationKey) { PerConversationPublicCounts() }.trashCount++
            nonProtectedAccumulator.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet)
            allAccumulator?.recordMessage(conversationKey, displayLabel, timestampEpochMs, rawSnippet)
        }
        return isProtected
    }

    fun recordVaultedThread(conversationKey: String) {
        vaultedThreadKeys += conversationKey
    }

    fun buildSnapshot(): RestorePreviewMessageSnapshot {
        var vaultedThreadSmsCount = 0
        var vaultedThreadMmsCount = 0
        var vaultedThreadTrashCount = 0
        var vaultedThreadNewSmsCount = 0
        var vaultedThreadDuplicateSmsCount = 0
        for (key in vaultedThreadKeys) {
            val counts = perConversationPublicCounts[key] ?: continue
            vaultedThreadSmsCount += counts.smsCount
            vaultedThreadMmsCount += counts.mmsCount
            vaultedThreadTrashCount += counts.trashCount
            vaultedThreadNewSmsCount += counts.newSmsCount
            vaultedThreadDuplicateSmsCount += counts.duplicateSmsCount
        }
        val totalProtectedVaultCount =
            rawProtectedVaultRecordCount + vaultedThreadSmsCount + vaultedThreadMmsCount + vaultedThreadTrashCount

        return if (includeProtectedVaultInPreview) {
            val allProtectedKeys =
                if (vaultedThreadKeys.isEmpty()) {
                    protectedConversationKeys
                } else {
                    protectedConversationKeys + vaultedThreadKeys
                }
            val accumulator = checkNotNull(allAccumulator)
            RestorePreviewMessageSnapshot(
                smsCount = rawSmsCount,
                mmsCount = rawMmsCount,
                vaultAndTrashCount = rawTrashCount + rawProtectedVaultRecordCount,
                protectedVaultCount = totalProtectedVaultCount,
                includesProtectedVault = totalProtectedVaultCount > 0,
                rawSmsCount = rawSmsCount,
                conversations = accumulator.buildSummaries(protectedKeys = allProtectedKeys),
                earliestTimestampEpochMs = accumulator.earliestTimestampEpochMs,
                latestTimestampEpochMs = accumulator.latestTimestampEpochMs,
                newMessageCount = rawNewSmsCount,
                duplicateMessageCount = rawDuplicateSmsCount,
            )
        } else {
            val summaries = nonProtectedAccumulator.buildSummariesExcluding(vaultedThreadKeys)
            val (earliest, latest) = resolveDateBounds(summaries)
            RestorePreviewMessageSnapshot(
                smsCount = (rawSmsCount - vaultedThreadSmsCount).coerceAtLeast(0),
                mmsCount = (rawMmsCount - vaultedThreadMmsCount).coerceAtLeast(0),
                vaultAndTrashCount = (rawTrashCount - vaultedThreadTrashCount).coerceAtLeast(0),
                protectedVaultCount = totalProtectedVaultCount,
                includesProtectedVault = false,
                rawSmsCount = rawSmsCount,
                conversations = summaries,
                earliestTimestampEpochMs = earliest,
                latestTimestampEpochMs = latest,
                newMessageCount = (rawNewSmsCount - vaultedThreadNewSmsCount).coerceAtLeast(0),
                duplicateMessageCount = (rawDuplicateSmsCount - vaultedThreadDuplicateSmsCount).coerceAtLeast(0),
            )
        }
    }

    private fun resolveDateBounds(summaries: List<RestoreConversationSummary>): Pair<Long?, Long?> {
        if (vaultedThreadKeys.isEmpty()) {
            return nonProtectedAccumulator.earliestTimestampEpochMs to nonProtectedAccumulator.latestTimestampEpochMs
        }
        var earliest: Long? = null
        var latest: Long? = null
        for (summary in summaries) {
            if (summary.earliestTimestampEpochMs > 0L &&
                (earliest == null || summary.earliestTimestampEpochMs < earliest)
            ) {
                earliest = summary.earliestTimestampEpochMs
            }
            if (summary.latestTimestampEpochMs > 0L &&
                (latest == null || summary.latestTimestampEpochMs > latest)
            ) {
                latest = summary.latestTimestampEpochMs
            }
        }
        return earliest to latest
    }
}
