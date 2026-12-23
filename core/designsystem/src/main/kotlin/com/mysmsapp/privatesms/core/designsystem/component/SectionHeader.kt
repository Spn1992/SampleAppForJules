package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

/**
 * Shared section and sheet title composable that unconditionally attaches
 * `Modifier.semantics { heading() }` so TalkBack heading granularity can jump
 * directly between sections and modal sheets (WCAG 2.2 SC 1.3.1 & SC 2.4.6).
 */
@Suppress("LongParameterList")
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    contentDescription: String? = null,
) {
    Text(
        text = title,
        style = style,
        color = color,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
        modifier =
            modifier.semantics {
                heading()
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            },
    )
}
