package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutNode
import alanna.diff.engine.scoring.collectSubtreeSignals
import alanna.diff.engine.scoring.scoreSemanticSubtreeOverlap
import alanna.diff.shared.filterVisualComposeNodes

/**
 * Chooses a branch by pairing the children of each branch with the design, for a condition that shows the whole
 * content of a container. For example, a sheet has
 * `when (mode) { Search -> SearchContent(); Details -> DetailsContent(); Hidden -> Unit }`, and the design draws one
 * of them. The texts are often only known when the app runs, so the way the children fit is compared too.
 *
 * @property pairChildren Pairs design children with visual Compose children, in that order.
 */
internal class SoleContentBranchChooser(
    private val pairChildren: (List<LayoutNode>, List<LayoutNode>, SiblingContext) -> List<ChildAlignmentStep>
) {

    /**
     * Returns the branch whose content fits [design] best. A shared text or name counts for a branch, and a child
     * without a partner counts against it. Loading branches are left out, because a placeholder often has the same
     * structure as the content it stands in for.
     *
     * @param choice Condition that is the last Compose child.
     * @param design The only design child that is left.
     * @param context Hints and parent information.
     * @return The best branch, or `null` when two branches fit equally well, when fewer than two branches show a
     *   single container, or when [design] is not a group of layers.
     */
    fun choose(choice: ChoiceNode, design: LayoutNode?, context: SiblingContext): ChoiceBranch? {
        if (design !is ContainerNode || design.children.size < 2) return null
        val shown = choice.branches.filter { !it.isLoading && filterVisualComposeNodes(it.nodes).isNotEmpty() }
        if (shown.size < 2) return null
        val fits = shown.map { branch -> fitOf(contentOf(branch.nodes) ?: return null, design, context) }
        val best = fits.max()
        return if (fits.count { it == best } == 1) shown[fits.indexOf(best)] else null
    }

    /** Scores how well the children of [content] fit [design]. A different direction is the worst fit. */
    private fun fitOf(content: ContainerNode, design: ContainerNode, context: SiblingContext): Int {
        val pair = context.foldPair(design, content)
        val figma = pair.figma as? ContainerNode ?: return Int.MIN_VALUE
        val compose = pair.compose as? ContainerNode ?: return Int.MIN_VALUE
        if (figma.direction != compose.direction) return Int.MIN_VALUE
        val steps = pairChildren(figma.children, filterVisualComposeNodes(compose.children), context)
        return scoreSemanticSubtreeOverlap(listOf(content), collectSubtreeSignals(listOf(design))) - steps.count { it.isUnpaired }
    }

    /**
     * Returns the container that a branch shows. Overlays are left out, and so is a condition that shows nothing in
     * its other branches, e.g. `if (item == null) return` before the content.
     */
    private fun contentOf(nodes: List<LayoutNode>): ContainerNode? =
        when (val only = filterVisualComposeNodes(nodes).filterNot { it.isOverlay }.singleOrNull()) {
            is ContainerNode -> only
            is ChoiceNode -> only.branches.singleOrNull { it.nodes.isNotEmpty() }?.let { contentOf(it.nodes) }
            else -> null
        }
}
