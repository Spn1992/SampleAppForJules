package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared purely decorative circular contact avatar that asynchronously decodes a local contact
 * photo URI off the main thread via [decodeSampledLocalImage] and falls back to single-line
 * [initials] when no photo is available.
 *
 * Applies [Modifier.decorativeSemantics] so assistive technologies skip the avatar and announce
 * the enclosing row or chip label once.
 */
@Composable
fun ContactAvatar(
    initials: String,
    photoUri: String?,
    baseSize: Dp,
    maxFontScale: Float,
    maxDimensionPx: Int,
    initialsTextStyle: TextStyle,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photoUri, key2 = maxDimensionPx) {
        value =
            if (photoUri.isNullOrBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    decodeSampledLocalImage(context, photoUri, maxDimensionPx = maxDimensionPx)
                }
            }
    }

    val avatarSize = baseSize * LocalDensity.current.fontScale.coerceIn(1f, maxFontScale)
    Box(
        modifier =
            modifier
                .size(avatarSize)
                .clip(CircleShape)
                .background(containerColor)
                .decorativeSemantics(),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = initials,
                style = initialsTextStyle,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
