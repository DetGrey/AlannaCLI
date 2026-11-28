package alanna.diff.rules

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.knownValue
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.compareKnown
import alanna.diff.engine.formatDp
import java.util.Locale

/**
 * Rule 2: Spacing, Padding, and Scroll Content Insets Tolerance Evaluator (FR-08, NFR-03, NFR-07).
 *
 * Validates matched `(figma, compose)` [ContainerNode] pairs using the configurable dp tolerance
 * from [ValidationContext.toleranceDp] (default ±1.0 dp):
 * 1. **Child spacing:** Compares container gaps via [Spacing.gapDp] across `Uniform`, `Variable`,
 *    `Token`, and `WithSpacers`, skipping non-scrollable 0–1 child containers when both sides use
 *    uniform/token spacing and attributing mismatches to `SpacerContribution` or `spacingLocations`.
 * 2. **Edge padding:** Compares all four [PaddingEdge] values via [PaddingValues.effectiveDp],
 *    attributing mismatches to `paddingLocations`.
 * 3. **Scrollable content insets:** Reconciles `scrollContentInsets` (`LazyColumn`/`LazyRow`
 *    `contentPadding`) separately when Figma provides them, or adds them to `compose.padding`
 *    when Figma models outer+inner insets directly inside `figma.padding`.
 */
class SpacingToleranceRule : LayoutValidationRule {

    override val ruleId: String = RULE_ID

    /**
     * Evaluates spacing, edge padding, and scroll content inset conformance for a matched node pair.
     *
     * Non-container pairs are ignored and produce an empty diagnostic list.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context providing dp tolerance and parent metadata.
     * @return Deterministic list of spacing and padding diagnostics for this container pair.
     */
    override fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic> {
        if (figma !is ContainerNode || compose !is ContainerNode) {
            return emptyList()
        }

        return buildList {
            validateSpacing(figma, compose, context, this)
            validatePaddingAndScrollInsets(figma, compose, context, this)
        }
    }

    /**
     * Compares inter-child container spacing when both sides provide [IrValue.Known] values.
     */
    private fun validateSpacing(
        figma: ContainerNode,
        compose: ContainerNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (hasIntermediateResidualSpacer(compose)) {
            return
        }
        val (figmaSpacing, composeSpacing) = compareKnown(figma.spacing, compose.spacing) ?: return
        if (isUniformSpacing(figmaSpacing) && isUniformSpacing(composeSpacing)) {
            if (!hasVisibleGaps(figma, compose)) {
                return
            }
            compareSpacingGap(
                figma = figma,
                compose = compose,
                figmaSpacing = figmaSpacing,
                composeSpacing = composeSpacing,
                gapIndex = 0,
                includeGapIndexInMessage = false,
                context = context,
                diagnostics = diagnostics
            )
            return
        }

        // TODO: Flag surplus trailing gaps when Variable/WithSpacers gap counts differ between Figma and Compose.
        val gapCount = resolveGapCount(figmaSpacing, composeSpacing)
        for (gapIndex in 0 until gapCount) {
            compareSpacingGap(
                figma = figma,
                compose = compose,
                figmaSpacing = figmaSpacing,
                composeSpacing = composeSpacing,
                gapIndex = gapIndex,
                includeGapIndexInMessage = true,
                context = context,
                diagnostics = diagnostics
            )
        }
    }

    /**
     * Evaluates a single spacing gap at [gapIndex] against [ValidationContext.toleranceDp].
     */
    private fun compareSpacingGap(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaSpacing: Spacing,
        composeSpacing: Spacing,
        gapIndex: Int,
        includeGapIndexInMessage: Boolean,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val mismatch = findDpMismatch(
            expected = figmaSpacing.gapDp(gapIndex),
            actual = composeSpacing.gapDp(gapIndex),
            context = context
        ) ?: return

        val expectedDp = formatDp(mismatch.expectedDp)
        val actualDp = formatDp(mismatch.actualDp)
        val message = if (includeGapIndexInMessage) {
            "Expected $expectedDp spacing at gap $gapIndex, found $actualDp."
        } else {
            "Expected $expectedDp spacing, found $actualDp."
        }
        val location = resolveSpacingLocation(compose, composeSpacing, gapIndex)

        diagnostics.add(
            LayoutDiagnostic(
                ruleId = SPACING_MISMATCH,
                severity = DiagnosticSeverity.ERROR,
                message = message,
                expected = expectedDp,
                actual = actualDp,
                sourceLocation = location
            ).withNodes(figma, compose)
        )
    }

