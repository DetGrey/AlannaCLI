package alanna.diff.engine

import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    /** `repeat(3) { Box(Modifier.size(6.dp).background(color, CircleShape)) }` draws ellipses; an unpainted box draws nothing. */
    @ParameterizedTest(name = "painted {0}")
    @ValueSource(booleans = [true, false])
    fun `a painted box in a loop qualifies against a design ellipse`(isPainted: Boolean) {
        val group = listOf(LeafNode(kind = LeafKind.GENERIC, name = "Ellipse 213"))
        val background = if (isPainted) IrValue.Unknown("Background paint could not be read") else IrValue.Absent
        val template = listOf(
            ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", style = StyleProperties(background = background))
        )

        val score = NodeSimilarityScorer.scoreRepeatTemplateGroup(group, template)

        assertEquals(isPainted, score >= NodeSimilarityScorer.minimumRepeatTemplateScore(template, group))
    }

    private fun fixed(dp: Float) = SizingConstraints(
        horizontal = IrValue.Known(SizingRule.FIXED(dp)),
        vertical = IrValue.Known(SizingRule.FIXED(dp))
    )

    /** Design FAB: a frame holding an icon frame that holds the vector, as Figma exports it. */
    private fun designFab(name: String?, sizeDp: Float = 56f) = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = name,
        constraints = fixed(sizeDp),
        children = listOf(
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), name = "icon/plus", constraints = fixed(24f),
                children = listOf(LeafNode(kind = LeafKind.ICON, name = "vector")))
        )
    )

    /** Compose FAB: `FloatingActionButton(Modifier.size(56.dp)) { Icon(...) }`. */
    private fun composeFab(name: String = "FloatingActionButton", sizeDp: Float = 56f) = ContainerNode(
        IrValue.Known(LayoutDirection.STACK),
        name = name,
        constraints = fixed(sizeDp),
        children = listOf(LeafNode(kind = LeafKind.ICON, name = "Icon"))
    )

    /** The design layer name alone marks the frame as a floating action button. */
    @ParameterizedTest(name = "design name \"{0}\"")
    @ValueSource(strings = ["FAB", "fab", "Floating action button", "FAB / Add", "FAB - primary"])
    fun `pairs a floating action button with a design layer named as one`(name: String) {
        assertTrue(NodeSimilarityScorer.hasContainerMatchEvidence(designFab(name, sizeDp = 70f), composeFab()))
    }

    /** One icon in a frame of the button's size also counts, for each Material 3 FAB variant. */
    @ParameterizedTest(name = "{0} at {1}dp")
    @CsvSource(
        "FloatingActionButton, 56",
        "SmallFloatingActionButton, 40",
        "LargeFloatingActionButton, 96",
        "ExtendedFloatingActionButton, 56"
    )
    fun `pairs a floating action button with an icon frame of its size`(name: String, sizeDp: Float) {
        assertTrue(NodeSimilarityScorer.isFloatingActionButtonPair(designFab("Add", sizeDp), composeFab(name, sizeDp)))
    }

    /** Neither the name nor the shape fits, or the Compose node is not a FAB. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["other size", "name with fab inside", "not a FAB in Compose", "two children"])
    fun `does not pair a floating action button without name or shape evidence`(case: String) {
        val (design, compose) = when (case) {
            "other size" -> designFab("Add", sizeDp = 48f) to composeFab()
            "name with fab inside" -> designFab("Prefab card", sizeDp = 48f) to composeFab()
            "not a FAB in Compose" -> designFab("FAB") to composeFab(name = "IconButton")
            else -> designFab("Add").let { it.copy(children = it.children + LeafNode(kind = LeafKind.ICON)) } to composeFab()
        }

        assertFalse(NodeSimilarityScorer.isFloatingActionButtonPair(design, compose))
    }

    /**
     * Text evidence counts a shared literal text and a design label that has the fixed beginning or
     * ending of a Compose template, e.g. "Total (4)" against `"Total ($count)"`.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "literal text, Total, Total, LITERAL, '', '', 1",
        "template beginning, Total (4), Total (\$count), EXPRESSION, Total (, '', 1",
        "template ending, 4 deals found, \$deals deals found, EXPRESSION, '', deals found, 1",
        "template beginning and ending, Total 4 articles, Total \$count articles, EXPRESSION, Total , articles, 1",
        "short template ending, 4 kg, \$weight kg, EXPRESSION, '', kg, 0",
        "other template ending, 4 deals found, \$count items left, EXPRESSION, '', items left, 0",
        "unrelated text, Total, Other, LITERAL, '', '', 0"
    )
    fun `counts the design labels a Compose text explains`(
        case: String,
        designText: String,
        composeText: String,
        sourceKind: TextSourceKind,
        prefix: String,
        suffix: String,
        expected: Int
    ) {
        val text = TextNode(composeText, IrValue.Known(14f), textSourceKind = sourceKind)
        val hints = ComposeMatchHintsBuilder().apply {
            recordTextPrefix(composeText, prefix)
            recordTextSuffix(composeText, suffix)
        }.build()
        val design = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(TextNode(designText, IrValue.Known(14f))))
        val compose = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text))

        assertEquals(expected, NodeSimilarityScorer.countTextEvidence(design, compose, hints))
    }
}
