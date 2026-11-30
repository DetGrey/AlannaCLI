package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode

/**
 * Atomic alignment step produced when synchronizing a Figma container's children
 * against a Compose container's children.
 */
sealed interface ChildAlignmentStep {

    /** A 1:1 matched pair of concrete Figma and Compose child nodes. */
    data class MatchedPair(
        val figma: LayoutNode,
        val compose: LayoutNode
    ) : ChildAlignmentStep

    /**
     * Incompatible nodes occupying the same sibling position, supported by the next pair or list ends.
     */
    data class TypeMismatch(
        val figma: LayoutNode,
        val compose: LayoutNode
    ) : ChildAlignmentStep

    /** A Compose [RepeatNode] matched against zero or more consecutive Figma node groups. */
    data class MatchedRepeat(
        val repeat: RepeatNode,
        val figmaGroups: List<List<LayoutNode>>
    ) : ChildAlignmentStep

    /** An optional Compose child (`isOptional == true`) skipped because Figma reflects the absent state. */
    data class SkippedOptionalCompose(
        val compose: LayoutNode
    ) : ChildAlignmentStep

    /** A Figma child node with no corresponding Compose child at this alignment position. */
    data class UnmatchedFigma(
        val figma: LayoutNode
    ) : ChildAlignmentStep

    /** A required Compose child node with no corresponding Figma child at this alignment position. */
    data class UnmatchedCompose(
        val compose: LayoutNode
    ) : ChildAlignmentStep
}

/**
 * Alignment output returned by [ChildAlignmentStrategy.alignWithMetadata], recording both the
 * ordered [steps] and whether any Compose wrapper containers were unwrapped inside a non-AutoLayout
 * Figma frame (`figmaDirection` is [IrValue.Unknown]).
 */
data class ChildAlignmentResult(
    val steps: List<ChildAlignmentStep>,
    val unwrappedComposeWrappers: Boolean = false
)

/**
 * Pluggable strategy for aligning a Figma container's child list with a Compose container's child list.
 *
 * Decouples [IRConformanceDiffVisitor] from child-matching heuristics.
 */
fun interface ChildAlignmentStrategy {

    /**
     * Aligns [figmaChildren] against [composeChildren] into an ordered sequence of [ChildAlignmentStep]s.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @return Deterministic list of alignment steps covering every input child.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep>

    /**
     * Aligns [figmaChildren] against [composeChildren] using the Figma parent's [figmaDirection]
     * to distinguish ordered Auto Layout containers from z-ordered frames without Auto Layout.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @param figmaDirection Layout direction of the parent Figma container.
     * @return Deterministic list of alignment steps covering every visible input child.
     */
    fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>
    ): List<ChildAlignmentStep> = align(figmaChildren, composeChildren)

    /**
     * Aligns [figmaChildren] against [composeChildren] and returns alignment metadata alongside [ChildAlignmentStep]s.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @param figmaDirection Layout direction of the parent Figma container.
     * @return [ChildAlignmentResult] pairing ordered steps with wrapper-unwrapping metadata.
     */
    fun alignWithMetadata(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>
    ): ChildAlignmentResult = ChildAlignmentResult(align(figmaChildren, composeChildren, figmaDirection))
}

/**
 * Two-track sibling alignment router (A.21 Rule 5, NFR-06, NFR-07):
 * - **Auto Layout (`figmaDirection` is [IrValue.Known]):** Delegates to [SequentialChildAligner] for
 *   strict ordered alignment with 1-element lookahead and cascade protection.
 * - **Non-AutoLayout (`figmaDirection` is [IrValue.Unknown]):** Delegates to [UnorderedChildAligner]
 *   for deterministic best-match pairing and bounded wrapper unpacking across z-order frames.
 *
 * Non-visual residual `Spacer` leaves are excluded from sibling matching on both tracks.
 */
