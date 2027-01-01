package com.mysmsapp.privatesms.core.database

/**
 * Shared fail-closed Private Vault classification predicates for block rules and trusted senders,
 * used by both `:feature:backup` and `:feature:blocking` so contact-scoped entries are classified
 * identically across backup/transfer and blocklist management.
 */
object VaultRuleIsolationPolicy {
    private val NON_CONTACT_BLOCK_RULE_TYPES: Set<String> =
        setOf(
            CanonicalBlockRuleKind.KEYWORD.storageType,
            CanonicalBlockRuleKind.NON_NUMERIC.storageType,
        )

    fun isNonContactBlockRuleType(rawRuleType: String): Boolean =
        CanonicalBlockRuleKind.fromStorageType(rawRuleType)?.storageType in NON_CONTACT_BLOCK_RULE_TYPES

    fun isAddressOrGroupVaulted(
        address: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean {
        if (isVaultedAddress(address)) return true
        if (',' in address) {
            return address
                .split(',')
                .any { part ->
                    val trimmed = part.trim()
                    trimmed.isNotEmpty() && isVaultedAddress(trimmed)
                }
        }
        return false
    }

    fun isBlockRuleVaulted(
        pattern: String,
        normalizedPattern: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean = isVaultedAddress(pattern) || isVaultedAddress(normalizedPattern)

    fun isBlockRuleVaulted(
        pattern: String,
        normalizedPattern: String,
        snapshot: VaultMembershipSnapshot,
    ): Boolean =
        isBlockRuleVaulted(
            pattern = pattern,
            normalizedPattern = normalizedPattern,
            isVaultedAddress = snapshot.asVaultedAddressPredicate(),
        )

    fun isTrustedSenderVaulted(
        normalizedAddress: String,
        displayAddress: String,
        isVaultedAddress: (String) -> Boolean,
    ): Boolean = isVaultedAddress(normalizedAddress) || isVaultedAddress(displayAddress)

    fun isTrustedSenderVaulted(
        normalizedAddress: String,
        displayAddress: String,
        snapshot: VaultMembershipSnapshot,
    ): Boolean =
        isTrustedSenderVaulted(
            normalizedAddress = normalizedAddress,
            displayAddress = displayAddress,
            isVaultedAddress = snapshot.asVaultedAddressPredicate(),
        )
}

fun VaultMembershipSnapshot.asVaultedAddressPredicate(): (String) -> Boolean =
    { address ->
        VaultRuleIsolationPolicy.isAddressOrGroupVaulted(address) { single ->
            isVaulted(threadId = null, address = single)
        }
    }
