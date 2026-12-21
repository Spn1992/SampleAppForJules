package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

/**
 * Verifies WCAG 2.2 accessibility semantics invariants on a Compose [SemanticsNode]:
 * 1. Label in Name (SC 2.5.3 / F96): If a node defines both [SemanticsProperties.Text] and
 *    [SemanticsProperties.ContentDescription], the combined content description must contain
 *    the visible text (case-insensitive).
 * 2. Single toggle state (SC 4.1.2 / F15): A node must not define both
 *    [SemanticsProperties.ToggleableState] and [SemanticsProperties.Selected] simultaneously.
 */
fun SemanticsNode.assertVoiceLabelAndToggleSemantics() {
    val visibleText =
        config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(separator = " ") { it.text.trim() }
            ?.trim()
            .orEmpty()
    val contentDescription =
        config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(separator = " ") { it.trim() }
            ?.trim()
            .orEmpty()

    if (visibleText.isNotEmpty() && contentDescription.isNotEmpty()) {
        if (!contentDescription.contains(visibleText, ignoreCase = true)) {
            val tag = config.getOrNull(SemanticsProperties.TestTag)?.let { " (testTag='$it')" }.orEmpty()
            throw AssertionError(
                "WCAG 2.5.3 Label in Name violation$tag: contentDescription '$contentDescription' " +
                    "must contain visible text '$visibleText' (case-insensitive).",
            )
        }
    }

    val hasToggleableState = config.getOrNull(SemanticsProperties.ToggleableState) != null
    val hasSelected = config.getOrNull(SemanticsProperties.Selected) != null
    if (hasToggleableState && hasSelected) {
        val tag = config.getOrNull(SemanticsProperties.TestTag)?.let { " (testTag='$it')" }.orEmpty()
        throw AssertionError(
            "WCAG 4.1.2 Name, Role, Value violation$tag: node defines both ToggleableState and Selected.",
        )
    }
}

/**
 * Verifies [assertVoiceLabelAndToggleSemantics] on every node in [nodes].
 */
fun assertVoiceLabelAndToggleSemantics(nodes: Iterable<SemanticsNode>) {
    nodes.forEach { it.assertVoiceLabelAndToggleSemantics() }
}
