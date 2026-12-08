package alanna.diff.engine

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tests for label matching and unordered text pairing in [NodeSimilarityScorer].
 */
class NodeSimilarityScorerTest {

    /**
     * Verifies that a designer's layer name matches the Compose call name when they differ only by
     * case, spaces, hyphens, or underscores, and that different or blank names do not match.
     */
    @ParameterizedTest(name = "''{0}'' vs ''{1}'' -> {2}")
    @CsvSource(
        "Top app bar, TopAppBar, true",
        "top-app-bar, TopAppBar, true",
        "top_app_bar, TopAppBar, true",
        "' Card ', card, true",
        "Top bar, TopAppBar, false",
        "' ', TopAppBar, false",
        "'-', '_', false"
    )
    fun `hasMatchingLabel ignores case and word separators`(figmaLabel: String, composeLabel: String, expected: Boolean) {
        assertEquals(expected, NodeSimilarityScorer.hasMatchingLabel(figmaLabel, composeLabel))
    }

    /**
     * In a frame without Auto Layout, a text read from data, e.g. `Text(question.text)`, pairs with a
     * design text of the same font size. A different size gives no pair.
     */
    @ParameterizedTest(name = "design {0}sp vs compose 22sp -> paired={1}")
    @CsvSource("22, true", "13, false")
    fun `pairs a data text with a design text of the same font size`(designSizeSp: Float, paired: Boolean) {
        val design = TextNode("How many times a day?", IrValue.Known(designSizeSp))
        val compose = TextNode("question.text", IrValue.Known(22f), textSourceKind = TextSourceKind.EXPRESSION)

        assertEquals(paired, NodeSimilarityScorer.scoreForUnorderedMatch(design, compose) > 0)
    }

    /**
     * An icon glyph layer is named after its own character, e.g. U+100063. That name is not a
     * label, so it does not conflict with the Compose name `Icon`. A real layer name such as
     * `Settings 1` still does.
     */
    @ParameterizedTest(name = "design icon named ''{0}'' vs Compose Icon -> paired={1}")
    @CsvSource("\uDBC0\uDC63, true", "Settings 1, false")
    fun `an icon glyph name does not conflict with the Compose icon name`(designName: String, paired: Boolean) {
        val design = LeafNode(kind = LeafKind.ICON, name = designName)
        val compose = LeafNode(kind = LeafKind.ICON, name = "Icon")

        assertEquals(paired, NodeSimilarityScorer.scoreForUnorderedMatch(design, compose) > 0)
    }

    /**
     * A list row drawn as a design group without Auto Layout keeps its layers in drawing order, e.g.
     * `Text, Line, Icon, Icon`, while the loop item is `Column { Row { Icon; Text; Icon }; Divider }`.
     * The first layer is not the first item, so the group still qualifies as one item of the loop.
     */
    @Test
    fun `a free-positioned design row qualifies as a loop item`() {
        val design = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            children = listOf(
                TextNode("How many?", IrValue.Known(16f)),
                LeafNode(kind = LeafKind.DIVIDER),
                LeafNode(kind = LeafKind.ICON),
                LeafNode(kind = LeafKind.ICON)
            )
        )
        val template = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    children = listOf(
                        LeafNode(kind = LeafKind.ICON),
                        TextNode("question.text", IrValue.Known(16f), textSourceKind = TextSourceKind.EXPRESSION),
                        LeafNode(kind = LeafKind.ICON)
                    )
                ),
                LeafNode(kind = LeafKind.DIVIDER)
            )
        )

        val score = NodeSimilarityScorer.scoreRepeatTemplateGroup(listOf(design), listOf(template))

        assertTrue(score >= NodeSimilarityScorer.MIN_REPEAT_CONTAINER_ITEM_SCORE)
    }
}
