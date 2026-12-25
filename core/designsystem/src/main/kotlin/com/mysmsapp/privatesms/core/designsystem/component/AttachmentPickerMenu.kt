package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Parameterized test tags for [AttachmentPickerMenu] so feature modules can preserve
 * screen-specific test tags or adopt the shared defaults.
 */
data class AttachmentPickerMenuTestTags(
    val media: String = "attachment_picker_menu_media",
    val contact: String = "attachment_picker_menu_contact",
    val files: String = "attachment_picker_menu_files",
    val contactText: String = "attachment_picker_menu_contact_text",
) {
    companion object {
        val Default = AttachmentPickerMenuTestTags()
    }
}

/**
 * Shared Material 3 attachment picker dropdown menu used across Compose and Conversation
 * reply flows.
 *
 * Renders `Photos & videos`, an optional `Contact as text (SMS)` entry when
 * [onInsertContactTextClick] is wired, an optional `Contact card (MMS)` (or `Contact` when
 * plain-text contact insertion is not wired) entry when [onAttachContactClick] is wired,
 * and `Audio & files` (or `Audio & contact card` when contact picking is not separately wired).
 * Each menu item enforces a `48.dp` minimum touch target height, uses decorative leading icons
 * (`contentDescription = null`), allows text wrapping at 200% font scale, dismisses the menu
 * before dispatching the action, and falls back to [onFallbackAttachClick] when a specialized
 * picker callback is `null`.
 */
@Composable
fun AttachmentPickerMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onFallbackAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachContactClick: (() -> Unit)?,
    onAttachDocumentClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    testTags: AttachmentPickerMenuTestTags = AttachmentPickerMenuTestTags.Default,
    onInsertContactTextClick: (() -> Unit)? = null,
    extraItems: (@Composable ColumnScope.() -> Unit)? = null,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.attachment_picker_menu_media)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissRequest()
                (onAttachVisualMediaClick ?: onFallbackAttachClick).invoke()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(testTags.media),
        )
        if (onInsertContactTextClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.attachment_picker_menu_contact_text)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onInsertContactTextClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.contactText),
            )
        }
        if (onAttachContactClick != null) {
            DropdownMenuItem(
                text = {
                    Text(
                        if (onInsertContactTextClick != null) {
                            stringResource(R.string.attachment_picker_menu_contact_card)
                        } else {
                            stringResource(R.string.attachment_picker_menu_contact)
                        },
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.ContactPage,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onAttachContactClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(testTags.contact),
            )
        }
        DropdownMenuItem(
            text = {
                Text(
                    if (onAttachContactClick != null) {
                        stringResource(R.string.attachment_picker_menu_files)
                    } else {
                        stringResource(R.string.attachment_picker_menu_files_fallback)
                    },
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.AttachFile,
                    contentDescription = null,
                )
            },
            onClick = {
                onDismissRequest()
                (onAttachDocumentClick ?: onFallbackAttachClick).invoke()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag(testTags.files),
        )
        extraItems?.invoke(this)
    }
}
