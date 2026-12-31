package alanna.compose.parser.values

import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.toPrimary
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Result of parsing the arrangement argument of a Compose container.
 *
 * @property spacing Spacing between children, for example from `Arrangement.spacedBy(8.dp)`.
 * @property alignment Placement along the primary axis, for example from `Arrangement.Center`.
 */
data class ParsedArrangement(
    val spacing: IrValue<Spacing> = IrValue.Known(Spacing.Uniform(0f)),
    val alignment: IrValue<PrimaryAlignment> = IrValue.Known(PrimaryAlignment.START)
)

/**
 * Reads arrangements such as Arrangement.Center and Arrangement.spacedBy(8.dp).
 */
object ComposeArrangementParser {
    private const val ARRANGEMENT_OWNER = "androidx.compose.foundation.layout.Arrangement"
    private const val ABSOLUTE_ARRANGEMENT_OWNER = "$ARRANGEMENT_OWNER.Absolute"
    private val ARRANGEMENT_RECEIVERS = setOf(
        "Arrangement",
        ARRANGEMENT_OWNER,
        "Arrangement.Absolute",
        ABSOLUTE_ARRANGEMENT_OWNER
    )

    /**
     * Parses the arrangement argument for a `Column` or `Row`.
     *
     * @param call The call expression representing the container.
     * @param argumentName The Compose parameter to look for, such as `verticalArrangement`.
     * @param positionalIndex The zero-based argument position, if supported by the caller.
     * @param declarations Named values visible at the call, so `spacedBy(ItemGap)` can read `ItemGap = 8.dp`.
     * @return [ParsedArrangement] with spacing and primary-axis placement.
     */
    fun parse(
        call: KtCallExpression,
        argumentName: String,
        positionalIndex: Int? = null,
        declarations: Map<String, KtExpression> = emptyMap()
    ): ParsedArrangement {
        val axis = if (argumentName == "horizontalArrangement") LayoutDirection.HORIZONTAL else LayoutDirection.VERTICAL
        val argument = PsiExpressionUtils.findArgumentExpression(call, argumentName, positionalIndex)
        return parseArrangementExpression(argument, axis, declarations)
    }

    /**
     * Reads an arrangement constant or a `spacedBy` call along the given axis.
     * Keeps a readable gap even when the placement expression is unknown.
     *
     * @param expression The arrangement argument, e.g. `Arrangement.spacedBy(ItemGap)`.
     * @param axis The axis along which the arrangement places the children.
     * @param declarations Named values visible at the call, used to read a named gap.
     * @return [ParsedArrangement] with spacing and primary-axis placement.
     */
    internal fun parseArrangementExpression(
        expression: KtExpression?,
        axis: LayoutDirection,
        declarations: Map<String, KtExpression> = emptyMap()
    ): ParsedArrangement {
        if (expression == null) return ParsedArrangement()
        val arrangement = PsiExpressionUtils.resolveValue(expression, declarations)
        val gapCall = findSpacedByCall(arrangement)
        if (gapCall == null) {
            val position = parseArrangementAlignment(arrangement, axis, declarations)
            val spacing = when (position) {
                is IrValue.Unknown -> position
                // These arrangements share out the free space, so they declare no fixed gap.
                IrValue.Known(PrimaryAlignment.SPACE_BETWEEN),
                IrValue.Known(PrimaryAlignment.SPACE_AROUND),
                IrValue.Known(PrimaryAlignment.SPACE_EVENLY) -> IrValue.Absent
                else -> IrValue.Known(Spacing.Uniform())
            }
            return ParsedArrangement(spacing, position)
        }

        // Keep the gap even when the second argument does not tell us where to place the items.
        val (space, alignment) = extractSpacedByArguments(gapCall)
        return ParsedArrangement(
            spacing = extractSpacing(space, declarations).knownOrUnknown("Arrangement gap could not be read"),
            alignment = parseSpacedByAlignment(alignment, axis, declarations)
        )
    }

