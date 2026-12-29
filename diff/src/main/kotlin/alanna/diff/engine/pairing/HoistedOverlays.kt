package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.LayoutNode
import alanna.core.ir.markOptional
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Overlays written deep in the Compose tree that the design places directly on the screen. A sheet inside
 * `Column { if (open) ModalBottomSheet { ... } }` is compared with the design layers of the screen, not with
 * the column's other children.
 *
 * @property root Compose root of the comparison.
 */
internal class HoistedOverlays(private val root: LayoutNode) {
    private val hoisted: MutableSet<LayoutNode> = Collections.newSetFromMap(IdentityHashMap())
    private val rootOverlays: List<LayoutNode> = collectNestedOverlays()

    /**
     * Adjusts the children of a container for the hoisted overlays: the root also gets the overlays found deeper
     * in the tree, and every other container loses its own.
     *
     * @param compose Compose container as it stands in the tree.
     * @param effectiveCompose The same container after wrapper folding.
     * @param children Children of [effectiveCompose].
     * @return The children to pair with the design.
     */
    fun childrenOf(
        compose: LayoutNode,
        effectiveCompose: LayoutNode,
        children: List<LayoutNode>
    ): List<LayoutNode> = when {
        hoisted.isEmpty() -> children
        compose === root || effectiveCompose === root -> children + rootOverlays
        else -> children.filterNot { it in hoisted }
    }

    /**
     * Iteratively collects nested Compose `isOverlay = true` nodes (and floating action buttons
     * placed inside a nested `Scaffold`) below [root]'s direct children into [hoisted] by object
     * identity without copying any container nodes, preserving [ComposeMatchHints] identity lookups.
     */
    private fun collectNestedOverlays(): List<LayoutNode> {
        if (root !is ContainerNode) return emptyList()
        val collected = mutableListOf<LayoutNode>()
        val queue = ArrayDeque<QueuedNode>()
        for (child in root.children) {
            if (!child.isOverlay) {
                enqueueDescendants(child, underBranchingChoice = false, queue = queue)
            }
        }
        while (queue.isNotEmpty()) {
            val (node, underBranchingChoice, fromNestedScaffold) = queue.removeFirst()
            val hoistedFab = fromNestedScaffold && isFloatingActionButtonGroup(node)
            if (node.isOverlay || hoistedFab) {
                if (hoisted.add(node)) {
                    val overlayNode = if (hoistedFab && node is ContainerNode) node.copy(isOverlay = true) else node
                    collected.add(if (underBranchingChoice && !overlayNode.isOptional) overlayNode.markOptional() else overlayNode)
                }
                continue
            }
            enqueueDescendants(node, underBranchingChoice, queue)
        }
        return collected
    }

    /** Enqueues direct descendants of [node] for iterative nested-overlay scanning. */
    private fun enqueueDescendants(
        node: LayoutNode,
        underBranchingChoice: Boolean,
        queue: ArrayDeque<QueuedNode>
    ) {
        when (node) {
            is ContainerNode -> {
                val isScaffold = node.role == ContainerRole.SCAFFOLD
                for (child in node.children) {
                    queue.addLast(QueuedNode(child, underBranchingChoice, fromNestedScaffold = isScaffold))
                }
            }
            is ChoiceNode -> {
                val branching = underBranchingChoice || node.branches.size > 1 || node.hasEmptyAlternative
                val allOverlayBranches = node.branches.all { b -> b.nodes.all { it.isOverlay } } &&
                    node.branches.any { it.nodes.isNotEmpty() }
                if (allOverlayBranches) {
                    hoisted.add(node)
                }
                for (branch in node.branches) {
                    for (child in branch.nodes) {
                        queue.addLast(QueuedNode(child, branching, fromNestedScaffold = false))
                    }
                }
            }
            else -> Unit
        }
    }

    /** Returns `true` when [node] is a floating action button or an unstyled group of floating action buttons. */
    private fun isFloatingActionButtonGroup(node: LayoutNode): Boolean {
        val container = node as? ContainerNode ?: return false
        if (container.role == ContainerRole.FLOATING_ACTION_BUTTON) return true
        return container.style.isUnset &&
            container.children.isNotEmpty() &&
            container.children.all { (it as? ContainerNode)?.role == ContainerRole.FLOATING_ACTION_BUTTON }
    }

    private data class QueuedNode(
        val node: LayoutNode,
        val underBranchingChoice: Boolean,
        val fromNestedScaffold: Boolean
    )
}
