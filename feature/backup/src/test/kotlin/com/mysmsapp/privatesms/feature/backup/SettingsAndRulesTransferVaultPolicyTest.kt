package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeMetadataKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAndRulesTransferVaultPolicyTest {
    private val filteredVisibility =
        TransferVaultVisibility.Filtered(
            VaultMembershipSnapshot(
                vaultedNormalizedAddresses =
                    setOf(
                        SenderAddressNormalizer.DEFAULT.normalize(VAULTED_NUMBER),
                    ),
            ),
        )

    @Test
    fun isSenderRuleHidden_enforcesUnrestrictedFailClosedAndFilteredModes() {
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isSenderRuleHidden(
                normalizedSender = VAULTED_NUMBER,
                displaySender = "Vault Contact",
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isSenderRuleHidden(
                normalizedSender = PUBLIC_NUMBER,
                displaySender = "Public Contact",
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isSenderRuleHidden(
                normalizedSender = VAULTED_NUMBER,
                displaySender = "Vault Contact",
                visibility = filteredVisibility,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isSenderRuleHidden(
                normalizedSender = "alias_sender",
                displaySender = VAULTED_NUMBER,
                visibility = filteredVisibility,
            ),
        )
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isSenderRuleHidden(
                normalizedSender = PUBLIC_NUMBER,
                displaySender = "Public Contact",
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun isBlockRuleHidden_enforcesUnrestrictedFailClosedAndFilteredModes() {
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isBlockRuleHidden(
                ruleType = "SENDER",
                pattern = VAULTED_NUMBER,
                normalizedPattern = VAULTED_NUMBER,
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isBlockRuleHidden(
                ruleType = "SENDER",
                pattern = PUBLIC_NUMBER,
                normalizedPattern = PUBLIC_NUMBER,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isBlockRuleHidden(
                ruleType = "KEYWORD",
                pattern = "casino",
                normalizedPattern = "casino",
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isBlockRuleHidden(
                ruleType = "NON_NUMERIC",
                pattern = "PROMO",
                normalizedPattern = "promo",
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isBlockRuleHidden(
                ruleType = "SENDER",
                pattern = VAULTED_NUMBER,
                normalizedPattern = "alias_pattern",
                visibility = filteredVisibility,
            ),
        )
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isBlockRuleHidden(
                ruleType = "SENDER",
                pattern = PUBLIC_NUMBER,
                normalizedPattern = PUBLIC_NUMBER,
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun isTrustedSenderHidden_enforcesUnrestrictedFailClosedAndFilteredModes() {
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isTrustedSenderHidden(
                normalizedAddress = VAULTED_NUMBER,
                displayAddress = VAULTED_NUMBER,
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isTrustedSenderHidden(
                normalizedAddress = PUBLIC_NUMBER,
                displayAddress = PUBLIC_NUMBER,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertTrue(
            SettingsAndRulesTransferVaultPolicy.isTrustedSenderHidden(
                normalizedAddress = "alias_addr",
                displayAddress = VAULTED_NUMBER,
                visibility = filteredVisibility,
            ),
        )
        assertFalse(
            SettingsAndRulesTransferVaultPolicy.isTrustedSenderHidden(
                normalizedAddress = PUBLIC_NUMBER,
                displayAddress = PUBLIC_NUMBER,
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun resolveMetadataEntryForExport_handlesRegularAndAwayModeKeys() {
        val mixedExclusions = "$VAULTED_NUMBER\n$PUBLIC_NUMBER"

        assertEquals(
            "DARK",
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = "theme_preference",
                value = "DARK",
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertEquals(
            mixedExclusions,
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = mixedExclusions,
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = mixedExclusions,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertEquals(
            PUBLIC_NUMBER,
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = mixedExclusions,
                visibility = filteredVisibility,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = VAULTED_NUMBER,
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun resolveMetadataEntryForExport_handlesPromoOptOutKeys() {
        val promoKeyVaulted = "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$VAULTED_NUMBER"
        val promoKeyPublic = "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$PUBLIC_NUMBER"
        val promoKeyAlias = "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}alias_sender"
        val promoValuePublic = """{"rawSender":"$PUBLIC_NUMBER","mode":"LOCAL_PROMO_MUTE"}"""
        val promoValueVaulted = """{"rawSender":"$VAULTED_NUMBER","mode":"LOCAL_PROMO_MUTE"}"""

        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = promoKeyPublic,
                value = promoValuePublic,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = promoKeyVaulted,
                value = promoValuePublic,
                visibility = filteredVisibility,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = promoKeyAlias,
                value = promoValueVaulted,
                visibility = filteredVisibility,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = promoKeyPublic,
                value = "{malformed",
                visibility = filteredVisibility,
            ),
        )
        assertEquals(
            promoValuePublic,
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForExport(
                key = promoKeyPublic,
                value = promoValuePublic,
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun resolveMetadataEntryForImport_handlesRegularAndPromoOptOutKeys() {
        val promoKeyPublic = "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$PUBLIC_NUMBER"
        val promoKeyVaulted = "${BackupSettingsAllowlist.PROMO_OPT_OUT_KEY_PREFIX}$VAULTED_NUMBER"
        val promoValuePublic = """{"rawSender":"$PUBLIC_NUMBER","mode":"LOCAL_PROMO_MUTE"}"""

        assertEquals(
            "AMOLED",
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = "theme_preference",
                value = "AMOLED",
                existingValue = "DARK",
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertEquals(
            promoValuePublic,
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = promoKeyVaulted,
                value = promoValuePublic,
                existingValue = null,
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = promoKeyPublic,
                value = promoValuePublic,
                existingValue = null,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = promoKeyVaulted,
                value = promoValuePublic,
                existingValue = null,
                visibility = filteredVisibility,
            ),
        )
        assertEquals(
            promoValuePublic,
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = promoKeyPublic,
                value = promoValuePublic,
                existingValue = null,
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun resolveMetadataEntryForImport_handlesContactScopedPrefixedKeys() {
        val contactKeyVaulted = "${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}$VAULTED_NUMBER"
        val contactKeyPublic = "${BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX}$PUBLIC_NUMBER"

        assertEquals(
            "sunset",
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = contactKeyVaulted,
                value = "sunset",
                existingValue = null,
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = contactKeyPublic,
                value = "sunset",
                existingValue = null,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = contactKeyVaulted,
                value = "sunset",
                existingValue = null,
                visibility = filteredVisibility,
            ),
        )
        assertEquals(
            "sunset",
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = contactKeyPublic,
                value = "sunset",
                existingValue = null,
                visibility = filteredVisibility,
            ),
        )
    }

    @Test
    fun resolveMetadataEntryForImport_mergesAwayModeExclusionsPreservingVaultedEntries() {
        assertEquals(
            PUBLIC_IMPORTED_NUMBER,
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = PUBLIC_IMPORTED_NUMBER,
                existingValue = VAULTED_NUMBER,
                visibility = TransferVaultVisibility.Unrestricted,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = PUBLIC_IMPORTED_NUMBER,
                existingValue = VAULTED_NUMBER,
                visibility = TransferVaultVisibility.FailClosed,
            ),
        )
        assertEquals(
            "$VAULTED_NUMBER\n$PUBLIC_IMPORTED_NUMBER",
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = "$PUBLIC_IMPORTED_NUMBER\n$VAULTED_NUMBER",
                existingValue = "$VAULTED_NUMBER\n$PUBLIC_NUMBER",
                visibility = filteredVisibility,
            ),
        )
        assertNull(
            SettingsAndRulesTransferVaultPolicy.resolveMetadataEntryForImport(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = VAULTED_NUMBER,
                existingValue = PUBLIC_NUMBER,
                visibility = filteredVisibility,
            ),
        )
    }

    companion object {
        private const val VAULTED_NUMBER = "+15550001111"
        private const val PUBLIC_NUMBER = "+15550003333"
        private const val PUBLIC_IMPORTED_NUMBER = "+15550004444"
    }
}
