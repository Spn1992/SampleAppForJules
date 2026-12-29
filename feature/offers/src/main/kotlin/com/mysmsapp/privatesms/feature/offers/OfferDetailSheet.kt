package com.mysmsapp.privatesms.feature.offers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Unsubscribe
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
internal fun OfferDetailSheet(
    offer: OfferCardItem,
    onDismissSheet: () -> Unit,
    onCopyCode: (String) -> Unit,
    onOpenSourceSms: () -> Unit,
    onToggleUsed: () -> Unit,
    onDismissOffer: () -> Unit,
    onToggleBookmark: () -> Unit = {},
    onShareOffer: () -> Unit = {},
    canScheduleReminder: Boolean = false,
    isSchedulingReminder: Boolean = false,
    reminderSuccessMessage: String? = null,
    reminderErrorMessage: String? = null,
    showReminderPermissionBlocked: Boolean = false,
    onOpenNotificationSettings: () -> Unit = {},
    onRemindBeforeExpiry: () -> Unit = {},
    dealLinkErrorMessage: String? = null,
    onRequestOpenDealUrl: (String) -> Unit = {},
    optOutRecord: PromoOptOutRecord? = null,
    unsubscribeErrorMessage: String? = null,
    isUnsubscribing: Boolean = false,
    onRequestUnsubscribe: () -> Unit = {},
    onUndoUnsubscribe: () -> Unit = {},
    onRetryUnsubscribe: () -> Unit = {},
    onMuteLocallyInstead: () -> Unit = {},
    showMuteLocallyFallback: Boolean = true,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismissSheet,
        testTag = OffersTestTags.DETAIL_SHEET,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    SectionHeader(
                        title = offer.merchantDisplayName,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${offer.senderAddress} · ${resolveOfferExpiryLabel(offer)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onToggleBookmark,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(OffersTestTags.SHEET_BOOKMARK_BUTTON),
                ) {
                    Icon(
                        imageVector =
                            if (offer.isBookmarked) {
                                Icons.Filled.Bookmark
                            } else {
                                Icons.Outlined.BookmarkBorder
                            },
                        contentDescription =
                            if (offer.isBookmarked) {
                                stringResource(R.string.offers_bookmark_remove_cd, offer.merchantDisplayName)
                            } else {
                                stringResource(R.string.offers_bookmark_save_cd, offer.merchantDisplayName)
                            },
                        tint =
                            if (offer.isBookmarked) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
                IconButton(
                    onClick = onDismissSheet,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.offers_detail_close_cd),
                    )
                }
            }

            Text(
                text = offer.discountSummary,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )

            val code = offer.couponCode
            if (code != null) {
                DashedCouponCodePill(
                    code = code,
                    merchantName = offer.merchantDisplayName,
                    onClick = { onCopyCode(code) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SectionHeader(
                        title = stringResource(R.string.offers_detail_original_sms),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val annotatedPreview =
                        buildOfferSmsPreviewAnnotatedString(
                            body = offer.sourceBodyPreview,
                            linkColor = MaterialTheme.colorScheme.primary,
                            onUrlClick = onRequestOpenDealUrl,
                        )
                    Text(
                        text = annotatedPreview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag(OffersTestTags.SHEET_ORIGINAL_SMS_BODY),
                    )
                }
            }

            val dealUrl = offer.dealUrl
            if (dealUrl != null) {
                val openDealLabel =
                    if (!offer.couponCode.isNullOrBlank()) {
                        stringResource(R.string.offers_detail_copy_and_open_deal)
                    } else {
                        stringResource(R.string.offers_detail_open_deal_link)
                    }
                val openDealCd =
                    stringResource(
                        R.string.offers_detail_open_deal_cd,
                        openDealLabel,
                        offer.merchantDisplayName,
                    )
                Button(
                    onClick = { onRequestOpenDealUrl(dealUrl) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = openDealCd
                            }.testTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = openDealLabel)
                }
            }

            if (!dealLinkErrorMessage.isNullOrBlank()) {
                AccessibleStatusBanner(
                    message = dealLinkErrorMessage,
                    severity = AccessibleStatusBannerSeverity.Error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.SHEET_DEAL_LINK_ERROR),
                )
            }

            ViewSourceSmsActionButton(
                isPrimary = dealUrl == null,
                onClick = onOpenSourceSms,
            )

            if (canScheduleReminder) {
                RemindBeforeExpiryButton(
                    merchantDisplayName = offer.merchantDisplayName,
                    isSchedulingReminder = isSchedulingReminder,
                    onClick = onRemindBeforeExpiry,
                )
            }

            if (showReminderPermissionBlocked) {
                NotificationPermissionBlockedBanner(
                    message = stringResource(R.string.offers_reminder_permission_blocked),
                    onOpenSettings = onOpenNotificationSettings,
                    bannerTestTag = OffersTestTags.SHEET_REMINDER_PERMISSION_BANNER,
                    settingsButtonTestTag = OffersTestTags.SHEET_REMINDER_OPEN_SETTINGS_BUTTON,
                )
            }

            if (!reminderSuccessMessage.isNullOrBlank()) {
                AccessibleStatusBanner(
                    message = reminderSuccessMessage,
                    severity = AccessibleStatusBannerSeverity.Info,
                    leadingIcon = Icons.Outlined.CheckCircle,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.SHEET_REMINDER_SUCCESS),
                )
            }

            if (!reminderErrorMessage.isNullOrBlank()) {
                AccessibleStatusBanner(
                    message = reminderErrorMessage,
                    severity = AccessibleStatusBannerSeverity.Error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.SHEET_REMINDER_ERROR),
                )
            }

            if (offer.isUsed && offer.isExpired) {
                AccessibleStatusBanner(
                    message = stringResource(R.string.offers_detail_expired_cannot_restore),
                    severity = AccessibleStatusBannerSeverity.Info,
                    leadingIcon = Icons.Outlined.Schedule,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.SHEET_EXPIRED_NOTICE),
                )
            }

            if (optOutRecord != null) {
                val optOutMessage =
                    when (optOutRecord.mode) {
                        PromoOptOutMode.STOP_SMS_SENT ->
                            stringResource(R.string.offers_detail_opted_out_stop_sent, offer.senderAddress)
                        PromoOptOutMode.LOCAL_PROMO_MUTE ->
                            stringResource(R.string.offers_detail_opted_out_local_mute, offer.senderAddress)
                    }
                AccessibleStatusBanner(
                    message = optOutMessage,
                    severity = AccessibleStatusBannerSeverity.Info,
                    leadingIcon = Icons.Outlined.NotificationsOff,
                    leadingIconContentDescription = null,
                    actionsContent = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.testTag(OffersTestTags.SHEET_OPTED_OUT_BADGE),
                            ) {
                                Text(
                                    text = stringResource(R.string.offers_detail_opted_out_badge),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                            TextButton(
                                onClick = onUndoUnsubscribe,
                                enabled = !isUnsubscribing,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(OffersTestTags.SHEET_OPT_OUT_UNDO_BUTTON),
                            ) {
                                Text(
                                    text = stringResource(R.string.offers_detail_opt_out_undo),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.SHEET_OPTED_OUT_BANNER),
                )
            }

            if (!unsubscribeErrorMessage.isNullOrBlank()) {
                AccessibleStatusBanner(
                    message = unsubscribeErrorMessage,
                    severity = AccessibleStatusBannerSeverity.Error,
                    actionsContent = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = onRetryUnsubscribe,
                                enabled = !isUnsubscribing,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(OffersTestTags.SHEET_UNSUBSCRIBE_RETRY_BUTTON),
                            ) {
                                Text(
                                    text = stringResource(R.string.offers_error_retry),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            if (showMuteLocallyFallback) {
                                TextButton(
                                    onClick = onMuteLocallyInstead,
                                    enabled = !isUnsubscribing,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(OffersTestTags.SHEET_UNSUBSCRIBE_MUTE_LOCALLY_BUTTON),
                                ) {
                                    Text(
                                        text = stringResource(R.string.offers_unsubscribe_mute_locally_instead),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.SHEET_UNSUBSCRIBE_ERROR),
                )
            }

            OfferDetailSecondaryActionsRow(
                offer = offer,
                isSenderOptedOut = optOutRecord != null,
                isUnsubscribing = isUnsubscribing,
                onShareOffer = onShareOffer,
                onToggleUsed = onToggleUsed,
                onDismissOffer = onDismissOffer,
                onRequestUnsubscribe = onRequestUnsubscribe,
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun RemindBeforeExpiryButton(
    merchantDisplayName: String,
    isSchedulingReminder: Boolean,
    onClick: () -> Unit,
) {
    val remindCd = stringResource(R.string.offers_remind_before_expiry_cd, merchantDisplayName)
    val schedulingLabel = stringResource(R.string.offers_detail_scheduling_reminder)
    OutlinedButton(
        onClick = onClick,
        enabled = !isSchedulingReminder,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics {
                    contentDescription = if (isSchedulingReminder) schedulingLabel else remindCd
                }.testTag(OffersTestTags.SHEET_REMIND_BUTTON),
    ) {
        if (isSchedulingReminder) {
            AccessibleProgressIndicator(
                contentDescription = schedulingLabel,
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .size(18.dp)
                        .clearAndSetSemantics {
                            testTag = OffersTestTags.SHEET_REMIND_PROGRESS
                        },
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.NotificationsActive,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text =
                if (isSchedulingReminder) {
                    schedulingLabel
                } else {
                    stringResource(R.string.offers_detail_remind_before_expiry)
                },
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun OfferDetailSecondaryActionsRow(
    offer: OfferCardItem,
    isSenderOptedOut: Boolean,
    isUnsubscribing: Boolean,
    onShareOffer: () -> Unit,
    onToggleUsed: () -> Unit,
    onDismissOffer: () -> Unit,
    onRequestUnsubscribe: () -> Unit,
) {
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val shareCd = stringResource(R.string.offers_share_cd, offer.merchantDisplayName)
    val unsubscribeCd = stringResource(R.string.offers_detail_unsubscribe_cd, offer.senderAddress)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onShareOffer,
            border = BorderStroke(1.dp, controlBorder),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = shareCd
                    }.testTag(OffersTestTags.SHEET_SHARE_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.Share,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.offers_detail_share))
        }
        if (offer.senderAddress.isNotBlank() && !isSenderOptedOut) {
            OutlinedButton(
                onClick = onRequestUnsubscribe,
                enabled = !isUnsubscribing,
                border = BorderStroke(1.dp, controlBorder),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = unsubscribeCd
                        }.testTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Unsubscribe,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = stringResource(R.string.offers_detail_unsubscribe))
            }
        }
        if (!offer.isUsed || offer.canRestoreToActive) {
            OutlinedButton(
                onClick = onToggleUsed,
                border = BorderStroke(1.dp, controlBorder),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offer_sheet_mark_used"),
            ) {
                Text(
                    text =
                        if (offer.isUsed) {
                            stringResource(R.string.offers_detail_mark_active)
                        } else {
                            stringResource(R.string.offers_detail_mark_used)
                        },
                )
            }
        }
        OutlinedButton(
            onClick = onDismissOffer,
            border = BorderStroke(1.dp, controlBorder),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("offer_sheet_dismiss"),
        ) {
            Text(text = stringResource(R.string.offers_detail_dismiss))
        }
    }
}

@Composable
private fun ViewSourceSmsActionButton(
    isPrimary: Boolean,
    onClick: () -> Unit,
) {
    val buttonModifier =
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("offer_sheet_view_source_sms")
    val buttonContent: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.Outlined.Sms,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = stringResource(R.string.offers_detail_view_source_sms))
    }
    if (isPrimary) {
        Button(
            onClick = onClick,
            modifier = buttonModifier,
        ) {
            buttonContent()
        }
    } else {
        PrivateSmsTonalButton(
            onClick = onClick,
            modifier = buttonModifier,
        ) {
            buttonContent()
        }
    }
}

@Composable
internal fun OffersEmptyState(
    selectedFilter: OfferFilterTab,
    hasSearchQuery: Boolean,
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
    hasActiveFilters: Boolean = hasSearchQuery,
    onClearFilters: () -> Unit = onClearSearch,
) {
    val (title, body) =
        when {
            hasSearchQuery ->
                stringResource(R.string.offers_empty_search_title) to
                    stringResource(R.string.offers_empty_search_body)
            hasActiveFilters ->
                stringResource(R.string.offers_empty_filters_title) to
                    stringResource(R.string.offers_empty_filters_body)
            selectedFilter == OfferFilterTab.EXPIRING_SOON ->
                stringResource(R.string.offers_empty_expiring_title) to
                    stringResource(R.string.offers_empty_expiring_body)
            selectedFilter == OfferFilterTab.SAVED ->
                stringResource(R.string.offers_empty_saved_title) to
                    stringResource(R.string.offers_empty_saved_body)
            selectedFilter == OfferFilterTab.USED ->
                stringResource(R.string.offers_empty_used_title) to
                    stringResource(R.string.offers_empty_used_body)
            else ->
                stringResource(R.string.offers_empty_active_title) to
                    stringResource(R.string.offers_empty_active_body)
        }

    Column(
        modifier =
            modifier
                .verticalScroll(rememberScrollState())
                .testTag(OffersTestTags.EMPTY_STATE),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            modifier =
                Modifier
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .testTag("${OffersTestTags.EMPTY_STATE}_status"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(64.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.LocalOffer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            SectionHeader(
                title = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (hasActiveFilters) {
            Spacer(modifier = Modifier.height(14.dp))
            OutlinedButton(
                onClick = onClearFilters,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text =
                        if (hasSearchQuery) {
                            stringResource(R.string.offers_empty_clear_search)
                        } else {
                            stringResource(R.string.offers_empty_clear_filters)
                        },
                )
            }
        }
    }
}

@Composable
internal fun OffersLoadErrorState(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AccessibleStatePlaceholder(
        kind = AccessibleStatePlaceholderKind.Error,
        title = stringResource(R.string.offers_error_load_title),
        message = stringResource(R.string.offers_error_load_recovery_body),
        icon = Icons.Outlined.ErrorOutline,
        actionLabel = stringResource(R.string.offers_error_try_again),
        onActionClick = onRetry,
        actionTestTag = OffersTestTags.LOAD_ERROR_RETRY_BUTTON,
        titleIsHeading = true,
        modifier = modifier.testTag(OffersTestTags.LOAD_ERROR_STATE),
    )
}

private fun buildOfferSmsPreviewAnnotatedString(
    body: String,
    linkColor: Color,
    onUrlClick: (String) -> Unit,
): AnnotatedString =
    buildAnnotatedString {
        append(body)
        val spans = OfferDealLinkHelper.detectDealUrlSpans(body)
        if (spans.isEmpty()) return@buildAnnotatedString
        val linkStyles =
            TextLinkStyles(
                style =
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Medium,
                    ),
            )
        for (span in spans) {
            addLink(
                clickable =
                    LinkAnnotation.Clickable(
                        tag = span.safeUrl,
                        styles = linkStyles,
                        linkInteractionListener = { onUrlClick(span.safeUrl) },
                    ),
                start = span.start,
                end = span.end,
            )
        }
    }
