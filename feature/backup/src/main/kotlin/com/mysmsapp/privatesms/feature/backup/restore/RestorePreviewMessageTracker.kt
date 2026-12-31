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
    private var failClosedVaultMetadata: Boolean = false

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

    fun markVaultMetadataFailClosed() {
        failClosedVaultMetadata = true
    }

    fun buildSnapshot(): RestorePreviewMessageSnapshot {
        val vaultedCounts = computeVaultedPublicCounts()
        val totalProtectedVaultCount =
            rawProtectedVaultRecordCount + vaultedCounts.sms + vaultedCounts.mms + vaultedCounts.trash

        return when {
            includeProtectedVaultInPreview -> buildUnlockedSnapshot(totalProtectedVaultCount)
            failClosedVaultMetadata -> buildFailClosedSnapshot()
            else -> buildLockedSnapshot(vaultedCounts, totalProtectedVaultCount)
        }
    }

    private fun computeVaultedPublicCounts(): VaultedPublicCounts {
        if (vaultedThreadKeys.isEmpty()) return VaultedPublicCounts()
        var sms = 0
        var mms = 0
        var trash = 0
        var newSms = 0
        var duplicateSms = 0
        for ((key, counts) in perConversationPublicCounts) {
            if (!RestoreMetadataKeyNormalizer.isBlockedByVaultKeys(key, vaultedThreadKeys)) continue
            sms += counts.smsCount
            mms += counts.mmsCount
            trash += counts.trashCount
            newSms += counts.newSmsCount
            duplicateSms += counts.duplicateSmsCount
        }
        return VaultedPublicCounts(sms, mms, trash, newSms, duplicateSms)
    }

    private fun buildUnlockedSnapshot(totalProtectedVaultCount: Int): RestorePreviewMessageSnapshot {
        val allProtectedKeys =
            if (vaultedThreadKeys.isEmpty()) {
                protectedConversationKeys
            } else {
                protectedConversationKeys + vaultedThreadKeys
            }
        val accumulator = checkNotNull(allAccumulator)
        return RestorePreviewMessageSnapshot(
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
    }

    private fun buildFailClosedSnapshot(): RestorePreviewMessageSnapshot =
        RestorePreviewMessageSnapshot(
            smsCount = 0,
            mmsCount = 0,
            vaultAndTrashCount = 0,
            protectedVaultCount = rawProtectedVaultRecordCount + rawSmsCount + rawMmsCount + rawTrashCount,
            includesProtectedVault = false,
            rawSmsCount = rawSmsCount,
            conversations = emptyList(),
            earliestTimestampEpochMs = null,
            latestTimestampEpochMs = null,
            newMessageCount = 0,
            duplicateMessageCount = 0,
        )

    private fun buildLockedSnapshot(
        vaultedCounts: VaultedPublicCounts,
        totalProtectedVaultCount: Int,
    ): RestorePreviewMessageSnapshot {
        val summaries = nonProtectedAccumulator.buildSummariesExcluding(vaultedThreadKeys)
        val (earliest, latest) =
            resolvePreviewDateBounds(
                vaultedThreadKeys = vaultedThreadKeys,
                summaries = summaries,
                fallbackEarliest = nonProtectedAccumulator.earliestTimestampEpochMs,
                fallbackLatest = nonProtectedAccumulator.latestTimestampEpochMs,
            )
        return RestorePreviewMessageSnapshot(
            smsCount = (rawSmsCount - vaultedCounts.sms).coerceAtLeast(0),
            mmsCount = (rawMmsCount - vaultedCounts.mms).coerceAtLeast(0),
            vaultAndTrashCount = (rawTrashCount - vaultedCounts.trash).coerceAtLeast(0),
            protectedVaultCount = totalProtectedVaultCount,
            includesProtectedVault = false,
            rawSmsCount = rawSmsCount,
            conversations = summaries,
            earliestTimestampEpochMs = earliest,
            latestTimestampEpochMs = latest,
            newMessageCount = (rawNewSmsCount - vaultedCounts.newSms).coerceAtLeast(0),
            duplicateMessageCount = (rawDuplicateSmsCount - vaultedCounts.duplicateSms).coerceAtLeast(0),
        )
    }

    private data class VaultedPublicCounts(
        val sms: Int = 0,
        val mms: Int = 0,
        val trash: Int = 0,
        val newSms: Int = 0,
        val duplicateSms: Int = 0,
    )
}

private fun resolvePreviewDateBounds(
    vaultedThreadKeys: Set<String>,
    summaries: List<RestoreConversationSummary>,
    fallbackEarliest: Long?,
    fallbackLatest: Long?,
): Pair<Long?, Long?> {
    if (vaultedThreadKeys.isEmpty()) {
        return fallbackEarliest to fallbackLatest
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
