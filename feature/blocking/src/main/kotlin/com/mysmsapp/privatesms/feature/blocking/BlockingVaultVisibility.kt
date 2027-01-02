package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultRuleIsolationPolicy
import com.mysmsapp.privatesms.core.database.asVaultedAddressPredicate
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumberEntry

internal sealed interface BlockingVaultVisibility {
    data object Unrestricted : BlockingVaultVisibility

    data object FailClosed : BlockingVaultVisibility

    data class Filtered(
        val snapshot: VaultMembershipSnapshot,
    ) : BlockingVaultVisibility
}

internal fun BlockingVaultVisibility.isAddressVisible(address: String): Boolean =
    when (this) {
        BlockingVaultVisibility.Unrestricted -> true
        BlockingVaultVisibility.FailClosed -> false
        is BlockingVaultVisibility.Filtered ->
            !snapshot.asVaultedAddressPredicate()(address)
    }

internal fun BlockingVaultVisibility.isBlockRuleVisible(
    kind: BlockingRuleKind,
    displayPattern: String,
    normalizedPattern: String,
): Boolean =
    when (this) {
        BlockingVaultVisibility.Unrestricted -> true
        BlockingVaultVisibility.FailClosed ->
            VaultRuleIsolationPolicy.isNonContactBlockRuleType(kind.storageType)

        is BlockingVaultVisibility.Filtered ->
            !VaultRuleIsolationPolicy.isBlockRuleVaulted(
                pattern = displayPattern,
                normalizedPattern = normalizedPattern,
                snapshot = snapshot,
            )
    }

internal object BlockingVaultPolicy {
    fun isBlockRuleEntityVisible(
        entity: BlockRuleEntity,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed ->
                VaultRuleIsolationPolicy.isNonContactBlockRuleType(entity.ruleType)

            is BlockingVaultVisibility.Filtered ->
                !VaultRuleIsolationPolicy.isBlockRuleVaulted(
                    pattern = entity.pattern,
                    normalizedPattern = entity.normalizedPattern,
                    snapshot = visibility.snapshot,
                )
        }

    fun isIncomingRuleAllowed(
        candidate: ImportedBlockRuleCandidate,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed ->
                VaultRuleIsolationPolicy.isNonContactBlockRuleType(candidate.kind.storageType)

            is BlockingVaultVisibility.Filtered ->
                !VaultRuleIsolationPolicy.isBlockRuleVaulted(
                    pattern = candidate.displayPattern,
                    normalizedPattern = candidate.normalizedPattern,
                    snapshot = visibility.snapshot,
                )
        }

    fun isTrustedSenderDisplayVisible(
        displayAddress: String,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed -> false
            is BlockingVaultVisibility.Filtered ->
                !VaultRuleIsolationPolicy.isTrustedSenderVaulted(
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(displayAddress),
                    displayAddress = displayAddress,
                    snapshot = visibility.snapshot,
                )
        }

    fun isTrustedSenderEntityVisible(
        entity: TrustedSenderEntity,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed -> false
            is BlockingVaultVisibility.Filtered ->
                !VaultRuleIsolationPolicy.isTrustedSenderVaulted(
                    normalizedAddress = entity.normalizedAddress,
                    displayAddress = entity.displayAddress,
                    snapshot = visibility.snapshot,
                )
        }

    fun isIncomingTrustedSenderAllowed(
        candidate: ImportedTrustedSenderCandidate,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed -> false
            is BlockingVaultVisibility.Filtered ->
                !VaultRuleIsolationPolicy.isTrustedSenderVaulted(
                    normalizedAddress = candidate.normalizedAddress,
                    displayAddress = candidate.displayAddress,
                    snapshot = visibility.snapshot,
                )
        }

    fun filterVisibleTrustedSenders(
        senders: List<String>,
        visibility: BlockingVaultVisibility,
    ): List<String> =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> senders
            BlockingVaultVisibility.FailClosed -> emptyList()
            is BlockingVaultVisibility.Filtered ->
                senders.filter { display ->
                    isTrustedSenderDisplayVisible(display, visibility)
                }
        }

    fun isTrai1909ReportVisible(
        senderAddress: String,
        normalizedSender: String,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed -> false
            is BlockingVaultVisibility.Filtered -> {
                val isVaultedAddress = visibility.snapshot.asVaultedAddressPredicate()
                !(isVaultedAddress(senderAddress) || isVaultedAddress(normalizedSender))
            }
        }

    fun isTrai1909ReportVisible(
        item: Trai1909ReportItem,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        isTrai1909ReportVisible(
            senderAddress = item.senderAddress,
            normalizedSender = item.normalizedSender,
            visibility = visibility,
        )

    fun isTrai1909ReportVisible(
        entity: Trai1909ReportEntity,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        isTrai1909ReportVisible(
            senderAddress = entity.senderAddress,
            normalizedSender = entity.normalizedSender,
            visibility = visibility,
        )

    fun isSystemBlockedNumberEntryVisible(
        entry: SystemBlockedNumberEntry,
        visibility: BlockingVaultVisibility,
    ): Boolean =
        when (visibility) {
            BlockingVaultVisibility.Unrestricted -> true
            BlockingVaultVisibility.FailClosed -> false
            is BlockingVaultVisibility.Filtered -> {
                val isVaultedAddress = visibility.snapshot.asVaultedAddressPredicate()
                val originalVaulted = isVaultedAddress(entry.originalNumber)
                val e164Vaulted = entry.e164Number?.let(isVaultedAddress) == true
                !(originalVaulted || e164Vaulted)
            }
        }
}
