package alanna.diff.shared

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.TextAlign
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.knownValue
import alanna.core.ir.transform.PreDiffWarning
import kotlin.math.abs

/**
 * Run-wide configuration and shared collectors that stay constant throughout a single conformance diff run.
 *
 * @property toleranceDp Maximum allowed dp delta for reported spacing, padding, sizing, and corner radius checks
 *   (default [ValidationContext.DEFAULT_TOLERANCE_DP]). It does not change how the design is read, see [ValidationContext.DESIGN_ROUNDING_DP].
 * @property preDiffWarnings Non-fatal warnings collected during pre-diff IR normalization passes.
 * @property matchHints Optional information used to find corresponding sections in the two layouts.
 * @property rootWidthDp Fixed screen root width in dp from Figma, or `null` when unavailable.
 * @property rootHeightDp Fixed screen root height in dp from Figma, or `null` when unavailable.
 * @property notCompared Collects the values that were not compared during the run. Copies of a context share
 *   one collector; the engine gives each run a new one.
 */
data class RunScope(
    val toleranceDp: Float = ValidationContext.DEFAULT_TOLERANCE_DP,
    val preDiffWarnings: List<PreDiffWarning> = emptyList(),
    val matchHints: LayoutMatchHints = LayoutMatchHints(),
    val rootWidthDp: Float? = null,
    val rootHeightDp: Float? = null,
    val notCompared: NotComparedCollector = NotComparedCollector()
) {
    init {
        require(toleranceDp.isFinite() && toleranceDp >= 0f) {
            "Tolerance must be a finite non-negative dp value, but was $toleranceDp."
        }
        require(rootWidthDp == null || (rootWidthDp.isFinite() && rootWidthDp >= 0f)) {
            "Root width must be a finite non-negative dp value, but was $rootWidthDp."
        }
        require(rootHeightDp == null || (rootHeightDp.isFinite() && rootHeightDp >= 0f)) {
            "Root height must be a finite non-negative dp value, but was $rootHeightDp."
        }
    }
}

/**
 * Enclosing container metadata shared by all direct children of the current parent node.
 * Replaced wholesale by [ValidationContext.withParent] so parent state never leaks into grandchildren.
 *
 * @property direction Layout direction of the enclosing parent container, or [IrValue.Absent] at the tree root.
 * @property nodePath Ordered ancestor path labels from the tree root to the current node for diagnostic context.
 * @property siblingCount Visible child count of the enclosing parent container, or `null` at the tree root.
 * @property isBar True when the enclosing container is a Material 3 top app bar, or a container marked
 *   as a top or bottom navigation region, whose direct children represent bar slots.
 * @property isScaffold True when the enclosing Compose container has [ContainerRole.SCAFFOLD].
 * @property isVerticalLazyList Whether the node is an item in a vertical single-column lazy list.
 * @property composeMaxWidthDp The proven upper width bound at the current Compose node.
 * @property composeCentersTextVertically Whether the enclosing Compose container is a row that centres its
 *   children vertically, e.g. `Row(verticalAlignment = Alignment.CenterVertically)`.
 * @property composeCentersHorizontally Whether the enclosing Compose container is a column that centres its
 *   children horizontally, e.g. `Column(horizontalAlignment = Alignment.CenterHorizontally)`.
 * @property figmaPrimaryAlignment Primary alignment of the enclosing Figma container.
 * @property figmaWeightCount Number of direct Figma children in the enclosing container that carry a known weight.
 * @property hasOneWeightPerSide True when one child has a weight in the design and one in the code. That child takes
 *   all the remaining space, so `Modifier.weight(3f)` is drawn like `Modifier.weight(1f)`.
 * @property freePositionParent Parents of the current pair when the design parent is a frame without Auto Layout,
 *   so the design child's position can be compared with Compose padding.
 * @property designBounds Measured bounds of the enclosing design layer minus its padding, when the design
 *   file has them, e.g. to see that a 44dp tall child fills a 44dp tall row.
 * @property designHeightOwnerId ID of the one design child that alone sets the height of the enclosing
 *   hugging row, e.g. a 40dp button in a row that is 40dp only because of that button.
 * @property composeTextPlacement Horizontal placement of a hugging text when the enclosing Compose container is a
 *   column, or a box holding only that text, e.g. CENTER for `Box(contentAlignment = Alignment.Center) { Text(...) }`.
 * @property surfaceBounds The [PairScope.loopItemSurface] of the enclosing loop item, passed one level down to
 *   the item's children. A row inside the item is placed from the card's edges.
 */
