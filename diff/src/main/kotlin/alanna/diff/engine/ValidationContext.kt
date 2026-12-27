package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.TextAlign
import alanna.core.ir.knownValue
import alanna.core.ir.transform.PreDiffWarning
import kotlin.math.abs

/**
 * Immutable execution context threaded through [IrConformanceDiffVisitor] and validation rules
 * during a conformance diff run (FR-08, FR-13, NFR-07).
 *
 * Carries configurable numerical tolerance thresholds, pre-diff warnings emitted by normalization
 * passes (e.g. redundant Box wrappers and suggested dimension tokens), and hierarchical parent
 * context needed by child-level rules.
 *
 * @property toleranceDp Maximum allowed dp delta for reported spacing, padding, sizing, and corner radius checks
 *   (default 0.9 dp). It does not change how the design is read, see [DESIGN_ROUNDING_DP].
 * @property preDiffWarnings Non-fatal warnings collected during pre-diff IR normalization passes.
 * @property parentDirection Layout direction of the enclosing parent container, or [IrValue.Absent] at the tree root.
 * @property nodePath Ordered ancestor path labels from the tree root to the current node for diagnostic context.
 * @property parentSiblingCount Visible child count of the enclosing parent container, or `null` at the tree root.
 * @property skipChildCountCheck Suppresses `CHILD_COUNT_MISMATCH` on the current non-AutoLayout parent when Compose wrappers were unwrapped (automatically reset on [withParent]).
 * @property matchHints Optional information used to find corresponding sections in the two layouts.
 * @property rootWidthDp Fixed screen root width in dp from Figma, or `null` when unavailable.
 * @property rootHeightDp Fixed screen root height in dp from Figma, or `null` when unavailable.
 * @property sectionSpacing Sibling gaps carried through an opened design group.
 * @property composeMaxWidthDp The proven upper width bound at the current Compose node.
 * @property parentIsVerticalLazyList Whether the node is an item in a vertical single-column lazy list.
 * @property freePositionParent Parents of the current pair when the design parent is a frame without Auto Layout,
 *   so the design child's position can be compared with Compose padding.
 * @property parentDesignBounds Measured bounds of the enclosing design layer minus its padding, when the design
 *   file has them, e.g. to see that a 44dp tall child fills a 44dp tall row.
 * @property parentDesignHeightOwnerId ID of the one design child that alone sets the height of the enclosing
 *   hugging row, e.g. a 40dp button in a row that is 40dp only because of that button.
 * @property parentComposeTextPlacement Horizontal placement of the text when the enclosing Compose container is a
 *   box holding only that text, e.g. CENTER for `Box(contentAlignment = Alignment.Center) { Text(...) }`.
 * @property sectionBounds Bounds of the design node when it is a section built from loose layers, which has
 *   no ID of its own in the design bounds.
 * @property loopItemSurface Bounds of the painted design card behind a loop, set on each loop item, e.g. a
 *   white rectangle behind four row groups while Compose paints each item with `Modifier.background(...)`.
 * @property parentSurfaceBounds The [loopItemSurface] of the enclosing loop item, passed one level down to the
 *   item's children. A row inside the item is placed from the card's edges, see
 *   [FreePositionPlacement.withSurfaceInset].
 * @property parentComposeCentersTextVertically Whether the enclosing Compose container is a row that centres its
 *   children vertically, e.g. `Row(verticalAlignment = Alignment.CenterVertically)`.
 * @property parentIsTopAppBar True when the enclosing container is a Material 3 top app bar, or a container marked
 *   as a top or bottom navigation region, whose direct children represent bar slots.
 * @property notCompared Collects the values that were not compared during the run. Copies of a context share
 *   one collector; [ConformanceDiffEngine.check] gives each run a new one.
 */
