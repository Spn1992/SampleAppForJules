package com.mysmsapp.privatesms.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAlertBanner
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAlertBannerSection
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditDisplayItem
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditTestTags
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionHistoryCard
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionHistoryCardSection
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

internal object VaultIntrusionTestTags {
    const val ALERT_BANNER = PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER
    const val ALERT_DISMISS_BUTTON = PinIntrusionAuditTestTags.DEFAULT_ALERT_DISMISS_BUTTON
    const val HISTORY_CARD = PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD
    const val HISTORY_ITEM_PREFIX = PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX
    const val HISTORY_CLEAR_BUTTON = PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON
    const val HISTORY_CLEAR_DIALOG = PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_DIALOG
    const val HISTORY_CLEAR_CONFIRM_BUTTON = PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CONFIRM_BUTTON
    const val HISTORY_CLEAR_CANCEL_BUTTON = PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CANCEL_BUTTON
}

private val vaultIntrusionTestTags = PinIntrusionAuditTestTags()

@Composable
internal fun VaultIntrusionAlertBannerSection(
    isAuthenticated: Boolean,
    unacknowledgedCount: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PinIntrusionAlertBannerSection(
        isAuthenticated = isAuthenticated,
        unacknowledgedCount = unacknowledgedCount,
        onDismiss = onDismiss,
        modifier = modifier,
        testTags = vaultIntrusionTestTags,
    )
}

@Composable
internal fun VaultIntrusionHistoryCardSection(
    isAuthenticated: Boolean,
    entries: List<PinIntrusionAuditEntry>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    PinIntrusionHistoryCardSection(
        isAuthenticated = isAuthenticated,
        entries = entries.map { PinIntrusionAuditDisplayItem(it.timestampMillis, surfaceLabelFor(it.surface)) },
        onClearHistory = onClearHistory,
        formatTimestamp = formatTimestamp,
        modifier = modifier,
        testTags = vaultIntrusionTestTags,
    )
}

@Composable
internal fun VaultIntrusionAlertBanner(
    unacknowledgedCount: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PinIntrusionAlertBanner(
        unacknowledgedCount = unacknowledgedCount,
        onDismiss = onDismiss,
        modifier = modifier,
        testTags = vaultIntrusionTestTags,
    )
}

@Composable
internal fun VaultIntrusionHistoryCard(
    entries: List<PinIntrusionAuditEntry>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    PinIntrusionHistoryCard(
        entries = entries.map { PinIntrusionAuditDisplayItem(it.timestampMillis, surfaceLabelFor(it.surface)) },
        onClearHistory = onClearHistory,
        formatTimestamp = formatTimestamp,
        modifier = modifier,
        testTags = vaultIntrusionTestTags,
    )
}

@Composable
internal fun surfaceLabelFor(surface: PinIntrusionSurface): String =
    when (surface) {
        PinIntrusionSurface.VAULT -> stringResource(DesignSystemR.string.pin_intrusion_surface_vault)
        PinIntrusionSurface.APP_LOCK -> stringResource(DesignSystemR.string.pin_intrusion_surface_app_lock)
        PinIntrusionSurface.ACTION_ONLY -> stringResource(DesignSystemR.string.pin_intrusion_surface_action_only)
        PinIntrusionSurface.FINANCE -> stringResource(DesignSystemR.string.pin_intrusion_surface_finance)
    }

internal inline fun VaultAuthSessionManager.runIfRealVaultUnlocked(action: VaultAuthSessionManager.() -> Unit) {
    onVaultUserInteraction()
    if (vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL) {
        action()
    }
}
