package alanna.diff.engine.scoring

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.shared.hasMatchingFixedSize
import alanna.diff.shared.reachesSingleIconLeaf

/** Leaf kinds that only draw something, unlike a divider or a control. */
private val GRAPHIC_LEAF_KINDS: Set<LeafKind> = setOf(LeafKind.ICON, LeafKind.IMAGE, LeafKind.GENERIC)

/** How deep a design container is searched for texts before it can stand for a `Switch` or another control. */
private const val MAX_CONTROL_TEXT_DEPTH: Int = 4

/** The full name of a floating action button in a design kit. */
private const val FAB_FULL_NAME: String = "Floating action button"

/** Names such as `FAB / Add` or `FAB - primary`. */
private val FAB_NAME_PREFIX = Regex("^fab\\s*[/\\-\u2013]")

/**
 * Returns `true` when [compose] is a floating action button and [figma] is its design
 * layer. Either the layer name says so, e.g. `FAB`, `Floating action button` or
 * `FAB / Add`, or the layer has the button's shape: one icon inside a frame of the same fixed
 * size as the button, e.g. a 60x60dp frame holding a plus icon against `FloatingActionButton(Modifier.size(60.dp))`.
 *
 * @param figma Candidate design container.
 * @param compose Candidate Compose container.
 */
internal fun isFloatingActionButtonPair(figma: ContainerNode, compose: ContainerNode): Boolean {
    if (compose.role != ContainerRole.FLOATING_ACTION_BUTTON) return false
    if (isFloatingActionButtonLabel(figma.name)) return true
    if (!reachesSingleIconLeaf(figma)) return false
    return hasMatchingFixedSize(figma, compose)
}

/**
 * Reads `FAB`, `Floating action button`, names starting with `FAB /` or `FAB -`, and more exact names that end with
 * `FloatingActionButton`, e.g. `LargeFloatingActionButton (Add)`.
 */
private fun isFloatingActionButtonLabel(name: String?): Boolean {
    val label = name?.matchKey() ?: return false
    if (label == "fab" || FAB_NAME_PREFIX.containsMatchIn(label)) return true
    // A shorter name such as `Action button` ends with the same words, but can be any button.
    return normalizeLabel(label).contains(normalizeLabel(FAB_FULL_NAME), ignoreCase = true) &&
        namesSameComponent(name, FAB_FULL_NAME)
}

/**
 * Returns [compose] as a shape leaf when [figma] is a shape leaf and [compose] is an empty
 * container that only paints, e.g. `Box(Modifier.size(25.dp).border(2.dp, color, CircleShape))`
 * against a design ellipse. Compose has no separate shape element, so an empty painted box is
 * how a circle or rectangle is drawn. The leaf keeps the box's id, size and style. It has no
 * name, because a function name such as `EmptyIndicator` is not a layer name and should not
 * count against a design name such as `Ellipse 2`. The leaf is only used for scoring; the rules
 * still compare the paint and the size on the original box.
 *
 * @param figma Design node the Compose node is compared with.
 * @param compose Compose node to read as a shape.
 * @return A [LeafKind.GENERIC] leaf for an empty painted box against a shape leaf, otherwise [compose].
 */
internal fun asShapeLeafFor(figma: LayoutNode, compose: LayoutNode): LayoutNode {
    if (figma !is LeafNode || figma.kind != LeafKind.GENERIC) return compose
    if (compose !is ContainerNode || compose.children.isNotEmpty()) return compose
    // Only a box that draws something counts, e.g. `.background(...)` or `.border(...)`.
    if (compose.style.background == IrValue.Absent && compose.style.border == IrValue.Absent) return compose
    return LeafNode(
        kind = LeafKind.GENERIC,
        id = compose.id,
        sourceLocation = compose.sourceLocation,
        constraints = compose.constraints,
        style = compose.style,
        isOptional = compose.isOptional,
        isOverlay = compose.isOverlay
    )
}

/**
 * Returns true when [compose] is an atomic selection control (`Switch`, `Checkbox`, `RadioButton`)
 * and [figma] is a non-textual component/frame container representing that control.
 */
private fun isControlAgainstContainer(figma: LayoutNode, compose: LayoutNode): Boolean =
    compose is LeafNode &&
        compose.kind == LeafKind.CONTROL &&
        figma is ContainerNode &&
        !hasTextDescendant(figma)

/**
 * Returns `true` when one [compose] leaf stands for all the layers in the design container [figma]: a selection
 * control, see [isControlAgainstContainer], or a drawing, see [isDrawingAgainstContainer].
 */
internal fun isLeafAgainstContainer(figma: LayoutNode, compose: LayoutNode): Boolean =
    isControlAgainstContainer(figma, compose) || isDrawingAgainstContainer(figma, compose)

/**
 * Returns `true` when [compose] draws its own content, e.g. `Canvas(Modifier.height(140.dp)) { drawRect(...) }`, and
 * [figma] is a frame with only shapes, icons or images, such as the bars of a chart. The drawing must have a fixed
 * width or height. Without one it often fills the space behind other content, and is not a layer in the same order.
 */
private fun isDrawingAgainstContainer(figma: LayoutNode, compose: LayoutNode): Boolean =
    compose is LeafNode && compose.isFreeDrawing &&
        LayoutAxis.entries.any { it.sizingOf(compose).knownValue() is SizingRule.FIXED } &&
        figma is ContainerNode && isPureGraphicContainer(figma)

private fun hasTextDescendant(container: ContainerNode, remainingDepth: Int = MAX_CONTROL_TEXT_DEPTH): Boolean {
    if (remainingDepth <= 0) return false
    for (child in container.children) {
        if (child is TextNode) return true
        if (child is ContainerNode && hasTextDescendant(child, remainingDepth - 1)) return true
    }
    return false
}

/**
 * Returns `true` when [container] has at least one child and every bounded descendant up to
 * [MAX_TEXT_SCAN_DEPTH] is either a container or a purely graphical [LeafNode] (no text,
 * repeat, choice, divider, or spacer leaves).
 */
internal fun isPureGraphicContainer(container: ContainerNode): Boolean {
    if (container.children.isEmpty()) return false
    var hasGraphicLeaf = false
    var pureGraphic = true
    forEachBoundedNode(
        roots = container.children,
        maxDepth = MAX_TEXT_SCAN_DEPTH,
        shouldContinue = { pureGraphic }
    ) { node ->
        when (node) {
            is LeafNode -> if (node.kind in GRAPHIC_LEAF_KINDS) {
                hasGraphicLeaf = true
            } else {
                pureGraphic = false
            }
            is ContainerNode -> Unit
            is TextNode, is RepeatNode, is ChoiceNode -> pureGraphic = false
        }
    }
    return pureGraphic && hasGraphicLeaf
}
