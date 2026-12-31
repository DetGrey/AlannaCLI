package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.RepeatNode
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.engine.scoring.NodeSimilarityScorer
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.ProjectedSectionSpacing
import alanna.diff.shared.filterVisualComposeNodes

/**
 * Atomic alignment step produced when synchronizing a Figma container's children
 * against a Compose container's children.
 */
sealed interface ChildAlignmentStep {

    /**
     * A 1:1 matched pair of concrete Figma and Compose child nodes.
     *
     * @property designBounds Bounds of a design section built for this pair from loose layers, or
     *   `null` for a real design layer, whose bounds are found through its ID.
     */
    data class MatchedPair(
        val figma: LayoutNode,
        val compose: LayoutNode,
        val designBounds: DesignBounds? = null
    ) : ChildAlignmentStep

    /** A scrollable content area whose Figma sections are grouped differently from Compose. */
    data class GroupedContent(
        val figma: ContainerNode,
        val compose: ContainerNode,
        val figmaChildren: List<LayoutNode>,
        val unpairedSections: List<ContainerNode>,
        val siblingDirection: IrValue<LayoutDirection>,
        val orderMismatch: LayoutDiagnostic?,
        val fixedPair: MatchedPair? = null,
        val sectionSpacing: ProjectedSectionSpacing? = null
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

/** `true` when the step leaves a required node without a fitting partner. */
internal val ChildAlignmentStep.isUnpaired: Boolean
    get() = this is ChildAlignmentStep.UnmatchedFigma ||
        this is ChildAlignmentStep.UnmatchedCompose ||
        this is ChildAlignmentStep.TypeMismatch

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
 * Decouples the tree traversal from child-matching heuristics.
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
     * @param matchHints Optional design section hints for recognizing unstyled, non-clipping Figma leaf wrappers.
     * @param isBarParent Whether the enclosing Compose parent is a top app bar or a marked navigation bar.
     * @param composeDirection Layout direction of the parent Compose container.
     * @return [ChildAlignmentResult] pairing ordered steps with wrapper-unwrapping metadata.
     */
    fun alignWithMetadata(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>,
        matchHints: LayoutMatchHints = LayoutMatchHints(),
        isBarParent: Boolean = false,
        composeDirection: IrValue<LayoutDirection> = IrValue.Absent
    ): ChildAlignmentResult = ChildAlignmentResult(align(figmaChildren, composeChildren, figmaDirection))
}

/**
 * Two-track sibling alignment router (NFR-06, NFR-07):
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
        sequentialAligner.align(figmaChildren, filterVisualComposeNodes(composeChildren), SiblingContext(LayoutMatchHints()))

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
     * @param matchHints Optional design section hints for recognizing unstyled, non-clipping Figma leaf wrappers.
     * @param isBarParent Whether the enclosing Compose parent is a top app bar or a marked navigation bar.
     * @param composeDirection Layout direction of the parent Compose container.
     * @return [ChildAlignmentResult] containing alignment steps and wrapper-unwrapping metadata.
     */
    override fun alignWithMetadata(
        figmaChildren: List<LayoutNode>,
        composeChildren: List<LayoutNode>,
        figmaDirection: IrValue<LayoutDirection>,
        matchHints: LayoutMatchHints,
        isBarParent: Boolean,
        composeDirection: IrValue<LayoutDirection>
    ): ChildAlignmentResult {
        val visualCompose = filterVisualComposeNodes(composeChildren)
        val context = SiblingContext(matchHints, isBarParent, composeDirection)
        return when (figmaDirection) {
            is IrValue.Unknown ->
                unorderedAligner.align(figmaChildren, visualCompose, context, composeDirection)
            is IrValue.Known, IrValue.Absent -> ChildAlignmentResult(
                sequentialAligner.align(figmaChildren, visualCompose, context)
            )
        }
    }
}

/**
 * Builds [ChildAlignmentStep.SkippedOptionalCompose] for optional nodes or [ChildAlignmentStep.UnmatchedCompose] otherwise.
 */
internal fun unmatchedComposeStep(compose: LayoutNode): ChildAlignmentStep =
    if (compose.isOptional) ChildAlignmentStep.SkippedOptionalCompose(compose)
    else ChildAlignmentStep.UnmatchedCompose(compose)
