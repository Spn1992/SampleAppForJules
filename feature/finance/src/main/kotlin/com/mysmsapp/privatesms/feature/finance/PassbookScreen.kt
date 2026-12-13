package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.TabularDisplayStyle
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket

@Composable
fun PassbookScreen(
    state: PassbookUiState,
    onToggleHideBalances: () -> Unit,
    onHeaderLockClick: () -> Unit,
    onUnlockWithBiometrics: () -> Unit,
    onUnlockWithPin: () -> Unit,
    onSelectTransaction: (String?) -> Unit,
    onApplyOverride: (String, FinancialTransactionState, String?) -> Unit,
    onOpenSourceSms: (String) -> Unit,
    authFeedbackMessage: String? = null,
    modifier: Modifier = Modifier,
) {
    val summary = state.summary
    val hideBalances = state.hideBalances

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
    ) {
        if (state.isFinanceLocked) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
            ) {
                PassbookHeader(
                    hideBalances = hideBalances,
                    isLocked = true,
                    isLockEnabled = state.isFinanceLockEnabled,
                    onToggleHideBalances = onToggleHideBalances,
                    onHeaderLockClick = onHeaderLockClick,
                )

                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .padding(horizontal = 16.dp, vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LockedPassbookCard(
                        authFeedbackMessage = authFeedbackMessage,
                        onUnlockWithBiometrics = onUnlockWithBiometrics,
                        onUnlockWithPin = onUnlockWithPin,
                    )
                }
            }
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
            ) {
                PassbookHeader(
                    hideBalances = hideBalances,
                    isLocked = false,
                    isLockEnabled = state.isFinanceLockEnabled,
                    onToggleHideBalances = onToggleHideBalances,
                    onHeaderLockClick = onHeaderLockClick,
                )

                if (!authFeedbackMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("passbook_auth_feedback"),
                    ) {
                        Text(
                            text = authFeedbackMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NetSpendHeroCard(
                        monthLabel = summary.monthLabel,
                        netSpendPaise = summary.netSpendPaise,
                        excludedTransfersPaise = summary.excludedInternalTransferPaise,
                        excludedMandateCapsPaise = summary.excludedMandateCapPaise,
                        buckets = summary.spendChartBuckets,
                        hideBalances = hideBalances,
                    )

                    AccountAndCardGrid(
                        accounts = summary.accounts,
                        hideBalances = hideBalances,
                    )

                    UpcomingAutoPayBanner(
                        openMandates = summary.openUpcomingMandates,
                        expiredMandates = summary.expiredMandates,
                        hideBalances = hideBalances,
                        onRowClick = { onSelectTransaction(it.id) },
                    )

                    SettledActivitySection(
                        transactions = summary.settledActivity,
                        mandateCaps = summary.mandateRegistrations,
                        hideBalances = hideBalances,
                        onRowClick = { onSelectTransaction(it.id) },
                    )
                }
            }
        }

        val selectedTxn = state.selectedTransaction
        if (selectedTxn != null && !state.isFinanceLocked) {
            TransactionDetailOverlay(
                transaction = selectedTxn,
                sourceSms = state.selectedSourceSms,
                onDismiss = { onSelectTransaction(null) },
                onSaveOverride = { newState, newMerchant ->
                    onApplyOverride(selectedTxn.id, newState, newMerchant)
                    onSelectTransaction(null)
                },
                onOpenSourceSms = { smsId ->
                    onOpenSourceSms(smsId)
                },
            )
        }
    }
}