    /**
     * Reads spacing and placement between the lines of a flow layout on the given axis.
     * An unreadable arrangement can leave both values unknown. Without an arrangement, such as
     * `FlowRow { ... }` with no `verticalArrangement`, the lines are placed with no gap (0dp).
     *
     * @param expression The arrangement argument between lines.
     * @param axis The axis along which the lines are placed.
     * @param declarations Named values visible at the call, used to read a named gap.
     * @return [FlowLayout] with line spacing and placement.
     */
    internal fun parseFlowLines(
        expression: KtExpression?,
        axis: LayoutDirection,
        declarations: Map<String, KtExpression> = emptyMap()
    ): FlowLayout {
        if (expression == null) return FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(0f)))
        val arrangement = PsiExpressionUtils.resolveValue(expression, declarations)
        val gapCall = findSpacedByCall(arrangement)
        if (gapCall == null) {
            val position = parseArrangementAlignment(arrangement, axis, declarations)
            // A known arrangement like Center declares no fixed gap. An unreadable arrangement could.
            val spacing = if (position is IrValue.Known) IrValue.Absent else IrValue.Unknown("Flow line spacing could not be read")
            return FlowLayout(lineSpacing = spacing, lineArrangement = position)
        }

        val (space, alignment) = extractSpacedByArguments(gapCall)
        val spaceExpression = space?.let(KtPsiUtil::deparenthesize)
        // A gap computed by a call, e.g. `spacedBy(gap())`, cannot be read statically.
        val gap = if (spaceExpression != null && PsiExpressionUtils.extractCallExpression(spaceExpression) == null) {
            spaceExpression
        } else {
            null
        }
        return FlowLayout(
            lineSpacing = extractSpacing(gap, declarations).knownOrUnknown("Flow line spacing could not be read"),
            lineArrangement = parseSpacedByAlignment(alignment, axis, declarations)
        )
    }

    private fun findSpacedByCall(expression: KtExpression): KtCallExpression? {
        val expr = KtPsiUtil.deparenthesize(expression)
        val call = PsiExpressionUtils.extractCallExpression(expr) ?: return null
        if (PsiExpressionUtils.extractIdentifierName(call) != "spacedBy") return null
        if (expr is KtDotQualifiedExpression && expr.receiverExpression.text !in ARRANGEMENT_RECEIVERS) {
            return null
        }
        return call
    }

    /**
     * Maps an arrangement constant such as `Arrangement.Center`, `Arrangement.Bottom`, or
     * `Arrangement.Absolute.Left` to its position on [axis]. `Top` and `Bottom` only count on a
     * vertical axis; `Start`, `End`, and `Arrangement.Absolute.*` only count on a horizontal axis.
     */
    private fun parseArrangementAlignment(
        expression: KtExpression,
        axis: LayoutDirection,
        declarations: Map<String, KtExpression>
    ): IrValue<PrimaryAlignment> {
        val horizontal = axis == LayoutDirection.HORIZONTAL
        val constant = PsiExpressionUtils.resolveConstantName(expression, ARRANGEMENT_OWNER, declarations)
        val position = when (constant) {
            "Center" -> PrimaryAlignment.CENTER
            "SpaceBetween" -> PrimaryAlignment.SPACE_BETWEEN
            "SpaceAround" -> PrimaryAlignment.SPACE_AROUND
            "SpaceEvenly" -> PrimaryAlignment.SPACE_EVENLY
            if (horizontal) "Start" else "Top" -> PrimaryAlignment.START
            if (horizontal) "End" else "Bottom" -> PrimaryAlignment.END
            else -> if (horizontal) parseAbsoluteHorizontalAlignment(expression, declarations) else null
        }
        return position.knownOrUnknown("Arrangement position could not be read")
    }

    /**
     * Maps `Arrangement.Absolute.*` horizontal constants under LTR layout (`Left` -> `START`,
     * `Right` -> `END`, plus `Center`, `SpaceBetween`, `SpaceAround`, and `SpaceEvenly`).
     */
    private fun parseAbsoluteHorizontalAlignment(
        expression: KtExpression,
        declarations: Map<String, KtExpression>
    ): PrimaryAlignment? = when (PsiExpressionUtils.resolveConstantName(expression, ABSOLUTE_ARRANGEMENT_OWNER, declarations)) {
        "Left" -> PrimaryAlignment.START
        "Right" -> PrimaryAlignment.END
        "Center" -> PrimaryAlignment.CENTER
        "SpaceBetween" -> PrimaryAlignment.SPACE_BETWEEN
        "SpaceAround" -> PrimaryAlignment.SPACE_AROUND
        "SpaceEvenly" -> PrimaryAlignment.SPACE_EVENLY
        else -> null
    }

    /**
     * Maps the optional alignment in `Arrangement.spacedBy` to placement along the arrangement axis.
     * Uses the start of that axis when no alignment is supplied.
     */
    private fun parseSpacedByAlignment(
        expression: KtExpression?,
        axis: LayoutDirection,
        declarations: Map<String, KtExpression>
    ): IrValue<PrimaryAlignment> {
        if (expression == null) return IrValue.Known(PrimaryAlignment.START)
        val position = ComposeAlignmentParser.parseAxisAlignment(expression, axis, declarations)?.toPrimary()
        return position.knownOrUnknown("SpacedBy alignment could not be read")
    }

    private fun extractSpacedByArguments(call: KtCallExpression): Pair<KtExpression?, KtExpression?> {
        // In spacedBy(4.dp, Alignment.Bottom), the gap comes first and placement comes second.
        val space = PsiExpressionUtils.findArgumentExpression(call, "space", positionalIndex = 0)
        val alignment = PsiExpressionUtils.findArgumentExpression(call, "alignment", positionalIndex = 1)
        return space to alignment
    }

    /**
     * Reads a gap such as `8.dp`, a theme token, or a named value like `ItemGap` from [declarations].
     *
     * @param expression The gap expression.
     * @param declarations Named values visible at the call.
     * @return The gap as [Spacing], or `null` when it cannot be read.
     */
    internal fun extractSpacing(expression: KtExpression?, declarations: Map<String, KtExpression> = emptyMap()): Spacing? =
        when (val dimension = ComposeValueParser.extractDimension(expression, declarations)) {
            is DimensionValue.Literal -> Spacing.Uniform(dimension.dp)
            is DimensionValue.TokenRef -> Spacing.Token(dimension)
            null -> null
        }
}
