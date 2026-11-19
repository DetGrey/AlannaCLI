package alanna.core.ir.dump

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode

/**
 * Renders a canonical [LayoutNode] hierarchy as a human-readable ASCII tree (FR-19).
 *
 * Utilizes standard tree-drawing glyphs (`├── `, `└── `, `│   `) and includes
 * rich node metadata (type, direction, constraints, spacing, padding, styling, and clickable source locations).
 */
object AsciiTreePrinter {

    /**
     * Renders the given [root] layout node into an ASCII tree string.
     *
     * @param root The root of the layout tree.
     * @param verbose When true, includes default zero metrics (spacing=0dp, padding=0dp).
     * @return Formatted multiline ASCII tree representation.
     */
    fun render(root: LayoutNode, verbose: Boolean = false): String {
        val builder = StringBuilder()
        renderNode(root, builder, prefix = "", isTail = true, isRoot = true, verbose = verbose)
        return builder.toString().trimEnd()
    }

    private fun renderNode(
        node: LayoutNode,
        builder: StringBuilder,
        prefix: String,
        isTail: Boolean,
        isRoot: Boolean,
        verbose: Boolean
    ) {
        val branch = if (isRoot) "" else if (isTail) "└── " else "├── "
        builder.append(prefix).append(branch).append(formatNodeSummary(node, verbose)).append("\n")

        val childPrefix = if (isRoot) {
            ""
        } else {
            prefix + if (isTail) "    " else "│   "
        }

        when (node) {
            is ContainerNode -> renderChildren(node.children, builder, childPrefix, verbose)
            is ChoiceNode -> node.branches.forEachIndexed { index, alternative ->
                val isLast = index == node.branches.lastIndex
                val connector = if (isLast) "└── " else "├── "
                builder.append(childPrefix).append(connector).append("BRANCH ").append(index + 1)
                if (alternative.nodes.isEmpty()) builder.append(" (empty)")
                builder.append('\n')

                val branchPrefix = childPrefix + if (isLast) "    " else "│   "
                renderChildren(alternative.nodes, builder, branchPrefix, verbose)
            }
            else -> Unit
        }
    }

    private fun renderChildren(
        children: List<LayoutNode>,
        builder: StringBuilder,
        prefix: String,
        verbose: Boolean
    ) {
        children.forEachIndexed { index, child ->
            renderNode(child, builder, prefix, isTail = index == children.lastIndex, isRoot = false, verbose = verbose)
        }
    }

    private fun formatNodeSummary(node: LayoutNode, verbose: Boolean): String {
        val parts = mutableListOf<String>()

        // 1. Node type & identification
        when (node) {
            is ContainerNode -> {
                parts.add("CONTAINER [${node.direction}]")
            }
            is TextNode -> {
                val escapedText = node.text.replace("\n", "\\n")
                val preview = if (escapedText.length > 30) escapedText.take(27) + "..." else escapedText
                parts.add("TEXT \"$preview\"")
            }
            is LeafNode -> {
                parts.add("LEAF [${node.kind}]")
            }
            is ChoiceNode -> {
                parts.add("CHOICE [${node.branches.size} branches]")
            }
        }

        node.name?.let { parts.add("\"$it\"") }
        node.id?.let { parts.add("(id=$it)") }

        // 2. Sizing constraints
        parts.add(formatConstraints(node.constraints))

        // 3. Container specific metrics: spacing and padding
        if (node is ContainerNode) {
            formatSpacing(node.spacing, verbose)?.let { parts.add(it) }
            formatPadding(node.padding, verbose)?.let { parts.add(it) }
        }

        // 4. TextNode specific typography
        if (node is TextNode) {
            parts.add("fontSize=${node.fontSizeSp.formatClean()}sp")
            if (node.fontWeight != 400) {
                parts.add("weight=${node.fontWeight}")
            }
            node.color?.hexValue?.let { parts.add("color=$it") }
            if (node.textAlign != TextAlign.START) {
                parts.add("align=${node.textAlign}")
            }
        }

        // 5. Visual styling (background and corner radius)
        formatStyle(node.style)?.let { parts.add(it) }

        // 6. Source location (FR-10, NFR-03)
        node.sourceLocation?.toBracketedString()?.let { parts.add(it) }

        return parts.joinToString(" ")
    }