    /**
     * Reconciles container edge padding and scrollable `scrollContentInsets` against Figma padding.
     */
    private fun validatePaddingAndScrollInsets(
        figma: ContainerNode,
        compose: ContainerNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (compareKnown(figma.scrollContentInsets, compose.scrollContentInsets) != null) {
            validatePaddingEdges(
                figma = figma,
                compose = compose,
                figmaPadding = figma.padding,
                composePadding = compose.padding,
                isScrollInset = false,
                context = context,
                diagnostics = diagnostics
            )
            // TODO: Extract per-edge SourceLocation for LazyList contentPadding in LazyListHandler for finer-grained hyperlinks.
            validatePaddingEdges(
                figma = figma,
                compose = compose,
                figmaPadding = figma.scrollContentInsets,
                composePadding = compose.scrollContentInsets,
                isScrollInset = true,
                context = context,
                diagnostics = diagnostics
            )
            return
        }

        if (compose.isScrollable && figma.scrollContentInsets is IrValue.Absent) {
            when (val composeScroll = compose.scrollContentInsets) {
                is IrValue.Known -> {
                    val combinedComposePadding = combineComposePaddingWithScrollInsets(compose.padding, composeScroll)
                    validatePaddingEdges(
                        figma = figma,
                        compose = compose,
                        figmaPadding = figma.padding,
                        composePadding = combinedComposePadding,
                        isScrollInset = false,
                        context = context,
                        diagnostics = diagnostics
                    )
                }
                is IrValue.Absent -> validatePaddingEdges(
                    figma = figma,
                    compose = compose,
                    figmaPadding = figma.padding,
                    composePadding = compose.padding,
                    isScrollInset = false,
                    context = context,
                    diagnostics = diagnostics
                )
                // Unreadable dynamic contentPadding makes the total effective inset unknown (NFR-07).
                is IrValue.Unknown -> return
            }
            return
        }

        validatePaddingEdges(
            figma = figma,
            compose = compose,
            figmaPadding = figma.padding,
            composePadding = compose.padding,
            isScrollInset = false,
            context = context,
            diagnostics = diagnostics
        )
    }

