package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutAxis
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.StyleProperties
import alanna.core.ir.isFullFill
import alanna.core.ir.isSpacer
import alanna.core.ir.knownValue
import alanna.diff.engine.IrConformanceDiffVisitor
import alanna.diff.engine.LayoutDiagnostic
import alanna.diff.engine.ProjectedSectionSpacing
import alanna.diff.engine.scoring.NodeSimilarityScorer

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
 * Decouples [IrConformanceDiffVisitor] from child-matching heuristics.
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
        val context = SiblingContext(matchHints, isBarParent)
        return when (figmaDirection) {
            is IrValue.Unknown ->
                unorderedAligner.align(figmaChildren, visualCompose, context, composeDirection)
            is IrValue.Known, IrValue.Absent -> ChildAlignmentResult(
                sequentialAligner.align(figmaChildren, visualCompose, context)
            )
        }
    }
}

/** `true` for a plain layout container that does not wrap into lines, such as a column, row or box. */
internal val ContainerNode.isPlainLayout: Boolean
    get() = role == ContainerRole.LAYOUT && flow == null

/** `true` for a plain layout container that stacks its children on top of each other, such as a box. */
internal val ContainerNode.isPlainStack: Boolean
    get() = isPlainLayout && direction.knownValue() == LayoutDirection.STACK

/**
 * Filters out non-visual residual `Spacer` leaves from [composeChildren] before sibling matching.
 */
internal fun filterVisualComposeNodes(composeChildren: List<LayoutNode>): List<LayoutNode> =
    composeChildren.filterNot { it.isSpacer }

/**
 * Returns the single content child of a stacking [container] whose other children are background
 * layers drawn behind it, e.g. the `Column` in
 * `Box { Image(Modifier.fillMaxSize()); Column(Modifier.padding(16.dp)) { ... } }`.
 * The background layers must come first, because a `Box` draws its children in order.
 *
 * @param container Compose container to look into.
 * @return The content child, or `null` when [container] does not stack its children or has no
 *   background layer followed by exactly one other child.
 */
internal fun contentAboveBackdrop(container: ContainerNode): LayoutNode? {
    if (container.direction.knownValue() != LayoutDirection.STACK) return null
    val visual = filterVisualComposeNodes(container.children)
    val firstContent = visual.indexOfFirst { !isBackdropLayer(it) }
    if (firstContent <= 0) return null
    return visual.drop(firstContent).singleOrNull()
}

/**
 * Returns `true` for a background layer: an image, `Canvas` or other drawn leaf that fills its parent
 * on both axes, such as `Image(Modifier.fillMaxSize())` or `Canvas(Modifier.matchParentSize())`.
 * A condition that only shows such a layer, like `if (bitmap != null) Image(...)`, also counts.
 */
internal fun isBackdropLayer(node: LayoutNode): Boolean = when (node) {
    is LeafNode -> node.kind in BACKDROP_LEAF_KINDS && fillsParent(node)
    is ChoiceNode -> node.branches.any { it.nodes.isNotEmpty() } &&
        node.branches.all { branch -> branch.nodes.isEmpty() || branch.nodes.singleOrNull()?.let(::isBackdropLayer) == true }
    else -> false
}

private fun fillsParent(node: LayoutNode): Boolean =
    LayoutAxis.entries.all { it.sizingOf(node).knownValue()?.isFullFill == true }

/**
 * `true` when this style draws nothing of its own. Clipping alone counts as nothing drawn, e.g. the
 * `Modifier.clipToBounds()` of a screen viewport, because it only cuts off what the children draw.
 */
internal val StyleProperties.drawsNothing: Boolean
    get() = copy(clipsContent = false).isUnset

/** Leaf kinds that can draw a background layer. */
private val BACKDROP_LEAF_KINDS: Set<LeafKind> = setOf(LeafKind.IMAGE, LeafKind.GENERIC)

/**
 * Builds [ChildAlignmentStep.SkippedOptionalCompose] for optional nodes or [ChildAlignmentStep.UnmatchedCompose] otherwise.
 */
internal fun unmatchedComposeStep(compose: LayoutNode): ChildAlignmentStep =
    if (compose.isOptional) ChildAlignmentStep.SkippedOptionalCompose(compose)
    else ChildAlignmentStep.UnmatchedCompose(compose)