data class ParentScope(
    val direction: IrValue<LayoutDirection> = IrValue.Absent,
    val nodePath: List<String> = emptyList(),
    val siblingCount: Int? = null,
    val isBar: Boolean = false,
    val isScaffold: Boolean = false,
    val isVerticalLazyList: Boolean = false,
    val composeMaxWidthDp: Float? = null,
    val composeCentersTextVertically: Boolean = false,
    val composeCentersHorizontally: Boolean = false,
    val figmaPrimaryAlignment: IrValue<PrimaryAlignment> = IrValue.Absent,
    val figmaWeightCount: Int = 0,
    val hasOneWeightPerSide: Boolean = false,
    val freePositionParent: FreePositionParent? = null,
    val designBounds: DesignBounds? = null,
    val designHeightOwnerId: String? = null,
    val composeTextPlacement: TextAlign? = null,
    val surfaceBounds: DesignBounds? = null
) {
    init {
        require(siblingCount == null || siblingCount >= 0) {
            "Parent sibling count must be non-negative, but was $siblingCount."
        }
    }
}

/**
 * Per-pair metadata scoped strictly to the currently evaluated `(figma, compose)` node pair.
 * Automatically reset to defaults on every [ValidationContext.withParent] call.
 *
 * @property skipChildCountCheck Suppresses `CHILD_COUNT_MISMATCH` on the current non-AutoLayout parent when Compose wrappers were unwrapped.
 * @property isLastFlowChild True when the Compose node is the last non-overlay flow child in its parent container.
 * @property compareTextInSharedSlot True when the pair sits inside a shared centered text slot.
 * @property sectionSpacing Sibling gaps carried through an opened design group.
 * @property sectionBounds Bounds of the design node when it is a section built from loose layers, which has no ID of its own.
 * @property loopItemSurface Bounds of the painted design card behind a loop, set on each loop item.
 */
data class PairScope(
    val skipChildCountCheck: Boolean = false,
    val isLastFlowChild: Boolean = false,
    val compareTextInSharedSlot: Boolean = false,
    val sectionSpacing: ProjectedSectionSpacing? = null,
    val sectionBounds: DesignBounds? = null,
    val loopItemSurface: DesignBounds? = null
)

/**
 * Immutable execution context threaded through the tree traversal and validation rules
 * during a conformance diff run (FR-08, FR-13, NFR-07).
 *
 * Groups state by lifetime into [run] (constant per run), [parent] (replaced on each container descent),
 * and [pair] (scoped to the current node pair and reset automatically on descent).
 *
 * @property run Constant run-wide configuration and shared collectors.
 * @property parent Enclosing parent container metadata.
 * @property pair Metadata scoped strictly to the current `(figma, compose)` pair.
 */
