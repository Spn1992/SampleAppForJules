package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Unsubscribe
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun ConversationPromoUnsubscribeActionRow(
    isPromoOptedOut: Boolean,
    testTag: String,
    onRequestPromoUnsubscribe: () -> Unit,
    onRequestReenableConfirmation: () -> Unit,
) {
    ConversationOptionsActionRow(
        label =
            if (isPromoOptedOut) {
                stringResource(R.string.inbox_menu_reenable_promotions)
            } else {
                stringResource(R.string.inbox_menu_unsubscribe_promotions)
            },
        trailingLabel =
            if (isPromoOptedOut) {
                stringResource(R.string.inbox_promo_opted_out_badge)
            } else {
                null
            },
        contentDescriptionOverride =
            if (isPromoOptedOut) {
                stringResource(R.string.inbox_menu_reenable_promotions_opted_out_cd)
            } else {
                null
            },
        icon =
            if (isPromoOptedOut) {
                Icons.Outlined.NotificationsActive
            } else {
                Icons.Outlined.Unsubscribe
            },
        testTag = testTag,
        onClick = {
            if (isPromoOptedOut) {
                onRequestReenableConfirmation()
            } else {
                onRequestPromoUnsubscribe()
            }
        },
    )
}
