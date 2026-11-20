package alanna.compose.parser

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.IrValue
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode

/**
 * Structured values extracted from a Jetpack Compose modifier chain (`Modifier.*`).
 */
data class ModifierValues(
    val padding: PaddingValues = PaddingValues(),
    val horizontalSizing: SizingRule? = null,
    val verticalSizing: SizingRule? = null,
    val background: IrValue<BackgroundStyle>? = null,
    val cornerRadius: CornerRadius? = null,
    val border: BorderStroke? = null,
    val weight: LayoutWeight? = null
) {
    val hasPadding: Boolean
        get() = !padding.isZero

    val isEmpty: Boolean
        get() = padding.topDp == 0f && padding.startDp == 0f && padding.bottomDp == 0f && padding.endDp == 0f && padding.token == null &&
            horizontalSizing == null && verticalSizing == null &&
            background == null && cornerRadius == null && border == null && weight == null

    /**
     * Applies these modifier values to an existing [LayoutNode], merging with or overriding its defaults.
     */
    fun applyTo(node: LayoutNode, keepWeight: Boolean = true): LayoutNode {
        if (isEmpty && (keepWeight || node.constraints.weight == IrValue.Absent)) return node

        // A padding wrapper can carry the weight for its inner node.
        val mergedConstraints = SizingConstraints(
            horizontal = horizontalSizing ?: node.constraints.horizontal,
            vertical = verticalSizing ?: node.constraints.vertical,
            weight = if (keepWeight) weight?.let { IrValue.Known(it) } ?: node.constraints.weight else IrValue.Absent
        )
        val mergedStyle = node.style.copy(
            background = when {
                background == null -> node.style.background
                node.style.background == IrValue.Absent -> background
                else -> IrValue.Unknown("Multiple background paints")
            },
            cornerRadius = cornerRadius ?: node.style.cornerRadius,
            border = border ?: node.style.border
        )

        return when (node) {
            is ContainerNode -> {
                val mergedPadding = PaddingValues(
                    topDp = node.padding.topDp + padding.topDp,
                    startDp = node.padding.startDp + padding.startDp,
                    bottomDp = node.padding.bottomDp + padding.bottomDp,
                    endDp = node.padding.endDp + padding.endDp,
                    token = padding.token ?: node.padding.token
                )
                node.copy(
                    padding = mergedPadding,
                    constraints = mergedConstraints,
                    style = mergedStyle
                )
            }
            is LeafNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is TextNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
            is ChoiceNode -> node.copy(constraints = mergedConstraints, style = mergedStyle)
        }
    }
}
