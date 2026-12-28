package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class SystemBlocklistMirrorOutcome(
    val attemptedAnyWrite: Boolean,
    val firstFailureReason: SystemBlocklistUnavailableReason?,
)

/**
 * Shared offline coordinator for syncing numeric `SENDER` block rules with Android's
 * [android.provider.BlockedNumberContract] via [SystemBlockedNumbersProvider].
 *
 * Strictly privacy-safe: never logs raw phone numbers.
 */
@Singleton
@Suppress("TooManyFunctions")
class SystemBlocklistSyncCoordinator private constructor(
    private val systemBlockedNumbersProvider: SystemBlockedNumbersProvider,
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val blockRuleDaoProvider: (() -> BlockRuleDao?)?,
) {
    @Inject
    constructor(
        systemBlockedNumbersProvider: SystemBlockedNumbersProvider,
        appMetadataDao: Lazy<AppMetadataDao>,
        blockRuleDao: Lazy<BlockRuleDao>,
    ) : this(
        systemBlockedNumbersProvider = systemBlockedNumbersProvider,
        appMetadataDaoProvider = { appMetadataDao.get() },
        blockRuleDaoProvider = { blockRuleDao.get() },
    )

    constructor(
        systemBlockedNumbersProvider: SystemBlockedNumbersProvider,
        appMetadataDao: AppMetadataDao? = null,
        blockRuleDao: BlockRuleDao? = null,
    ) : this(
        systemBlockedNumbersProvider = systemBlockedNumbersProvider,
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        blockRuleDaoProvider = blockRuleDao?.let { dao -> { dao } },
    )

    fun isAvailable(): Boolean = systemBlockedNumbersProvider.isAvailable()

    fun unavailableReason(): SystemBlocklistUnavailableReason? = systemBlockedNumbersProvider.unavailableReason()

    suspend fun queryBlockedNumbers(): SystemBlocklistReadResult = systemBlockedNumbersProvider.queryBlockedNumbers()

    suspend fun blockNumberDirect(number: String): SystemBlocklistWriteResult = systemBlockedNumbersProvider.blockNumber(number)

    suspend fun blockNumbersDirect(
        numbers: List<String>,
        existingSnapshot: List<SystemBlockedNumberEntry>? = null,
    ): SystemBlocklistBatchWriteResult =
        systemBlockedNumbersProvider.blockNumbers(
            numbers = numbers,
            existingSnapshot = existingSnapshot,
        )

    fun observeSyncEnabled(fallback: Flow<Boolean>? = null): Flow<Boolean> {
        val dao = resolveAppMetadataDao()
        return dao
            ?.observeByKey(KEY_SYNC_SYSTEM_BLOCKLIST)
            ?.map { entity -> entity?.metadataValue.equals("true", ignoreCase = true) }
            ?.distinctUntilChanged()
            ?: fallback
            ?: flowOf(false)
    }

    suspend fun isSyncEnabled(fallbackValue: Boolean = false): Boolean {
        val dao = resolveAppMetadataDao() ?: return fallbackValue
        return runCatching {
            dao.getByKey(KEY_SYNC_SYSTEM_BLOCKLIST)?.metadataValue.equals("true", ignoreCase = true)
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }.getOrDefault(fallbackValue)
    }

    suspend fun setSyncEnabled(
        enabled: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        val dao = resolveAppMetadataDao() ?: return
        dao.upsertValue(
            key = KEY_SYNC_SYSTEM_BLOCKLIST,
            value = enabled.toString(),
            nowMillis = nowEpochMillis,
        )
    }

    suspend fun mirrorBlockIfEnabled(
        rawNumber: String,
        syncEnabledOverride: Boolean? = null,
    ): SystemBlocklistMirrorOutcome {
        if (!isNumericSyncableSender(rawNumber)) {
            return SystemBlocklistMirrorOutcome(attemptedAnyWrite = false, firstFailureReason = null)
        }
        return mirrorChangesIfEnabled(
            numbersToBlock = listOf(rawNumber),
            syncEnabledOverride = syncEnabledOverride,
        )
    }

    suspend fun mirrorUnblockIfEnabled(
        rawNumber: String,
        syncEnabledOverride: Boolean? = null,
    ): SystemBlocklistMirrorOutcome {
        if (!isNumericSyncableSender(rawNumber)) {
            return SystemBlocklistMirrorOutcome(attemptedAnyWrite = false, firstFailureReason = null)
        }
        return mirrorChangesIfEnabled(
            numbersToUnblock = listOf(rawNumber),
            syncEnabledOverride = syncEnabledOverride,
        )
    }

    suspend fun mirrorChangesIfEnabled(
        numbersToBlock: List<String> = emptyList(),
        numbersToUnblock: List<String> = emptyList(),
        syncEnabledOverride: Boolean? = null,
    ): SystemBlocklistMirrorOutcome {
        val numericToBlock = numbersToBlock.filter(::isNumericSyncableSender)
        val numericToUnblock = numbersToUnblock.filter(::isNumericSyncableSender)
        if (numericToBlock.isEmpty() && numericToUnblock.isEmpty()) {
            return SystemBlocklistMirrorOutcome(attemptedAnyWrite = false, firstFailureReason = null)
        }
        val syncEnabled = syncEnabledOverride ?: isSyncEnabled()
        if (!syncEnabled) {
            return SystemBlocklistMirrorOutcome(attemptedAnyWrite = false, firstFailureReason = null)
        }

        val enabledNumericSenderKeys =
            if (numericToUnblock.isNotEmpty()) {
                loadEnabledNumericSenderDedupKeys()
            } else {
                emptySet()
            }

        val unblockOutcome =
            mirrorUnblockBatch(
                numbersToUnblock = numericToUnblock,
                enabledNumericSenderKeys = enabledNumericSenderKeys,
            )
        val blockOutcome = mirrorBlockBatch(numbersToBlock = numericToBlock)

        return SystemBlocklistMirrorOutcome(
            attemptedAnyWrite = unblockOutcome.attemptedAnyWrite || blockOutcome.attemptedAnyWrite,
            firstFailureReason = unblockOutcome.firstFailureReason ?: blockOutcome.firstFailureReason,
        )
    }

    private suspend fun mirrorUnblockBatch(
        numbersToUnblock: List<String>,
        enabledNumericSenderKeys: Set<String>,
    ): SystemBlocklistMirrorOutcome {
        val dedupedNumbers = mutableListOf<String>()
        val seenKeys = HashSet<String>()
        for (rawNumber in numbersToUnblock) {
            val targetKeys = extractSenderDedupKeys(rawNumber)
            if (targetKeys.isNotEmpty()) {
                if (targetKeys.any { it in enabledNumericSenderKeys || it in seenKeys }) continue
                seenKeys.addAll(targetKeys)
            }
            dedupedNumbers.add(rawNumber)
        }
        if (dedupedNumbers.isEmpty()) {
            return SystemBlocklistMirrorOutcome(
                attemptedAnyWrite = false,
                firstFailureReason = null,
            )
        }
        val batchResult = systemBlockedNumbersProvider.unblockNumbers(dedupedNumbers)
        return SystemBlocklistMirrorOutcome(
            attemptedAnyWrite = true,
            firstFailureReason = batchResult.firstFailureReason,
        )
    }

    private suspend fun mirrorBlockBatch(numbersToBlock: List<String>): SystemBlocklistMirrorOutcome {
        val dedupedNumbers = mutableListOf<String>()
        val seenKeys = HashSet<String>()
        for (rawNumber in numbersToBlock) {
            val targetKeys = extractSenderDedupKeys(rawNumber)
            if (targetKeys.isNotEmpty()) {
                if (targetKeys.any { it in seenKeys }) continue
                seenKeys.addAll(targetKeys)
            }
            dedupedNumbers.add(rawNumber)
        }
        if (dedupedNumbers.isEmpty()) {
            return SystemBlocklistMirrorOutcome(
                attemptedAnyWrite = false,
                firstFailureReason = null,
            )
        }
        val batchResult = systemBlockedNumbersProvider.blockNumbers(dedupedNumbers)
        return SystemBlocklistMirrorOutcome(
            attemptedAnyWrite = true,
            firstFailureReason = batchResult.firstFailureReason,
        )
    }

    private suspend fun loadEnabledNumericSenderDedupKeys(): Set<String> {
        val dao = resolveBlockRuleDao() ?: return emptySet()
        val enabledNumericRules =
            runCatching {
                dao.getRulesByType(BlockRuleType.SENDER.name).filter { it.isEnabled && isNumericSenderRule(it) }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }.getOrDefault(emptyList())
        return buildSenderDedupKeys(enabledNumericRules)
    }

    private fun resolveAppMetadataDao(): AppMetadataDao? = runCatching { appMetadataDaoProvider?.invoke() }.getOrNull()

    private fun resolveBlockRuleDao(): BlockRuleDao? = runCatching { blockRuleDaoProvider?.invoke() }.getOrNull()

    companion object {
        const val KEY_SYNC_SYSTEM_BLOCKLIST = "blocking_sync_system_blocklist"
        private const val ALLOWED_PHONE_SYMBOLS = "+-() ./\t\u00A0"

        /**
         * Returns true only for numeric phone-number sender patterns eligible for Android's
         * `BlockedNumberContract`. Rejects alphanumeric headers, keywords, wildcards, regexes,
         * and non-phone strings.
         */
        fun isNumericSyncableSender(rawPattern: String): Boolean {
            val trimmed = rawPattern.trim()
            if (trimmed.isEmpty()) return false
            var hasDigit = false
            for (ch in trimmed) {
                when {
                    ch.isDigit() -> hasDigit = true
                    ch.isLetter() -> return false
                    ch in ALLOWED_PHONE_SYMBOLS -> Unit
                    else -> return false
                }
            }
            return hasDigit && BlockRuleMatcher.extractDigits(trimmed).isNotEmpty()
        }

        /**
         * Computes all deduplication keys for a sender pattern: both its compact `BlockRuleMatcher`
         * normalized pattern and its canonical `SenderAddressNormalizer` E.164 key.
         */
        fun extractSenderDedupKeys(rawPattern: String): Set<String> {
            val trimmed = rawPattern.trim()
            if (trimmed.isEmpty()) return emptySet()
            val keys = LinkedHashSet<String>(3)
            val cleaned =
                if (trimmed.none { it.isLetter() }) {
                    trimmed.replace("(", "").replace(")", "")
                } else {
                    trimmed
                }
            val normalized = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, cleaned)
            if (normalized.isNotEmpty()) {
                keys.add(normalized)
            }
            val canonical = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
            if (canonical.isNotEmpty()) {
                keys.add(canonical)
            }
            return keys
        }

        /**
         * Computes deduplication keys from both `COLUMN_E164_NUMBER` and `COLUMN_ORIGINAL_NUMBER`
         * so local and international formats map to the same key space.
         */
        fun extractEntryDedupKeys(entry: SystemBlockedNumberEntry): Set<String> {
            val keys = LinkedHashSet<String>(4)
            entry.e164Number?.let { keys.addAll(extractSenderDedupKeys(it)) }
            keys.addAll(extractSenderDedupKeys(entry.originalNumber))
            return keys
        }

        /**
         * Selects the preferred numeric representation for storing or unblocking a system blocked
         * number, preferring E.164 when available and numeric.
         */
        fun selectPreferredNumericNumber(entry: SystemBlockedNumberEntry): String? {
            val e164 = entry.e164Number?.trim().orEmpty()
            if (isNumericSyncableSender(e164)) {
                return e164
            }
            val original = entry.originalNumber.trim()
            if (isNumericSyncableSender(original)) {
                return original
            }
            return null
        }

        fun buildSenderDedupKeys(rules: List<BlockRuleEntity>): Set<String> =
            buildSet(rules.size * 2) {
                for (rule in rules) {
                    addAll(extractSenderDedupKeys(rule.pattern))
                    addAll(extractSenderDedupKeys(rule.normalizedPattern))
                }
            }

        fun isNumericSenderRule(rule: BlockRuleEntity): Boolean =
            rule.ruleType == BlockRuleType.SENDER.name && isNumericSyncableSender(rule.pattern)

        /**
         * Returns local numeric sender patterns from [enabledLocalNumericPatterns] that are not yet
         * covered by [systemEntries], deduplicating by normalized/E.164 keys so each unique phone
         * number is pushed at most once.
         */
        fun filterMissingLocalNumbersToPush(
            enabledLocalNumericPatterns: List<String>,
            systemEntries: List<SystemBlockedNumberEntry>,
        ): List<String> {
            val coveredKeys = HashSet<String>(systemEntries.size * 2)
            for (entry in systemEntries) {
                coveredKeys.addAll(extractEntryDedupKeys(entry))
            }
            val toPush = mutableListOf<String>()
            for (rawPattern in enabledLocalNumericPatterns) {
                if (!isNumericSyncableSender(rawPattern)) continue
                val keys = extractSenderDedupKeys(rawPattern)
                if (keys.isEmpty() || keys.any { it in coveredKeys }) continue
                coveredKeys.addAll(keys)
                toPush.add(rawPattern)
            }
            return toPush
        }
    }
}
