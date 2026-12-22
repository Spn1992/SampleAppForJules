package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAlertBannerSection
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditDisplayItem
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditTestTags
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionHistoryCardSection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

object FinanceIntrusionTestTags {
    const val ALERT_BANNER = "finance_intrusion_alert_banner"
    const val ALERT_DISMISS_BUTTON = "finance_intrusion_alert_dismiss"
    const val HISTORY_CARD = "finance_intrusion_history_card"
    const val HISTORY_ITEM_PREFIX = "finance_intrusion_history_item_"
    const val HISTORY_CLEAR_BUTTON = "finance_intrusion_history_clear_button"
    const val HISTORY_CLEAR_DIALOG = "finance_intrusion_history_clear_dialog"
    const val HISTORY_CLEAR_CONFIRM_BUTTON = "finance_intrusion_history_clear_confirm_button"
    const val HISTORY_CLEAR_CANCEL_BUTTON = "finance_intrusion_history_clear_cancel_button"
}

private val financeIntrusionTestTags =
    PinIntrusionAuditTestTags(
        alertBanner = FinanceIntrusionTestTags.ALERT_BANNER,
        alertDismissButton = FinanceIntrusionTestTags.ALERT_DISMISS_BUTTON,
        historyCard = FinanceIntrusionTestTags.HISTORY_CARD,
        historyItemPrefix = FinanceIntrusionTestTags.HISTORY_ITEM_PREFIX,
        historyClearButton = FinanceIntrusionTestTags.HISTORY_CLEAR_BUTTON,
        historyClearDialog = FinanceIntrusionTestTags.HISTORY_CLEAR_DIALOG,
        historyClearConfirmButton = FinanceIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON,
        historyClearCancelButton = FinanceIntrusionTestTags.HISTORY_CLEAR_CANCEL_BUTTON,
    )

@Composable
internal fun FinanceIntrusionAlertBannerSection(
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
        testTags = financeIntrusionTestTags,
    )
}

@Composable
internal fun FinanceIntrusionHistoryCardSection(
    isAuthenticated: Boolean,
    entries: List<PinIntrusionAuditEntry>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    PinIntrusionHistoryCardSection(
        isAuthenticated = isAuthenticated,
        entries = entries.map { PinIntrusionAuditDisplayItem(it.timestampMillis, financeSurfaceLabelFor(it.surface)) },
        onClearHistory = onClearHistory,
        formatTimestamp = formatTimestamp,
        modifier = modifier,
        testTags = financeIntrusionTestTags,
    )
}

@Composable
private fun financeSurfaceLabelFor(surface: PinIntrusionSurface): String =
    when (surface) {
        PinIntrusionSurface.VAULT -> stringResource(DesignSystemR.string.pin_intrusion_surface_vault)
        PinIntrusionSurface.APP_LOCK -> stringResource(DesignSystemR.string.pin_intrusion_surface_app_lock)
        PinIntrusionSurface.ACTION_ONLY -> stringResource(DesignSystemR.string.pin_intrusion_surface_action_only)
        PinIntrusionSurface.FINANCE -> stringResource(DesignSystemR.string.pin_intrusion_surface_finance)
    }

inline fun FinanceAuthSessionManager.runIfFinanceLockUnlocked(action: FinanceAuthSessionManager.() -> Unit) {
    onUserInteraction()
    if (isFinanceLockEnabled.value && isFinanceUnlocked.value) {
        action()
    }
}
