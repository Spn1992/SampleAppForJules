package com.mysmsapp.privatesms.feature.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mysmsapp.privatesms.core.designsystem.labelRes
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSwipeAction

@StringRes
fun SwipeActionUiOption.labelRes(): Int =
    when (this) {
        SwipeActionUiOption.OFF -> R.string.settings_swipe_action_off
        SwipeActionUiOption.PIN -> R.string.settings_swipe_action_pin
        SwipeActionUiOption.MARK_READ_UNREAD -> InboxSwipeAction.MARK_READ_UNREAD.labelRes()
        SwipeActionUiOption.ARCHIVE -> InboxSwipeAction.ARCHIVE.labelRes()
        SwipeActionUiOption.MOVE_TO -> InboxSwipeAction.MOVE_TO.labelRes()
        SwipeActionUiOption.STAR -> InboxSwipeAction.STAR.labelRes()
        SwipeActionUiOption.MUTE -> InboxSwipeAction.MUTE.labelRes()
        SwipeActionUiOption.SNOOZE -> InboxSwipeAction.SNOOZE.labelRes()
        SwipeActionUiOption.MOVE_TO_TRASH -> InboxSwipeAction.MOVE_TO_TRASH.labelRes()
    }

@Composable
fun SwipeActionUiOption.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun ChatFontSizeOption.labelRes(): Int =
    when (this) {
        ChatFontSizeOption.SMALL -> R.string.settings_chat_font_size_small
        ChatFontSizeOption.NORMAL -> R.string.settings_chat_font_size_normal
        ChatFontSizeOption.LARGE -> R.string.settings_chat_font_size_large
        ChatFontSizeOption.EXTRA_LARGE -> R.string.settings_chat_font_size_extra_large
    }

@Composable
fun ChatFontSizeOption.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun InboxPreviewLineDensityOption.labelRes(): Int =
    when (this) {
        InboxPreviewLineDensityOption.COMPACT -> R.string.settings_inbox_preview_density_compact
        InboxPreviewLineDensityOption.BALANCED -> R.string.settings_inbox_preview_density_balanced
        InboxPreviewLineDensityOption.COMFORTABLE -> R.string.settings_inbox_preview_density_comfortable
    }

@Composable
fun InboxPreviewLineDensityOption.localizedLabel(): String = stringResource(labelRes())

@StringRes
fun InboxSortMode.labelRes(): Int =
    when (this) {
        InboxSortMode.NEWEST_FIRST -> R.string.settings_inbox_sort_mode_newest_first
        InboxSortMode.OLDEST_FIRST -> R.string.settings_inbox_sort_mode_oldest_first
        InboxSortMode.UNREAD_FIRST -> R.string.settings_inbox_sort_mode_unread_first
        InboxSortMode.SENDER_A_Z -> R.string.settings_inbox_sort_mode_sender_a_z
    }

@Composable
fun InboxSortMode.localizedLabel(): String = stringResource(labelRes())
