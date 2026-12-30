package alanna.diff.rules

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DesignBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Tests [ContentHeight], which computes a Compose node's height from its content.
 */
class ContentHeightTest {

    private fun text(lineHeightSp: Float?, id: String? = null) = TextNode(
        text = "Save",
        fontSizeSp = IrValue.Known(16f),
        lineHeightSp = lineHeightSp?.let { IrValue.Known(it) } ?: IrValue.Absent,
        id = id
    )

    private fun button(
        padding: PaddingValues,
        lineHeightSp: Float,
        touchTarget: IrValue<Float> = IrValue.Absent
    ) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        padding = IrValue.Known(padding),
        constraints = SizingConstraints(
            minHeight = IrValue.Known(DimensionValue.Literal(40f)),
            minimumInteractiveSizeDp = touchTarget
        ),
        children = listOf(text(lineHeightSp))
    )

    private fun fixedHeight(dp: Float) =
        LeafNode(LeafKind.ICON, constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(dp))))

    /**
     * A button is its vertical padding plus the label's line height, but at least its 40dp minimum:
     * 8 + 20 + 8 = 36dp becomes 40dp, while 8 + 28 + 8 = 44dp stays 44dp.
     */
    @ParameterizedTest(name = "padding {0}dp, line height {1}sp -> {2}dp")
    @CsvSource("8, 20, 40", "8, 28, 44", "0, 16, 40", "12, 24, 48")
    fun `computes a button height from padding and line height within the minimum`(
        paddingDp: Float,
        lineHeightSp: Float,
        expectedDp: Float
    ) {
        val node = button(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = paddingDp), lineHeightSp)

        assertEquals(expectedDp, ContentHeight.drawnHeightDp(node))
    }

    /**
     * The default text button padding keeps its 8dp base in the layout, although the drawn inset of a
     * short label is unknown. Any other unknown inset leaves the height unknown.
     */
    @ParameterizedTest(name = "centred in min height={0} -> {1}")
    @CsvSource("true, 44", "false, ")
    fun `uses the 8dp base of a label centred in the minimum height`(centredInMinHeight: Boolean, expectedDp: Float?) {
        val unknown = if (centredInMinHeight) PaddingValues.CENTERED_IN_MIN_HEIGHT else IrValue.Unknown("Padding value could not be read")
        val padding = PaddingValues.symmetric(horizontalDp = 24f, verticalDp = 8f)
            .withContribution(PaddingEdge.TOP, unknown)
            .withContribution(PaddingEdge.BOTTOM, unknown)

        assertEquals(expectedDp, ContentHeight.drawnHeightDp(button(padding, lineHeightSp = 28f)))
    }

    /** `Modifier.fillMaxWidth().aspectRatio(1.5f)` gives the height from the width, so the content does not decide it. */
    @Test
    fun `does not compute a height that follows an aspect ratio`() {
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            constraints = SizingConstraints(aspectRatio = IrValue.Known(1.5f)),
            children = listOf(text(20f))
        )

        assertNull(ContentHeight.drawnHeightDp(node))
    }

    /** A touch target raises the height a node takes up in its parent, not its drawn height. */
    @Test
    fun `raises the layout height to the touch target`() {
        val node = button(PaddingValues(), lineHeightSp = 16f, touchTarget = IrValue.Known(48f))

        assertEquals(40f to 48f, ContentHeight.drawnHeightDp(node) to ContentHeight.layoutHeightDp(node))
    }

    /**
     * A row takes its tallest child and a column adds its children and gaps: a 20sp text and a 48dp
     * icon give a 48dp row, or 20 + 4 + 48 = 72dp in a column with a 4dp gap.
     */
    @ParameterizedTest(name = "{0} -> {1}dp")
    @CsvSource("HORIZONTAL, 48", "VERTICAL, 72")
    fun `combines child heights by the container direction`(direction: LayoutDirection, expectedDp: Float) {
        val container = ContainerNode(
            direction = IrValue.Known(direction),
            spacing = IrValue.Known(Spacing.Uniform(4f)),
            children = listOf(text(20f), fixedHeight(48f))
        )

        assertEquals(expectedDp, ContentHeight.drawnHeightDp(container))
    }

    /** A condition whose branches have the same height keeps that height; different heights give `null`. */
    @ParameterizedTest(name = "second branch {0}sp -> {1}")
    @CsvSource("16, 16", "24, ")
    fun `uses a condition's height only when every branch has it`(secondLineHeightSp: Float, expectedDp: Float?) {
        val choice = ChoiceNode(
            branches = listOf(ChoiceBranch(listOf(text(16f))), ChoiceBranch(listOf(text(secondLineHeightSp))))
        )

        assertEquals(expectedDp, ContentHeight.drawnHeightDp(choice))
    }

    /** Content Alanna cannot measure gives `null`. */
    @ParameterizedTest(name = "{0}")
    @CsvSource("text without line height", "optional child", "icon without height")
    fun `returns null when the content height cannot be read`(case: String) {
        val child: LayoutNode = when (case) {
            "text without line height" -> text(null)
            "optional child" -> text(20f).copy(isOptional = true)
            else -> LeafNode(LeafKind.ICON)
        }
        val row = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(child))

        assertNull(ContentHeight.drawnHeightDp(row))
    }

    /** Only a child whose touch target is taller than its drawn height adds height to its parent. */
    @ParameterizedTest(name = "touch target {0}dp -> {1}")
    @CsvSource("48, true", "40, false")
    fun `detects a touch target taller than the drawn child`(touchTargetDp: Float, expected: Boolean) {
        val row = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(button(PaddingValues(), lineHeightSp = 16f, touchTarget = IrValue.Known(touchTargetDp)))
        )

        assertEquals(expected, ContentHeight.hasTallerTouchTarget(row))
    }

    /** A design text counts as one line when it is less than one and a half line heights tall. */
    @ParameterizedTest(name = "text {0}dp tall -> {1}")
    @CsvSource("20, true", "40, false")
    fun `checks that every design text is on one line`(textHeightDp: Float, expected: Boolean) {
        val design = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text(20f, id = "t")))
        val hints = LayoutMatchHints(designBounds = mapOf("t" to DesignBounds(0f, 0f, 80f, textHeightDp)))

        assertEquals(expected, ContentHeight.isSingleLineDesign(design, hints))
    }

    /** A design text without measured bounds cannot be shown to be on one line. */
    @Test
    fun `does not treat an unmeasured design text as one line`() {
        assertFalse(ContentHeight.isSingleLineDesign(text(20f, id = "t"), LayoutMatchHints()))
    }
}