    /**
     * Compares all four [PaddingEdge]s in deterministic order via [PaddingValues.effectiveDp],
     * ignoring edge deltas within [ValidationContext.toleranceDp] and skipping [IrValue.Unknown] edges.
     */
    private fun validatePaddingEdges(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaPadding: IrValue<PaddingValues>,
        composePadding: IrValue<PaddingValues>,
        isScrollInset: Boolean,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val (figmaKnownPadding, composeKnownPadding) = compareKnown(figmaPadding, composePadding) ?: return

        val (leadingEdge, trailingEdge) = primaryPaddingEdges(compose)
        val skipLeading = !isScrollInset && leadingEdge != null && isResidualSpacer(compose.children.firstOrNull())
        val skipTrailing = !isScrollInset && trailingEdge != null && isResidualSpacer(compose.children.lastOrNull())

        val kindLabel = if (isScrollInset) "scroll content inset" else "padding"
        for (edge in PaddingEdge.entries) {
            if ((skipLeading && edge == leadingEdge) || (skipTrailing && edge == trailingEdge)) {
                continue
            }
            val mismatch = findDpMismatch(
                expected = figmaKnownPadding.effectiveDp(edge),
                actual = composeKnownPadding.effectiveDp(edge),
                context = context
            ) ?: continue

            val expectedDp = formatDp(mismatch.expectedDp)
            val actualDp = formatDp(mismatch.actualDp)
            val edgeLabel = edge.name.lowercase(Locale.ROOT)
            val location = resolvePaddingLocation(compose, edge, isScrollInset)

            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = paddingRuleId(edge, isScrollInset),
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected $expectedDp $edgeLabel $kindLabel, found $actualDp.",
                    expected = expectedDp,
                    actual = actualDp,
                    sourceLocation = location
                ).withNodes(figma, compose)
            )
        }
    }

    private fun combineComposePaddingWithScrollInsets(
        composePadding: IrValue<PaddingValues>,
        composeScroll: IrValue.Known<PaddingValues>
    ): IrValue<PaddingValues> = when (composePadding) {
        is IrValue.Known -> IrValue.Known(composePadding.value + composeScroll.value)
        IrValue.Absent -> composeScroll
        is IrValue.Unknown -> composePadding
    }

    private fun isUniformSpacing(spacing: Spacing): Boolean =
        spacing is Spacing.Uniform || spacing is Spacing.Token

    /**
     * Guards against false positives on 1-child Figma AutoLayout frames/buttons that retain default
     * `itemSpacing`, while still checking scrollable lists whose children may be a single template.
     */
    private fun hasVisibleGaps(figma: ContainerNode, compose: ContainerNode): Boolean =
        compose.isScrollable || figma.children.size > 1 || compose.children.size > 1

    private fun isResidualSpacer(node: LayoutNode?): Boolean =
        node is LeafNode && node.kind == LeafKind.SPACER

    private fun hasIntermediateResidualSpacer(compose: ContainerNode): Boolean {
        val children = compose.children
        val firstContent = children.indexOfFirst { !isResidualSpacer(it) }
        val lastContent = children.indexOfLast { !isResidualSpacer(it) }
        if (firstContent == -1 || firstContent >= lastContent) return false
        return (firstContent + 1 until lastContent).any { isResidualSpacer(children[it]) }
    }

    private fun primaryPaddingEdges(compose: ContainerNode): Pair<PaddingEdge?, PaddingEdge?> =
        when (compose.direction.knownValue()) {
            LayoutDirection.VERTICAL -> PaddingEdge.TOP to PaddingEdge.BOTTOM
            LayoutDirection.HORIZONTAL -> PaddingEdge.START to PaddingEdge.END
            LayoutDirection.STACK, null -> null to null
        }

    private fun resolveGapCount(figmaSpacing: Spacing, composeSpacing: Spacing): Int {
        val figmaCount = declaredGapCount(figmaSpacing)
        val composeCount = declaredGapCount(composeSpacing)
        return when {
            figmaCount != null && composeCount != null -> minOf(figmaCount, composeCount)
            figmaCount != null -> figmaCount
            composeCount != null -> composeCount
            else -> 0
        }
    }

    private fun declaredGapCount(spacing: Spacing): Int? = when (spacing) {
        is Spacing.Variable -> spacing.valuesDp.size
        is Spacing.WithSpacers -> spacing.gaps.size
        is Spacing.Uniform, is Spacing.Token -> null
    }

    private fun resolveSpacingLocation(
        compose: ContainerNode,
        composeSpacing: Spacing,
        gapIndex: Int
    ): SourceLocation? {
        if (composeSpacing is Spacing.WithSpacers) {
            // TODO: Preserve all Spacer source locations when multiple consecutive Spacers contribute to a single gap.
            val contributionLocation = composeSpacing.gaps.getOrNull(gapIndex)
                ?.firstNotNullOfOrNull { it.sourceLocation }
            if (contributionLocation != null) {
                return contributionLocation
            }
        }
        return compose.spacingLocations.getOrNull(gapIndex)
            ?: compose.spacingLocations.firstOrNull()
            ?: compose.sourceLocation
    }

    private fun resolvePaddingLocation(
        compose: ContainerNode,
        edge: PaddingEdge,
        isScrollInset: Boolean
    ): SourceLocation? {
        if (isScrollInset) {
            return compose.sourceLocation
        }
        // TODO: Consider reporting all modifier locations when multiple Modifier.padding calls contribute to the same edge.
        return compose.paddingLocations[edge]?.firstOrNull() ?: compose.sourceLocation
    }

    private fun paddingRuleId(edge: PaddingEdge, isScrollInset: Boolean): String {
        return if (isScrollInset) {
            when (edge) {
                PaddingEdge.TOP -> SCROLL_INSET_TOP_MISMATCH
                PaddingEdge.START -> SCROLL_INSET_START_MISMATCH
                PaddingEdge.BOTTOM -> SCROLL_INSET_BOTTOM_MISMATCH
                PaddingEdge.END -> SCROLL_INSET_END_MISMATCH
            }
        } else {
            when (edge) {
                PaddingEdge.TOP -> PADDING_TOP_MISMATCH
                PaddingEdge.START -> PADDING_START_MISMATCH
                PaddingEdge.BOTTOM -> PADDING_BOTTOM_MISMATCH
                PaddingEdge.END -> PADDING_END_MISMATCH
            }
        }
    }

    companion object {
        /** Unique identifier registering this rule in [CompositeRuleEngine]. */
        const val RULE_ID: String = "SPACING_TOLERANCE"

        /** Diagnostic ID emitted when inter-child spacing differs beyond dp tolerance. */
        const val SPACING_MISMATCH: String = "SPACING_MISMATCH"

        /** Diagnostic ID emitted when top padding differs beyond dp tolerance. */
        const val PADDING_TOP_MISMATCH: String = "PADDING_TOP_MISMATCH"

        /** Diagnostic ID emitted when start padding differs beyond dp tolerance. */
        const val PADDING_START_MISMATCH: String = "PADDING_START_MISMATCH"

        /** Diagnostic ID emitted when bottom padding differs beyond dp tolerance. */
        const val PADDING_BOTTOM_MISMATCH: String = "PADDING_BOTTOM_MISMATCH"

        /** Diagnostic ID emitted when end padding differs beyond dp tolerance. */
        const val PADDING_END_MISMATCH: String = "PADDING_END_MISMATCH"

        /** Diagnostic ID emitted when top scroll content inset differs beyond dp tolerance. */
        const val SCROLL_INSET_TOP_MISMATCH: String = "SCROLL_INSET_TOP_MISMATCH"

        /** Diagnostic ID emitted when start scroll content inset differs beyond dp tolerance. */
        const val SCROLL_INSET_START_MISMATCH: String = "SCROLL_INSET_START_MISMATCH"

        /** Diagnostic ID emitted when bottom scroll content inset differs beyond dp tolerance. */
        const val SCROLL_INSET_BOTTOM_MISMATCH: String = "SCROLL_INSET_BOTTOM_MISMATCH"

        /** Diagnostic ID emitted when end scroll content inset differs beyond dp tolerance. */
        const val SCROLL_INSET_END_MISMATCH: String = "SCROLL_INSET_END_MISMATCH"
    }
}
