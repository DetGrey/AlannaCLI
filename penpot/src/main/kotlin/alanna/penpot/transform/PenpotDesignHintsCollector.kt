package alanna.penpot.transform

import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DesignVerticalBounds
import alanna.penpot.model.PenpotNode
import alanna.penpot.model.PenpotShapeType

/**
 * Collects comparison hints ([DesignSectionHints] and [DesignBounds]) from a reconstructed
 * [PenpotNode] tree so `:diff` can fold undecorated wrappers, group free-positioned layers,
 * and prune system UI chrome identically to Figma designs.
 */
object PenpotDesignHintsCollector {

    /**
     * Collects section measurements, undecorated-frame flags, and vector flags indexed by shape UUID.
     *
     * @param root Root [PenpotNode] of the screen or component.
     * @return Hints map indexed by Penpot shape ID.
     */
    fun collectDesignSectionHints(root: PenpotNode): Map<String, DesignSectionHints> = buildMap {
        val pending = ArrayDeque<PenpotNode>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val current = pending.removeLast()
            val shape = current.shape
            if (!shape.isVisible) continue
            if (shape.id.isNotBlank()) {
                buildHintsFor(current)?.let { put(shape.id, it) }
            }
            for (child in current.children.asReversed()) {
                pending.add(child)
            }
        }
    }

    /**
     * Collects the canvas bounding box of every visible Penpot shape indexed by shape UUID.
     *
     * @param root Root [PenpotNode] of the screen or component.
     * @return Canvas bounds map indexed by Penpot shape ID.
     */
    fun collectDesignBounds(root: PenpotNode): Map<String, DesignBounds> = buildMap {
        val pending = ArrayDeque<PenpotNode>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val current = pending.removeLast()
            val shape = current.shape
            if (!shape.isVisible) continue
            val bounds = shape.validBounds()
            if (bounds != null && shape.id.isNotBlank()) {
                put(shape.id, bounds)
            }
            for (child in current.children.asReversed()) {
                pending.add(child)
            }
        }
    }

    private fun buildHintsFor(node: PenpotNode): DesignSectionHints? {
        val shape = node.shape
        val bounds = shape.validBounds()
        val isVector = (shape.shapeType in VECTOR_TYPES && shape.shadow.none { !it.hidden }) ||
            PenpotVectorMapper.isVectorDrawing(node)
        if (isVector && bounds != null) {
            return DesignSectionHints(
                verticalBounds = null,
                isUndecoratedFrame = false,
                widthDp = bounds.width,
                heightDp = bounds.height,
                isVectorDrawing = true
            )
        }
        if (shape.shapeType != PenpotShapeType.FRAME && shape.shapeType != PenpotShapeType.GROUP) {
            return null
        }
        val verticalBounds = bounds?.let {
            if (it.bottom > it.top) DesignVerticalBounds(it.top, it.bottom) else null
        }
        val drawsNothing = shape.isUnstyledFrame(ignoreCornerRadius = true)
        val isUndecorated = shape.isUnstyledFrame(ignoreCornerRadius = false)
        return DesignSectionHints(
            verticalBounds = verticalBounds,
            isUndecoratedFrame = isUndecorated,
            widthDp = bounds?.width,
            heightDp = bounds?.height,
            drawsNothing = drawsNothing
        )
    }

    private val VECTOR_TYPES = setOf(PenpotShapeType.PATH, PenpotShapeType.BOOL, PenpotShapeType.SVG_RAW)
}
