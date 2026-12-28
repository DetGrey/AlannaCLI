package alanna.diff.rules

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.hasPositiveWeight
import alanna.core.ir.isFullFill
import alanna.core.ir.knownValue
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ValidationContext
import alanna.diff.engine.filterVisualComposeNodes
import alanna.diff.engine.formatDecimal
import alanna.diff.engine.formatDp
import alanna.diff.engine.isPlainLayout
import alanna.diff.engine.isWithinDesignRounding
import alanna.diff.rules.SizingConstraintRule.Companion.HARDCODED_OFFSET_WARNING
import kotlin.math.abs

/**
 * Rule 3: Sizing Constraints, Weight, AspectRatio, and Hardcoded Offset Evaluator (FR-07, FR-08, NFR-07).
 *
 * Validates matched `(figma, compose)` [LayoutNode] pairs across four constraint aspects using
 * purely canonical IR semantics:
 * 1. **Horizontal & vertical sizing:** Compares `FILL`, `HUG`, and `FIXED` rules (interpreting
 *    Compose `Absent` as `FILL` when a `weight` is applied on the parent's primary axis, and
 *    otherwise implicit `HUG`, while silently skipping `IrValue.Unknown`). Compares fixed dp
 *    dimensions via [DimensionValue.valueDp] within `ValidationContext.toleranceDp`.
 * 2. **Layout weight:** Compares `LayoutWeight.value` and `LayoutWeight.fill` when both sides
 *    provide `Known` weights, and warns when a multi-child linear container uses unconditional
 *    primary-axis `FILL` without `Modifier.weight(...)`.
 * 3. **Aspect ratio:** Compares `constraints.aspectRatio` within [aspectRatioTolerance] when both
 *    sides are `IrValue.Known`.
 * 4. **Hardcoded coordinate offsets:** Emits [HARDCODED_OFFSET_WARNING] (`WARNING`) for static
 *    non-zero `Modifier.offset` / `Modifier.absoluteOffset` coordinates while ignoring `0dp`
 *    no-ops and dynamic lambda offsets (`IrValue.Unknown`).
 *
 * @property aspectRatioTolerance Allowed absolute delta for `aspectRatio` comparisons.
 */
