package com.mysmsapp.privatesms.core.designsystem

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow

@StringRes
fun InboxFilterTab.labelRes(): Int =
    when (this) {
        InboxFilterTab.ALL_MESSAGES -> R.string.inbox_filter_tab_all_messages
        InboxFilterTab.PERSONAL -> R.string.inbox_filter_tab_personal
        InboxFilterTab.TRANSACTIONS -> R.string.inbox_filter_tab_transactions
        InboxFilterTab.PROMOTIONS -> R.string.inbox_filter_tab_promotions
        InboxFilterTab.STARRED -> R.string.inbox_filter_tab_starred
        InboxFilterTab.ARCHIVED -> R.string.inbox_filter_tab_archived
    }

@Composable
fun InboxFilterTab.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun InboxSwipeAction.labelRes(): Int =
    when (this) {
        InboxSwipeAction.OFF -> R.string.inbox_swipe_action_off
        InboxSwipeAction.PIN -> R.string.inbox_swipe_action_pin
        InboxSwipeAction.MARK_READ_UNREAD -> R.string.inbox_swipe_action_mark_read_unread
        InboxSwipeAction.ARCHIVE -> R.string.inbox_swipe_action_archive
        InboxSwipeAction.MOVE_TO -> R.string.inbox_swipe_action_move_to
        InboxSwipeAction.STAR -> R.string.inbox_swipe_action_star
        InboxSwipeAction.MUTE -> R.string.inbox_swipe_action_mute
        InboxSwipeAction.SNOOZE -> R.string.inbox_swipe_action_snooze
        InboxSwipeAction.MOVE_TO_TRASH -> R.string.inbox_swipe_action_move_to_trash
    }

@Composable
fun InboxSwipeAction.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun OtpRetentionWindow.labelRes(): Int =
    when (this) {
        OtpRetentionWindow.OFF -> R.string.retention_window_off
        OtpRetentionWindow.DAYS_1 -> R.string.retention_window_1_day
        OtpRetentionWindow.DAYS_3 -> R.string.retention_window_3_days
        OtpRetentionWindow.DAYS_7 -> R.string.retention_window_7_days
        OtpRetentionWindow.DAYS_30 -> R.string.retention_window_30_days
    }

@Composable
fun OtpRetentionWindow.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun FolderRetentionWindow.labelRes(): Int =
    when (this) {
        FolderRetentionWindow.OFF -> R.string.retention_window_off
        FolderRetentionWindow.DAYS_7 -> R.string.retention_window_7_days
        FolderRetentionWindow.DAYS_30 -> R.string.retention_window_30_days
        FolderRetentionWindow.DAYS_365 -> R.string.retention_window_1_year
    }

@Composable
fun FolderRetentionWindow.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun MessageProtocol.labelRes(): Int =
    when (this) {
        MessageProtocol.SMS -> R.string.message_protocol_sms
        MessageProtocol.MMS -> R.string.message_protocol_mms
    }

@Composable
fun MessageProtocol.localizedLabel(): String = stringResource(labelRes())