data class ValidationContext(
    val toleranceDp: Float = DEFAULT_TOLERANCE_DP,
    val preDiffWarnings: List<PreDiffWarning> = emptyList(),
    val parentDirection: IrValue<LayoutDirection> = IrValue.Absent,
    val nodePath: List<String> = emptyList(),
    val parentSiblingCount: Int? = null,
    val skipChildCountCheck: Boolean = false,
    val matchHints: LayoutMatchHints = LayoutMatchHints(),
    val rootWidthDp: Float? = null,
    val rootHeightDp: Float? = null,
    val parentIsTopAppBar: Boolean = false,
    val sectionSpacing: ProjectedSectionSpacing? = null,
    val composeMaxWidthDp: Float? = null,
    val parentIsVerticalLazyList: Boolean = false,
    val parentComposeCentersTextVertically: Boolean = false,
    val compareTextInSharedSlot: Boolean = false,
    val parentFigmaPrimaryAlignment: IrValue<PrimaryAlignment> = IrValue.Absent,
    val freePositionParent: FreePositionParent? = null,
    val parentDesignBounds: DesignBounds? = null,
    val parentDesignHeightOwnerId: String? = null,
    val parentComposeTextPlacement: TextAlign? = null,
    val sectionBounds: DesignBounds? = null,
    val loopItemSurface: DesignBounds? = null,
    val parentSurfaceBounds: DesignBounds? = null,
    val parentFigmaWeightCount: Int = 0,
    val isLastFlowChild: Boolean = false,
    val parentIsScaffold: Boolean = false,
    val notCompared: NotComparedCollector = NotComparedCollector()
) {
    init {
        require(toleranceDp.isFinite() && toleranceDp >= 0f) {
            "Tolerance must be a finite non-negative dp value, but was $toleranceDp."
        }
        require(parentSiblingCount == null || parentSiblingCount >= 0) {
            "Parent sibling count must be non-negative, but was $parentSiblingCount."
        }
        require(rootWidthDp == null || (rootWidthDp.isFinite() && rootWidthDp >= 0f)) {
            "Root width must be a finite non-negative dp value, but was $rootWidthDp."
        }
        require(rootHeightDp == null || (rootHeightDp.isFinite() && rootHeightDp >= 0f)) {
            "Root height must be a finite non-negative dp value, but was $rootHeightDp."
        }
    }

    /**
     * Compares [figmaValue] with [composeValue] like [compareKnown]. When one side is unknown, the value
     * is recorded in [notCompared] with the unknown value's reason, e.g. a text colour whose theme token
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
            notCompared.add(property, comparison.reason, figma, compose)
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
        notCompared.add(property, reason, figma, compose)
    }

    /**
     * Derives a child context for descending into a container with [direction] and optional [containerLabel].
     *
     * Appends [containerLabel] to the end of [nodePath] so ancestor names remain ordered from
     * outermost root to innermost parent (e.g. `["Screen", "HeaderRow", "SearchButton"]`).
     *
     * @param direction Layout direction of the container being entered.
     * @param containerLabel Optional container label (for example the Figma layer name or Compose node name)
     *                       appended to [nodePath] when non-blank.
     * @param siblingCount Visible child count of the container being entered, or `null` when unavailable.
     * @return A new [ValidationContext] reflecting the child container scope.
     */
    fun withParent(
        direction: IrValue<LayoutDirection>,
        containerLabel: String? = null,
        siblingCount: Int? = null,
        isTopAppBar: Boolean = false,
        parentFigmaPrimaryAlignment: IrValue<PrimaryAlignment> = IrValue.Absent
    ): ValidationContext {
        val nextPath = if (!containerLabel.isNullOrBlank()) {
            val parent = nodePath as? AncestorPath ?: nodePath.toList()
            AncestorPath(parent, containerLabel)
        } else {
            nodePath
        }
        return copy(
            parentDirection = direction,
            nodePath = nextPath,
            parentSiblingCount = siblingCount,
            skipChildCountCheck = false,
            parentIsTopAppBar = isTopAppBar,
            compareTextInSharedSlot = false,
            parentFigmaPrimaryAlignment = parentFigmaPrimaryAlignment,
            freePositionParent = null,
            parentDesignBounds = null,
            parentDesignHeightOwnerId = null,
            sectionBounds = null,
            parentComposeTextPlacement = null,
            loopItemSurface = null,
            parentSurfaceBounds = null,
            parentFigmaWeightCount = 0,
            isLastFlowChild = false,
            parentIsScaffold = false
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
        return copy(composeMaxWidthDp = width, parentIsVerticalLazyList = isVerticalList)
    }

    /** Resolves the width available to children after explicit sizing and horizontal insets. */
    private fun resolveInnerWidth(container: ContainerNode): Float? {
        val sizing = container.constraints.horizontal
        if (sizing is IrValue.Unknown) return null
        val width = when (val rule = sizing.knownValue()) {
            is SizingRule.FIXED -> {
                val fixed = rule.measure.knownValue()?.valueDp?.knownValue() ?: return null
                composeMaxWidthDp?.let { minOf(it, fixed) } ?: fixed
            }
            is SizingRule.FILL -> {
                val fraction = if (rule.fraction == IrValue.Absent) 1f else rule.fraction.knownValue() ?: return null
                composeMaxWidthDp?.times(fraction)
            }
            else -> composeMaxWidthDp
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
     * @return `true` if the absolute difference is within [toleranceDp].
     */
    fun isWithinTolerance(
        expectedDp: Float,
        actualDp: Float
    ): Boolean {
        if (!expectedDp.isFinite() || !actualDp.isFinite()) {
            return false
        }
        return abs(actualDp - expectedDp) <= toleranceDp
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
 * Gap measurements for wrapped sections exposed by a projected list.
 *
 * @property designGapById Expected sibling gap, including the wrapper margin, by layer ID.
 * @property composeListGapDp Fixed space added between items by the Compose list itself.
 */
data class ProjectedSectionSpacing(val designGapById: Map<String, Float>, val composeListGapDp: Float)