class SizingConstraintRule(
    private val aspectRatioTolerance: Float = DEFAULT_ASPECT_RATIO_TOLERANCE
) : LayoutValidationRule {

    init {
        require(aspectRatioTolerance.isFinite() && aspectRatioTolerance >= 0f) {
            "Aspect ratio tolerance must be a finite non-negative value, but was $aspectRatioTolerance."
        }
    }

    override val ruleId: String = RULE_ID

    /**
     * Evaluates sizing constraints, weight, aspect ratio, and hardcoded coordinate offsets
     * for a matched node pair.
     *
     * @param figma Concrete Figma IR node.
     * @param compose Matched Compose IR node.
     * @param context Active validation context providing dp tolerance and enclosing parent metadata.
     * @return Deterministic list of sizing diagnostics for this node pair.
     */
    override fun evaluate(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext
    ): List<LayoutDiagnostic> = buildList {
        val axes = if (noteDrawingSizedImage(figma, compose, context)) emptyList() else LayoutAxis.entries
        for (axis in axes) {
            val start = size
            validateAxisSizing(figma, compose, axis, context, this)
            pointAtSizingModifier(this, start, compose, axis.sizeLocationOf(compose))
        }
        validateWeight(figma, compose, context, this)
        validateAspectRatio(figma, compose, context, this)
        validateHardcodedOffset(figma, compose, this)
        // TODO: Account for SizingConstraints.minimumInteractiveSizeDp (e.g. 48 dp from `Modifier.minimumInteractiveComponentSize()`) when comparing sizes. Figma has no matching field, so today it only stops wrapper folding.
    }

    /**
     * Evaluates horizontal or vertical [SizingRule] conformance for a matched node pair.
     */
    private fun validateAxisSizing(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (compareVectorIconBounds(figma, compose, axis, context, diagnostics)) return
        if (context.pair.compareTextInSharedSlot && axis == LayoutAxis.HORIZONTAL &&
            figma is TextNode && compose is TextNode &&
            figma.constraints.horizontal.knownValue() is SizingRule.FILL &&
            compose.constraints.horizontal == IrValue.Absent
        ) return
        if (axis == LayoutAxis.HORIZONTAL && isTextPlacedInBox(figma, compose, context)) return
        val figmaAxis = axis.sizingOf(figma)
        val composeAxis = axis.sizingOf(compose)
        // A direction change can invalidate inferred sizing. Explicit constraints stay comparable.
        if (composeAxis == IrValue.Absent && hasDifferentAutoLayoutDirection(figma, compose)) return
        if (isRootViewportSizingMatch(figma, compose, figmaAxis, composeAxis, context)) return
        val effectiveComposeAxis = resolveEffectiveComposeSizing(compose, composeAxis, axis, context)

        val (figmaRule, composeRule) =
            context.compareOrNote("${axis.label} sizing", figma, compose, figmaAxis, effectiveComposeAxis) ?: return
        val availableWidth = context.parent.composeMaxWidthDp
        val isBoundedPlacement = context.parent.isVerticalLazyList || context.run.matchHints.compose.isBottomBar(compose)
        if (axis == LayoutAxis.HORIZONTAL && isBoundedPlacement && availableWidth != null &&
            figmaRule is SizingRule.FIXED && composeRule is SizingRule.FILL &&
            composeRule.isFullFill
        ) {
            compareFixedMeasures(figma, compose, axis, figmaRule, SizingRule.FIXED(availableWidth), context, diagnostics)
            return
        }
        if (isScrollableViewportSizingMatch(compose, axis, figmaRule, composeRule, context)) return
        if (figmaRule == SizingRule.HUG &&
            composeRule is SizingRule.FILL &&
            axis.isPrimaryIn(context.parent.direction) &&
            compose.constraints.weight is IrValue.Known &&
            context.parent.figmaPrimaryAlignment.knownValue() == PrimaryAlignment.SPACE_BETWEEN
        ) {
            return
        }
        if (isImplicitHorizontalFillMatch(figma, compose, axis, figmaRule, composeRule, context.run.matchHints)) return
        if (isSimulatedSpaceBetweenHugVsFill(figma, compose, axis, figmaRule, composeRule)) return
        if (isMeasuredHugSize(figma, axis, figmaRule, composeRule, context)) return
        if (isFixedParentSpace(axis, figmaRule, composeRule, context)) return
        if (isWrapWidthText(figma, compose, axis, figmaRule, composeRule, context)) return
        if (isRemainingRowSpace(figma, compose, axis, figmaRule, composeRule, context)) return
        val hasBounds = axis.minBoundOf(compose) != IrValue.Absent || axis.maxBoundOf(compose) != IrValue.Absent
        if (figmaRule is SizingRule.FIXED && composeRule == SizingRule.HUG && hasBounds) {
            findBoundsMismatch(figma, compose, axis, figmaRule, context)?.let(diagnostics::add)
            return
        }
        when (figmaRule) {
            is SizingRule.FIXED if composeRule is SizingRule.FIXED ->
                compareFixedMeasures(figma, compose, axis, figmaRule, composeRule, context, diagnostics)

            is SizingRule.FILL if composeRule is SizingRule.FILL -> {
                // TODO: Handle SizingRule.FILL.fraction edge cases (e.g. fillMaxWidth(0.5f) vs. Figma full FILL) once Figma fractional sizing is modeled.
                return
            }

            is SizingRule.HUG if composeRule is SizingRule.HUG -> {
                if (axis == LayoutAxis.VERTICAL) compareTouchTargetHeight(figma, compose, context, diagnostics)
            }
            else -> {
                val expected = formatSizingRule(figmaRule)
                val actual = formatSizingRule(composeRule)
                diagnostics.add(axis.sizingMismatch(expected, actual, figma, compose))
            }
        }
    }

    /**
     * Moves the findings added from [start] on to the line of the modifier that sets the size, e.g.
     * `.height(40.dp)` on its own line below `Row(`. Findings that already point elsewhere keep
     * their line, and without such a modifier they stay on the composable call.
     */
    private fun pointAtSizingModifier(
        diagnostics: MutableList<LayoutDiagnostic>,
        start: Int,
        compose: LayoutNode,
        location: SourceLocation?
    ) {
        if (location == null) return
        for (index in start until diagnostics.size) {
            if (diagnostics[index].sourceLocation == compose.sourceLocation) {
                diagnostics[index] = diagnostics[index].copy(sourceLocation = location)
            }
        }
    }

    /**
     * Compares a fixed design size with a Compose size that follows its content within bounds, e.g.
     * `Modifier.widthIn(max = 80.dp)`, `Modifier.heightIn(min = 48.dp)` or the 40dp minimum height of a `Button`.
     * - A design size outside the bounds is reported: a 100dp design width against `widthIn(max = 80.dp)` gives
     *   `Expected FIXED(100dp), found HUG(max 80dp)`, and a 40dp design button against `heightIn(min = 48.dp)`
     *   gives `Expected FIXED(40dp), found HUG(min 48dp)`.
     * - A design height inside the bounds is compared with the height computed from the content, e.g.
     *   a `Button` with 8dp vertical padding and a 20sp line height is 40dp tall, so a 44dp design button
     *   gives `Expected FIXED(44dp), found HUG(40dp)`. This needs every design text to be on one line.
     * - A design width inside the bounds depends on the content, such as the width of a text, so it is not compared.
     * - When a bound or the content height cannot be read, the size is not compared.
     *
     * A size that is not compared is recorded in [context].
     *
     * @param figma Design node.
     * @param compose Compose node with at least one bound on [axis].
     * @param axis Axis being compared.
     * @param figmaRule Fixed design size on [axis].
     * @param context Context holding the tolerance and the record of values not compared.
     * @return A finding, or `null` when the sizes agree or cannot be compared.
     */
    private fun findBoundsMismatch(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule.FIXED,
        context: ValidationContext
    ): LayoutDiagnostic? {
        // A token that the theme pass could not resolve, e.g. `sizing.touchTarget`, has no dp value.
        val minBound = axis.minBoundOf(compose).resolveDp()
        val maxBound = axis.maxBoundOf(compose).resolveDp()
        val unknownBound = (minBound as? IrValue.Unknown) ?: (maxBound as? IrValue.Unknown)
        if (unknownBound != null) {
            val reason = unknownBound.reason ?: "A ${axis.sizeName} bound is unknown"
            context.noteNotCompared("${axis.label} sizing", reason, figma, compose)
            return null
        }
        val designDp = figmaRule.fixedDpOrNull() ?: return null
        val expected = formatSizingRule(figmaRule)
        if (isOutsideBounds(designDp, minBound.knownValue(), maxBound.knownValue(), context)) {
            val bounds = listOfNotNull(
                minBound.knownValue()?.let { "min ${formatDp(it)}" },
                maxBound.knownValue()?.let { "max ${formatDp(it)}" }
            )
            return axis.sizingMismatch(expected, "HUG(${bounds.joinToString(", ")})", figma, compose)
        }
        // Inside the bounds the content sets the height, e.g. 8 + 20 + 8 = 36dp, raised to 40dp.
        val contentDp = if (axis == LayoutAxis.VERTICAL) singleLineContentHeightDp(figma, compose, context) else null
        if (contentDp == null) {
            context.noteNotCompared(
                "${axis.label} sizing",
                "The Compose ${axis.sizeName} follows its content within the ${axis.sizeName} bounds, " +
                    "so the drawn ${axis.sizeName} is not known",
                figma,
                compose
            )
            return null
        }
        if (context.isWithinTolerance(designDp, contentDp)) return null
        return axis.sizingMismatch(expected, "HUG(${formatDp(contentDp)})", figma, compose)
    }

    /**
     * Returns `true` when [designDp] is below [minDp] or above [maxDp] by more than the tolerance.
     */
    private fun isOutsideBounds(designDp: Float, minDp: Float?, maxDp: Float?, context: ValidationContext): Boolean {
        val belowMin = minDp != null && designDp < minDp && !context.isWithinTolerance(designDp, minDp)
        val aboveMax = maxDp != null && designDp > maxDp && !context.isWithinTolerance(designDp, maxDp)
        return belowMin || aboveMax
    }

    /**
     * Returns the drawn height computed from the content of [compose], or `null` when it cannot be computed or a
     * design text wraps onto more lines.
     */
    private fun singleLineContentHeightDp(figma: LayoutNode, compose: LayoutNode, context: ValidationContext): Float? =
        ContentHeight.drawnHeightDp(compose)?.takeIf { ContentHeight.isSingleLineDesign(figma, context.run.matchHints) }

    /**
     * Compares the height of a design layer and a Compose container that both follow their content,
     * when a child's touch target makes the Compose container taller than its drawn content. A row
     * holding a `TextButton` drawn 40dp tall takes up 48dp, so it is reported against a 40dp design row:
     * `Expected vertical sizing HUG(40dp), found HUG(48dp)`. The button itself is still compared on its
     * drawn height. Containers without such a child are not compared on height.
     *
     * A height that cannot be computed is recorded in [context] as not compared.
     *
     * @param figma Design node that hugs its height.
     * @param compose Compose node that hugs its height.
     * @param context Context holding the design bounds, the tolerance and the record of values not compared.
     * @param diagnostics Output list for a finding.
     */
    private fun compareTouchTargetHeight(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (compose !is ContainerNode || !ContentHeight.hasTallerTouchTarget(compose)) return
        val bounds = context.run.matchHints.findDesignBounds(figma)
        val contentDp = singleLineContentHeightDp(figma, compose, context)
        if (bounds == null || contentDp == null) {
            context.noteNotCompared(
                "vertical sizing",
                "A child's touch target adds height, but the height of the content could not be computed",
                figma,
                compose
            )
            return
        }
        val designDp = bounds.height
        if (context.isWithinTolerance(designDp, contentDp)) return
        val expected = "HUG(${formatDp(designDp)})"
        diagnostics.add(LayoutAxis.VERTICAL.sizingMismatch(expected, "HUG(${formatDp(contentDp)})", figma, compose))
    }

    /**
     * Returns `true` when a filling design text and a hugging Compose text are drawn at the same place.
     * `Box(contentAlignment = Alignment.Center) { Text("Title", maxLines = 1) }` places its one-line text
     * in the middle of the box, as a design text that fills the frame with CENTER alignment does.
     *
     * @param figma Design node.
     * @param compose Compose node paired with [figma].
     * @param context Context holding the placement from the enclosing Compose box.
     * @return `true` when the FILL vs HUG difference does not move the text.
     */
    private fun isTextPlacedInBox(figma: LayoutNode, compose: LayoutNode, context: ValidationContext): Boolean {
        val placement = context.parent.composeTextPlacement ?: return false
        if (figma !is TextNode || compose !is TextNode) return false
        if (figma.constraints.horizontal.knownValue() !is SizingRule.FILL) return false
        val composeWidth = compose.constraints.horizontal
        if (composeWidth != IrValue.Absent && composeWidth.knownValue() != SizingRule.HUG) return false
        // A text that can wrap uses its own alignment, so it must agree with the box.
        if (compose.maxLines.knownValue() != 1 && compose.textAlign.knownValue() != placement) return false
        val designAlign = figma.textAlign.knownValue() ?: return false
        // Alanna compares left-to-right layouts, so a design text aligned left sits at `Alignment.Start`.
        return designAlign == placement || (placement == TextAlign.START && designAlign == TextAlign.LEFT)
    }

    /**
     * Returns `true` when a design layer that hugs its content measures the size that Compose fixes.
     * A design row that hugs a 44dp tall child is 44dp tall, the same as `Row(Modifier.height(44.dp))`.
     * The measured size comes from the layer's bounds in the design file.
     *
     * @param figma Design node.
     * @param axis Axis being compared.
     * @param figmaRule Design sizing on [axis].
     * @param composeRule Compose sizing on [axis].
     * @param context Context holding the design bounds and the tolerance.
     * @return `true` when HUG and the fixed size describe the same measured size.
     */
    private fun isMeasuredHugSize(
        figma: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule,
        context: ValidationContext
    ): Boolean {
        if (figmaRule != SizingRule.HUG || composeRule !is SizingRule.FIXED) return false
        val fixedDp = composeRule.fixedDpOrNull() ?: return false
        val bounds = context.run.matchHints.findDesignBounds(figma) ?: return false
        return context.isWithinTolerance(axis.lengthOf(bounds), fixedDp)
    }

    /**
     * Returns `true` when a fixed design size equals the measured space of its parent, so the design
     * layer fills that space as `Modifier.fillMaxWidth()` does. A 327dp wide layer in a 327dp wide list
     * frame is drawn the same as a filling Compose row. When the design parent has no bounds of its
     * own, e.g. a section of loose layers, a fixed width is compared with the width that the Compose
     * parent passes on to its children instead.
     *
     * @param axis Axis being compared.
     * @param figmaRule Design sizing on [axis].
     * @param composeRule Compose sizing on [axis].
     * @param context Context holding the parent's inner bounds, the Compose width and the tolerance.
     * @return `true` when FIXED and a full FILL describe the same size.
     */
    private fun isFixedParentSpace(
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule,
        context: ValidationContext
    ): Boolean {
        if (figmaRule !is SizingRule.FIXED || !canBeFullFill(composeRule)) return false
        val fixedDp = figmaRule.fixedDpOrNull() ?: return false
        val parent = context.parent.designBounds
        val spaceDp = when {
            parent != null -> axis.lengthOf(parent)
            // A section of loose layers has no frame of its own. A full-width Compose child in a
            // `Column` or `Box` is as wide as the width the column passes on, e.g. 375 - 2 * 16 = 343.
            axis == LayoutAxis.HORIZONTAL -> context.parent.composeMaxWidthDp ?: return false
            else -> return false
        }
        return isWithinDesignRounding(spaceDp, fixedDp)
    }

    /**
     * Returns `true` when a design text box with a fixed width and a hugging Compose text wrap at the
     * same width and start at the same edge. A hugging `Text` can grow up to the width its parent
     * passes on, so a long heading wraps there, as a 318dp design box does when the parent passes
     * 318dp. A start-aligned text then draws the same in both.
     *
     * @param figma Design node.
     * @param compose Compose node.
     * @param axis Axis being compared. Only the horizontal axis is checked.
     * @param figmaRule Design sizing on [axis].
     * @param composeRule Compose sizing on [axis].
     * @param context Context holding the Compose width and the tolerance.
     * @return `true` when the fixed width equals the Compose width and both texts start at the same edge.
     */
    private fun isWrapWidthText(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule,
        context: ValidationContext
    ): Boolean {
        if (axis != LayoutAxis.HORIZONTAL || figma !is TextNode || compose !is TextNode) return false
        if (figmaRule !is SizingRule.FIXED || composeRule != SizingRule.HUG) return false
        val fixedDp = figmaRule.fixedDpOrNull() ?: return false
        val availableDp = context.parent.composeMaxWidthDp ?: return false
        if (!isWithinDesignRounding(availableDp, fixedDp)) return false
        // In a left-to-right layout the start edge is the left edge.
        val designStarts = figma.textAlign.knownValue().let { it == null || it == TextAlign.START || it == TextAlign.LEFT }
        val composeStarts = compose.textAlign.knownValue().let { it == null || it == TextAlign.START || it == TextAlign.LEFT }
        return designStarts && composeStarts
    }

    /**
     * Returns `true` when a design child with a fixed width ends at the inner end edge of its row, and
     * the Compose child takes the rest of the row with `Modifier.weight(...)`. Both then fill the space
     * left after the siblings, e.g. a 242dp answer text after a 25dp indicator in a padded row.
     *
     * @param figma Design node.
     * @param compose Compose node.
     * @param axis Axis being compared. Only the horizontal axis is checked.
     * @param figmaRule Design sizing on [axis].
     * @param composeRule Compose sizing on [axis].
     * @param context Context holding the parent's inner bounds, the design bounds and the tolerance.
     * @return `true` when the fixed child reaches the row's inner end edge and the Compose child is weighted.
     */
    private fun isRemainingRowSpace(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule,
        context: ValidationContext
    ): Boolean {
        if (axis != LayoutAxis.HORIZONTAL || context.parent.direction.knownValue() != LayoutDirection.HORIZONTAL) return false
        if (figmaRule !is SizingRule.FIXED || composeRule !is SizingRule.FILL) return false
        if (compose.constraints.weight !is IrValue.Known) return false
        val parent = context.parent.designBounds ?: return false
        val own = context.run.matchHints.findDesignBounds(figma) ?: return false
        // In a left-to-right layout the row ends at its right edge.
        val endGap = parent.right - own.right
        return isWithinDesignRounding(endGap, 0f)
    }

    /** Checks whether both containers use known horizontal or vertical flows that disagree. */
    private fun hasDifferentAutoLayoutDirection(figma: LayoutNode, compose: LayoutNode): Boolean {
        if (figma !is ContainerNode || compose !is ContainerNode) return false
        val expected = figma.direction.knownValue() ?: return false
        val actual = compose.direction.knownValue() ?: return false
        return expected != actual && expected != LayoutDirection.STACK && actual != LayoutDirection.STACK
    }

    /**
     * Records the size as not compared when an `Image` has the size of the drawing inside the design's
     * icon frame. For example, "Home" is drawn 19x20dp in a 24x24dp frame, and the code is
     * `Image(painterResource(R.drawable.tab_home), null, Modifier.size(19.dp, 20.dp))`.
     *
     * The size is right when the image file is cropped to the drawing, but too small when the file holds
     * the whole frame, because the frame is then scaled down. The file is not read, so this cannot be
     * decided. An `Icon`, and an `Image` in any other size, is compared with the frame as usual.
     *
     * @param figma Design node, an icon that carries the size of its frame.
     * @param compose Compose node.
     * @param context Context with the design bounds, the tolerance and the record of values not compared.
     * @return `true` when the size was recorded as not compared.
     */
    private fun noteDrawingSizedImage(figma: LayoutNode, compose: LayoutNode, context: ValidationContext): Boolean {
        if ((figma as? LeafNode)?.kind != LeafKind.ICON || (compose as? LeafNode)?.kind != LeafKind.IMAGE) return false
        val drawing = context.run.matchHints.findDesignBounds(figma) ?: return false
        val drawingDp = listOf(drawing.width, drawing.height)
        val frameDp = LayoutAxis.entries.map { fixedDp(figma, it) ?: return false }
        val imageDp = LayoutAxis.entries.map { fixedDp(compose, it) ?: return false }
        fun isImageSize(size: List<Float>) = size.zip(imageDp).all { (expected, actual) -> abs(expected - actual) <= context.run.toleranceDp }

        if (isImageSize(frameDp) || !isImageSize(drawingDp)) return false
        val drawingLabel = drawingDp.joinToString(" x ", transform = ::formatDp)
        val frameLabel = frameDp.joinToString(" x ", transform = ::formatDp)
        context.noteNotCompared(
            "size",
            "The image has the size of the $drawingLabel drawing inside the $frameLabel icon frame, " +
                "but the image file was not read and may include the empty space of the frame",
            figma,
            compose
        )
        return true
    }

    /** Returns the single fixed dp size of [node] on [axis], or `null` when it has none. */
    private fun fixedDp(node: LayoutNode, axis: LayoutAxis): Float? {
        val fixed = axis.sizingOf(node).knownValue() as? SizingRule.FIXED ?: return null
        return if (fixed.possibleDp.isEmpty()) fixed.fixedDpOrNull() else null
    }

    /**
     * Checks raw Figma vector icon glyphs against a standard Compose icon box size using a simple
     * bounding-box range rather than pixel rendering.
     */
    private fun compareVectorIconBounds(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ): Boolean {
        if (figma !is LeafNode || compose !is LeafNode || figma.kind != LeafKind.ICON || compose.kind != LeafKind.ICON) {
            return false
        }
        val design = context.run.matchHints.findDesignSection(figma) ?: return false
        if (!design.isVectorDrawing) return false
        val designWidth = design.widthDp ?: return false
        val designHeight = design.heightDp ?: return false
        // An icon unwrapped from its Figma frame carries the frame size, for example `Icon/info` 20x20
        // around a 17dp glyph. That box is the intended icon size, so the normal exact comparison is used.
        val glyphAxisDp = if (axis == LayoutAxis.HORIZONTAL) designWidth else designHeight
        if (hasIconBoxSize(figma, axis, glyphAxisDp)) return false
        // The Compose parser gives `Icon` and the selection controls their Material size, so a leaf
        // without a fixed size has no size to compare.
        val composeDp = axis.sizingOf(compose).fixedDpOrNull() ?: return false

        val figmaMax = maxOf(designWidth, designHeight)
        val minBoxDp = (figmaMax - ValidationContext.DESIGN_ROUNDING_DP).coerceAtLeast(0f)
        val maxBoxDp = maxOf(
            figmaMax * VECTOR_ICON_BOX_MAX_RATIO + ValidationContext.DESIGN_ROUNDING_DP,
            MIN_STANDARD_ICON_BOX_DP + ValidationContext.DESIGN_ROUNDING_DP
        )
        if (composeDp in minBoxDp..maxBoxDp) {
            return true
        }

        val figmaAxisDp = if (axis == LayoutAxis.HORIZONTAL) designWidth else designHeight
        compareFixedMeasures(figma, compose, axis, SizingRule.FIXED(figmaAxisDp), SizingRule.FIXED(composeDp), context, diagnostics)
        return true
    }

    /**
     * Checks whether a Figma icon leaf carries a fixed icon-box size on [axis] that is larger than its
     * own glyph bounds. This happens when the leaf was unwrapped from an icon frame and took over the
     * frame size (for example a 20dp `Icon/info` frame around a 17dp vector). A size smaller than the
     * glyph comes from a layout wrapper rather than an icon frame, so the glyph range is kept.
     *
     * @param figma Figma icon leaf being compared.
     * @param axis Axis to inspect.
     * @param glyphAxisDp Glyph bounds of the vector on [axis], from the design section hints.
     * @return `true` when the leaf has a known fixed size larger than the glyph bounds plus
     *   [ValidationContext.DESIGN_ROUNDING_DP].
     */
    private fun hasIconBoxSize(
        figma: LeafNode,
        axis: LayoutAxis,
        glyphAxisDp: Float
    ): Boolean {
        val boxDp = axis.sizingOf(figma).fixedDpOrNull() ?: return false
        return boxDp > glyphAxisDp + ValidationContext.DESIGN_ROUNDING_DP
    }

    /**
     * Allows undecorated `HUG` Compose containers and `START`-aligned texts/rows to match Figma
     * `FILL` when their width is visually identical: an undecorated `Column` stretched by a
     * full-width child, an undecorated `START`-aligned `Text`, or an undecorated `START`-aligned `Row`.
     */
    private fun isImplicitHorizontalFillMatch(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule,
        matchHints: LayoutMatchHints
    ): Boolean {
        if (axis != LayoutAxis.HORIZONTAL || figmaRule !is SizingRule.FILL || composeRule != SizingRule.HUG) {
            return false
        }
        return when (compose) {
            is ContainerNode if compose.direction.knownValue() == LayoutDirection.VERTICAL &&
                !compose.isScrollable &&
                hasNoVisibleDecoration(compose, matchHints) -> hasFullWidthChild(compose.children)

            is TextNode if figma is TextNode &&
                hasNoVisibleDecoration(compose, matchHints) &&
                hasNoVisibleDecoration(figma, matchHints) -> {
                val align = compose.textAlign.knownValue()
                align == null || align == TextAlign.LEFT || align == TextAlign.START
            }

            is ContainerNode if figma is ContainerNode &&
                compose.direction.knownValue() == LayoutDirection.STACK &&
                !compose.isScrollable &&
                hasNoVisibleDecoration(compose, matchHints) &&
                hasNoVisibleDecoration(figma, matchHints) &&
                compose.children.singleOrNull() is TextNode -> {
                val text = compose.children.single() as TextNode
                val align = text.textAlign.knownValue()
                hasNoVisibleDecoration(text, matchHints) &&
                    (align == null || align == TextAlign.LEFT || align == TextAlign.START)
            }

            is ContainerNode if figma is ContainerNode &&
                compose.direction.knownValue() == LayoutDirection.HORIZONTAL &&
                !compose.isScrollable &&
                hasNoVisibleDecoration(compose, matchHints) &&
                hasNoVisibleDecoration(figma, matchHints) &&
                compose.children.none { it.constraints.weight != IrValue.Absent } -> {
                val figmaPrimary = figma.alignment.primary.knownValue()
                val composePrimary = compose.alignment.primary.knownValue()
                (figmaPrimary == null || figmaPrimary == PrimaryAlignment.START) &&
                    (composePrimary == null || composePrimary == PrimaryAlignment.START)
            }

            else -> false
        }
    }

    /**
     * Allows a Compose container with `FILL` and `SPACE_BETWEEN` (or a weighted push child) to
     * match a Figma `HUG` container that simulates `SPACE_BETWEEN` using a large (`>= 24dp`)
     * uniform `itemSpacing`.
     */
    private fun isSimulatedSpaceBetweenHugVsFill(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule
    ): Boolean {
        if (figma !is ContainerNode || compose !is ContainerNode) return false
        if (!axis.isPrimaryIn(figma.direction) || figmaRule != SizingRule.HUG || composeRule !is SizingRule.FILL) {
            return false
        }
        val gapDp = figma.spacing.knownValue()?.gapDp(0)?.knownValue() ?: return false
        if (!gapDp.isFinite() || gapDp < LARGE_SIMULATED_SPACE_BETWEEN_DP) return false
        if (compose.alignment.primary.knownValue() == PrimaryAlignment.SPACE_BETWEEN) return true
        val visualChildren = filterVisualComposeNodes(compose.children)
        return visualChildren.size >= 2 && visualChildren.any { it.hasPositiveWeight }
    }

    /**
     * Returns `true` when [node] carries no visual surface decoration (using `DesignSectionHints`
     * for Figma frames when available, and otherwise checking for absent background and border and
     * no rounded corners). Square corners, e.g. a Figma frame without `cornerRadius`, are no decoration.
     * Clipping and elevation are ignored, unlike in `StyleProperties.isUnset`.
     */
    private fun hasNoVisibleDecoration(node: LayoutNode, matchHints: LayoutMatchHints): Boolean {
        val hint = matchHints.findDesignSection(node)
        if (hint != null) return hint.isUndecoratedFrame
        // An unknown or absent radius counts as square, like a known radius of 0.
        val radius = node.style.cornerRadius.knownValue()
        val hasRoundedCorners = radius != null && !radius.isZero
        return node.style.background == IrValue.Absent &&
            node.style.border == IrValue.Absent &&
            !hasRoundedCorners
    }

    /**
     * Returns `true` when [children] (or any nested `RepeatNode` template) includes a full-width
     * `FILL` child that stretches an undecorated vertical `Column`.
     */
    private fun hasFullWidthChild(children: List<LayoutNode>): Boolean = children.any { child ->
        when (child) {
            is RepeatNode -> hasFullWidthChild(child.nodes)
            else -> {
                val horizontal = child.constraints.horizontal
                if (horizontal is IrValue.Unknown) {
                    true
                } else {
                    horizontal.knownValue()?.isFullFill == true
                }
            }
        }
    }
    /**
     * Allows screen-root Compose containers to conform to root viewport artboards:
     * - Figma `FIXED` viewport bounds accept Compose `FILL` or omitted axis sizing.
     * - Figma `HUG` artboards accept Compose `FILL` only when Compose explicitly fills both
     *   horizontal and vertical viewport axes, e.g. `Scaffold` or `Modifier.fillMaxSize()`.
     *
     * @param figma Root Figma node being evaluated.
     * @param compose Root Compose node being evaluated.
     * @param figmaAxis Figma sizing rule along the current axis.
     * @param composeAxis Compose sizing rule along the current axis.
     * @param context Parent direction and tolerance context for the current diff step.
     * @return `true` when the root axis difference represents valid viewport sizing.
     */
    private fun isRootViewportSizingMatch(
        figma: LayoutNode,
        compose: LayoutNode,
        figmaAxis: IrValue<SizingRule>,
        composeAxis: IrValue<SizingRule>,
        context: ValidationContext
    ): Boolean {
        if (figma !is ContainerNode || compose !is ContainerNode) return false
        if (context.parent.direction != IrValue.Absent) return false
        return when (figmaAxis.knownValue()) {
            is SizingRule.FIXED -> composeAxis == IrValue.Absent || composeAxis.knownValue() is SizingRule.FILL
            SizingRule.HUG -> isFullViewportComposeRoot(compose)
            else -> false
        }
    }

    /**
     * Returns `true` when [compose] explicitly fills the device viewport on both axes
     * (such as `Scaffold` or a root container with `Modifier.fillMaxSize()`).
     *
     * @param compose Root Compose container node.
     * @return `true` if both horizontal and vertical constraints are `SizingRule.FILL`.
     */
    private fun isFullViewportComposeRoot(compose: ContainerNode): Boolean =
        compose.constraints.horizontal.knownValue() is SizingRule.FILL &&
            compose.constraints.vertical.knownValue() is SizingRule.FILL

    /**
     * Allows a full-viewport (`FILL` with fraction absent or >= 1) scrollable or lazy Compose container
     * to match Figma's content-sized `HUG` on the scroll axis and Figma's screen-width/height `FIXED`
     * viewport dimension on the cross-axis within `ValidationContext.toleranceDp`.
     *
     * @param compose Matched Compose node being evaluated.
     * @param axis Axis currently under evaluation.
     * @param figmaRule Resolved Figma sizing rule on [axis].
     * @param composeRule Effective Compose sizing rule on [axis].
     * @param context Validation context carrying screen root viewport bounds and dp tolerance.
     * @return `true` when the difference represents standard scrollable viewport sizing.
     */
    private fun isScrollableViewportSizingMatch(
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule,
        composeRule: SizingRule,
        context: ValidationContext
    ): Boolean {
        if (compose !is ContainerNode || (!compose.isScrollable && !compose.isLazyContainer)) return false
        if (!canBeFullFill(composeRule)) return false
        val scrollAxis = LayoutAxis.of(compose.direction.knownValue()) ?: return false

        if (axis == scrollAxis) {
            return figmaRule == SizingRule.HUG
        }
        val fixedDp = figmaRule.fixedDpOrNull() ?: return false
        val viewportDp = axis.viewportDp(context) ?: return false
        return isWithinDesignRounding(viewportDp, fixedDp)
    }

    /**
     * Returns `true` when [rule] requests the full available space on its axis, or fills a fraction that
     * could not be read, e.g. `Modifier.fillMaxWidth(progress)`. Use [isFullFill] when the fraction must be known.
     */
    private fun canBeFullFill(rule: SizingRule): Boolean =
        rule.isFullFill || rule is SizingRule.FILL && rule.fraction is IrValue.Unknown

    /**
     * Interprets omitted Compose axis sizing (`Absent`) using canonical IR semantics: `FILL` when
     * `constraints.weight` applies along the parent's primary axis, and implicit `HUG` otherwise.
     */
    private fun resolveEffectiveComposeSizing(
        compose: LayoutNode,
        composeAxis: IrValue<SizingRule>,
        axis: LayoutAxis,
        context: ValidationContext
    ): IrValue<SizingRule> {
        if (composeAxis != IrValue.Absent) {
            return composeAxis
        }
        if (axis == LayoutAxis.HORIZONTAL && compose is ContainerNode &&
            (hasFillingRowWeights(compose, context) || hasFullWidthFooterChild(compose, context))
        ) {
            return IrValue.Known(SizingRule.FILL())
        }
        // TODO: Built-in Material 3 full-width components (e.g. TopAppBar, Scaffold, HorizontalDivider) should emit explicit sizing in :compose handlers rather than special-casing component names in :diff (ADR-05).
        return if (axis.isPrimaryIn(context.parent.direction) && compose.constraints.weight is IrValue.Known) {
            IrValue.Known(SizingRule.FILL())
        } else {
            IrValue.Known(SizingRule.HUG)
        }
    }

    /** A bounded Row fills when all participating weights require their allocated width. */
    private fun hasFillingRowWeights(row: ContainerNode, context: ValidationContext): Boolean {
        if (context.parent.composeMaxWidthDp == null || !row.isPlainLayout || row.isScrollable ||
            row.direction.knownValue() != LayoutDirection.HORIZONTAL
        ) return false
        var hasRequiredWeight = false
        for (child in row.children) {
            if (child is ChoiceNode || child is RepeatNode) return false
            val value = child.constraints.weight
            if (value == IrValue.Absent) continue
            val weight = value.knownValue() ?: return false
            val amount = weight.value.knownValue() ?: return false
            if (!amount.isFinite() || amount <= 0f || weight.fill.knownValue() != true) return false
            if (!child.isOptional) hasRequiredWeight = true
        }
        return hasRequiredWeight
    }
    /** A required full-width child gives a bounded footer the viewport width, including its insets. */
    private fun hasFullWidthFooterChild(footer: ContainerNode, context: ValidationContext): Boolean {
        if (context.parent.composeMaxWidthDp == null || footer.direction.knownValue() != LayoutDirection.VERTICAL ||
            footer.isScrollable || !context.run.matchHints.compose.isBottomBar(footer)
        ) return false
        return footer.children.any { child ->
            if (child.isOptional) return@any false
            child.constraints.horizontal.knownValue()?.isFullFill == true
        }
    }
    /**
     * Compares fixed dp measurements on both sides within `ValidationContext.toleranceDp`,
     * skipping unresolved [IrValue.Unknown] measures or tokens (FR-08, NFR-07).
     */
    private fun compareFixedMeasures(
        figma: LayoutNode,
        compose: LayoutNode,
        axis: LayoutAxis,
        figmaRule: SizingRule.FIXED,
        composeRule: SizingRule.FIXED,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        if (composeRule.possibleDp.isNotEmpty()) {
            val expectedValue = figmaRule.measure.resolveDp()
            if (expectedValue is IrValue.Unknown) {
                context.noteNotCompared("${axis.label} size", expectedValue.reason ?: "Design size is unknown", figma, compose)
                return
            }
            val expected = expectedValue.knownValue() ?: return
            val values = composeRule.possibleDp.sorted()
            if (values.any { abs(expected - it) <= context.run.toleranceDp }) return
            val alternatives = values.joinToString(" or ", transform = ::formatDp)
            diagnostics.add(axis.fixedSizeMismatch(formatDp(expected), alternatives, figma, compose))
            return
        }
        val mismatch = findDpMismatch(
            expected = figmaRule.measure.resolveDp(),
            actual = composeRule.measure.resolveDp(),
            context = context,
            property = "${axis.label} size",
            figma = figma,
            compose = compose
        ) ?: return

        val expected = formatDp(mismatch.expectedDp)
        diagnostics.add(axis.fixedSizeMismatch(expected, formatDp(mismatch.actualDp), figma, compose))
    }

    /** Name of the axis in a message, e.g. `Expected horizontal sizing FILL, found HUG.` */
    private val LayoutAxis.label: String
        get() = when (this) {
            LayoutAxis.HORIZONTAL -> "horizontal"
            LayoutAxis.VERTICAL -> "vertical"
        }

    /** Name of the size along the axis, used when a value is not compared. */
    private val LayoutAxis.sizeName: String
        get() = when (this) {
            LayoutAxis.HORIZONTAL -> "width"
            LayoutAxis.VERTICAL -> "height"
        }

    private val LayoutAxis.ruleId: String
        get() = when (this) {
            LayoutAxis.HORIZONTAL -> SIZING_HORIZONTAL_MISMATCH
            LayoutAxis.VERTICAL -> SIZING_VERTICAL_MISMATCH
        }

    /**
     * Returns the screen root's known fixed viewport dimension in dp along this axis, if available.
     *
     * @param context Active validation context.
     * @return Root width or height in dp, or `null` when unavailable.
     */
    private fun LayoutAxis.viewportDp(context: ValidationContext): Float? = when (this) {
        LayoutAxis.HORIZONTAL -> context.run.rootWidthDp
        LayoutAxis.VERTICAL -> context.run.rootHeightDp
    }

    /**
     * Builds the error for two different sizing rules, e.g. `Expected vertical sizing HUG, found FILL.`
     */
    private fun LayoutAxis.sizingMismatch(
        expected: String,
        actual: String,
        figma: LayoutNode,
        compose: LayoutNode
    ): LayoutDiagnostic = valueMismatch(ruleId, "$label sizing", expected, actual, figma, compose)

    /**
     * Builds the error for two different fixed sizes, e.g. `Expected vertical size 48dp, found 40dp.` with
     * `FIXED(48dp)` and `FIXED(40dp)` as the expected and actual values.
     */
    private fun LayoutAxis.fixedSizeMismatch(
        expected: String,
        actual: String,
        figma: LayoutNode,
        compose: LayoutNode
    ): LayoutDiagnostic = valueMismatch(ruleId, "$label size", expected, actual, figma, compose)
        .copy(expected = "FIXED($expected)", actual = "FIXED($actual)")

    /**
     * Validates `LayoutWeight` proportions and `fill` behavior when both sides specify weights,
     * and warns if a multi-child linear container uses unconditional `FILL` without `weight`.
     */
    private fun validateWeight(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val figmaWeightValue = figma.constraints.weight
        val composeWeightValue = compose.constraints.weight

        val weightComparison = context.compareOrNote("layout weight", figma, compose, figmaWeightValue, composeWeightValue)
        if (weightComparison != null) {
            val expectedWeight = weightComparison.figma
            val actualWeight = weightComparison.compose

            val valueCmp = context.compareOrNote("layout weight", figma, compose, expectedWeight.value, actualWeight.value)
            if (valueCmp != null && !isWithinWeightTolerance(valueCmp.figma, valueCmp.compose)) {
                val expected = formatDecimal(valueCmp.figma)
                val actual = formatDecimal(valueCmp.compose)
                diagnostics.add(valueMismatch(LAYOUT_WEIGHT_MISMATCH, "layout weight", expected, actual, figma, compose))
            }

            val fillCmp = context.compareOrNote("layout weight fill", figma, compose, expectedWeight.fill, actualWeight.fill)
            if (fillCmp != null && fillCmp.figma != fillCmp.compose) {
                diagnostics.add(valueMismatch(LAYOUT_WEIGHT_MISMATCH, "layout weight", "fill=${fillCmp.figma}", "fill=${fillCmp.compose}", figma, compose))
            }
            return
        }

        val siblingCount = context.parent.siblingCount ?: return
        if (siblingCount <= 1 || figmaWeightValue !is IrValue.Known || composeWeightValue != IrValue.Absent) {
            return
        }
        // In Compose, unconditional FILL on the sole filling child at the end of a linear container
        // (or inside a Scaffold content slot) fills the remaining space just like Modifier.weight(1f).
        if (context.parent.figmaWeightCount <= 1 && (context.pair.isLastFlowChild || context.parent.isScaffold)) {
            return
        }

        val primaryAxis = LayoutAxis.of(context.parent.direction.knownValue()) ?: return
        val explicitPrimarySizing = primaryAxis.sizingOf(compose).knownValue() ?: return
        if (canBeFullFill(explicitPrimarySizing)) {
            diagnostics.add(
                LayoutDiagnostic(
                    ruleId = LAYOUT_WEIGHT_MISMATCH,
                    severity = DiagnosticSeverity.WARNING,
                    message = "Expected Modifier.weight(...) for primary-axis FILL in a multi-child container instead of unconditional FILL.",
                    expected = "weight",
                    actual = formatSizingRule(explicitPrimarySizing)
                ).withNodes(figma, compose)
            )
        }
    }

    /**
     * Validates `constraints.aspectRatio` within [aspectRatioTolerance] when both sides are [IrValue.Known].
     */
    private fun validateAspectRatio(
        figma: LayoutNode,
        compose: LayoutNode,
        context: ValidationContext,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        // TODO: Consider exposing aspectRatioTolerance as an optional CLI flag in [CLI-CORE] if real-world testing requires tuning.
        val (expected, actual) = context.compareOrNote(
            "aspect ratio", figma, compose, figma.constraints.aspectRatio, compose.constraints.aspectRatio
        ) ?: return
        if (expected.isFinite() && actual.isFinite() && abs(actual - expected) <= aspectRatioTolerance) {
            return
        }

        val expectedFormatted = formatDecimal(expected)
        val actualFormatted = formatDecimal(actual)
        diagnostics.add(valueMismatch(ASPECT_RATIO_MISMATCH, "aspect ratio", expectedFormatted, actualFormatted, figma, compose))
    }

    /**
     * Warns when Compose uses a static non-zero `Modifier.offset` or `Modifier.absoluteOffset`
     * instead of declarative layout spacing, padding, or alignment (FR-07).
     */
    private fun validateHardcodedOffset(
        figma: LayoutNode,
        compose: LayoutNode,
        diagnostics: MutableList<LayoutDiagnostic>
    ) {
        val offset = compose.constraints.offset.knownValue() ?: return
        if (isKnownZero(offset.x) && isKnownZero(offset.y)) {
            return
        }

        val formattedOffset = "x=${formatOffsetAxis(offset.x)}, y=${formatOffsetAxis(offset.y)}"
        diagnostics.add(
            LayoutDiagnostic(
                ruleId = HARDCODED_OFFSET_WARNING,
                severity = DiagnosticSeverity.WARNING,
                message = "Avoid hardcoded coordinate offset ($formattedOffset); prefer layout spacing, padding, or alignment.",
                actual = formattedOffset
            ).withNodes(figma, compose)
        )
    }

    private fun isWithinWeightTolerance(expected: Float, actual: Float): Boolean =
        expected.isFinite() && actual.isFinite() && abs(actual - expected) <= WEIGHT_TOLERANCE

    private fun isKnownZero(axisOffset: IrValue<DimensionValue>): Boolean =
        axisOffset.knownValue()?.valueDp?.knownValue() == 0f

    /**
     * Formats one offset axis for a message: a dp value, a token name, `unknown` or `0dp`.
     */
    private fun formatOffsetAxis(axisOffset: IrValue<DimensionValue>): String = when (axisOffset) {
        is IrValue.Known -> when (val dim = axisOffset.value) {
            is DimensionValue.Literal -> formatDp(dim.dp)
            is DimensionValue.TokenRef -> {
                val resolved = dim.resolvedDp.knownValue()
                if (resolved != null) formatDp(resolved) else dim.name
            }
        }
        is IrValue.Unknown -> "unknown"
        IrValue.Absent -> "0dp"
    }

    /**
     * Formats a sizing rule for a message, e.g. `FILL`, `HUG` or `FIXED(48dp)`.
     */
    private fun formatSizingRule(rule: SizingRule): String = when (rule) {
        is SizingRule.FILL -> {
            val fraction = rule.fraction.knownValue()
            if (fraction != null) "FILL(${formatDecimal(fraction)})" else "FILL"
        }
        SizingRule.HUG -> "HUG"
        is SizingRule.FIXED -> {
            val dp = rule.fixedDpOrNull()
            if (dp != null) "FIXED(${formatDp(dp)})" else "FIXED"
        }
    }

    companion object {
        /** Unique identifier registering this rule in [CompositeRuleEngine]. */
        const val RULE_ID: String = "SIZING_CONSTRAINT"

        /** Diagnostic ID emitted when horizontal sizing rules or fixed widths disagree. */
        const val SIZING_HORIZONTAL_MISMATCH: String = "SIZING_HORIZONTAL_MISMATCH"

        /** Diagnostic ID emitted when vertical sizing rules or fixed heights disagree. */
        const val SIZING_VERTICAL_MISMATCH: String = "SIZING_VERTICAL_MISMATCH"

        /** Diagnostic ID emitted when layout weights disagree or unconditional FILL is used without weight in multi-child containers. */
        const val LAYOUT_WEIGHT_MISMATCH: String = "LAYOUT_WEIGHT_MISMATCH"

        /** Diagnostic ID emitted when explicit aspect ratios differ beyond tolerance. */
        const val ASPECT_RATIO_MISMATCH: String = "ASPECT_RATIO_MISMATCH"

        /** Diagnostic warning ID emitted when Compose applies static coordinate offsets via `Modifier.offset`. */
        const val HARDCODED_OFFSET_WARNING: String = "HARDCODED_OFFSET_WARNING"

        /** Default absolute tolerance allowed when comparing `aspectRatio` ratios. */
        const val DEFAULT_ASPECT_RATIO_TOLERANCE: Float = 0.02f

        private const val WEIGHT_TOLERANCE: Float = 0.01f
        private const val VECTOR_ICON_BOX_MAX_RATIO: Float = 1.6f
        private const val MIN_STANDARD_ICON_BOX_DP: Float = 16f
        private const val LARGE_SIMULATED_SPACE_BETWEEN_DP: Float = 24f
    }
}
