package alanna.diff.engine.pairing

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.RunScope
import alanna.diff.engine.ValidationContext
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SpacingToleranceRule
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

/**
 * Tests for [FreePositionPlacement]: in a design frame without Auto Layout, a child's position is
 * compared with the Compose padding that puts the content at the same place.
 */
class FreePositionPlacementTest {

    private val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(SpacingToleranceRule())))

    // Design: a screen frame without Auto Layout with a 263dp image and, 25dp below it,
    // a content frame placed 24dp from both sides.
    private val design = ContainerNode(
        IrValue.Unknown("No Auto Layout"),
        id = "screen",
        children = listOf(
            LeafNode(LeafKind.IMAGE, id = "image"),
            ContainerNode(
                IrValue.Known(LayoutDirection.VERTICAL),
                id = "content",
                children = listOf(TextNode("Title", IrValue.Known(22f), id = "title"))
            )
        )
    )
    private val bounds = mapOf(
        "screen" to DesignBounds(0f, 0f, 375f, 812f),
        "image" to DesignBounds(0f, 0f, 375f, 263f),
        "content" to DesignBounds(24f, 288f, 351f, 330f)
    )
    private val hints = LayoutMatchHints(designBounds = bounds)

    /**
     * Builds `Column { Image(); Column(Modifier.fillMaxWidth().padding(start, top = 25.dp, end = 24.dp)) { Text("Title") } }`,
     * optionally with a `weight(1f)` image that takes the free space.
     */
    private fun compose(startDp: Float, weightedImage: Boolean = false): ContainerNode = ContainerNode(
        IrValue.Known(LayoutDirection.VERTICAL),
        children = listOf(
            LeafNode(
                LeafKind.IMAGE,
                constraints = if (weightedImage) {
                    SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))))
                } else SizingConstraints()
            ),
            ContainerNode(
                IrValue.Known(LayoutDirection.VERTICAL),
                padding = IrValue.Known(PaddingValues(topDp = 25f, startDp = startDp, bottomDp = 24f, endDp = 24f)),
                constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
                children = listOf(TextNode("Title", IrValue.Known(22f), textSourceKind = TextSourceKind.LITERAL))
            )
        )
    )

    /** The content's 24dp distance from the frame edge matches `padding(start = 24.dp)`, and 16dp does not. */
    @ParameterizedTest
    @CsvSource("24, ''", "16, PADDING_START_MISMATCH")
    fun `compares the position in the frame with compose padding`(startDp: Float, expectedRules: String) {
        val diagnostics = engine.diff(design, compose(startDp), ValidationContext(run = RunScope(matchHints = hints)))

        assertEquals(expectedRules.split(" ").filter { it.isNotEmpty() }, diagnostics.map { it.ruleId }.filter { it.startsWith("PADDING_") })
    }

    /** A `weight(1f)` sibling above takes the free space, so the top distance is not compared. */
    @ParameterizedTest
    @CsvSource("false", "true")
    fun `leaves the top edge unmeasured after a weighted sibling`(weightedImage: Boolean) {
        val shifted = LayoutMatchHints(designBounds = bounds + ("content" to DesignBounds(24f, 400f, 351f, 442f)))

        val diagnostics = engine.diff(design, compose(24f, weightedImage), ValidationContext(run = RunScope(matchHints = shifted)))

        assertEquals(if (weightedImage) emptyList() else listOf("PADDING_TOP_MISMATCH"), diagnostics.map { it.ruleId }.filter { it.startsWith("PADDING_") })
    }

    /**
     * Builds the design of a result screen: a 44dp bar and, as loose layers below it, a badge 51dp
     * under the bar, a heading and a body text.
     */
    private val resultDesign = ContainerNode(
        IrValue.Unknown("No Auto Layout"),
        id = "screen",
        children = listOf(
            LeafNode(LeafKind.IMAGE, id = "bar"),
            LeafNode(LeafKind.IMAGE, id = "badge"),
            TextNode("Heading", IrValue.Known(34f), id = "heading"),
            TextNode("Body", IrValue.Known(15f), id = "body")
        )
    )
    private val resultHints = LayoutMatchHints(
        designBounds = mapOf(
            "screen" to DesignBounds(0f, 0f, 375f, 812f),
            "bar" to DesignBounds(0f, 0f, 375f, 44f),
            "badge" to DesignBounds(110f, 95f, 265f, 250f),
            "heading" to DesignBounds(60f, 280f, 315f, 320f),
            "body" to DesignBounds(40f, 330f, 335f, 370f)
        )
    )

    /**
     * Builds `Column { Bar(); Column { Column(Modifier.padding(top = ...), CenterHorizontally) { Badge(); Text(); Text() } } }`,
     * with the body column optionally inside `when { passed -> ...; else -> ... }`.
     */
    private fun resultCompose(topDp: Float, insideWhen: Boolean): ContainerNode {
        val header = ContainerNode(
            IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(topDp = topDp)),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(
                LeafNode(LeafKind.IMAGE),
                TextNode("Heading", IrValue.Known(34f), textSourceKind = TextSourceKind.LITERAL),
                TextNode("Body", IrValue.Known(15f), textSourceKind = TextSourceKind.LITERAL)
            )
        )
        val body = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(header, LeafNode(LeafKind.ICON)))
        val bodySlot = if (insideWhen) {
            ChoiceNode(branches = listOf(ChoiceBranch(listOf(body)), ChoiceBranch(listOf(LeafNode(LeafKind.ICON)))))
        } else body
        return ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(LeafNode(LeafKind.IMAGE), bodySlot))
    }

    /**
     * The badge sits 51dp below the bar in the design. A section of the badge and the two texts is
     * compared with `padding(top = 51.dp)` on the Compose header, also when the header is the first
     * child of a body column inside a `when` branch.
     */
    @ParameterizedTest
    @CsvSource("51, false, ''", "60, false, PADDING_TOP_MISMATCH", "60, true, PADDING_TOP_MISMATCH")
    fun `compares the top of a section of loose layers with compose padding`(topDp: Float, insideWhen: Boolean, expectedRules: String) {
        val diagnostics = engine.diff(resultDesign, resultCompose(topDp, insideWhen), ValidationContext(run = RunScope(matchHints = resultHints)))

        assertEquals(expectedRules.split(" ").filter { it.isNotEmpty() }, diagnostics.map { it.ruleId }.filter { it.startsWith("PADDING_") })
    }

    /**
     * A bar that covers the top of the section, e.g. a translucent bar over the picture, places the
     * section by overlap. Its top edge is then not compared with Compose padding.
     */
    @ParameterizedTest
    @CsvSource("44, PADDING_TOP_MISMATCH", "110, ''")
    fun `leaves the top of a section unmeasured under a covering layer`(barBottom: Float, expectedRules: String) {
        val hints = resultHints.copy(designBounds = resultHints.designBounds + ("bar" to DesignBounds(0f, 0f, 375f, barBottom)))

        val diagnostics = engine.diff(resultDesign, resultCompose(60f, insideWhen = false), ValidationContext(run = RunScope(matchHints = hints)))

        assertEquals(expectedRules.split(" ").filter { it.isNotEmpty() }, diagnostics.map { it.ruleId }.filter { it.startsWith("PADDING_") })
    }
}
