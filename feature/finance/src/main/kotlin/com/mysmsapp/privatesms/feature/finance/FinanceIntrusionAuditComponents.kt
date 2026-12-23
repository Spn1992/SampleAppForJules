package com.mysmsapp.privatesms.feature.finance

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAlertBannerSection
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditDisplayItem
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditTestTags
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionHistoryCard
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

object FinanceIntrusionTestTags {
    const val ALERT_BANNER = "finance_intrusion_alert_banner"
    const val ALERT_DISMISS_BUTTON = "finance_intrusion_alert_dismiss"
    const val ALERT_REVIEW_LOG_BUTTON = "finance_intrusion_alert_review_log"
    const val LOG_TRIGGER_BUTTON = "finance_intrusion_log_trigger"
    const val HISTORY_CARD = "finance_intrusion_history_card"
    const val HISTORY_SHEET = "finance_intrusion_history_sheet"
    const val HISTORY_SHEET_CLOSE_BUTTON = "finance_intrusion_history_sheet_close"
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
        alertReviewLogButton = FinanceIntrusionTestTags.ALERT_REVIEW_LOG_BUTTON,
        historyCard = FinanceIntrusionTestTags.HISTORY_CARD,
        historySheet = FinanceIntrusionTestTags.HISTORY_SHEET,
        historySheetCloseButton = FinanceIntrusionTestTags.HISTORY_SHEET_CLOSE_BUTTON,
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
    onReviewLog: (() -> Unit)? = null,
) {
    PinIntrusionAlertBannerSection(
        isAuthenticated = isAuthenticated,
        unacknowledgedCount = unacknowledgedCount,
        onDismiss = onDismiss,
        modifier = modifier,
        onReviewLog = onReviewLog,
        testTags = financeIntrusionTestTags,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FinanceIntrusionHistorySheet(
    entries: List<PinIntrusionAuditEntry>,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    val displayItems =
        entries.map { PinIntrusionAuditDisplayItem(it.timestampMillis, financeSurfaceLabelFor(it.surface)) }
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        testTag = FinanceIntrusionTestTags.HISTORY_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = true,
        modifier = modifier,
    ) {
        PinIntrusionHistoryCard(
            entries = displayItems,
            onClearHistory = onClearHistory,
            formatTimestamp = formatTimestamp,
            testTags = financeIntrusionTestTags,
            showCardChrome = false,
            onClose = onDismiss,
        )
    }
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
