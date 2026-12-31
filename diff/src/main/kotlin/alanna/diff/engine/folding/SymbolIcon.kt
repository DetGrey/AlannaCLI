package alanna.diff.engine.folding

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.TextNode
import alanna.diff.shared.MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH
import alanna.diff.shared.reachesSingleIconLeaf
import alanna.diff.shared.singleChildChain

/** Asks for the emoji version of the character before it. It draws nothing itself. */
private const val EMOJI_VARIATION_SELECTOR: String = "\uFE0F"

/** Unicode categories for characters that are pictures or signs, e.g. `☺`, `✎` and `×`. */
private val SYMBOL_TYPES: Set<CharCategory> = setOf(CharCategory.OTHER_SYMBOL, CharCategory.MATH_SYMBOL)

private const val SYMBOL_SIZE_UNKNOWN: String = "The design shows the icon as a text character, which has no icon size"

/**
 * Reads a design text with one symbol as an icon when the code has an icon in its place. Designers type a symbol such
 * as `☺` when they have no drawing of the icon. The size is unknown, because the text layer has the height of a text
 * line and not of the icon.
 *
 * Both nodes may hold their icon in frames with one child, e.g. a round frame around `☺` against
 * `IconButton { Icon(...) }`. The frames are kept.
 *
 * @param figma Design node that is compared with [compose].
 * @param compose Compose node in the same place.
 * @return [figma] with the text replaced by an icon, or [figma] unchanged when it does not only hold a symbol or
 * [compose] does not only hold an icon.
 */
internal fun readSymbolAsIcon(figma: LayoutNode, compose: LayoutNode): LayoutNode {
    if (!holdsOnlyIcon(compose)) return figma
    val symbol = singleChildChain(figma).take(MAX_UNSTYLED_FIGMA_ICON_WRAPPER_DEPTH + 1).last()
    if (symbol !is TextNode || !isSingleSymbol(symbol.text)) return figma
    return replaceInnermost(figma, iconFor(symbol))
}

private fun holdsOnlyIcon(node: LayoutNode): Boolean = when (node) {
    is LeafNode -> node.kind == LeafKind.ICON
    is ContainerNode -> reachesSingleIconLeaf(node)
    else -> false
}

/** Rebuilds the frames of [node], which each have one child, with [icon] as the innermost node. */
private fun replaceInnermost(node: LayoutNode, icon: LeafNode): LayoutNode =
    if (node is ContainerNode) node.copy(children = node.children.map { replaceInnermost(it, icon) }) else icon

private fun iconFor(symbol: TextNode): LeafNode = LeafNode(
    kind = LeafKind.ICON,
    id = symbol.id,
    name = symbol.name,
    constraints = SizingConstraints(
        horizontal = IrValue.Unknown(SYMBOL_SIZE_UNKNOWN),
        vertical = IrValue.Unknown(SYMBOL_SIZE_UNKNOWN)
    ),
    isOverlay = symbol.isOverlay
)

/** Returns `true` when [leaf] was read from a symbol, see [readSymbolAsIcon]. */
internal fun isSymbolIcon(leaf: LeafNode): Boolean =
    leaf.kind == LeafKind.ICON && leaf.constraints.horizontal == IrValue.Unknown(SYMBOL_SIZE_UNKNOWN)

/** Returns `true` when [text] is one symbol. An emoji may take two `Char`s, so whole characters are counted. */
private fun isSingleSymbol(text: String): Boolean {
    val symbol = text.trim().removeSuffix(EMOJI_VARIATION_SELECTOR)
    if (symbol.isEmpty() || symbol.codePointCount(0, symbol.length) != 1) return false
    return Character.getType(symbol.codePointAt(0)) in SYMBOL_TYPES.map { it.value }
}
