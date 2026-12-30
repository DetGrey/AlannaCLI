package alanna.core.ir.dump

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.core.ir.knownValue

/**
 * Renders a canonical [LayoutNode] hierarchy as a human-readable ASCII tree (FR-19).
 *
 * Utilizes standard tree-drawing glyphs (`├── `, `└── `, `│   `) and includes
 * rich node metadata (type, direction, constraints, spacing, padding, styling, and clickable source locations).
 *
 * With ANSI colours on, the node type is cyan, `optional` and `role=...` are magenta, and unknown
 * values such as `unknown (Text color could not be read)` are yellow. Source locations stay
 * uncoloured, so IDE terminals still turn them into links.
 */
object AsciiTreePrinter {

    /**
     * Renders the given [root] layout node into an ASCII tree string.
     *
     * @param root The root of the layout tree.
     * @param verbose When true, includes default zero metrics (spacing=0dp, padding=0dp).
     * @param ansiEnabled When true, colours node types, markers and unknown values for a terminal.
     * @return Formatted multiline ASCII tree representation.
     */
    fun render(root: LayoutNode, verbose: Boolean = false, ansiEnabled: Boolean = false): String {
        val builder = StringBuilder()
        renderNode(root, builder, prefix = "", isTail = true, isRoot = true, style = Style(verbose, ansiEnabled))
        return builder.toString().trimEnd()
    }

    /**
     * Options for one rendering: [verbose] shows default values, [ansi] adds terminal colours.
     */
    private data class Style(val verbose: Boolean, val ansi: Boolean) {
        /** Wraps [text] in [color] when colours are on. */
        fun paint(text: String, color: String): String = if (ansi) "$color$text$ANSI_RESET" else text
    }

    /**
     * Appends a node and its descendants using the correct tree connectors for children and choice branches.
     */
    private fun renderNode(
        node: LayoutNode,
        builder: StringBuilder,
        prefix: String,
        isTail: Boolean,
        isRoot: Boolean,
        style: Style
    ) {
        val branch = if (isRoot) "" else if (isTail) "└── " else "├── "
        builder.append(prefix).append(branch).append(formatNodeSummary(node, style)).append("\n")

        val childPrefix = if (isRoot) {
            ""
        } else {
            prefix + if (isTail) "    " else "│   "
        }

        when (node) {
            is ContainerNode -> renderChildren(node.children, builder, childPrefix, style)
            is ChoiceNode -> node.branches.forEachIndexed { index, alternative ->
                val isLast = index == node.branches.lastIndex
                val connector = if (isLast) "└── " else "├── "
                builder.append(childPrefix).append(connector).append("BRANCH ").append(index + 1)
                if (alternative.nodes.isEmpty()) builder.append(" (empty)")
                builder.append('\n')

                val branchPrefix = childPrefix + if (isLast) "    " else "│   "
                renderChildren(alternative.nodes, builder, branchPrefix, style)
            }
            is RepeatNode -> renderChildren(node.nodes, builder, childPrefix, style)
            else -> Unit
        }
    }

    private fun renderChildren(
        children: List<LayoutNode>,
        builder: StringBuilder,
        prefix: String,
        style: Style
    ) {
        children.forEachIndexed { index, child ->
            renderNode(child, builder, prefix, isTail = index == children.lastIndex, isRoot = false, style = style)
        }
    }

