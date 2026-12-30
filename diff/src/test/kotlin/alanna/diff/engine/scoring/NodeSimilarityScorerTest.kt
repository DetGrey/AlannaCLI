package alanna.diff.engine.scoring

import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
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
        assertEquals(expected, hasMatchingLabel(figmaLabel, composeLabel))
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

        val score = scoreRepeatTemplateGroup(listOf(design), listOf(template))

        assertTrue(score >= MIN_REPEAT_CONTAINER_ITEM_SCORE)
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

        val score = scoreRepeatTemplateGroup(group, template)

        assertEquals(isPainted, score >= minimumRepeatTemplateScore(template, group))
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
    private fun composeFab(sizeDp: Float = 56f, role: ContainerRole = ContainerRole.FLOATING_ACTION_BUTTON) = ContainerNode(
        IrValue.Known(LayoutDirection.STACK),
        name = "FloatingActionButton",
        role = role,
        constraints = fixed(sizeDp),
        children = listOf(LeafNode(kind = LeafKind.ICON, name = "Icon"))
    )

    /** The design layer name alone marks the frame as a floating action button. */
    @ParameterizedTest(name = "design name \"{0}\"")
    @ValueSource(strings = ["FAB", "fab", "Floating action button", "FAB / Add", "FAB - primary"])
    fun `pairs a floating action button with a design layer named as one`(name: String) {
        assertTrue(hasContainerMatchEvidence(designFab(name, sizeDp = 70f), composeFab()))
    }

    /** One icon in a frame of the button's size also counts, also when the design is rounded by 1dp. */
    @ParameterizedTest(name = "design {0}dp, button {1}dp")
    @CsvSource("56, 56", "40, 40", "96, 96", "57, 56")
    fun `pairs a floating action button with an icon frame of its size`(designDp: Float, buttonDp: Float) {
        assertTrue(isFloatingActionButtonPair(designFab("Add", designDp), composeFab(buttonDp)))
    }

    /** Neither the name nor the shape fits, or the Compose node is not a FAB. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["other size", "name with fab inside", "not a FAB in Compose", "two children"])
    fun `does not pair a floating action button without name or shape evidence`(case: String) {
        val (design, compose) = when (case) {
            "other size" -> designFab("Add", sizeDp = 48f) to composeFab()
            "name with fab inside" -> designFab("Prefab card", sizeDp = 48f) to composeFab()
            "not a FAB in Compose" -> designFab("FAB") to composeFab(role = ContainerRole.ICON_BUTTON)
            else -> designFab("Add").let { it.copy(children = it.children + LeafNode(kind = LeafKind.ICON)) } to composeFab()
        }

        assertFalse(isFloatingActionButtonPair(design, compose))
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

        assertEquals(expected, countTextEvidence(design, compose, hints))
    }

    /**
     * Verifies that lazy containers sample each design child against the best-matching Compose
     * template rather than positionally, so a single-repeat lazy list with matching item direction
     * beats a multi-section lazy list whose items have a mismatched direction.
     */
    @Test
    fun `scores lazy containers by best template match rather than child count`() {
        val verticalCard = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
        val horizontalCard = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL))
        val figmaList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(verticalCard, verticalCard, verticalCard)
        )
        val matchingLazy = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAZY_LIST,
            children = listOf(alanna.core.ir.RepeatNode(nodes = listOf(verticalCard)))
        )
        val mismatchedMultiSectionLazy = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAZY_LIST,
            children = listOf(
                alanna.core.ir.RepeatNode(nodes = listOf(horizontalCard)),
                horizontalCard,
                horizontalCard
            )
        )

        val matchingScore = NodeSimilarityScorer.scoreNodePair(figmaList, matchingLazy)
        val mismatchedScore = NodeSimilarityScorer.scoreNodePair(figmaList, mismatchedMultiSectionLazy)

        assertTrue(matchingScore > mismatchedScore)
    }

    /**
     * Verifies that scoring a `STACK` container wrapping a single unstyled linear container
     * looks through the wrapper so it matches a same-direction Figma card.
     */
    @Test
    fun `looks through single-child STACK wrapper when scoring containers`() {
        val figmaCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(TextNode("Title", IrValue.Known(16f)), TextNode("Body", IrValue.Known(14f)))
        )
        val wrappedCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(TextNode("", IrValue.Known(16f)), TextNode("", IrValue.Known(14f)))
                )
            )
        )
        val mismatchedRowCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(LeafNode(kind = LeafKind.ICON))
        )

        assertTrue(
            NodeSimilarityScorer.scoreNodePair(figmaCard, wrappedCard) >
                NodeSimilarityScorer.scoreNodePair(figmaCard, mismatchedRowCard)
        )
    }
}
