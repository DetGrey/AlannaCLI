package alanna.diff.engine

import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Integration-level unit tests for [ConformanceDiffEngine] and [IRConformanceDiffVisitor],
 * verifying synchronous Parr Pattern 13 traversal, Unknown Auto Layout tolerance,
 * ChoiceNode splicing, RepeatNode deduplication, optional node skipping, and determinism (NFR-06, NFR-07).
 */
class ConformanceDiffEngineTest {

    private fun text(value: String, sizeSp: Float = 14f, line: Int = 10, optional: Boolean = false): TextNode =
        TextNode(
            text = value,
            fontSizeSp = IrValue.Known(sizeSp),
            sourceLocation = SourceLocation("Screen.kt", line, 5),
            isOptional = optional
        )

    /**
     * Verifies that a Figma container lacking Auto Layout (direction = Unknown) does not block
     * traversal into its AutoLayout children and allows rules to skip the Unknown direction field.
     */
    @Test
    fun `traverses children inside Figma container with Unknown direction without false direction error`() {
        val visitedPairs = mutableListOf<Pair<String?, String?>>()
        val evaluator = NodePairEvaluator { figma, compose, _ ->
            visitedPairs.add(figma.name to compose.name)
            if (figma is ContainerNode && compose is ContainerNode) {
                when (val dir = compareIrValue(figma.direction, compose.direction)) {
                    is IrValueComparison.BothKnown -> if (dir.figma != dir.compose) {
                        listOf(LayoutDiagnostic("DIR_MISMATCH", DiagnosticSeverity.ERROR, "Direction mismatch"))
                    } else {
                        emptyList()
                    }
                    else -> emptyList()
                }
            } else {
                emptyList()
            }
        }

        val figmaRoot = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "ScreenFrame",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "HeaderRow",
                    children = listOf(text("Title"))
                )
            )
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "ScreenColumn",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "HeaderRow",
                    children = listOf(text("Title"))
                )
            )
        )

        val engine = ConformanceDiffEngine(IRConformanceDiffVisitor(nodePairEvaluator = evaluator))
        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertTrue(diagnostics.isEmpty())
        assertEquals(3, visitedPairs.size)
        assertEquals("ScreenFrame" to "ScreenColumn", visitedPairs[0])
        assertEquals("HeaderRow" to "HeaderRow", visitedPairs[1])
    }

    /**
     * Verifies that ChoiceNode inside a container splices multi-node or empty branches into
     * the traversal stream and evaluates the matched subtree accurately.
     */
    @Test
    fun `splices winning multi-node ChoiceBranch into container traversal`() {
        val visitedTexts = mutableListOf<String>()
        val evaluator = NodePairEvaluator { figma, compose, _ ->
            if (figma is TextNode && compose is TextNode) {
                visitedTexts.add("${figma.text}->${compose.text}")
            }
            emptyList()
        }

        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Title"), text("Subtitle"), text("Footer"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ChoiceNode(
                    branches = listOf(
                        ChoiceBranch(emptyList()),
                        ChoiceBranch(listOf(text("Title"), text("Subtitle")))
                    )
                ),
                text("Footer")
            )
        )

        val engine = ConformanceDiffEngine(IRConformanceDiffVisitor(nodePairEvaluator = evaluator))
        engine.diff(figmaRoot, composeRoot)

        assertEquals(listOf("Title->Title", "Subtitle->Subtitle", "Footer->Footer"), visitedTexts)
    }

    /**
     * Verifies that RepeatNode validates all matched Figma items while deduplicating identical
     * diagnostics on the same Compose template line and still capturing distinct item discrepancies.
     */
    @Test
    fun `deduplicates identical diagnostics across RepeatNode iterations while preserving distinct findings`() {
        val templateLocation = SourceLocation("ListScreen.kt", 30, 9)
        val paddingEvaluator = NodePairEvaluator { figma, compose, ctx ->
            if (figma is ContainerNode && compose is ContainerNode) {
                val cmp = compareIrValue(figma.padding, compose.padding)
                if (cmp is IrValueComparison.BothKnown && !ctx.isWithinTolerance(cmp.figma.topDp, cmp.compose.topDp)) {
                    listOf(
                        LayoutDiagnostic(
                            ruleId = "PADDING_MISMATCH",
                            severity = DiagnosticSeverity.ERROR,
                            message = "Expected ${cmp.figma.topDp}dp padding, found ${cmp.compose.topDp}dp",
                            expected = "${cmp.figma.topDp}dp",
                            actual = "${cmp.compose.topDp}dp",
                            sourceLocation = compose.sourceLocation,
                            figmaNodeId = figma.id,
                            figmaNodeName = figma.name
                        )
                    )
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }

        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), padding = IrValue.Known(PaddingValues.all(16f)), id = "1:1", name = "Item 1"),
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), padding = IrValue.Known(PaddingValues.all(16f)), id = "1:2", name = "Item 2"),
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), padding = IrValue.Known(PaddingValues.all(24f)), id = "1:3", name = "Item 3")
            )
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                RepeatNode(
                    nodes = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                            padding = IrValue.Known(PaddingValues.all(12f)),
                            sourceLocation = templateLocation
                        )
                    ),
                    count = IrValue.Unknown("Dynamic collection size")
                )
            )
        )

        val engine = ConformanceDiffEngine(IRConformanceDiffVisitor(nodePairEvaluator = paddingEvaluator))
        val diagnostics = engine.diff(figmaRoot, composeRoot)

        // Items 1 & 2 share identical (16dp vs 12dp) -> collapsed to 1; Item 3 (24dp vs 12dp) preserved separately
        assertEquals(2, diagnostics.size)
        assertEquals("16.0dp", diagnostics[0].expected)
        assertEquals("24.0dp", diagnostics[1].expected)
    }

    /**
     * Verifies that a RepeatNode with a statically known count emits REPEAT_COUNT_MISMATCH
     * when Figma contains a different number of matching items.
     */
    @Test
    fun `emits REPEAT_COUNT_MISMATCH when statically known repeat count disagrees with Figma`() {
        val repeatLoc = SourceLocation("GridScreen.kt", 18, 9)
        val item = LeafNode(kind = LeafKind.ICON, name = "Star")
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "2:10",
            name = "RatingRow",
            children = listOf(item, item)
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(
                RepeatNode(
                    nodes = listOf(item),
                    count = IrValue.Known(5),
                    sourceLocation = repeatLoc
                )
            )
        )

        val engine = ConformanceDiffEngine()
        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertEquals(1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertEquals(IRConformanceDiffVisitor.RULE_REPEAT_COUNT_MISMATCH, diagnostic.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
        assertEquals("5", diagnostic.expected)
        assertEquals("2", diagnostic.actual)
        assertEquals(repeatLoc, diagnostic.sourceLocation)
        assertEquals("2:10", diagnostic.figmaNodeId)
        assertEquals("RatingRow", diagnostic.figmaNodeName)
    }

    /**
     * Verifies that an optional Compose child (isOptional = true) is skipped silently when absent
     * from Figma so the following required child aligns cleanly (A.21 Rule 5).
     */
    @Test
    fun `skips absent optional Compose node and aligns subsequent required sibling`() {
        val visited = mutableListOf<String>()
        val evaluator = NodePairEvaluator { figma, compose, _ ->
            if (figma is TextNode && compose is TextNode) {
                visited.add(compose.text)
            }
            emptyList()
        }

        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Headline"), text("Body"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                text("Headline"),
                LeafNode(kind = LeafKind.ICON, name = "OptionalBadge", isOptional = true),
                text("Body")
            )
        )

        val engine = ConformanceDiffEngine(IRConformanceDiffVisitor(nodePairEvaluator = evaluator))
        engine.diff(figmaRoot, composeRoot)

        assertEquals(listOf("Headline", "Body"), visited)
    }

    /**
     * Verifies 100% deterministic identical diagnostic output across repeated invocations (NFR-06).
     */
    @Test
    fun `produces identical deterministic diagnostics across repeated runs`() {
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(LeafNode(kind = LeafKind.ICON, name = "Star"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                RepeatNode(
                    nodes = listOf(LeafNode(kind = LeafKind.ICON, name = "Star")),
                    count = IrValue.Known(3),
                    sourceLocation = SourceLocation("Rating.kt", 12, 5)
                )
            )
        )

        val engine = ConformanceDiffEngine()
        val firstRun = engine.diff(figmaRoot, composeRoot)
        repeat(20) {
            assertEquals(firstRun, engine.diff(figmaRoot, composeRoot))
        }
    }
}