data class ValidationContext(
    val run: RunScope = RunScope(),
    val parent: ParentScope = ParentScope(),
    val pair: PairScope = PairScope()
) {
    /**
     * Compares [figmaValue] with [composeValue] like [compareKnown]. When one side is unknown, the value
     * is recorded in [RunScope.notCompared] with the unknown value's reason, e.g. a text colour whose theme token
     * could not be read. A value that is absent on one side is not recorded, because the rules decide
     * what absence means.
     *
     * @param property Compared property, e.g. `text color`.
     * @param figma Design node of the pair.
     * @param compose Compose node of the pair.
     * @param figmaValue Value from the design.
     * @param composeValue Value from the Compose code.
     * @return Both known values, or `null` when the values cannot be compared.
     */
    fun <T : Any> compareOrNote(
        property: String,
        figma: LayoutNode,
        compose: LayoutNode,
        figmaValue: IrValue<T>,
        composeValue: IrValue<T>
    ): IrValueComparison.BothKnown<T>? = when (val comparison = compareIrValue(figmaValue, composeValue)) {
        is IrValueComparison.BothKnown -> comparison
        is IrValueComparison.Skipped -> {
            run.notCompared.add(property, comparison.reason, figma, compose)
            null
        }
        else -> null
    }

    /**
     * Records that [property] of the pair [figma] and [compose] was not compared, for a rule that
     * cannot decide a value although both sides are known.
     *
     * @param property Compared property, e.g. `vertical sizing`.
     * @param reason Why the value was not compared.
     * @param figma Design node of the pair.
     * @param compose Compose node of the pair.
     */
    fun noteNotCompared(property: String, reason: String, figma: LayoutNode, compose: LayoutNode) {
        run.notCompared.add(property, reason, figma, compose)
    }

    /**
     * Derives a child context for descending into a container with [direction] and optional [containerLabel].
     *
     * Appends [containerLabel] to the end of [ParentScope.nodePath] so ancestor names remain ordered from
     * outermost root to innermost parent (e.g. `["Screen", "HeaderRow", "SearchButton"]`), replaces the
     * entire [ParentScope], and resets [PairScope] to defaults.
     *
     * @param direction Layout direction of the container being entered.
     * @param containerLabel Optional container label appended to [ParentScope.nodePath] when non-blank.
     * @param siblingCount Visible child count of the container being entered, or `null` when unavailable.
     * @param isBar True when the entered container is a top app bar or marked navigation bar.
     * @param parentFigmaPrimaryAlignment Primary alignment of the entered Figma container.
     * @return A new [ValidationContext] reflecting the child container scope.
     */
    fun withParent(
        direction: IrValue<LayoutDirection>,
        containerLabel: String? = null,
        siblingCount: Int? = null,
        isBar: Boolean = false,
        parentFigmaPrimaryAlignment: IrValue<PrimaryAlignment> = IrValue.Absent
    ): ValidationContext {
        val nextPath = if (!containerLabel.isNullOrBlank()) {
            val base = parent.nodePath as? AncestorPath ?: parent.nodePath.toList()
            AncestorPath(base, containerLabel)
        } else {
            parent.nodePath
        }
        return copy(
            parent = ParentScope(
                direction = direction,
                nodePath = nextPath,
                siblingCount = siblingCount,
                isBar = isBar,
                isVerticalLazyList = parent.isVerticalLazyList,
                composeMaxWidthDp = parent.composeMaxWidthDp,
                figmaPrimaryAlignment = parentFigmaPrimaryAlignment
            ),
            pair = PairScope(sectionSpacing = pair.sectionSpacing)
        )
    }

    /**
     * Carries the available width through vertical and stacked Compose containers.
     * A horizontal layout divides its width between children, whose budgets are not known here.
     */
    internal fun withComposeWidthForChildren(container: ContainerNode): ValidationContext {
        val direction = container.direction.knownValue()
        val isVerticalList = container.role == ContainerRole.LAZY_LIST && direction == LayoutDirection.VERTICAL
        val canPassWidth = (direction == LayoutDirection.VERTICAL || direction == LayoutDirection.STACK) &&
            (!container.isScrollable || isVerticalList)
        val width = if (canPassWidth) {
            resolveInnerWidth(container)
        } else null
        return copy(parent = parent.copy(composeMaxWidthDp = width, isVerticalLazyList = isVerticalList))
    }

    /** Resolves the width available to children after explicit sizing and horizontal insets. */
    private fun resolveInnerWidth(container: ContainerNode): Float? {
        val sizing = container.constraints.horizontal
        if (sizing is IrValue.Unknown) return null
        val width = when (val rule = sizing.knownValue()) {
            is SizingRule.FIXED -> {
                val fixed = rule.fixedDpOrNull() ?: return null
                parent.composeMaxWidthDp?.let { minOf(it, fixed) } ?: fixed
            }
            is SizingRule.FILL -> {
                val fraction = if (rule.fraction == IrValue.Absent) 1f else rule.fraction.knownValue() ?: return null
                parent.composeMaxWidthDp?.times(fraction)
            }
            else -> parent.composeMaxWidthDp
        } ?: return null
        val padding = horizontalInsets(container.padding) ?: return null
        val scrollInsets = horizontalInsets(container.scrollContentInsets) ?: return null
        return (width - padding - scrollInsets).coerceAtLeast(0f)
    }

    /** Returns the sum only when both horizontal edges are known. */
    private fun horizontalInsets(insets: IrValue<PaddingValues>): Float? {
        if (insets == IrValue.Absent) return 0f
        val padding = insets.knownValue() ?: return null
        val start = padding.effectiveDp(PaddingEdge.START).knownValue() ?: return null
        val end = padding.effectiveDp(PaddingEdge.END).knownValue() ?: return null
        return start + end
    }

    /**
     * Evaluates the local numerical tolerance predicate `|actualDp - expectedDp| <= toleranceDp` (FR-08).
     *
     * Returns `false` if either measurement is non-finite.
     *
     * @param expectedDp Expected measurement in dp from Figma.
     * @param actualDp Observed measurement in dp from Compose.
     * @return `true` if the absolute difference is within [RunScope.toleranceDp].
     */
    fun isWithinTolerance(
        expectedDp: Float,
        actualDp: Float
    ): Boolean {
        if (!expectedDp.isFinite() || !actualDp.isFinite()) {
            return false
        }
        return abs(actualDp - expectedDp) <= run.toleranceDp
    }

    /**
     * Shares ancestor labels between contexts so extending the path does not copy every label.
     * The root-to-leaf list is materialized only if a consumer reads it.
     */
    private class AncestorPath(
        private val parent: List<String>,
        private val label: String
    ) : AbstractList<String>() {
        override val size: Int = parent.size + 1

        private val orderedPath: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val labels = ArrayDeque<String>()
            var path: List<String> = this
            while (path is AncestorPath) {
                labels.addFirst(path.label)
                path = path.parent
            }
            buildList(size) {
                addAll(path)
                addAll(labels)
            }
        }

        /** Returns the label at [index], with constant-time access to the closest ancestor. */
        override fun get(index: Int): String = if (index == lastIndex) label else orderedPath[index]

        /** Iterates labels from the root to the closest ancestor. */
        override fun iterator(): Iterator<String> = orderedPath.iterator()

        /** Iterates labels in either direction from the root. */
        override fun listIterator(): ListIterator<String> = orderedPath.listIterator()

        /** Iterates labels in either direction from [index]. */
        override fun listIterator(index: Int): ListIterator<String> = orderedPath.listIterator(index)
    }

    companion object {
        /**
         * Standard tolerance for reported comparisons (FR-08): differences below 1 dp match, and a
         * difference of 1 dp is reported, e.g. a `0.dp` divider against a 1dp design line. Design
         * values are rounded to whole dp, so the tolerance only matters for values such as `12.5.dp`.
         * `--tolerance` replaces it.
         */
        const val DEFAULT_TOLERANCE_DP: Float = 0.9f

        /**
         * Allowance used when Alanna reads the layout from the design's own geometry, e.g. whether a
         * text is centred or a child fills its row. It decides how the design is read, not what is
         * reported, so `--tolerance` does not change it. Figma rounds an odd pixel to one side, so a
         * centred text can sit 2dp from the top and 3dp from the bottom.
         */
        const val DESIGN_ROUNDING_DP: Float = 1f
    }
}

