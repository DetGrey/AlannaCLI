package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.core.ir.isOverlayOrScrollable
import alanna.core.ir.mergeWith
import alanna.diff.engine.folding.CandidatePair
import alanna.diff.engine.folding.isUnstyledStaticContainer
import alanna.diff.engine.scoring.ChoiceBranchSelector
import alanna.diff.shared.filterVisualComposeNodes

/**
 * Finds the content of a screen when it lies behind a condition that looks like it shows nothing. For example,
 * `val items = state.items ?: return` followed by `LazyColumn { items(items) { Row(it) } }` has one branch with the
 * list and one that is empty. The texts of the list are only known when the app runs, so no text or name points to
 * the branch with the list, and the empty branch is chosen.
 *
 * When the design has one layer left for the content and the code has nothing else to show there, the layer must be
 * what the condition holds.
 *
 * @property choiceSelector Tells which branch of a condition is chosen on names and texts.
 * @property branchChooser Chooses between several possible contents.
 */
internal class HiddenContentPairing(
    private val choiceSelector: ChoiceBranchSelector,
    private val branchChooser: SoleContentBranchChooser
) {

    /**
     * Finds the hidden container that belongs to the only content layer in [figma].
     *
     * @param figma All design siblings. Those on top of the content, e.g. a floating bar, are not content.
     * @param freeCompose Compose siblings without a partner, after conditions are replaced by the chosen branch.
     * @param visualCompose Compose siblings with their conditions.
     * @param context Hints and parent information.
     * @return The content layer without the plain frames around it and the container it belongs to, or `null` when
     *   the design has another number of content layers, when a Compose sibling that is always shown is still free, or
     *   when it is not clear which content the design draws.
     */
    fun find(
        figma: List<LayoutNode>,
        freeCompose: List<LayoutNode>,
        visualCompose: List<LayoutNode>,
        context: SiblingContext
    ): CandidatePair? {
        val design = figma.singleOrNull { !it.isOverlay } as? ContainerNode ?: return null
        if (freeCompose.any { !it.isOverlay && !it.isOptional }) return null
        val contents = visualCompose.filterIsInstance<ChoiceNode>()
            .filter { looksEmpty(it, figma) }
            .map(::contentsOf)
            .singleOrNull { it.isNotEmpty() } ?: return null
        val group = innermostGroup(design, context)
        val content = contents.singleOrNull()
            ?: branchChooser.choose(ChoiceNode(contents.map { ChoiceBranch(listOf(it)) }), group, context)?.nodes?.single()
            ?: return null
        return CandidatePair(group, content)
    }

    /** Returns `true` when the branch chosen on names and texts shows nothing. */
    private fun looksEmpty(choice: ChoiceNode, figma: List<LayoutNode>): Boolean = choiceSelector
        .expandInUnorderedOrOverlayContainer(listOf(choice), figma, ChoiceBranchSelector.MAX_OVERLAY_CHOICE_EXPANSIONS)
        .isEmpty()

    /**
     * Returns the single container that each branch of [choice] shows, also when it lies behind another condition.
     * A branch that shows a loading placeholder or several elements is left out.
     */
    private fun contentsOf(choice: ChoiceNode): List<ContainerNode> = choice.branches.filterNot { it.isLoading }.flatMap { branch ->
        when (val content = filterVisualComposeNodes(branch.nodes).singleOrNull { !it.isOverlay }) {
            is ContainerNode -> listOf(content)
            is ChoiceNode -> contentsOf(content)
            else -> emptyList()
        }
    }

    /**
     * Opens frames that only hold one plain frame, down to the frame with the layers of the content. That frame takes
     * over the background and the padding of the opened frames, so they are still compared.
     */
    private fun innermostGroup(design: ContainerNode, context: SiblingContext): ContainerNode {
        var group = design
        while (true) {
            val inner = group.children.singleOrNull() as? ContainerNode ?: return group
            if (group.isOverlayOrScrollable || !isUnstyledStaticContainer(inner, context.matchHints)) return group
            group = inner.copy(padding = inner.padding.mergeWith(group.padding), style = group.style)
        }
    }
}
