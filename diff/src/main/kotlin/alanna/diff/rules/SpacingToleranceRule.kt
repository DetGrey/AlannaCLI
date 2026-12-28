package alanna.diff.rules

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.isSpacer
import alanna.core.ir.knownValue
import alanna.core.ir.mergeWith
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.compareKnown
import alanna.diff.engine.formatDp
import alanna.diff.engine.isWithinDesignRounding
import java.util.Locale

/**
 * Rule 2: Spacing, Padding, and Scroll Content Insets Tolerance Evaluator (FR-08, NFR-03, NFR-07).
 *
 * Validates matched `(figma, compose)` [ContainerNode] pairs using the configurable dp tolerance
 * from `ValidationContext.toleranceDp` (default [ValidationContext.DEFAULT_TOLERANCE_DP]):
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
        val (figmaSpacing, composeSpacing) = context.compareOrNote("spacing", figma, compose, figma.spacing, compose.spacing) ?: return
        if (isUniformSpacing(figmaSpacing) && isUniformSpacing(composeSpacing)) {
            if (!hasVisibleGaps(figma, compose) || isSimulatedSpaceBetweenSpacing(figma, compose, figmaSpacing)) {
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
     * Evaluates a single spacing gap at [gapIndex] against `ValidationContext.toleranceDp`.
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
            context = context,
            property = if (includeGapIndexInMessage) "spacing at gap $gapIndex" else "spacing",
            figma = figma,
            compose = compose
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
        val comparesInsetsSeparately = compareKnown(figma.scrollContentInsets, compose.scrollContentInsets) != null
        val scrollPadding = compose.scrollContentInsets
        val composePadding = when {
            comparesInsetsSeparately || !hasInsetsDrawnAsPadding(figma, compose, context) -> compose.padding
            // Unreadable dynamic contentPadding makes the total effective inset unknown (NFR-07).
            scrollPadding is IrValue.Unknown -> {
                context.noteNotCompared(
                    "padding", scrollPadding.reason ?: "Scroll content padding is unknown", figma, compose
                )
                return
            }
            scrollPadding is IrValue.Known -> compose.padding.mergeWith(scrollPadding)
            else -> compose.padding
        }
        // An edge without a padding modifier points at `contentPadding` when that is part of the compared padding.
        val insetsLocation = if (composePadding == compose.padding) null else compose.scroll?.insetsLocation
        validatePaddingEdges(
            figma = figma,
            compose = compose,
            figmaPadding = figma.padding,
            composeInsets = ComposeInsets(composePadding, isScrollInset = false, insetsLocation),
            context = context,
            diagnostics = diagnostics
        )
        if (comparesInsetsSeparately) {
            validatePaddingEdges(
                figma = figma,
                compose = compose,
                figmaPadding = figma.scrollContentInsets,
                composeInsets = ComposeInsets(compose.scrollContentInsets, isScrollInset = true, compose.scroll?.insetsLocation),
                context = context,
                diagnostics = diagnostics
            )
        }
    }

    /**
     * Checks whether the design draws the `contentPadding` of a scrollable [compose] container as ordinary
     * padding, e.g. a frame with 16dp padding for `LazyColumn(contentPadding = PaddingValues(16.dp))`.
     */
    private fun hasInsetsDrawnAsPadding(figma: ContainerNode, compose: ContainerNode, context: ValidationContext): Boolean =
        compose.isScrollable && figma.scrollContentInsets is IrValue.Absent && !hasSeparateDesignContentFrame(figma, context)

    /**
     * The Compose padding of one comparison.
     *
     * @property padding Padding or scroll insets of the container, or both added together.
     * @property isScrollInset `true` when [padding] holds only the `contentPadding` of a scrollable container.
     * @property argumentLocation Where a `contentPadding` that is part of [padding] is written, if known.
     */
    private class ComposeInsets(
        val padding: IrValue<PaddingValues>,
        val isScrollInset: Boolean,
        val argumentLocation: SourceLocation?
    )

    /**
     * Compares all four [PaddingEdge]s in deterministic order via [PaddingValues.effectiveDp],
     * ignoring edge deltas within `ValidationContext.toleranceDp` and skipping [IrValue.Unknown] edges.
     */
    private fun validatePaddingEdges(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaPadding: IrValue<PaddingValues>,
        composeInsets: ComposeInsets,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val isScrollInset = composeInsets.isScrollInset
        val kindLabel = if (isScrollInset) "scroll content inset" else "padding"
        val (figmaKnownPadding, composeKnownPadding) =
            context.compareOrNote(kindLabel, figma, compose, figmaPadding, composeInsets.padding) ?: return

        val axis = LayoutAxis.of(compose.direction.knownValue())
        val leadingEdge = axis?.startEdge
        val trailingEdge = axis?.endEdge
        val skipLeading = !isScrollInset && leadingEdge != null && isResidualSpacer(compose.children.firstOrNull())
        val skipTrailing = !isScrollInset && trailingEdge != null && isResidualSpacer(compose.children.lastOrNull())

        for (edge in PaddingEdge.entries) {
            if ((skipLeading && edge == leadingEdge) || (skipTrailing && edge == trailingEdge)) {
                continue
            }
            val actualPadding = composeKnownPadding.effectiveDp(edge)
            val projectedSpacing = context.pair.sectionSpacing
            // The section gap replaces the top padding only when the Compose container pads the top edge alone.
            val usesSectionGap = !isScrollInset && edge == PaddingEdge.TOP &&
                PaddingEdge.entries.all { it == edge || composeKnownPadding.effectiveDp(it).knownValue() == 0f }
            val designGap = figma.id?.let { projectedSpacing?.designGapById?.get(it) }
            val expectedGap = if (usesSectionGap) designGap else null
            val mismatch = if (expectedGap != null && projectedSpacing != null) {
                val actualGap = actualPadding.knownValue()?.plus(projectedSpacing.composeListGapDp) ?: continue
                findDpMismatch(IrValue.Known(expectedGap), IrValue.Known(actualGap), context)
            } else {
                findDpMismatch(
                    figmaKnownPadding.effectiveDp(edge), actualPadding, context,
                    "${edge.name.lowercase(Locale.ROOT)} $kindLabel", figma, compose
                )
            } ?: continue

            val expectedDp = formatDp(mismatch.expectedDp)
            val actualDp = formatDp(mismatch.actualDp)
            val measurement = if (expectedGap != null) "gap before this section"
            else "${edge.name.lowercase(Locale.ROOT)} $kindLabel"
            val location = resolvePaddingLocation(compose, edge, composeInsets)

            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = if (expectedGap != null) SPACING_MISMATCH else paddingRuleId(edge, isScrollInset),
                    severity = DiagnosticSeverity.ERROR,
                    message = "Expected $expectedDp $measurement, found $actualDp.",
                    expected = expectedDp,
                    actual = actualDp,
                    sourceLocation = location
                ).withNodes(figma, compose)
            )
        }
    }

    /** Recognizes one plain grouping frame that carries content separately from the scroll viewport. */
    private fun hasSeparateDesignContentFrame(figma: ContainerNode, context: ValidationContext): Boolean {
        val content = figma.children.singleOrNull() as? ContainerNode ?: return false
        if (content.isOverlayOrScrollable) return false
        if (content.direction is IrValue.Unknown) return true
        val contentHints = context.run.matchHints.findDesignSection(content) ?: return false
        if (!contentHints.isUndecoratedFrame) return false
        val outerWidth = context.run.matchHints.findDesignSection(figma)?.widthDp ?: return false
        val innerWidth = contentHints.widthDp ?: return false
        return isWithinDesignRounding(outerWidth, innerWidth)
    }

    private fun isUniformSpacing(spacing: Spacing): Boolean =
        spacing is Spacing.Uniform || spacing is Spacing.Token

    /**
     * Returns `true` when Figma simulates `SPACE_BETWEEN` via a large fixed uniform `itemSpacing`
     * while Compose uses `Arrangement.SpaceBetween` or a weighted push child, see [isSimulatedSpaceBetween].
     * A design that uses `SPACE_BETWEEN` itself does not simulate it.
     */
    private fun isSimulatedSpaceBetweenSpacing(
        figma: ContainerNode,
        compose: ContainerNode,
        figmaSpacing: Spacing
    ): Boolean = figma.alignment.primary.knownValue() != PrimaryAlignment.SPACE_BETWEEN &&
        isSimulatedSpaceBetween(figmaSpacing, compose)

    /**
     * Guards against false positives on 1-child Figma AutoLayout frames/buttons that retain default
     * `itemSpacing`, while still checking scrollable lists whose children may be a single template.
     */
    private fun hasVisibleGaps(figma: ContainerNode, compose: ContainerNode): Boolean =
        compose.isScrollable || figma.children.size > 1 || compose.children.size > 1

    private fun isResidualSpacer(node: LayoutNode?): Boolean = node?.isSpacer == true

    private fun hasIntermediateResidualSpacer(compose: ContainerNode): Boolean {
        val children = compose.children
        val firstContent = children.indexOfFirst { !isResidualSpacer(it) }
        val lastContent = children.indexOfLast { !isResidualSpacer(it) }
        if (firstContent == -1 || firstContent >= lastContent) return false
        return (firstContent + 1 until lastContent).any { isResidualSpacer(children[it]) }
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

    /**
     * Returns the source location to report for a gap: the spacer that adds to it, then the
     * arrangement argument (the first entry in [ContainerNode.spacingLocations] when the code has
     * one), or the container itself.
     */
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
        return compose.spacingLocations.firstOrNull() ?: compose.sourceLocation
    }

    /**
     * Returns the source location to report for a padding edge: the first padding modifier on that edge,
     * then the `contentPadding` argument when it is part of the compared padding, or the container itself.
     */
    private fun resolvePaddingLocation(
        compose: ContainerNode,
        edge: PaddingEdge,
        composeInsets: ComposeInsets
    ): SourceLocation? {
        val fallback = composeInsets.argumentLocation ?: compose.sourceLocation
        if (composeInsets.isScrollInset) return fallback
        // TODO: Consider reporting all modifier locations when multiple Modifier.padding calls contribute to the same edge.
        return compose.paddingLocations[edge]?.firstOrNull() ?: fallback
    }

    /**
     * Returns the rule ID for a padding or scroll inset difference on [edge].
     */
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
