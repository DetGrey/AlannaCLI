package alanna.core.ir.transform

import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.DimensionValue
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
import alanna.core.ir.map
import kotlin.math.roundToInt

/**
 * Granularity options for deterministic subpixel rounding (FR-08).
 *
 * @property stepDp The step increment in density-independent pixels (dp).
 */
enum class RoundingGranularity(val stepDp: Float) {
    /**
     * Rounds values to the nearest 1.0 dp (standard Material / Android dp grid).
     */
    ONE_DP(1.0f),

    /**
     * Rounds values to the nearest 0.5 dp (preserves half-dp precision).
     */
    HALF_DP(0.5f)
}

/**
 * Deterministically rounds a finite floating-point dp value to the nearest positive [stepDp]
 * increment using half-up semantics (`roundToInt`), normalizing negative zero (`-0.0f`) to `0.0f`.
 *
 * @throws IllegalArgumentException If the receiver is non-finite (`NaN`/`Infinity`) or [stepDp] is non-finite / `<= 0f`.
 */
fun Float.roundToDp(stepDp: Float = RoundingGranularity.ONE_DP.stepDp): Float {
    require(this.isFinite()) { "Cannot round non-finite dp value: $this" }
    require(stepDp.isFinite() && stepDp > 0f) { "Rounding stepDp must be finite and positive, got: $stepDp" }
    val rounded = (this / stepDp).roundToInt() * stepDp
    return if (rounded == 0f) 0f else rounded
}

/**
 * Immutable Parr Pattern 15 Tree Rewriter that eliminates floating-point subpixel artifacts
 * across the IR tree (FR-08, NFR-06, NFR-07).
 *
 * Rounds container spacing, 4-edge padding, `SizingRule.FIXED` dimensions, corner radii,
 * and visual style properties deterministically, returning a new normalized [LayoutNode] tree.
 * Thin borders (`widthDp < 2.0f`) preserve 0.5 dp granularity so hairline strokes are not lost.
 */
fun LayoutNode.roundSubpixels(
    granularity: RoundingGranularity = RoundingGranularity.ONE_DP
): LayoutNode {
    val step = granularity.stepDp
    return when (this) {
        is ContainerNode -> copy(
            spacing = spacing.map { it.roundSubpixels(step) },
            padding = padding.map { it.roundSubpixels(step) },
            scroll = scroll?.copy(contentInsets = scroll.contentInsets.map { it.roundSubpixels(step) }),
            margin = margin.map { it.roundSubpixels(step) },
            flow = flow?.copy(lineSpacing = flow.lineSpacing.map { it.roundSubpixels(step) }),
            constraints = constraints.roundSubpixels(step),
            style = style.roundSubpixels(step),
            children = children.map { it.roundSubpixels(granularity) }
        )

        is TextNode -> copy(
            constraints = constraints.roundSubpixels(step),
            style = style.roundSubpixels(step)
        )

        is LeafNode -> copy(
            constraints = constraints.roundSubpixels(step),
            style = style.roundSubpixels(step)
        )

        is ChoiceNode -> copy(
            constraints = constraints.roundSubpixels(step),
            style = style.roundSubpixels(step),
            branches = branches.map { branch ->
                branch.copy(nodes = branch.nodes.map { it.roundSubpixels(granularity) })
            }
        )

        is RepeatNode -> copy(
            constraints = constraints.roundSubpixels(step),
            style = style.roundSubpixels(step),
            nodes = nodes.map { it.roundSubpixels(granularity) }
        )
    }
}

private fun Spacing.roundSubpixels(stepDp: Float): Spacing = when (this) {
    is Spacing.Uniform -> Spacing.Uniform(valueDp.roundToDp(stepDp))
    is Spacing.Variable -> Spacing.Variable(valuesDp.map { it?.roundToDp(stepDp) })
    is Spacing.Token -> Spacing.Token(token.roundSubpixels(stepDp))
    is Spacing.WithSpacers -> copy(
        base = base.map { it.roundSubpixels(stepDp) },
        gaps = gaps.map { gap -> gap.map { it.copy(dp = it.dp.roundToDp(stepDp)) } }
    )
}

private fun PaddingValues.roundSubpixels(stepDp: Float): PaddingValues = copy(
    topDp = topDp.roundToDp(stepDp),
    startDp = startDp.roundToDp(stepDp),
    bottomDp = bottomDp.roundToDp(stepDp),
    endDp = endDp.roundToDp(stepDp),
    contributions = contributions.mapValues { (_, terms) -> terms.map { it.map { dim -> dim.roundSubpixels(stepDp) } } }
)

private fun SizingConstraints.roundSubpixels(stepDp: Float): SizingConstraints = copy(
    horizontal = horizontal.map { it.roundSubpixels(stepDp) },
    vertical = vertical.map { it.roundSubpixels(stepDp) },
    offset = offset.map { it.roundSubpixels(stepDp) },
    minHeight = minHeight.map { it.roundSubpixels(stepDp) },
    maxHeight = maxHeight.map { it.roundSubpixels(stepDp) },
    minWidth = minWidth.map { it.roundSubpixels(stepDp) },
    maxWidth = maxWidth.map { it.roundSubpixels(stepDp) }
)

private fun LayoutOffset.roundSubpixels(stepDp: Float): LayoutOffset = copy(
    x = x.map { it.roundSubpixels(stepDp) },
    y = y.map { it.roundSubpixels(stepDp) }
)

private fun SizingRule.roundSubpixels(stepDp: Float): SizingRule = when (this) {
    is SizingRule.FIXED -> copy(measure = measure.map { it.roundSubpixels(stepDp) })
    is SizingRule.FILL -> this
    SizingRule.HUG -> this
}

private fun DimensionValue.roundSubpixels(stepDp: Float): DimensionValue = when (this) {
    is DimensionValue.Literal -> copy(dp = dp.roundToDp(stepDp))
    is DimensionValue.TokenRef -> roundSubpixels(stepDp)
}

private fun DimensionValue.TokenRef.roundSubpixels(stepDp: Float): DimensionValue.TokenRef = copy(
    resolvedDp = resolvedDp.map { it.roundToDp(stepDp) },
    suggestedDp = suggestedDp?.roundToDp(stepDp)
)

private fun CornerRadius.roundSubpixels(stepDp: Float): CornerRadius =
    if (isCircular) this else copy(
        topStartDp = topStartDp.map { it.roundToDp(stepDp) },
        topEndDp = topEndDp.map { it.roundToDp(stepDp) },
        bottomEndDp = bottomEndDp.map { it.roundToDp(stepDp) },
        bottomStartDp = bottomStartDp.map { it.roundToDp(stepDp) }
    )

private fun StyleProperties.roundSubpixels(stepDp: Float): StyleProperties = copy(
    cornerRadius = cornerRadius.map { it.roundSubpixels(stepDp) },
    border = border.map { it.roundSubpixels(stepDp) },
    elevationDp = elevationDp.map { it.roundToDp(stepDp) }
)

private fun BorderStroke.roundSubpixels(stepDp: Float): BorderStroke {
    // Preserve 0.5 dp precision for thin hairline borders (< 2.0 dp)
    return copy(widthDp = widthDp.map { width ->
        val effectiveStep = if (width in 0f..<2f) minOf(stepDp, RoundingGranularity.HALF_DP.stepDp) else stepDp
        width.roundToDp(effectiveStep)
    })
}