    /**
     * Builds the text shown beside a node, including layout, typography, style, and source location.
     * A node that may be left out at runtime, e.g. inside `if (showError)`, is marked `optional`.
     */
    private fun formatNodeSummary(node: LayoutNode, style: Style): String {
        val verbose = style.verbose
        val parts = mutableListOf<String>()

        // 1. Node type & identification
        parts.add(paintHeader(formatNodeHeader(node, verbose), style))
        if (node.isOptional) parts.add(style.paint("optional", ANSI_MAGENTA))
        node.name?.let { parts.add("\"$it\"") }
        node.id?.let { parts.add("(id=$it)") }

        // 2. Sizing constraints
        parts.add(formatConstraints(node.constraints))
        formatValue(node.constraints.weight, verbose) { weight ->
            "${formatValue(weight.value, true) { it.formatClean() }} (fill=${formatValue(weight.fill, true)})"
        }?.let { parts.add("layoutWeight=$it") }
        formatValue(node.constraints.offset, verbose) { offset ->
            val x = formatValue(offset.x, true, ::formatDimension)
            val y = formatValue(offset.y, true, ::formatDimension)
            "[x=$x, y=$y]"
        }?.let { parts.add("offset=$it") }
        formatBounds(node.constraints.minWidth, node.constraints.maxWidth, verbose)?.let { parts.add("widthBounds=$it") }
        formatBounds(node.constraints.minHeight, node.constraints.maxHeight, verbose)?.let { parts.add("heightBounds=$it") }

        // 3. Container specific metrics: spacing and padding
        if (node is ContainerNode) {
            formatContainerMetrics(node, style, parts)
        }

        // 4. TextNode specific typography
        if (node is TextNode) {
            formatTextTypography(node, verbose, parts)
        }

        // 5. LeafNode specific icon tint
        if (node is LeafNode) {
            formatValue(node.tint, verbose, ::formatColor)?.let { parts.add("tint=$it") }
        }

        // 6. Visual styling (background and corner radius)
        formatStyle(node.style, verbose)?.let { parts.add(it) }

        // 7. Source location (FR-10, NFR-03), uncoloured so it stays a link.
        val summary = paintUnknownValues(parts.joinToString(" "), style)
        val location = node.sourceLocation?.toBracketedString() ?: return summary
        return "$summary $location"
    }

    /**
     * Colours the node type at the start of [header], e.g. `CONTAINER` in `CONTAINER [VERTICAL]`.
     */
    private fun paintHeader(header: String, style: Style): String {
        if (!style.ansi) return header
        val type = header.substringBefore(' ')
        return style.paint(type, ANSI_CYAN) + header.removePrefix(type)
    }

    /**
     * Colours each unknown value in [summary], e.g. `unknown (Text color could not be read)` or the
     * direction `UNKNOWN`. Text in quotes, such as a text preview or a layer name, is left as it is.
     */
    private fun paintUnknownValues(summary: String, style: Style): String {
        if (!style.ansi) return summary
        val result = StringBuilder()
        var last = 0
        for (quoted in QUOTED_TEXT.findAll(summary)) {
            result.append(paintUnknownSegment(summary.substring(last, quoted.range.first), style))
            result.append(quoted.value)
            last = quoted.range.last + 1
        }
        result.append(paintUnknownSegment(summary.substring(last), style))
        return result.toString()
    }

    private fun paintUnknownSegment(segment: String, style: Style): String =
        UNKNOWN_VALUE.replace(segment) { style.paint(it.value, ANSI_YELLOW) }

    /**
     * Formats the first part of a tree line: the node type with its direction, text preview or kind.
     */
    private fun formatNodeHeader(node: LayoutNode, verbose: Boolean): String = when (node) {
        is ContainerNode -> {
            val dir = when (val d = node.direction) {
                is IrValue.Known -> d.value.name
                is IrValue.Unknown -> if (verbose && d.reason != null) "UNKNOWN: ${d.reason}" else "UNKNOWN"
                IrValue.Absent -> "ABSENT"
            }
            "CONTAINER [$dir]"
        }
        is TextNode -> {
            val escapedText = node.text.replace("\n", "\\n")
            val preview = if (escapedText.length > 30) escapedText.take(27) + "..." else escapedText
            val source = when (node.textSourceKind) {
                TextSourceKind.LITERAL -> "Literal(\"$preview\")"
                TextSourceKind.RESOURCE_REFERENCE -> "ResourceReference($preview)"
                TextSourceKind.EXPRESSION -> "Expression($preview)"
                null -> "\"$preview\""
            }
            "TEXT $source"
        }
        is LeafNode -> "LEAF [${node.kind}]"
        is ChoiceNode -> "CHOICE [${node.branches.size} branches]"
        is RepeatNode -> {
            val countStr = when (val c = node.count) {
                is IrValue.Known -> c.value.toString()
                is IrValue.Unknown, IrValue.Absent -> "unknown"
            }
            "REPEAT [count=$countStr]"
        }
    }

