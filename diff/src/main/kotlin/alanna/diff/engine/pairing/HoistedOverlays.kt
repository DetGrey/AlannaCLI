package alanna.diff.engine.pairing

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.knownValue
import alanna.core.ir.markOptional
import alanna.diff.engine.scoring.isFloatingActionButtonPair
import alanna.diff.shared.hasNoKnownPadding
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Overlays written deep in the Compose tree that the design places directly on the screen. A sheet inside
 * `Column { if (open) ModalBottomSheet { ... } }` is compared with the design layers of the screen, not with
 * the column's other children.
 *
 * A floating action button in the content of the screen is treated in the same way when the design places it directly
 * on the screen, e.g. `Scaffold { Box { List(); Box(Modifier.align(Alignment.BottomEnd)) { AddButton() } } }`.
 *
 * @property root Compose root of the comparison.
 * @param design Design root of the comparison. A button in the content is only moved when it has a partner here.
 */
internal class HoistedOverlays(private val root: LayoutNode, design: LayoutNode) {
    /** Design containers placed on top of the screen, or none when the code already has the button on the root. */
    private val screenOverlays: List<ContainerNode> =
        if (childrenOf(root).any(::isFloatingActionButtonGroup)) emptyList()
        else childrenOf(design).filterIsInstance<ContainerNode>().filter { it.isOverlay }
    private var movedContentButton = false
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
     * Prepares a nested scaffold for wrapper folding by leaving out children that are compared on the root. A
     * scaffold with one plain container left only places that container, so the container is returned with the
     * scaffold's size and paint.
     *
     * Example: `Scaffold(floatingActionButton = { AddButton() }) { LazyColumn { ... } }` inside a screen is
     * compared as the list.
     *
     * @param compose Compose container as it stands in the tree.
     * @return The container to compare, or [compose] unchanged for other containers and for the root.
     */
    fun withoutHoistedChildren(compose: ContainerNode): ContainerNode {
        if (compose.role != ContainerRole.SCAFFOLD || compose === root) return compose
        val rest = compose.children.filterNot { it in hoisted }
        if (rest.size == compose.children.size) return compose
        val content = rest.singleOrNull() as? ContainerNode
        if (content == null || !content.style.isUnset || !hasNoKnownPadding(content.padding)) return compose.copy(children = rest)
        return content.copy(
            padding = IrValue.Absent,
            constraints = compose.constraints,
            style = compose.style,
            isOptional = compose.isOptional
        )
    }

    /**
     * Returns `true` when a button from the content or from a nested scaffold is compared as a child of this container.
     * The code has one child less than the design then, so the child counts should not be compared.
     */
    fun addsContentButtonTo(compose: LayoutNode, effectiveCompose: LayoutNode): Boolean =
        (movedContentButton || rootOverlays.any(::isFloatingActionButtonGroup)) &&
            (compose === root || effectiveCompose === root)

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
            val queued = queue.removeFirst()
            val contentButton = moveContentButton(queued)
            if (contentButton != null) {
                collected.add(contentButton)
                continue
            }
            val hoistedFab = queued.fromNestedScaffold && isFloatingActionButtonGroup(queued.node)
            if (queued.node.isOverlay || hoistedFab) {
                if (hoisted.add(queued.node)) collected.add(asRootOverlay(queued, hoistedFab))
                continue
            }
            enqueueDescendants(queued.node, queued.underBranchingChoice, queue)
        }
        return collected
    }

    /** Returns the overlay as it is compared on the root. It is optional when only one branch of a condition shows it. */
    private fun asRootOverlay(queued: QueuedNode, isScaffoldButton: Boolean): LayoutNode {
        val node = queued.node
        val overlay = if (isScaffoldButton && node is ContainerNode) node.copy(isOverlay = true) else node
        return if (queued.underBranchingChoice && !overlay.isOptional) overlay.markOptional() else overlay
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
                val holdsLayers = node.direction.knownValue() == LayoutDirection.STACK && node.children.size > 1
                for (child in node.children) {
                    queue.addLast(QueuedNode(child, underBranchingChoice, isScaffold, fromLayers = holdsLayers))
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

    /**
     * Takes the floating action button out of a layer of a box, see [findContentButton]. The layer is hidden from the
     * box, and the button becomes an overlay on the root. It is optional when the code only shows it sometimes.
     *
     * @return The button, or `null` when [queued] holds no button to move.
     */
    private fun moveContentButton(queued: QueuedNode): LayoutNode? {
        if (!queued.fromLayers) return null
        val button = findContentButton(queued.node)?.copy(isOverlay = true) ?: return null
        hoisted.add(queued.node)
        movedContentButton = true
        return if (queued.underBranchingChoice || queued.node.isOptional) button.markOptional() else button
    }

    /**
     * Returns the floating action button in [node], a layer of a box, when the design has the same button on top of
     * the screen. The button may lie alone in a box that only places it.
     */
    private fun findContentButton(node: LayoutNode): ContainerNode? {
        if (screenOverlays.isEmpty() || !isFloatingActionButtonGroup(node)) return null
        val button = if (isFloatingActionButton(node)) node else childrenOf(node).singleOrNull()
        if (button !is ContainerNode) return null
        return if (screenOverlays.any { isFloatingActionButtonPair(it, button) }) button else null
    }

    private fun childrenOf(node: LayoutNode): List<LayoutNode> = (node as? ContainerNode)?.children.orEmpty()

    private fun isFloatingActionButton(node: LayoutNode): Boolean =
        (node as? ContainerNode)?.role == ContainerRole.FLOATING_ACTION_BUTTON

    /** Returns `true` when [node] is a floating action button or an unstyled group of floating action buttons. */
    private fun isFloatingActionButtonGroup(node: LayoutNode): Boolean {
        val container = node as? ContainerNode ?: return false
        if (isFloatingActionButton(container)) return true
        return container.style.isUnset &&
            container.children.isNotEmpty() &&
            container.children.all(::isFloatingActionButton)
    }

    /**
     * A node still to be searched.
     *
     * @property underBranchingChoice Whether the node is only shown in one branch of a condition.
     * @property fromNestedScaffold Whether the parent is a scaffold.
     * @property fromLayers Whether the parent is a box with several children on top of each other.
     */
    private data class QueuedNode(
        val node: LayoutNode,
        val underBranchingChoice: Boolean,
        val fromNestedScaffold: Boolean,
        val fromLayers: Boolean = false
    )
}
