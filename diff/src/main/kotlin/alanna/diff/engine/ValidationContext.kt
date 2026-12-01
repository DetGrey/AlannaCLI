package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.knownValue
import alanna.core.ir.transform.PreDiffWarning
import kotlin.math.abs

/**
 * Immutable execution context threaded through [IRConformanceDiffVisitor] and validation rules
 * during a conformance diff run (FR-08, FR-13, NFR-07).
 *
 * Carries configurable numerical tolerance thresholds, pre-diff warnings emitted by normalization
 * passes (e.g. redundant Box wrappers and suggested dimension tokens), and hierarchical parent
 * context needed by child-level rules.
 *
 * @property toleranceDp Maximum allowed dp delta for spacing, padding, sizing, and corner radius checks (default 1.0 dp).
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
 * @property parentIsTopAppBar True when the enclosing container is a Material 3 top app bar whose direct children represent top-bar slots.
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
    val parentFigmaPrimaryAlignment: IrValue<PrimaryAlignment> = IrValue.Absent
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
            parentFigmaPrimaryAlignment = parentFigmaPrimaryAlignment
        )
    }

    /**
     * Carries the available width through vertical and stacked Compose containers.
     * A horizontal layout divides its width between children, whose budgets are not known here.
     */
    internal fun withComposeWidthForChildren(container: ContainerNode): ValidationContext {
        val direction = container.direction.knownValue()
        val isVerticalList = container.name == "LazyColumn" && container.isLazyContainer && direction == LayoutDirection.VERTICAL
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
     * Evaluates the local numerical tolerance predicate `|actualDp - expectedDp| <= toleranceDp` (FR-08, A.21 §7).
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
        /** Standard numerical tolerance of ±1.0 dp specified by FR-08 and A.21 §7. */
        const val DEFAULT_TOLERANCE_DP: Float = 1.0f
    }
}

/**
 * Gap measurements for wrapped sections exposed by a projected list.
 *
 * @property designGapById Expected sibling gap, including the wrapper margin, by layer ID.
 * @property composeListGapDp Fixed space added between items by the Compose list itself.
 */
data class ProjectedSectionSpacing(val designGapById: Map<String, Float>, val composeListGapDp: Float)
