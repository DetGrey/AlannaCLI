package alanna.diff.engine.folding

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.shared.ParentScope
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * Tests for design padding around an icon that the Compose code makes by centring the icon.
 */
class CentredInsetTest {

    /** A 44dp design frame with 10dp padding around a 24dp icon. */
    private val design = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        padding = IrValue.Known(PaddingValues(topDp = INSET_DP, startDp = INSET_DP, bottomDp = INSET_DP, endDp = INSET_DP)),
        children = listOf(LeafNode(LeafKind.ICON, id = "icon")),
        id = "frame"
    )

    private fun fixed(dp: Float): IrValue<SizingRule> = IrValue.Known(SizingRule.FIXED(dp))

    /** `Box(Modifier.size(width, height), contentAlignment = Alignment.Center) { Image(...) }`. */
    private fun centredBox(
        width: IrValue<SizingRule> = fixed(FRAME_DP),
        height: IrValue<SizingRule> = fixed(FRAME_DP),
        content: LayoutNode = LeafNode(LeafKind.IMAGE)
    ) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.STACK),
        alignment = Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.CENTER)),
        children = listOf(content),
        constraints = SizingConstraints(horizontal = width, vertical = height)
    )

    /** Context with the 24dp icon placed [iconStart] from the left edge of the 44dp frame. */
    private fun context(iconStart: Float = INSET_DP) = ValidationContext(
        run = RunScope(
            matchHints = LayoutMatchHints(
                designBounds = mapOf(
                    "frame" to DesignBounds(0f, 0f, FRAME_DP, FRAME_DP),
                    "icon" to DesignBounds(iconStart, INSET_DP, iconStart + ICON_DP, INSET_DP + ICON_DP)
                )
            )
        ),
        parent = ParentScope(direction = IrValue.Known(LayoutDirection.HORIZONTAL))
    )

    private fun paddingAfter(compose: ContainerNode, context: ValidationContext = context()): PaddingValues? =
        CentredInset.remove(design, compose, context).padding.knownValue()

    @Test
    fun `removes the padding when the outer size is the same`() {
        assertEquals(PaddingValues(), paddingAfter(centredBox()))
    }

    @Test
    fun `centres the design content when the padding is removed`() {
        val result = CentredInset.remove(design, centredBox(), context())

        assertEquals(Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.CENTER)), result.alignment)
    }

    /** A 40dp tall box leaves 8dp above and below the icon, not 10dp. */
    @Test
    fun `keeps the padding on an axis with another outer size`() {
        assertEquals(PaddingValues(topDp = INSET_DP, bottomDp = INSET_DP), paddingAfter(centredBox(height = fixed(40f))))
    }

    /** A box that follows its content is as small as the icon, so the padding is missing in the code. */
    @Test
    fun `keeps the padding when the code follows the content size`() {
        assertEquals(PaddingValues(topDp = INSET_DP, bottomDp = INSET_DP), paddingAfter(centredBox(height = IrValue.Absent)))
    }

    /** `Modifier.weight(1f).height(44.dp)` has a known height, but its width is set at runtime. */
    @Test
    fun `records the padding as not compared when the outer size is set by a weight`() {
        val box = centredBox(width = IrValue.Absent)
        val weighted = box.copy(constraints = box.constraints.copy(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))))
        val context = context()

        CentredInset.remove(design, weighted, context)

        assertEquals(listOf("start and end padding"), context.run.notCompared.values().map { it.property })
    }

    /** The icon lies 2dp from the start and 18dp from the end, so it is not centred in the design. */
    @Test
    fun `keeps the padding when the design content is not centred`() {
        assertEquals(PaddingValues(startDp = INSET_DP, endDp = INSET_DP), paddingAfter(centredBox(), context(iconStart = 2f)))
    }

    @Test
    fun `keeps the padding when the code does not centre its content`() {
        val box = centredBox().copy(alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.START)))

        assertEquals(design.padding.knownValue(), paddingAfter(box))
    }

    /** An image that fills the box has no space around it. */
    @Test
    fun `keeps the padding when the content fills the container`() {
        val fill: IrValue<SizingRule> = IrValue.Known(SizingRule.FILL())
        val image = LeafNode(LeafKind.IMAGE, constraints = SizingConstraints(horizontal = fill, vertical = fill))

        assertEquals(design.padding.knownValue(), paddingAfter(centredBox(content = image)))
    }

    /** Start and end padding also decide where a text wraps, so it is still compared. */
    @Test
    fun `keeps the start and end padding around a text`() {
        val text = TextNode("Next", IrValue.Known(14f))

        assertEquals(PaddingValues(startDp = INSET_DP, endDp = INSET_DP), paddingAfter(centredBox(content = text)))
    }

    @Test
    fun `keeps the padding when the design positions are not known`() {
        assertEquals(design.padding.knownValue(), paddingAfter(centredBox(), ValidationContext()))
    }

    /** The same 44dp frame, where the design only centres the icon and has no padding. */
    private val centredDesign = design.copy(padding = IrValue.Known(PaddingValues()))

    private fun paddedBox(insetDp: Float, endDp: Float = insetDp, width: IrValue<SizingRule> = IrValue.Known(SizingRule.FILL())) =
        centredBox(width = width).copy(padding = IrValue.Known(PaddingValues(startDp = insetDp, endDp = endDp)))

    private fun unseenPadding(compose: ContainerNode, context: ValidationContext = context()): PaddingValues? =
        CentredInset.addUnseenPadding(centredDesign, compose, context).padding.knownValue()

    /** 8dp at each side of a centred icon cannot be seen, because the design has 10dp of space there. */
    @Test
    fun `leaves out equal padding around centred content`() {
        assertEquals(PaddingValues(startDp = 8f, endDp = 8f), unseenPadding(paddedBox(8f)))
    }

    /** Padding that moves or squeezes the content, or decides the size of the container, can be seen. */
    @Test
    fun `keeps padding that is larger than the space in the design`() {
        assertEquals(PaddingValues(), unseenPadding(paddedBox(12f)))
    }

    @Test
    fun `keeps padding that differs at the two ends`() {
        assertEquals(PaddingValues(), unseenPadding(paddedBox(8f, endDp = 4f)))
    }

    @Test
    fun `keeps padding in a container that follows its content`() {
        assertEquals(PaddingValues(), unseenPadding(paddedBox(8f, width = IrValue.Known(SizingRule.HUG))))
    }

    @Test
    fun `keeps padding when the design content is not centred`() {
        assertEquals(PaddingValues(), unseenPadding(paddedBox(8f), context(iconStart = 18f)))
    }

    private companion object {
        private const val FRAME_DP = 44f
        private const val ICON_DP = 24f
        private const val INSET_DP = 10f
    }
}
