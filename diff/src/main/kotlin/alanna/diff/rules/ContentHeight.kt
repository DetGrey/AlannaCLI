package alanna.diff.rules

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.engine.isWithinDesignRounding

/**
 * Computes the height of a Compose node from its content, for nodes whose height is not set in code.
 * `Button(contentPadding = PaddingValues(vertical = 8.dp)) { Text("Add") }` with a 20sp line height
 * is 8 + 20 + 8 = 36dp, raised to the button's 40dp minimum height.
 *
 * Every text is counted as one line. Callers check with [isSingleLineDesign] that the design draws
 * its texts on one line first. A height that depends on something Alanna cannot read, such as a
 * loop, an optional child or an unresolved token, gives `null`.
 */
internal object ContentHeight {

    /**
     * Returns the drawn height of [node] in dp: its fixed height, or its content height kept within
     * its height bounds.
     *
     * @param node Compose node.
     * @return The drawn height, or `null` when it cannot be computed.
     */
    fun drawnHeightDp(node: LayoutNode): Float? {
        when (val rule = node.constraints.vertical) {
            IrValue.Absent -> Unit
            is IrValue.Unknown -> return null
            is IrValue.Known -> when (val value = rule.value) {
                is SizingRule.FIXED -> return value.measure.knownValue()?.valueDp?.knownValue()
                SizingRule.HUG -> Unit
                else -> return null
            }
        }
        val contentDp = when (node) {
            is TextNode -> node.lineHeightSp.knownValue()
            is ContainerNode -> containerContentHeightDp(node)
            is ChoiceNode -> choiceHeightDp(node)
            else -> null
        } ?: return null
        return withinHeightBounds(node, contentDp)
    }

    /**
     * Returns the height [node] takes up in its parent's layout: its drawn height, raised to its
     * touch target. A `TextButton` drawn 40dp tall takes up 48dp.
     *
     * @param node Compose node.
     * @return The layout height, or `null` when it cannot be computed.
     */
    fun layoutHeightDp(node: LayoutNode): Float? {
        val drawn = drawnHeightDp(node) ?: return null
        return when (val touchTarget = node.constraints.minimumInteractiveSizeDp) {
            IrValue.Absent -> drawn
            is IrValue.Unknown -> null
            is IrValue.Known -> maxOf(drawn, touchTarget.value)
        }
    }

    /**
     * Returns `true` when a direct child of [container] has a touch target taller than its drawn
     * height, so the child makes the container taller than the drawn content.
     *
     * @param container Compose container.
     * @return `true` when a touch target adds height inside [container].
     */
    fun hasTallerTouchTarget(container: ContainerNode): Boolean = container.children.any { child ->
        val touchTarget = child.constraints.minimumInteractiveSizeDp.knownValue() ?: return@any false
        val drawn = drawnHeightDp(child) ?: return@any false
        touchTarget > drawn && !isWithinDesignRounding(touchTarget, drawn)
    }

    /**
     * Returns `true` when every text inside the design node [figma] is drawn on one line, i.e. its
     * measured height is less than one and a half times its line height. A design without texts
     * also returns `true`.
     *
     * @param figma Design node.
     * @param hints Hints holding the measured design bounds.
     * @return `true` when no design text wraps, `false` when one wraps or cannot be measured.
     */
    fun isSingleLineDesign(figma: LayoutNode, hints: LayoutMatchHints): Boolean = when (figma) {
        is TextNode -> {
            val lineHeight = figma.lineHeightSp.knownValue()
            val bounds = hints.findDesignBounds(figma)
            lineHeight != null && bounds != null && bounds.bottom - bounds.top < lineHeight * 1.5f
        }
        is ContainerNode -> figma.children.all { isSingleLineDesign(it, hints) }
        else -> true
    }

    /**
     * Returns the content height of [container] plus its top and bottom padding. A row or box takes
     * the tallest child; a column adds its children and the gaps between them.
     */
    private fun containerContentHeightDp(container: ContainerNode): Float? {
        val padding = when (val value = container.padding) {
            IrValue.Absent -> PaddingValues()
            is IrValue.Unknown -> return null
            is IrValue.Known -> value.value
        }
        val top = padding.layoutDp(PaddingEdge.TOP).knownValue() ?: return null
        val bottom = padding.layoutDp(PaddingEdge.BOTTOM).knownValue() ?: return null
        // A `Spacer` in a row only adds width, so it has no height of its own.
        val children = container.children.filterNot { child ->
            child.isOverlay ||
                (child is LeafNode && child.kind == LeafKind.SPACER && child.constraints.vertical == IrValue.Absent)
        }
        // A child that is only shown under a condition can change the height.
        if (children.any { it.isOptional }) return null
        val content = when (container.direction.knownValue()) {
            LayoutDirection.HORIZONTAL, LayoutDirection.STACK ->
                children.map { layoutHeightDp(it) ?: return null }.maxOrNull() ?: 0f
            LayoutDirection.VERTICAL -> {
                val heights = children.map { layoutHeightDp(it) ?: return null }
                val spacing = container.spacing.knownValue() ?: return null
                val gaps = (0 until (heights.size - 1).coerceAtLeast(0)).sumOf { index ->
                    (spacing.gapDp(index).knownValue() ?: return null).toDouble()
                }
                heights.sum() + gaps.toFloat()
            }
            null -> return null
        }
        return top + content + bottom
    }

    /** Returns the height shared by every branch of [choice], or `null` when the branches differ. */
    private fun choiceHeightDp(choice: ChoiceNode): Float? {
        if (choice.hasEmptyAlternative) return null
        val heights = choice.branches.map { branch ->
            layoutHeightDp(branch.nodes.singleOrNull() ?: return null) ?: return null
        }
        val first = heights.firstOrNull() ?: return null
        return first.takeIf { heights.all { isWithinDesignRounding(first, it) } }
    }

    /** Keeps [contentDp] within the `heightIn` bounds or minimum height of [node]. */
    private fun withinHeightBounds(node: LayoutNode, contentDp: Float): Float? {
        val min = when (val bound = node.constraints.minHeight.resolveDp()) {
            IrValue.Absent -> null
            is IrValue.Unknown -> return null
            is IrValue.Known -> bound.value
        }
        val max = when (val bound = node.constraints.maxHeight.resolveDp()) {
            IrValue.Absent -> null
            is IrValue.Unknown -> return null
            is IrValue.Known -> bound.value
        }
        var height = contentDp
        if (min != null) height = maxOf(height, min)
        if (max != null) height = minOf(height, max)
        return height
    }
}