    /**
     * Adds a container's role, alignment, spacing, padding and flow settings to [parts].
     * Alignment is shown per physical axis, e.g. `horizontal=CENTER`.
     */
    private fun formatContainerMetrics(node: ContainerNode, style: Style, parts: MutableList<String>) {
        val verbose = style.verbose
        node.role?.let { parts.add(style.paint("role=$it", ANSI_MAGENTA)) }
        val row = node.direction.knownValue() == LayoutDirection.HORIZONTAL
        val primary = formatAxis(node.alignment.primary, PrimaryAlignment.START, verbose)
        val counter = formatAxis(node.alignment.counter, CounterAlignment.START, verbose)
        (if (row) primary else counter)?.let { parts.add("horizontal=$it") }
        (if (row) counter else primary)?.let { parts.add("vertical=$it") }
        formatSpacing(node.spacing, verbose)?.let { parts.add(it) }
        formatPadding(node.padding, verbose)?.let { parts.add("padding=$it") }
        formatPadding(node.scrollContentInsets, verbose)?.let { parts.add("scrollContentInsets=$it") }
        formatPadding(node.margin, verbose)?.let { parts.add("margin=$it") }
        node.flow?.let { flow ->
            parts.add("flow=wrap")
            formatValue(flow.lineSpacing, verbose, ::formatSpacingValue)?.let { parts.add("lineSpacing=$it") }
            formatValue(flow.lineArrangement, verbose)?.let { parts.add("lineArrangement=$it") }
            formatValue(flow.maxItemsPerLine, verbose)?.let { parts.add("maxItemsPerLine=$it") }
            formatValue(flow.maxLines, verbose)?.let { parts.add("maxLines=$it") }
        }
        node.grid?.let { grid ->
            val label = if (row) "rows" else "columns"
            formatValue(grid.spanCount, verbose)?.let { parts.add("$label=$it") }
            formatValue(grid.crossAxisSpacing, verbose, ::formatSpacingValue)?.let { parts.add("crossSpacing=$it") }
        }
    }

    /**
     * Adds a text's typography, colour and line settings to [parts].
     * The default font weight 400 is left out unless [verbose] is set.
     */
    private fun formatTextTypography(node: TextNode, verbose: Boolean, parts: MutableList<String>) {
        node.typographyRole?.let { parts.add("typography=$it") }
        formatValue(node.fontSizeSp, verbose) { "${it.formatClean()}sp" }?.let { parts.add("fontSize=$it") }
        formatValue(node.fontFamily, verbose) { it }?.let { parts.add("fontFamily=$it") }
        formatValue(node.lineHeightSp, verbose) { "${it.formatClean()}sp" }?.let { parts.add("lineHeight=$it") }
        node.hardcodedFontSizeDp?.let { parts.add("hardcodedFontSize=${it.formatClean()}dp") }
        if (verbose || node.fontWeight != IrValue.Known(400) || node.textSourceKind != null) {
            formatValue(node.fontWeight, verbose)?.let { parts.add("weight=$it") }
        }
        formatValue(node.color, verbose, ::formatColor)?.let { parts.add("color=$it") }
        formatValue(node.maxLines, verbose)?.let { parts.add("maxLines=$it") }
        formatValue(node.overflow, verbose)?.let { parts.add("overflow=$it") }
        formatAxis(node.textAlign, TextAlign.START, verbose)?.let { parts.add("align=$it") }
    }

    private fun formatConstraints(constraints: SizingConstraints): String {
        val h = formatValue(constraints.horizontal, true, ::formatSizingRule)
        val v = formatValue(constraints.vertical, true, ::formatSizingRule)
        return "constraints=[H:$h, V:$v]"
    }

