package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.knownValue

/**
 * Pairs the content of a scaffold with the design's content frame when they are the only containers left without a
 * partner. The bars and buttons have their own slots, so what is left on both sides is the content. For example,
 * `Scaffold(topBar = { TopBar() }) { Box { ... } }` against a design with the layers `Top bar` and `Content`.
 *
 * Nothing changes when a side has more than one node left, or when both have a known direction that differs. A Compose
 * box is accepted for any direction, because the design has no layout that puts children on top of each other.
 *
 * @param steps Steps for the children of the scaffold.
 * @return [steps] with the two containers paired, or [steps] unchanged.
 */
internal fun pairScaffoldBody(steps: List<ChildAlignmentStep>): List<ChildAlignmentStep> {
    val layer = steps.filterIsInstance<ChildAlignmentStep.UnmatchedFigma>().singleOrNull { !it.figma.isOverlay } ?: return steps
    val body = steps.filterIsInstance<ChildAlignmentStep.UnmatchedCompose>().singleOrNull { !it.compose.isOverlay } ?: return steps
    val design = layer.figma as? ContainerNode ?: return steps
    val compose = body.compose as? ContainerNode ?: return steps
    if (compose.isOptional || !mayHoldSameContent(design, compose)) return steps
    return steps.mapNotNull { step ->
        when {
            step === layer -> null
            step === body -> ChildAlignmentStep.MatchedPair(design, compose)
            else -> step
        }
    }
}

/** Returns `true` when the directions are equal, one of them is unknown, or the code puts its children in layers. */
private fun mayHoldSameContent(design: ContainerNode, compose: ContainerNode): Boolean {
    val designDirection = design.direction.knownValue() ?: return true
    val composeDirection = compose.direction.knownValue() ?: return true
    return designDirection == composeDirection || composeDirection == LayoutDirection.STACK
}
