package com.mysmsapp.privatesms.feature.offers

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun OfferBookmarkIconButton(
    isBookmarked: Boolean,
    merchantDisplayName: String,
    onToggleBookmark: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp? = null,
) {
    IconButton(
        onClick = onToggleBookmark,
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .then(modifier),
    ) {
        Icon(
            imageVector =
                if (isBookmarked) {
                    Icons.Filled.Bookmark
                } else {
                    Icons.Outlined.BookmarkBorder
                },
            contentDescription =
                if (isBookmarked) {
                    stringResource(R.string.offers_bookmark_remove_cd, merchantDisplayName)
                } else {
                    stringResource(R.string.offers_bookmark_save_cd, merchantDisplayName)
                },
            tint =
                if (isBookmarked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier =
                if (iconSize != null) {
                    Modifier.size(iconSize)
                } else {
                    Modifier
                },
        )
    }
}