    private fun formatSizingRule(rule: SizingRule): String = when (rule) {
        is SizingRule.HUG -> "HUG"
        is SizingRule.FILL -> {
            val fraction = formatAxis(rule.fraction, 1f, false)
            if (fraction != null) "FILL(fraction=$fraction)" else "FILL"
        }
        is SizingRule.FIXED -> formatValue(rule.measure, true, ::formatDimension) ?: "unknown"
    }

    private fun formatSpacing(spacing: IrValue<Spacing>, verbose: Boolean): String? {
        if (!verbose && spacing == IrValue.Known(Spacing.Uniform())) return null
        return formatValue(spacing, verbose, ::formatSpacingValue)?.let { "spacing=$it" }
    }

    private fun formatSpacingValue(spacing: Spacing): String = when (spacing) {
        is Spacing.Uniform -> "${spacing.valueDp.formatClean()}dp"
        is Spacing.Variable -> "[${spacing.valuesDp.joinToString(", ") { it?.let { gap -> "${gap.formatClean()}dp" } ?: "unknown" }}]"
        is Spacing.Token -> formatDimension(spacing.token)
        is Spacing.WithSpacers -> spacing.gaps.mapIndexed { index, contributions ->
            val distance = formatValue(spacing.gapDp(index), true) { "${it.formatClean()}dp" }
            val terms = contributions.joinToString(" + ") { "${it.dp.formatClean()}dp" }
            if (terms.isEmpty()) distance else "$distance (spacers: $terms)"
        }.joinToString(", ", "[", "]")
    }

    private fun formatDimension(value: DimensionValue): String = when (value) {
        is DimensionValue.Literal -> "${value.dp.formatClean()}dp"
        is DimensionValue.TokenRef -> {
            val dp = formatValue(value.valueDp, true) { "${it.formatClean()}dp" }
            val suggestion = if (value.suggestedDp != null) ", suggested=${value.suggestedDp.formatClean()}dp" else ""
            "${value.name} ($dp$suggestion)"
        }
    }

    /**
     * Formats padding as a single value, paired axes, or four separate edges.
     */
    private fun formatPadding(padding: IrValue<PaddingValues>, verbose: Boolean): String? {
        if (!verbose && padding == IrValue.Known(PaddingValues())) return null
        return formatValue(padding, verbose) { value ->
            val start = formatPaddingEdge(value, PaddingEdge.START)
            val top = formatPaddingEdge(value, PaddingEdge.TOP)
            val end = formatPaddingEdge(value, PaddingEdge.END)
            val bottom = formatPaddingEdge(value, PaddingEdge.BOTTOM)
            when {
                value.isUniform -> start
                value.isSymmetric -> "[H:$start, V:$top]"
                else -> "[L:$start, T:$top, R:$end, B:$bottom]"
            }
        }
    }

    private fun formatPaddingEdge(padding: PaddingValues, edge: PaddingEdge): String {
        val baseLiteral = padding.baseLiteralDp(edge)
        val terms = padding.contributions[edge].orEmpty().mapNotNull { formatValue(it, false, ::formatDimension) }
        return if (terms.isEmpty() || baseLiteral != 0f) {
            (listOf("${baseLiteral.formatClean()}dp") + terms).joinToString(" + ")
        } else terms.joinToString(" + ")
    }