    private fun formatConstraints(constraints: SizingConstraints): String {
        val h = formatSizingRule(constraints.horizontal)
        val v = formatSizingRule(constraints.vertical)
        return "constraints=[H:$h, V:$v]"
    }

    private fun formatSizingRule(rule: SizingRule): String = when (rule) {
        is SizingRule.HUG -> "HUG"
        is SizingRule.FILL -> if (rule.weight == 1f) "FILL" else "FILL(w=${rule.weight.formatClean()})"
        is SizingRule.FIXED -> "${rule.valueDp.formatClean()}dp"
        is SizingRule.TokenFixed -> rule.token.name
    }

    private fun formatSpacing(spacing: Spacing, verbose: Boolean): String? = when (spacing) {
        is Spacing.Uniform -> if (spacing.valueDp > 0f) "spacing=${spacing.valueDp.formatClean()}dp" else if (verbose) "spacing=0dp" else null
        is Spacing.Variable -> "spacing=[${spacing.valuesDp.joinToString(", ") { "${it.formatClean()}dp" }}]"
        is Spacing.Token -> "spacing=${spacing.token.name}"
    }

    private fun formatPadding(padding: PaddingValues, verbose: Boolean): String? {
        if (padding.isZero) return if (verbose) "padding=0dp" else null
        padding.token?.let { return "padding=${it.name}" }

        val start = padding.startDp.formatClean()
        val top = padding.topDp.formatClean()
        val end = padding.endDp.formatClean()
        val bottom = padding.bottomDp.formatClean()

        return when {
            padding.isUniform -> "padding=${start}dp"
            padding.isSymmetric -> "padding=[H:${start}dp, V:${top}dp]"
            else -> "padding=[L:${start}dp, T:${top}dp, R:${end}dp, B:${bottom}dp]"
        }
    }

    private fun formatStyle(style: StyleProperties): String? {
        val parts = mutableListOf<String>()

        style.background.let { bg ->
            when (bg) {
                is BackgroundStyle.Solid -> {
                    when (val color = bg.color) {
                        is ColorValue.Literal -> parts.add("bg=${color.hex}")
                        is ColorValue.TokenRef -> {
                            val values = listOfNotNull(
                                color.resolvedHex?.let { "light=$it" },
                                color.resolvedDarkHex?.let { "dark=$it" }
                            )
                            val details = if (values.isEmpty()) "unresolved" else values.joinToString(", ")
                            parts.add("bg=${color.name} ($details)")
                        }
                        null -> Unit
                    }
                    bg.alphaOverride?.let { parts.add("alphaOverride=${it.formatClean()}") }
                }
                is BackgroundStyle.Unverified -> parts.add("bg=unverified (${bg.reason})")
                is BackgroundStyle.Gradient -> {
                    parts.add("bg=gradient(${bg.orientation})")
                }
            }
        }

        val corner = style.cornerRadius
        if (!corner.isZero) {
            when {
                corner.isCircular -> parts.add("corner=Circle")
                corner.isUniform -> parts.add("corner=${corner.topStartDp.formatClean()}dp")
                else -> parts.add("corner=[${corner.topStartDp.formatClean()}, ${corner.topEndDp.formatClean()}, ${corner.bottomEndDp.formatClean()}, ${corner.bottomStartDp.formatClean()}]dp")
            }
        }

        return if (parts.isNotEmpty()) parts.joinToString(" ") else null
    }

    private fun Float.formatClean(): String =
        if (this % 1f == 0f) this.toInt().toString() else this.toString()
}

/**
 * Extension function rendering this [LayoutNode] as an ASCII tree.
 */
fun LayoutNode.toAsciiTree(verbose: Boolean = false): String = AsciiTreePrinter.render(this, verbose)