class SequentialChildAlignmentStrategy(
    choiceSelector: ChoiceBranchSelector = ChoiceBranchSelector(),
    repeatMatcher: RepeatNodeMatcher = RepeatNodeMatcher(),
    scorer: NodeSimilarityScorer = NodeSimilarityScorer
) : ChildAlignmentStrategy {

    private val sequentialAligner = SequentialChildAligner(choiceSelector, repeatMatcher, scorer)
    private val unorderedAligner = UnorderedChildAligner(choiceSelector, repeatMatcher, scorer)

    /**
     * Aligns [figmaChildren] and [composeChildren] sequentially after filtering non-visual spacers.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @return Deterministic list of sequential alignment steps.
     */
    override fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>
    ): List<ChildAlignmentStep> =
        sequentialAligner.align(figmaChildren, filterVisualComposeNodes(composeChildren))

    /**
     * Selects sequential alignment for Auto Layout containers and deterministic unordered best-match
     * alignment for Figma frames lacking Auto Layout (`direction` is [IrValue.Unknown]).
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @param figmaDirection Layout direction of the parent Figma container.
     * @return Deterministic list of alignment steps for the selected track.
     */
    override fun align(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>
    ): List<ChildAlignmentStep> = alignWithMetadata(figmaChildren, composeChildren, figmaDirection).steps

    /**
     * Selects sequential alignment for Auto Layout containers and deterministic unordered best-match
     * alignment with bounded Compose wrapper unpacking for Figma frames lacking Auto Layout.
     *
     * @param figmaChildren Ordered visible children from a Figma [ContainerNode].
     * @param composeChildren Ordered children from a Compose [ContainerNode].
     * @param figmaDirection Layout direction of the parent Figma container.
     * @return [ChildAlignmentResult] containing alignment steps and wrapper-unwrapping metadata.
     */
    override fun alignWithMetadata(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>
    ): ChildAlignmentResult {
        val visualCompose = filterVisualComposeNodes(composeChildren)
        return when (figmaDirection) {
            is IrValue.Unknown -> unorderedAligner.align(figmaChildren, visualCompose)
            is IrValue.Known, IrValue.Absent -> ChildAlignmentResult(sequentialAligner.align(figmaChildren, visualCompose))
        }
    }
}

/** Canonical lowercase names for standard structural Compose containers. */
internal val GENERIC_COMPOSE_CONTAINER_NAMES: Set<String> =
    setOf("column", "row", "box", "flowrow", "flowcolumn")

/**
 * Filters out non-visual residual `Spacer` leaves from [composeChildren] before sibling matching.
 */
internal fun filterVisualComposeNodes(composeChildren: List<LayoutNode>): List<LayoutNode> =
    composeChildren.filterNot { it is LeafNode && it.kind == LeafKind.SPACER }

/**
 * Builds [ChildAlignmentStep.SkippedOptionalCompose] for optional nodes or [ChildAlignmentStep.UnmatchedCompose] otherwise.
 */
internal fun unmatchedComposeStep(compose: LayoutNode): ChildAlignmentStep =
    if (compose.isOptional) ChildAlignmentStep.SkippedOptionalCompose(compose)
    else ChildAlignmentStep.UnmatchedCompose(compose)

private const val MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH: Int = 2

/**
 * Unwraps up to [MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH] unstyled, zero-padded, non-overlay
 * single-child Figma container wrappers when matching against a bare Compose [TextNode] or
 * [LeafNode], exposing the inner leaf or text directly for R4 evaluation while leaving valid
 * `Container ↔ Container` pairs and styled/padded wrappers untouched (RC-28).
 *
 * @param figma Candidate Figma [LayoutNode] from the enclosing container's children.
 * @param compose Candidate Compose [LayoutNode] being matched against [figma].
 * @return The unwrapped inner [TextNode] or [LeafNode] when compatible, or [figma] unchanged.
 */
internal fun unwrapUnstyledFigmaLeafWrapper(figma: LayoutNode, compose: LayoutNode): LayoutNode {
    if (compose !is TextNode && compose !is LeafNode) return figma
    if (figma !is ContainerNode) return figma

    var current: LayoutNode = figma
    var depth = 0
    while (depth < MAX_UNSTYLED_FIGMA_LEAF_WRAPPER_DEPTH &&
        current is ContainerNode &&
        isUnstyledSingleChildLeafWrapper(current)
    ) {
        current = current.children.single()
        depth++
    }
    val matchesTargetKind = (compose is TextNode && current is TextNode) ||
        (compose is LeafNode && current is LeafNode)
    return if (matchesTargetKind) current else figma
}

/**
 * Returns `true` when [container] is a neutral single-child Figma wrapper with no overlay flag,
 * no scrollability, default visual style, and absent or zero edge padding.
 *
 * @param container Figma container node inspected for wrapper unwrapping.
 * @return `true` if [container] adds no styling, padding, or sibling structure.
 */
private fun isUnstyledSingleChildLeafWrapper(container: ContainerNode): Boolean {
    if (container.isOverlay || container.isScrollable || container.children.size != 1) return false
    if (container.style != StyleProperties()) return false
    return container.padding == IrValue.Absent || container.padding == IrValue.Known(PaddingValues())
}