@Composable
private fun PassbookHeader(
    hideBalances: Boolean,
    isLocked: Boolean,
    isLockEnabled: Boolean,
    onToggleHideBalances: () -> Unit,
    onHeaderLockClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "Passbook",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Offline · As per SMS alerts",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val lockContentDescription =
                when {
                    isLocked -> "Passbook locked. Authenticate to unlock."
                    isLockEnabled -> "Finance lock enabled. Authenticate to disable."
                    else -> "Enable Finance Passbook lock"
                }
            IconButton(
                onClick = onHeaderLockClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("toggle_finance_lock"),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                if (isLocked || isLockEnabled) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                                } else {
                                    Color.Transparent
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isLocked) Icons.Filled.Lock else Icons.Outlined.LockOpen,
                        contentDescription = lockContentDescription,
                        tint =
                            if (isLocked || isLockEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            IconButton(
                onClick = onToggleHideBalances,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("toggle_hide_balances"),
            ) {
                Icon(
                    imageVector = if (hideBalances) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                    contentDescription = if (hideBalances) "Show balances" else "Hide balances",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun LockedPassbookCard(
    authFeedbackMessage: String?,
    onUnlockWithBiometrics: () -> Unit,
    onUnlockWithPin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("locked_passbook_card"),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Passbook Locked",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Text(
                text = "Balances and transactions stay encrypted on-device with SQLCipher. Authenticate to view your passbook.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (!authFeedbackMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("passbook_auth_feedback"),
                ) {
                    Text(
                        text = authFeedbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onUnlockWithBiometrics,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("passbook_unlock_biometrics_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Unlock with Biometrics",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onUnlockWithPin,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("passbook_unlock_pin_btn"),
                ) {
                    Text(
                        text = "Use Vault PIN",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Auto-locks when you leave the app · Screenshots blocked",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun NetSpendHeroCard(
    monthLabel: String,
    netSpendPaise: Long,
    excludedTransfersPaise: Long,
    excludedMandateCapsPaise: Long,
    buckets: List<SpendBreakdownBucket>,
    hideBalances: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("net_spend_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Net Spend · $monthLabel",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = InrCurrencyFormatter.formatMaskedOrValue(netSpendPaise, hideBalances),
                style = TabularDisplayStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("net_spend_value"),
            )
            Text(
                text =
                    "Excludes ${InrCurrencyFormatter.formatMaskedOrValue(excludedTransfersPaise, hideBalances)} " +
                        "internal transfers & " +
                        "${InrCurrencyFormatter.formatMaskedOrValue(excludedMandateCapsPaise, hideBalances)} mandate caps",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (netSpendPaise > 0L && !hideBalances) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .testTag("spend_breakdown_bar"),
                ) {
                    buckets.forEach { bucket ->
                        if (bucket.shareFraction > 0.005f) {
                            val segmentColor =
                                when (bucket.key) {
                                    "autopay_settled" -> MaterialTheme.colorScheme.primary
                                    "rupay_credit_upi" -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.tertiary
                                }
                            Box(
                                modifier =
                                    Modifier
                                        .weight(bucket.shareFraction)
                                        .fillMaxHeight()
                                        .background(segmentColor),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    buckets.forEach { bucket ->
                        val dotColor =
                            when (bucket.key) {
                                "autopay_settled" -> MaterialTheme.colorScheme.primary
                                "rupay_credit_upi" -> MaterialTheme.colorScheme.secondary
                                else -> MaterialTheme.colorScheme.tertiary
                            }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                            )
                            Text(
                                text =
                                    "${bucket.label.substringBefore(" ")} " +
                                        InrCurrencyFormatter.formatRupeesFromPaise(bucket.amountPaise),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountAndCardGrid(
    accounts: List<FinancialAccountRef>,
    hideBalances: Boolean,
) {
    val bankAccount = accounts.firstOrNull { it.accountKind == AccountKind.BANK_ACCOUNT }
    val ruPayCard = accounts.firstOrNull { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
    val walletAccount = accounts.firstOrNull { it.accountKind == AccountKind.WALLET }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (bankAccount != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("bank_account_tile"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = bankAccount.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Avl Bal",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text =
                                    InrCurrencyFormatter.formatMaskedOrValue(
                                        bankAccount.reportedBalancePaise ?: 0L,
                                        hideBalances,
                                    ),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = SmsDateFormatter.formatAsPerLastSms(bankAccount.lastSmsTimestampMillis),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (ruPayCard != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("rupay_card_tile"),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = ruPayCard.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            StateBadgePill(
                                text = "Card Liability",
                                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                                textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text =
                                    buildAnnotatedString {
                                        append("UPI Spend ")
                                        withStyle(
                                            SpanStyle(
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            ),
                                        ) {
                                            append(
                                                InrCurrencyFormatter.formatMaskedOrValue(
                                                    ruPayCard.cycleUpiSpendPaise,
                                                    hideBalances,
                                                ),
                                            )
                                        }
                                    },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text =
                                    "Avl Limit " +
                                        InrCurrencyFormatter.formatMaskedOrValue(
                                            ruPayCard.availableCreditLimitPaise ?: 0L,
                                            hideBalances,
                                        ) +
                                        " · " +
                                        SmsDateFormatter.formatAsPerLastSms(
                                            ruPayCard.lastSmsTimestampMillis,
                                            compactPrefix = true,
                                        ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (walletAccount != null && walletAccount.reportedBalancePaise != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text =
                            "${walletAccount.displayName} · " +
                                SmsDateFormatter.formatAsPerLastSms(walletAccount.lastSmsTimestampMillis),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text =
                            "Bal " +
                                InrCurrencyFormatter.formatMaskedOrValue(
                                    walletAccount.reportedBalancePaise ?: 0L,
                                    hideBalances,
                                ),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun UpcomingAutoPayBanner(
    openMandates: List<FinancialTransaction>,
    expiredMandates: List<FinancialTransaction>,
    hideBalances: Boolean,
    onRowClick: (FinancialTransaction) -> Unit,
) {
    val displayedNotices = if (openMandates.isNotEmpty()) openMandates else expiredMandates
    if (displayedNotices.isEmpty()) return

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("upcoming_autopay_banner"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.NotificationsActive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Upcoming AutoPay · 24h RBI Notice",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }

            displayedNotices.forEach { notice ->
                val scheduledText =
                    notice.scheduledDebitEpochMillis
                        ?.let { SmsDateFormatter.formatDayMonth(it) }
                        ?: SmsDateFormatter.formatDayMonth(notice.occurredAtEpochMillis)
                val shortBank = notice.institution.substringBefore(" Bank")
                val umnLabel = notice.umnOrMandateRef?.substringBefore("@") ?: "e-Mandate"
                val statusDetail =
                    if (notice.mandateStatus == MandateLifecycleStatus.OPEN) {
                        "Will be debited $scheduledText · Mandate $umnLabel · Not in spend"
                    } else {
                        "Scheduled $scheduledText · Mandate $umnLabel · Opted-out (48h expired) · Not in spend"
                    }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onRowClick(notice) }
                            .testTag("mandate_row_${notice.sourceSmsId}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "${notice.merchantDisplayName} · $shortBank ··${notice.last4}",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = statusDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = InrCurrencyFormatter.formatMaskedOrValue(notice.amountPaise, hideBalances),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettledActivitySection(
    transactions: List<FinancialTransaction>,
    mandateCaps: List<FinancialTransaction>,
    hideBalances: Boolean,
    onRowClick: (FinancialTransaction) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Settled Activity",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                val combined = transactions + mandateCaps
                combined.forEachIndexed { index, txn ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            thickness = 1.dp,
                        )
                    }
                    ActivityTransactionRow(
                        txn = txn,
                        hideBalances = hideBalances,
                        onClick = { onRowClick(txn) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityTransactionRow(
    txn: FinancialTransaction,
    hideBalances: Boolean,
    onClick: () -> Unit,
) {
    val shortInst =
        txn.institution
            .replace(" Bank", "")
            .replace(" Credit Card", "")
            .replace(" Card", "")

    val subtitle =
        when (txn.state) {
            FinancialTransactionState.INTERNAL_TRANSFER -> {
                if (txn.counterpartyLast4 != null) {
                    "$shortInst ··${txn.last4} to ··${txn.counterpartyLast4}"
                } else {
                    "$shortInst ··${txn.last4} · Excluded from spend"
                }
            }
            FinancialTransactionState.MANDATE_REGISTRATION -> {
                val formattedCap =
                    InrCurrencyFormatter.formatMaskedOrValue(
                        txn.maxMandateCapPaise ?: txn.amountPaise,
                        hideBalances,
                    )
                "$shortInst ··${txn.last4} · Cap up to $formattedCap · ₹0 spend"
            }
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> {
                "$shortInst ··${txn.last4}"
            }
            else -> {
                if (txn.rrn != null && !txn.isAutoPayMatched) {
                    "$shortInst ··${txn.last4} · UPI Ref ${txn.rrn}"
                } else {
                    "$shortInst ··${txn.last4}"
                }
            }
        }

    val isExpense = txn.countsTowardMonthlySpend
    val amountColor = if (isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("txn_row_${txn.sourceSmsId}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = txn.merchantDisplayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                when {
                    txn.state == FinancialTransactionState.INTERNAL_TRANSFER -> {
                        StateBadgePill(
                            text = "Internal Transfer",
                            backgroundColor = MaterialTheme.colorScheme.surfaceContainer,
                            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> {
                        StateBadgePill(
                            text = "RuPay Credit UPI",
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    txn.isAutoPayMatched -> {
                        StateBadgePill(
                            text = "AutoPay Matched",
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    txn.state == FinancialTransactionState.MANDATE_REGISTRATION -> {
                        StateBadgePill(
                            text = "Mandate Cap",
                            backgroundColor = MaterialTheme.colorScheme.surfaceContainer,
                            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (txn.userOverridden) {
                    StateBadgePill(
                        text = "Edited",
                        backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                        textColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Text(
            text =
                if (txn.state == FinancialTransactionState.MANDATE_REGISTRATION) {
                    "Cap ${InrCurrencyFormatter.formatMaskedOrValue(txn.amountPaise, hideBalances)}"
                } else {
                    InrCurrencyFormatter.formatMaskedOrValue(
                        paise = txn.amountPaise,
                        hideBalances = hideBalances,
                        showNegativeSign = isExpense,
                    )
                },
            style = MaterialTheme.typography.titleMedium,
            color = amountColor,
        )
    }
}

@Composable
fun StateBadgePill(
    text: String,
    backgroundColor: Color,
    textColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = backgroundColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransactionDetailOverlay(
    transaction: FinancialTransaction,
    sourceSms: PassbookSmsRecord?,
    onDismiss: () -> Unit,
    onSaveOverride: (FinancialTransactionState, String?) -> Unit,
    onOpenSourceSms: (String) -> Unit,
) {
    var selectedState by remember(transaction.id) { mutableStateOf(transaction.state) }
    var merchantInput by remember(transaction.id) { mutableStateOf(transaction.merchantDisplayName) }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(onClick = onDismiss)
                .imePadding()
                .padding(16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false) {}
                    .testTag("transaction_detail_sheet"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "Transaction & Ledger State",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text =
                                "${transaction.institution} ··${transaction.last4} · " +
                                    InrCurrencyFormatter.formatRupeesFromPaise(transaction.amountPaise),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Close detail sheet",
                        )
                    }
                }

                // Source SMS preview & link
                if (sourceSms != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Source SMS (${sourceSms.smsId} · ${sourceSms.senderAddress})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = AccountMaskValidator.redactAccountRuns(sourceSms.body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = { onOpenSourceSms(sourceSms.smsId) },
                                modifier = Modifier.testTag("open_source_sms_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Sms,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open in All Messages")
                            }
                        }
                    }
                }

                // Merchant link override
                OutlinedTextField(
                    value = merchantInput,
                    onValueChange = { merchantInput = it },
                    label = { Text("Merchant / Payee Link") },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("merchant_override_input"),
                )

                Text(
                    text = "Reclassify Ledger State (updates Net Spend & Chart)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FinancialTransactionState.entries.forEach { option ->
                        val isSelected = option == selectedState
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
                            modifier =
                                Modifier
                                    .clickable { selectedState = option }
                                    .testTag("state_chip_${option.name}"),
                        ) {
                            Text(
                                text = option.displayLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                Button(
                    onClick = { onSaveOverride(selectedState, merchantInput) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("save_override_button"),
                ) {
                    Text("Save Local Override")
                }
            }
        }
    }
}
