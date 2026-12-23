package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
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

/**
 * Verifies WCAG 2.2 SC 4.1.2: no interactive semantics node ([SemanticsActions.OnClick] or
 * [SemanticsProperties.ToggleableState]) may be nested inside another interactive ancestor.
 */
fun SemanticsNode.assertNoNestedInteractiveNodes() {
    fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

    fun walk(
        node: SemanticsNode,
        interactiveAncestor: SemanticsNode?,
    ) {
        val currentIsInteractive = node.isInteractive()
        if (currentIsInteractive && interactiveAncestor != null) {
            throw AssertionError(
                "WCAG 4.1.2 Name, Role, Value violation: nested interactive semantics node " +
                    "${node.config} found inside ancestor ${interactiveAncestor.config}.",
            )
        }
        val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
        node.children.forEach { child -> walk(child, nextAncestor) }
    }

    walk(this, interactiveAncestor = null)
}

/**
 * Verifies WCAG 2.2 SC 4.1.2 / F59: every clickable node ([SemanticsActions.OnClick]) in the
 * subtree rooted at this [SemanticsNode] (excluding editable text inputs) must declare a
 * semantic [SemanticsProperties.Role].
 */
fun SemanticsNode.assertClickableNodesHaveRole() {
    fun walk(node: SemanticsNode) {
        val hasOnClick = SemanticsActions.OnClick in node.config
        val isEditableText = SemanticsProperties.EditableText in node.config
        if (hasOnClick && !isEditableText && node.config.getOrNull(SemanticsProperties.Role) == null) {
            val tag =
                node.config
                    .getOrNull(SemanticsProperties.TestTag)
                    ?.let { " (testTag='$it')" }
                    .orEmpty()
            throw AssertionError(
                "WCAG 4.1.2 Name, Role, Value violation$tag: clickable node with OnClick action " +
                    "must declare a semantic Role (config=${node.config}).",
            )
        }
        node.children.forEach { child -> walk(child) }
    }

    walk(this)
}

/**
 * Verifies [assertVoiceLabelAndToggleSemantics] on this [SemanticsNode] and every descendant in
 * its subtree.
 */
fun SemanticsNode.assertSubtreeVoiceLabelAndToggleSemantics() {
    fun walk(node: SemanticsNode) {
        node.assertVoiceLabelAndToggleSemantics()
        node.children.forEach { child -> walk(child) }
    }

    walk(this)
}

private val SELECTABLE_GROUP_ALLOWED_ROLES = setOf(Role.RadioButton, Role.Tab)

private fun SemanticsNode.isInteractiveSemanticsNode(): Boolean =
    SemanticsActions.OnClick in config ||
        SemanticsProperties.ToggleableState in config ||
        SemanticsProperties.Selected in config

private fun assertSelectableGroupMember(
    child: SemanticsNode,
    groupTag: String,
) {
    val hasSelected = SemanticsProperties.Selected in child.config
    val role = child.config.getOrNull(SemanticsProperties.Role)
    if (!hasSelected || role !in SELECTABLE_GROUP_ALLOWED_ROLES) {
        val childTag =
            child.config
                .getOrNull(SemanticsProperties.TestTag)
                ?.let { " (testTag='$it')" }
                .orEmpty()
        throw AssertionError(
            "WCAG 1.3.1 Info and Relationships violation$childTag inside selectableGroup$groupTag: " +
                "interactive child must define Selected with Role.RadioButton or Role.Tab " +
                "(hasSelected=$hasSelected, role=$role).",
        )
    }
}

private fun verifySelectableGroupDescendants(
    node: SemanticsNode,
    groupTag: String,
) {
    for (child in node.children) {
        if (child.isInteractiveSemanticsNode()) {
            assertSelectableGroupMember(child, groupTag)
        }
        verifySelectableGroupDescendants(child, groupTag)
    }
}

/**
 * Verifies WCAG 2.2 SC 1.3.1 (Info and Relationships): for every `selectableGroup()` node in the
 * subtree rooted at this [SemanticsNode], every interactive descendant must expose
 * [SemanticsProperties.Selected] with a single-select [Role] ([Role.RadioButton] or [Role.Tab]).
 */
fun SemanticsNode.assertSelectableGroupChildrenAreSelectable() {
    fun walk(node: SemanticsNode) {
        if (SemanticsProperties.SelectableGroup in node.config) {
            val groupTag =
                node.config
                    .getOrNull(SemanticsProperties.TestTag)
                    ?.let { " (testTag='$it')" }
                    .orEmpty()
            verifySelectableGroupDescendants(node, groupTag)
        }
        node.children.forEach { child -> walk(child) }
    }

    walk(this)
}