/**
 * Returns `true` when two measurements read from the design are equal within
 * [ValidationContext.DESIGN_ROUNDING_DP], and `false` if either is non-finite. Use
 * [ValidationContext.isWithinTolerance] to decide whether a difference is reported.
 */
internal fun isWithinDesignRounding(firstDp: Float, secondDp: Float): Boolean {
    if (!firstDp.isFinite() || !secondDp.isFinite()) return false
    return abs(firstDp - secondDp) <= ValidationContext.DESIGN_ROUNDING_DP
}

/**
 * Returns `true` when both edges of [axis] can be read and are equal within
 * [ValidationContext.DESIGN_ROUNDING_DP], e.g. 2dp above and 3dp below a centred text.
 */
internal fun hasEqualPadding(padding: PaddingValues, axis: LayoutAxis): Boolean {
    val startDp = padding.effectiveDp(axis.startEdge).knownValue() ?: return false
    val endDp = padding.effectiveDp(axis.endEdge).knownValue() ?: return false
    return isWithinDesignRounding(startDp, endDp)
}

/**
 * Gap measurements for wrapped sections exposed by a projected list.
 *
 * @property designGapById Expected sibling gap, including the wrapper margin, by layer ID.
 * @property composeListGapDp Fixed space added between items by the Compose list itself.
 */
data class ProjectedSectionSpacing(val designGapById: Map<String, Float>, val composeListGapDp: Float)