    /**
     * Formats a node's background and corner shape for the ASCII dump.
     */
    private fun formatStyle(style: StyleProperties, verbose: Boolean): String? {
        val parts = mutableListOf<String>()

        formatValue(style.background, verbose) { bg ->
            when (bg) {
                is BackgroundStyle.Solid -> {
                    val alpha = formatValue(bg.alphaOverride, verbose) { it.formatClean() }
                    formatColor(bg.color) + if (alpha == null) "" else " alphaOverride=$alpha"
                }
                is BackgroundStyle.Gradient -> "gradient(${bg.orientation})"
            }
        }?.let { parts.add("bg=$it") }

        if (verbose || style.cornerRadius.knownValue()?.isZero != true) {
            formatValue(style.cornerRadius, verbose) { corner ->
                when {
                    corner.isCircular -> "Circle"
                    corner.isUniform -> formatValue(corner.topStartDp, true) { "${it.formatClean()}dp" }.orEmpty()
                    else -> listOf(corner.topStartDp, corner.topEndDp, corner.bottomEndDp, corner.bottomStartDp)
                        .joinToString(", ", "[", "]") { formatValue(it, true) { dp -> "${dp.formatClean()}dp" }.orEmpty() }
                }
            }?.let { parts.add("corner=$it") }
        }
        formatValue(style.border, verbose) { border ->
            val width = formatValue(border.widthDp, true) { "${it.formatClean()}dp" }
            val color = formatValue(border.color, true, ::formatColor)
            "$width $color"
        }?.let { parts.add("border=$it") }
        formatValue(style.elevationDp, verbose) { "${it.formatClean()}dp" }?.let { parts.add("elevation=$it") }

        return if (parts.isNotEmpty()) parts.joinToString(" ") else null
    }

    // Show a hex color or a color name with any known light and dark values.
    private fun formatColor(color: ColorValue): String = when (color) {
        is ColorValue.Literal -> color.hex
        is ColorValue.TokenRef -> {
            val light = formatValue(color.resolvedHex, true)
            val dark = formatValue(color.resolvedDarkHex, true)
            "${color.name} (light=$light, dark=$dark)"
        }
    }

    private fun <T : Any> formatAxis(value: IrValue<T>, default: T, verbose: Boolean): String? =
        if (!verbose && value == IrValue.Known(default)) null else formatValue(value, verbose)

    /**
     * Renders a known value with the supplied formatter and includes any reason for an unknown value.
     * Absent values are shown only in verbose output.
     */
    private fun <T : Any> formatValue(
        irValue: IrValue<T>,
        verbose: Boolean,
        render: (T) -> String = { it.toString() }
    ): String? = when (irValue) {
        is IrValue.Known -> render(irValue.value)
        is IrValue.Unknown -> irValue.reason?.let { "unknown ($it)" } ?: "unknown"
        IrValue.Absent -> if (verbose) "absent" else null
    }

    /**
     * Renders width or height bounds as `[min=40dp, max=absent]`, or `null` when the node has none
     * and [verbose] is off.
     *
     * @param minBound Lower bound, e.g. from `heightIn(min = 40.dp)`.
     * @param maxBound Upper bound, e.g. from `widthIn(max = 280.dp)`.
     * @param verbose Whether absent bounds are shown.
     */
    private fun formatBounds(minBound: IrValue<DimensionValue>, maxBound: IrValue<DimensionValue>, verbose: Boolean): String? {
        if (!verbose && minBound == IrValue.Absent && maxBound == IrValue.Absent) return null
        val min = formatValue(minBound, true, ::formatDimension)
        val max = formatValue(maxBound, true, ::formatDimension)
        return "[min=$min, max=$max]"
    }

    private fun Float.formatClean(): String =
        if (this % 1f == 0f) this.toInt().toString() else this.toString()

    /** A quoted text such as `"Title"`, which may itself contain the word unknown. */
    private val QUOTED_TEXT = Regex(""""(?:[^"\\]|\\.)*"""")

    /** An unknown value with its optional reason, e.g. `unknown (Font size could not be read)`. */
    private val UNKNOWN_VALUE = Regex("""\bunknown(?: \([^)]*\))?|\bUNKNOWN(?:: [^\]]*)?""")

    private const val ANSI_RESET = "\u001B[0m"
    private const val ANSI_CYAN = "\u001B[36m"
    private const val ANSI_MAGENTA = "\u001B[35m"
    private const val ANSI_YELLOW = "\u001B[33m"
}

/**
 * Extension function rendering this [LayoutNode] as an ASCII tree.
 *
 * @param verbose When true, includes default zero metrics.
 * @param ansiEnabled When true, colours the tree for a terminal.
 */
fun LayoutNode.toAsciiTree(verbose: Boolean = false, ansiEnabled: Boolean = false): String =
    AsciiTreePrinter.render(this, verbose, ansiEnabled)
