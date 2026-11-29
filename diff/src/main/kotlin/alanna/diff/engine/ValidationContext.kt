package alanna.diff.engine

import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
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
 */
data class ValidationContext(
    val toleranceDp: Float = DEFAULT_TOLERANCE_DP,
    val preDiffWarnings: List<PreDiffWarning> = emptyList(),
    val parentDirection: IrValue<LayoutDirection> = IrValue.Absent,
    val nodePath: List<String> = emptyList(),
    val parentSiblingCount: Int? = null,
    val skipChildCountCheck: Boolean = false
) {
    init {
        require(toleranceDp.isFinite() && toleranceDp >= 0f) {
            "Tolerance must be a finite non-negative dp value, but was $toleranceDp."
        }
        require(parentSiblingCount == null || parentSiblingCount >= 0) {
            "Parent sibling count must be non-negative, but was $parentSiblingCount."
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
        siblingCount: Int? = null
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
            skipChildCountCheck = false
        )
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
