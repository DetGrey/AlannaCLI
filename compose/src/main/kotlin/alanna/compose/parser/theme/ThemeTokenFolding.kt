package alanna.compose.parser.theme

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutOffset
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.map

/**
 * Folds theme token references in an extracted IR tree into their resolved values, so a
 * dimension such as `AppTheme.dimens.medium` or a colour token carries its light and dark value
 * (FR-15, Rule 3).
 */
internal object ThemeTokenFolding {

    /**
     * Walks the IR tree, including each choice branch, and resolves theme colors and dimension tokens.
     */
    internal fun foldThemeTokens(
        node: LayoutNode,
        themeTokens: ThemeTokensMap,
        matchHints: ComposeMatchHintsBuilder?
    ): LayoutNode {
        val resolvedConstraints = foldConstraints(node.constraints, themeTokens)
        val replacement = when (node) {
            is ContainerNode -> node.copy(
                constraints = resolvedConstraints,
                style = foldStyle(node.style, themeTokens),
                spacing = foldSpacing(node.spacing, themeTokens),
                padding = foldPadding(node.padding, themeTokens),
                scroll = node.scroll?.let { it.copy(contentInsets = foldPadding(it.contentInsets, themeTokens)) },
                margin = foldPadding(node.margin, themeTokens),
                flow = node.flow?.let { foldFlow(it, themeTokens) },
                children = node.children.map { foldThemeTokens(it, themeTokens, matchHints) }
            )
            is TextNode -> node.copy(
                constraints = resolvedConstraints,
                style = foldStyle(node.style, themeTokens)
            )
            is LeafNode -> node.copy(
                constraints = resolvedConstraints,
                style = foldStyle(node.style, themeTokens)
            )
            is ChoiceNode -> node.copy(
                constraints = resolvedConstraints,
                style = foldStyle(node.style, themeTokens),
                branches = node.branches.map { branch ->
                    branch.copy(nodes = branch.nodes.map { foldThemeTokens(it, themeTokens, matchHints) })
                }
            )
            is RepeatNode -> node.copy(
                constraints = resolvedConstraints,
                style = foldStyle(node.style, themeTokens),
                nodes = node.nodes.map { foldThemeTokens(it, themeTokens, matchHints) }
            )
        }
        matchHints?.replaceNode(node, replacement)
        return replacement
    }

    /**
     * Resolves dimension tokens embedded in fixed sizing rules, coordinate offsets and height bounds.
     */
    private fun foldConstraints(constraints: SizingConstraints, themeTokens: ThemeTokensMap): SizingConstraints {
        if (themeTokens.dimensions.isEmpty()) return constraints
        val horizontal = constraints.horizontal.map { rule -> foldSizingRule(rule, themeTokens) }
        val vertical = constraints.vertical.map { rule -> foldSizingRule(rule, themeTokens) }
        val offset = constraints.offset.map { pos ->
            LayoutOffset(
                x = pos.x.map { foldDimension(it, themeTokens) },
                y = pos.y.map { foldDimension(it, themeTokens) }
            )
        }
        return constraints.copy(
            horizontal = horizontal,
            vertical = vertical,
            offset = offset,
            minHeight = constraints.minHeight.map { foldDimension(it, themeTokens) },
            maxHeight = constraints.maxHeight.map { foldDimension(it, themeTokens) },
            minWidth = constraints.minWidth.map { foldDimension(it, themeTokens) },
            maxWidth = constraints.maxWidth.map { foldDimension(it, themeTokens) }
        )
    }

    private fun foldSizingRule(rule: SizingRule, themeTokens: ThemeTokensMap): SizingRule = when (rule) {
        is SizingRule.FIXED -> rule.copy(measure = rule.measure.map { foldDimension(it, themeTokens) })
        is SizingRule.FILL, SizingRule.HUG -> rule
    }

    private fun foldSpacing(spacing: IrValue<Spacing>, themeTokens: ThemeTokensMap): IrValue<Spacing> {
        if (themeTokens.dimensions.isEmpty()) return spacing
        return spacing.map { value ->
            when (value) {
                is Spacing.Token -> Spacing.Token(themeTokens.resolveDimensionToken(value.token))
                is Spacing.WithSpacers -> value.copy(base = foldSpacing(value.base, themeTokens))
                is Spacing.Uniform, is Spacing.Variable -> value
            }
        }
    }

    /**
     * Resolves dimension tokens inside padding contributions with the theme's values.
     * Returns [padding] unchanged when the theme defines no dimensions.
     */
    private fun foldPadding(padding: IrValue<PaddingValues>, themeTokens: ThemeTokensMap): IrValue<PaddingValues> {
        if (themeTokens.dimensions.isEmpty()) return padding
        return padding.map { values ->
            if (values.contributions.isEmpty()) {
                values
            } else {
                values.copy(
                    contributions = values.contributions.mapValues { (_, list) ->
                        list.map { item -> item.map { foldDimension(it, themeTokens) } }
                    }
                )
            }
        }
    }

    private fun foldFlow(flow: FlowLayout, themeTokens: ThemeTokensMap): FlowLayout {
        if (themeTokens.dimensions.isEmpty()) return flow
        return flow.copy(lineSpacing = foldSpacing(flow.lineSpacing, themeTokens))
    }

    private fun foldDimension(dimension: DimensionValue, themeTokens: ThemeTokensMap): DimensionValue =
        if (dimension is DimensionValue.TokenRef) themeTokens.resolveDimensionToken(dimension) else dimension

    /**
     * Looks up light and dark theme colors for a known background or border.
     * Preserves the state of an unknown or absent background.
     */
    private fun foldStyle(style: StyleProperties, themeTokens: ThemeTokensMap): StyleProperties {
        val background = style.background.map { paint ->
            when (paint) {
                is BackgroundStyle.Solid -> paint.copy(color = themeTokens.resolveColor(paint.color))
                is BackgroundStyle.Gradient -> paint.copy(colors = paint.colors.map(themeTokens::resolveColor))
            }
        }

        val resolvedBorder = style.border.map { border ->
            border.copy(color = border.color.map(themeTokens::resolveColor))
        }

        return style.copy(background = background, border = resolvedBorder)
    }
}
