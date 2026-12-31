package alanna.diff.engine

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.core.ir.transform.PreDiffWarning
import alanna.diff.engine.pairing.SequentialChildAlignmentStrategy
import alanna.diff.engine.scoring.countSharedKnownTexts
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SizingConstraintRule
import alanna.diff.rules.SpacingToleranceRule
import alanna.diff.rules.StyleTokenRule
import alanna.diff.rules.TopologyRule
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.IrValueComparison
import alanna.diff.shared.LayoutDiagnostic
import alanna.diff.shared.NodePairEvaluator
import alanna.diff.shared.RuleIds
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import alanna.diff.shared.compareIrValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Integration-level unit tests for [ConformanceDiffEngine] and [IrConformanceDiffVisitor],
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

    /** Validates the contents of the selected settled visibility state. */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `compares details only when visible in the design`(expanded: Boolean) {
        val heading = text("Bought")
        val item = text("Bread").copy(color = IrValue.Known(ColorValue.Literal("#FF222222")))
        val composeItem = item.copy(color = IrValue.Known(ColorValue.Literal("#FF444444")))
        val container = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL))
        val figma = container.copy(children = if (expanded) listOf(heading, item) else listOf(heading))
        val compose = container.copy(children = listOf(
            heading,
            ChoiceNode(listOf(ChoiceBranch(listOf(composeItem)), ChoiceBranch(emptyList())))
        ))
        val engine = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule(), StyleTokenRule()))

        val diagnostics = engine.diff(figma, compose)

        assertEquals(if (expanded) listOf("TEXT_COLOR_MISMATCH") else emptyList(), diagnostics.map { it.ruleId })
    }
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

        val engine = ConformanceDiffEngine(IrConformanceDiffVisitor(nodePairEvaluator = evaluator))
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

        val engine = ConformanceDiffEngine(IrConformanceDiffVisitor(nodePairEvaluator = evaluator))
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

        val engine = ConformanceDiffEngine(IrConformanceDiffVisitor(nodePairEvaluator = paddingEvaluator))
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
        assertEquals(RuleIds.REPEAT_COUNT_MISMATCH, diagnostic.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostic.severity)
        assertEquals("5", diagnostic.expected)
        assertEquals("2", diagnostic.actual)
        assertEquals(repeatLoc, diagnostic.sourceLocation)
        assertEquals("2:10", diagnostic.figmaNodeId)
        assertEquals("RatingRow", diagnostic.figmaNodeName)
    }

    /**
     * Verifies that an optional Compose child (isOptional = true) is skipped silently when absent
     * from Figma so the following required child aligns cleanly.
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

        val engine = ConformanceDiffEngine(IrConformanceDiffVisitor(nodePairEvaluator = evaluator))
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

    /**
     * Verifies the diagnostic and traceability for a missing or extra child in the middle of a list.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `reports a middle child without a counterpart`(extraCompose: Boolean) {
        val title = text("Title")
        val help = text("Help", line = 12).copy(id = "2:12", name = "Help label")
        val save = text("Save", line = 14)
        val parentLocation = SourceLocation("Screen.kt", 8, 1)
        val parent = ContainerNode(
            IrValue.Known(LayoutDirection.VERTICAL),
            id = "2:1",
            name = "Screen",
            sourceLocation = parentLocation
        )
        val shorter = listOf(title, save)
        val longer = listOf(title, help, save)
        val figma = parent.copy(children = if (extraCompose) shorter else longer, sourceLocation = null)
        val compose = parent.copy(children = if (extraCompose) longer else shorter)

        val findings = ConformanceDiffEngine().diff(figma, compose)

        val expected = if (extraCompose) {
            LayoutDiagnostic(
                "EXTRA_NODE_WARNING",
                DiagnosticSeverity.WARNING,
                "Compose child 'Help' (text) has no matching design node.",
                actual = "'Help' (text)",
                sourceLocation = help.sourceLocation,
                figmaNodeId = figma.id,
                figmaNodeName = figma.name
            )
        } else {
            LayoutDiagnostic(
                "MISSING_NODE_ERROR",
                DiagnosticSeverity.ERROR,
                "Design child 'Help' (text) has no matching Compose node.",
                expected = "'Help' (text)",
                sourceLocation = parentLocation,
                figmaNodeId = help.id,
                figmaNodeName = help.name
            )
        }
        assertEquals(listOf(expected), findings)
    }

    /**
     * Verifies that a supported type mismatch produces one error at the Compose node's source.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `reports one type mismatch with Figma as expected and Compose as actual`(hasNext: Boolean) {
        val title = text("Title").copy(id = "2:3", name = "Title layer", sourceLocation = null)
        val icon = LeafNode(LeafKind.ICON, sourceLocation = SourceLocation("Screen.kt", 6, 5))
        val tail = if (hasNext) listOf(text("Save")) else emptyList()
        val parent = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL))
        val figma = parent.copy(children = listOf(title) + tail)
        val compose = parent.copy(children = listOf(icon) + tail)

        val findings = ConformanceDiffEngine().diff(figma, compose)

        assertEquals(
            listOf(
                LayoutDiagnostic(
                    "NODE_TYPE_MISMATCH",
                    DiagnosticSeverity.ERROR,
                    "Expected a design text node, but found a Compose leaf (ICON) node at this position.",
                    expected = "text",
                    actual = "leaf (ICON)",
                    sourceLocation = icon.sourceLocation,
                    figmaNodeId = title.id,
                    figmaNodeName = title.name
                )
            ),
            findings
        )
    }

    /**
     * Verifies that a deep tree reaches its leaf with an intact ancestry path.
     */
    @Test
    fun `traverses deep named containers without exhausting the call stack`() {
        val depth = 12_000
        var tree: LayoutNode = text("Title")
        repeat(depth) { index ->
            tree = ContainerNode(
                IrValue.Known(LayoutDirection.VERTICAL),
                children = listOf(tree),
                name = "Container $index"
            )
        }
        var leafPath: List<String> = emptyList()
        val engine = ConformanceDiffEngine { figma, _, context ->
            if (figma is TextNode) leafPath = context.parent.nodePath
            emptyList()
        }

        engine.diff(tree, tree)

        assertEquals(List(depth) { index -> "Container ${depth - 1 - index}" }, leafPath)
    }

    /**
     * Verifies that nested choices reach their concrete node through child alignment or a repeat template.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `traverses deeply nested choices`(insideRepeat: Boolean) {
        val title = text("Title")
        var template: LayoutNode = title
        repeat(12_000) {
            template = ChoiceNode(listOf(ChoiceBranch(listOf(template))))
        }
        val figma = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(title))
        val child = if (insideRepeat) RepeatNode(listOf(template), count = IrValue.Known(1)) else template
        val compose = figma.copy(children = listOf(child))
        val visited = mutableListOf<String>()
        val engine = ConformanceDiffEngine { _, node, _ ->
            if (node is TextNode) visited.add(node.text)
            emptyList()
        }

        engine.diff(figma, compose)

        assertEquals(listOf("Title"), visited)
    }

    /**
     * Verifies that pre-diff warnings in ValidationContext are emitted once per diff run
     * through PreDiffDiagnosticMapper with exact severity and source locations.
     */
    @Test
    fun `emits pre-diff warnings once per diff run with source locations`() {
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Title"), text("Subtitle"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Title", line = 10), text("Subtitle", line = 12))
        )
        val boxLoc = SourceLocation("Screen.kt", 7, 5)
        val tokenLoc = SourceLocation("Screen.kt", 12, 17)
        val context = ValidationContext(
            run = RunScope(
                preDiffWarnings = listOf(
                    PreDiffWarning.RedundantBoxWrapper(boxLoc),
                    PreDiffWarning.SuggestedDimensionToken("Spacing.medium", 16f, tokenLoc)
                )
            )
        )

        val diagnostics = ConformanceDiffEngine().diff(figmaRoot, composeRoot, context)

        assertEquals(2, diagnostics.size)
        assertEquals(RuleIds.REDUNDANT_BOX_WARNING, diagnostics[0].ruleId)
        assertEquals(DiagnosticSeverity.WARNING, diagnostics[0].severity)
        assertEquals(boxLoc, diagnostics[0].sourceLocation)
        assertEquals(RuleIds.SUGGESTED_DIMENSION_TOKEN_WARNING, diagnostics[1].ruleId)
        assertEquals(DiagnosticSeverity.WARNING, diagnostics[1].severity)
        assertEquals("Spacing.medium", diagnostics[1].actual)
        assertEquals(tokenLoc, diagnostics[1].sourceLocation)
    }

    /**
     * Verifies that ConformanceDiffEngine interleaves PreDiffWarning diagnostics between
     * rule diagnostics at their matching same-file line numbers.
     */
    @Test
    fun `interleaves pre-diff warnings between rule diagnostics by source line`() {
        val headerLoc = SourceLocation("Screen.kt", 10, 5)
        val middleBoxLoc = SourceLocation("Screen.kt", 18, 5)
        val footerLoc = SourceLocation("Screen.kt", 30, 5)
        val tokenLoc = SourceLocation("Screen.kt", 24, 9)

        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Header"), text("Footer"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                text("Header").copy(sourceLocation = headerLoc),
                text("Footer").copy(sourceLocation = footerLoc)
            )
        )
        val evaluator = NodePairEvaluator { _, compose, _ ->
            if (compose is TextNode) {
                listOf(
                    LayoutDiagnostic(
                        ruleId = "TEXT_RULE",
                        severity = DiagnosticSeverity.ERROR,
                        message = "Mismatch on ${compose.text}",
                        sourceLocation = compose.sourceLocation
                    )
                )
            } else {
                emptyList()
            }
        }
        val context = ValidationContext(
            run = RunScope(
                preDiffWarnings = listOf(
                    PreDiffWarning.RedundantBoxWrapper(middleBoxLoc),
                    PreDiffWarning.SuggestedDimensionToken("Spacing.medium", 16f, tokenLoc)
                )
            )
        )

        val diagnostics = ConformanceDiffEngine(evaluator).diff(figmaRoot, composeRoot, context)

        assertEquals(4, diagnostics.size)
        assertEquals(listOf(headerLoc, middleBoxLoc, tokenLoc, footerLoc), diagnostics.map { it.sourceLocation })
        assertEquals(
            listOf(
                "TEXT_RULE",
                RuleIds.REDUNDANT_BOX_WARNING,
                RuleIds.SUGGESTED_DIMENSION_TOKEN_WARNING,
                "TEXT_RULE"
            ),
            diagnostics.map { it.ruleId }
        )
    }

    /**
     * Verifies that a single-child Compose root wrapper shell (such as BoxWithConstraints wrapping Scaffold)
     * unwraps cleanly against a multi-child Figma screen root.
     */
    @Test
    fun `unwraps single-child Compose root wrapper shell against multi-child Figma root`() {
        val figmaRoot = ContainerNode(
            direction = IrValue.Unknown("No Auto Layout"),
            name = "Detail",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Top Navigation",
                    children = listOf(text("Detail Title"))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "Bottom Sheet",
                    children = listOf(text("Buy Now"))
                )
            )
        )
        val scaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    children = listOf(text("Detail Title"))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "Column", role = ContainerRole.LAYOUT,
                    children = listOf(text("Buy Now"))
                )
            )
        )
        val boxWithConstraints = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "BoxWithConstraints",
            children = listOf(scaffold)
        )

        val matchedPairs = mutableListOf<Pair<String?, String?>>()
        val engine = ConformanceDiffEngine(
            IrConformanceDiffVisitor(
                nodePairEvaluator = { figma, compose, _ ->
                    matchedPairs.add(figma.name to compose.name)
                    emptyList()
                }
            )
        )

        val diagnostics = engine.diff(figmaRoot, boxWithConstraints)

        assertTrue(diagnostics.isEmpty())
        assertEquals("Detail" to "Scaffold", matchedPairs.first())
        assertTrue(("Top Navigation" to "Row") in matchedPairs)
        assertTrue(("Bottom Sheet" to "Column") in matchedPairs)
    }

    /**
     * Verifies end-to-end wrapper unpacking on a non-AutoLayout Figma screen root so inner sections
     * and repeated LazyColumn cards are descended into and checked by rules without false root child-count noise.
     */
    @Test
    fun `unwraps non-AutoLayout screen wrappers and validates inner sections and repeated list items`() {
        val visited = mutableListOf<String>()
        val ruleEngine = CompositeRuleEngine(TopologyRule(), StyleTokenRule())
        val evaluator = NodePairEvaluator { figma, compose, ctx ->
            if (figma is ContainerNode && compose is ContainerNode) {
                visited.add("${figma.name ?: figma.id}->${compose.name}")
            }
            ruleEngine.evaluate(figma, compose, ctx)
        }

        val figmaRoot = ContainerNode(
            direction = IrValue.Unknown("No Auto Layout"),
            name = "ShoppingBag",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    id = "1:10",
                    name = "Top Navigation",
                    children = listOf(text("My Shopping Cart", sizeSp = 20f))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    id = "1:20",
                    name = "Items",
                    children = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                            id = "1:21",
                            children = listOf(text("Road Bike", sizeSp = 16f))
                        ),
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                            id = "1:22",
                            children = listOf(text("Helmet", sizeSp = 16f))
                        )
                    )
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    id = "1:30",
                    name = "Checkout",
                    children = listOf(text("Checkout", sizeSp = 15f))
                )
            )
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    children = listOf(text("My Shopping Cart", sizeSp = 20f))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "LazyColumn", role = ContainerRole.LAZY_LIST,
                    children = listOf(
                        RepeatNode(
                            nodes = listOf(
                                ContainerNode(
                                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                                    children = listOf(text("Product", sizeSp = 14f, line = 42))
                                )
                            ),
                            count = IrValue.Unknown("dynamic")
                        ),
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                            name = "CheckoutButton",
                            children = listOf(text("Checkout", sizeSp = 15f))
                        )
                    )
                )
            )
        )

        val engine = ConformanceDiffEngine(IrConformanceDiffVisitor(nodePairEvaluator = evaluator))
        val diagnostics = engine.diff(figmaRoot, composeScaffold)

        assertEquals(listOf(RuleIds.FONT_SIZE_MISMATCH), diagnostics.map { it.ruleId })
        assertTrue("Top Navigation->Row" in visited)
        assertTrue("Checkout->CheckoutButton" in visited)
    }

    /**
     * Verifies that visitor-scoped SUGGESTED_DIMENSION_TOKEN_WARNING is emitted for unresolved
     * tokens on the active ChoiceNode branch, skipped for inactive branches, and emitted once for RepeatNode.
     */
    @Test
    fun `scopes suggested dimension token warnings to active visited branch and deduplicates repeat`() {
        val suggestedSmall = DimensionValue.TokenRef("small", suggestedDp = 8f)
        val suggestedLarge = DimensionValue.TokenRef("large", suggestedDp = 24f)
        val activeLoc = SourceLocation("Active.kt", 12, 5)
        val repeatLoc = SourceLocation("Active.kt", 20, 9)
        val inactiveLoc = SourceLocation("Skeletons.kt", 40, 5)

        val inactiveBranch = ChoiceBranch(
            listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    spacing = IrValue.Known(Spacing.Token(suggestedLarge)),
                    sourceLocation = inactiveLoc,
                    children = listOf(LeafNode(LeafKind.GENERIC, name = "Skeleton"))
                )
            )
        )
        val repeatedTemplateWithToken = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(contributions = mapOf(PaddingEdge.TOP to listOf(IrValue.Known(suggestedSmall))))),
            sourceLocation = repeatLoc,
            children = listOf(text("Item"))
        )
        val figmaWithContainers = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(text("Item 1"))),
                ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(text("Item 2")))
            )
        )
        val composeActiveWithRepeat = ChoiceNode(
            branches = listOf(
                inactiveBranch,
                ChoiceBranch(
                    listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.VERTICAL),
                            spacing = IrValue.Known(Spacing.Token(suggestedSmall)),
                            sourceLocation = activeLoc,
                            children = listOf(RepeatNode(nodes = listOf(repeatedTemplateWithToken), count = IrValue.Unknown("dynamic")))
                        )
                    )
                )
            )
        )

        val diagnostics = ConformanceDiffEngine().diff(figmaWithContainers, composeActiveWithRepeat)

        val tokenWarnings = diagnostics.filter { it.ruleId == RuleIds.SUGGESTED_DIMENSION_TOKEN_WARNING }
        assertEquals(2, tokenWarnings.size)
        assertEquals(listOf(activeLoc, repeatLoc), tokenWarnings.map { it.sourceLocation })
        assertTrue(tokenWarnings.none { it.sourceLocation == inactiveLoc })
    }

    /**
     * Verifies that a synthetic function root wrapping Scaffold plus an optional AlertDialog
     * unwraps to Scaffold when Figma has no modal dialog, while preserving AlertDialog when Figma renders it.
     */
    @Test
    fun `unwraps synthetic root with optional AlertDialog when absent in Figma and keeps it when present`() {
        val figmaHeader = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Header",
            isOverlay = true,
            children = listOf(text("Shopping Mode"))
        )
        val figmaMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Main",
            children = listOf(text("Milk"))
        )
        val figmaScreenWithoutDialog = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "ShoppingScreen",
            children = listOf(figmaMain, figmaHeader)
        )
        val alertDialog = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "AlertDialog",
            isOptional = true,
            children = listOf(text("Quick Add"))
        )
        val figmaScreenWithDialog = figmaScreenWithoutDialog.copy(
            children = listOf(figmaMain, figmaHeader, alertDialog)
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(figmaHeader.copy(isOverlay = false), figmaMain)
        )
        val syntheticRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "GroceryListScreen",
            children = listOf(composeScaffold, alertDialog)
        )

        val matchedWithoutDialog = mutableListOf<Pair<String?, String?>>()
        val withoutDialogVisitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, _ ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedWithoutDialog.add(figma.name to compose.name)
                }
                emptyList()
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        val noDialogDiagnostics = ConformanceDiffEngine(withoutDialogVisitor)
            .diff(figmaScreenWithoutDialog, syntheticRoot)

        assertTrue(noDialogDiagnostics.isEmpty())
        assertTrue(("Header" to "Header") in matchedWithoutDialog)
        assertTrue(("Main" to "Main") in matchedWithoutDialog)

        val matchedWithDialog = mutableListOf<Pair<String?, String?>>()
        val withDialogVisitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, _ ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedWithDialog.add(figma.name to compose.name)
                }
                emptyList()
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        ConformanceDiffEngine(withDialogVisitor).diff(figmaScreenWithDialog, syntheticRoot)
        assertTrue(("AlertDialog" to "AlertDialog") in matchedWithDialog)
    }

    /**
     * Verifies that synthetic root unwrapping ignores shared button/dialog labels on closed modals
     * and pure RepeatNode structural signals, while still preserving unnamed open Figma modals.
     */
    @Test
    fun `unwraps synthetic root when closed modals share button text or contain RepeatNode and preserves unnamed open modal`() {
        val figmaHeader = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Header",
            isOverlay = true,
            children = listOf(text("Shopping Mode"))
        )
        val figmaMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Main",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "CategoryRow",
                    children = listOf(text("Produce"), text("2 items"))
                )
            )
        )
        val figmaBottomBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Fixed Bottom Bar",
            isOverlay = true,
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val figmaClosedScreen = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "ShoppingScreen",
            children = listOf(figmaMain, figmaBottomBar, figmaHeader)
        )

        val dealsDialog = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "AlertDialog",
            children = listOf(
                RepeatNode(
                    nodes = listOf(ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Store")))),
                    count = IrValue.Unknown("dynamic")
                )
            )
        )
        val quickAddDialog = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "AlertDialog",
            children = listOf(text("Quick Add"), text("Cancel"), text("Save"))
        )
        val modalChoice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(dealsDialog)),
                ChoiceBranch(listOf(quickAddDialog)),
                ChoiceBranch(emptyList())
            )
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(
                figmaHeader.copy(isOverlay = false, name = "CenterAlignedTopAppBar"),
                figmaMain.copy(name = "LazyColumn"),
                figmaBottomBar.copy(isOverlay = false, name = "Row")
            )
        )
        val syntheticRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "GroceryListScreen",
            children = listOf(composeScaffold, modalChoice)
        )

        val matchedClosed = mutableListOf<Pair<String?, String?>>()
        val closedVisitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, _ ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedClosed.add(figma.name to compose.name)
                }
                emptyList()
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        val closedDiagnostics = ConformanceDiffEngine(closedVisitor).diff(figmaClosedScreen, syntheticRoot)

        assertTrue(closedDiagnostics.isEmpty())
        assertTrue(("Header" to "CenterAlignedTopAppBar") in matchedClosed)
        assertTrue(("Main" to "LazyColumn") in matchedClosed)
        assertTrue(("Fixed Bottom Bar" to "Row") in matchedClosed)

        val figmaUnnamedOpenModal = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Frame 42",
            children = listOf(text("Quick Add"), text("Cancel"), text("Save"))
        )
        val figmaOpenScreen = figmaClosedScreen.copy(
            children = figmaClosedScreen.children + figmaUnnamedOpenModal
        )
        val matchedOpen = mutableListOf<Pair<String?, String?>>()
        val openVisitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, _ ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedOpen.add(figma.name to compose.name)
                }
                emptyList()
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        ConformanceDiffEngine(openVisitor).diff(figmaOpenScreen, syntheticRoot)

        assertTrue(("Frame 42" to "AlertDialog") in matchedOpen)
    }

    /**
     * Verifies that a full-viewport Scaffold
     * matches a HUG Figma artboard without root sizing errors, pairs `CenterAlignedTopAppBar`
     * with a VERTICAL `Header` overlay via conditional static title `ChoiceNode`, and selects
     * `ShoppingFooter` against `Fixed Bottom Bar` even when `Main` exceeds 24 signals.
     */
    @Test
    fun `matches full-viewport Scaffold against HUG Figma screen with vertical Header overlay and large Main`() {
        val figmaMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:3",
            name = "Main",
            children = (1..30).map { index -> text("Product $index") }
        )
        val figmaBottomBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:187",
            name = "Fixed Bottom Bar",
            isOverlay = true,
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val figmaHeader = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:207",
            name = "Header",
            isOverlay = true,
            children = listOf(text("Shopping Mode"))
        )
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:2",
            name = "Shopping",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            children = listOf(figmaMain, figmaBottomBar, figmaHeader)
        )

        val composeTopBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "CenterAlignedTopAppBar", role = ContainerRole.TOP_APP_BAR,
            children = listOf(
                ChoiceNode(
                    branches = listOf(
                        ChoiceBranch(listOf(text("Grocery List"))),
                        ChoiceBranch(listOf(text("Shopping Mode")))
                    )
                )
            )
        )
        val composeShoppingList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn", role = ContainerRole.LAZY_LIST,
            children = (1..30).map { index -> text("Product $index") }
        )
        val composePlanningList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn", role = ContainerRole.LAZY_LIST,
            children = listOf(text("Planning Item"))
        )
        val composeShoppingFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ShoppingFooter",
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val composePlanningFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "PlanningFooter",
            children = listOf(text("Review"), text("Add"))
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FILL())
            ),
            children = listOf(
                composeTopBar,
                ChoiceNode(listOf(ChoiceBranch(listOf(composePlanningList)), ChoiceBranch(listOf(composeShoppingList)))),
                ChoiceNode(listOf(ChoiceBranch(listOf(composePlanningFooter)), ChoiceBranch(listOf(composeShoppingFooter))))
            )
        )

        val matchedPairs = mutableListOf<Pair<String?, String?>>()
        val sizingRule = SizingConstraintRule()
        val visitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, context ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedPairs.add(figma.name to compose.name)
                }
                sizingRule.evaluate(figma, compose, context)
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        val diagnostics = ConformanceDiffEngine(visitor).diff(figmaRoot, composeScaffold)

        val rootSizingErrors = diagnostics.filter {
            it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH ||
                it.ruleId == RuleIds.SIZING_VERTICAL_MISMATCH
        }
        assertTrue(rootSizingErrors.isEmpty())
        assertTrue(("Header" to "CenterAlignedTopAppBar") in matchedPairs)
        assertTrue(("Fixed Bottom Bar" to "ShoppingFooter") in matchedPairs)
        assertTrue(("Main" to "LazyColumn") in matchedPairs)
    }

    /**
     * Verifies that depth-4 Figma overlay texts pair vertical overlay wrappers against horizontal
     * Compose bars (`Header` -> `CenterAlignedTopAppBar` and `Fixed Bottom Bar` -> `ShoppingFooter`).
     */
    @Test
    fun `pairs overlays and bottom bars when shared label text sits at depth 4 inside Figma wrappers`() {
        fun wrapDepth4(name: String, leafTexts: List<TextNode>, isOverlay: Boolean = false): ContainerNode =
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                name = name,
                isOverlay = isOverlay,
                children = listOf(
                    ContainerNode(
                        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                        name = "${name}Inner1",
                        children = listOf(
                            ContainerNode(
                                direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                                name = "${name}Inner2",
                                children = listOf(
                                    ContainerNode(
                                        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                                        name = "${name}Inner3",
                                        children = leafTexts
                                    )
                                )
                            )
                        )
                    )
                )
            )

        val figmaHeader = wrapDepth4("Header", listOf(text("Shopping Mode")), isOverlay = true)
        val figmaBottomBar = wrapDepth4("Fixed Bottom Bar", listOf(text("Quick Add"), text("Finish")), isOverlay = true)
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Shopping",
            children = listOf(figmaBottomBar, figmaHeader)
        )

        val composeTopBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "CenterAlignedTopAppBar", role = ContainerRole.TOP_APP_BAR,
            children = listOf(
                ChoiceNode(
                    branches = listOf(
                        ChoiceBranch(listOf(text("Grocery List"))),
                        ChoiceBranch(listOf(text("Shopping Mode")))
                    )
                )
            )
        )
        val composeShoppingFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ShoppingFooter",
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(composeTopBar, composeShoppingFooter)
        )

        val matchedPairs = mutableListOf<Pair<String?, String?>>()
        val visitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, _ ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedPairs.add(figma.name to compose.name)
                }
                emptyList()
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        ConformanceDiffEngine(visitor).diff(figmaRoot, composeScaffold)

        assertTrue(("HeaderInner1" to "CenterAlignedTopAppBar") in matchedPairs)
        assertTrue(("Fixed Bottom BarInner1" to "ShoppingFooter") in matchedPairs)
    }

    /**
     * Verifies direction-switching overlay wrapper descent:
     * - Single-child vertical overlay `Fixed Bottom Bar` descends directly to its inner horizontal
     *   row (`BottomRow`) so spacing and sizing align cleanly with 0 errors.
     * - Multi-child vertical overlay `Header` descends to its matching horizontal `AppBar` (running
     *   R1–R4 directly on the bar and its title) while reporting the unpruned `StatusContainer`
     *   sibling as `MISSING_NODE_ERROR`.
     */
    @Test
    fun `descends through mismatched overlay wrappers to matching inner horizontal bar while reporting leftover siblings`() {
        val figmaStatusContainer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:208",
            name = "Container",
            children = listOf(text("9:41"))
        )
        val figmaAppBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:218",
            name = "AppBar",
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(text("Shopping Mode", sizeSp = 22f))
        )
        val figmaHeaderOverlay = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:207",
            name = "Header",
            isOverlay = true,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(390f))),
            children = listOf(figmaStatusContainer, figmaAppBar)
        )
        val figmaBottomRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:188",
            name = "BottomRow",
            spacing = IrValue.Known(Spacing.Uniform(12f)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val figmaBottomOverlay = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:187",
            name = "Fixed Bottom Bar",
            isOverlay = true,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(390f))),
            children = listOf(figmaBottomRow)
        )
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:2",
            name = "Shopping",
            children = listOf(figmaBottomOverlay, figmaHeaderOverlay)
        )

        val composeTopBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "CenterAlignedTopAppBar", role = ContainerRole.TOP_APP_BAR,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(
                ChoiceNode(
                    branches = listOf(
                        ChoiceBranch(listOf(text("Grocery List", sizeSp = 22f))),
                        ChoiceBranch(listOf(text("Shopping Mode", sizeSp = 22f)))
                    )
                )
            )
        )
        val composeShoppingFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ShoppingFooter",
            spacing = IrValue.Known(Spacing.Uniform(12f)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(composeTopBar, composeShoppingFooter)
        )

        val matchedPairs = mutableListOf<Pair<String?, String?>>()
        val compositeRules = CompositeRuleEngine(
            TopologyRule(),
            SpacingToleranceRule(),
            SizingConstraintRule(),
            StyleTokenRule()
        )
        val visitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, context ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedPairs.add(figma.name to compose.name)
                }
                compositeRules.evaluate(figma, compose, context)
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        val diagnostics = ConformanceDiffEngine(visitor).diff(figmaRoot, composeScaffold)

        assertTrue(("AppBar" to "CenterAlignedTopAppBar") in matchedPairs)
        assertTrue(("BottomRow" to "ShoppingFooter") in matchedPairs)
        assertEquals(1, diagnostics.size)
        val missingStatus = diagnostics.single()
        assertEquals(RuleIds.MISSING_NODE_ERROR, missingStatus.ruleId)
        assertEquals("1:208", missingStatus.figmaNodeId)
    }

    /**
     * Verifies that a direction-compatible `LazyColumn` carrying a `RepeatNode` pairs against a
     * named Figma section even without shared static text, whereas a direction-incompatible
     * `LazyRow` is still rejected.
     */
    @Test
    fun `pairs direction-compatible LazyColumn with RepeatNode against named Figma container while rejecting LazyRow`() {
        val figmaMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:3",
            name = "Main",
            children = listOf(text("Item 1"), text("Item 2"), text("Item 3"), text("Item 4"))
        )
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Screen",
            children = listOf(figmaMain)
        )

        val composeLazyColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn", role = ContainerRole.LAZY_LIST,
            children = listOf(RepeatNode(listOf(text("Item")), count = IrValue.Unknown()))
        )
        val composeCompatibleRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(composeLazyColumn)
        )

        val matchedPairs = mutableListOf<Pair<String?, String?>>()
        val visitor = IrConformanceDiffVisitor(
            nodePairEvaluator = { figma, compose, _ ->
                if (figma is ContainerNode && compose is ContainerNode) {
                    matchedPairs.add(figma.name to compose.name)
                }
                emptyList()
            },
            childAlignmentStrategy = SequentialChildAlignmentStrategy()
        )
        val compatibleDiagnostics = ConformanceDiffEngine(visitor).diff(figmaRoot, composeCompatibleRoot)
        assertTrue(("Main" to "LazyColumn") in matchedPairs)
        assertTrue(
            compatibleDiagnostics.none {
                it.ruleId == RuleIds.MISSING_NODE_ERROR ||
                    it.ruleId == RuleIds.EXTRA_NODE_WARNING
            }
        )

        val composeLazyRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "LazyRow", role = ContainerRole.LAZY_LIST,
            children = listOf(RepeatNode(listOf(text("Item")), count = IrValue.Unknown()))
        )
        val composeIncompatibleRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(composeLazyRow)
        )
        val incompatibleDiagnostics = ConformanceDiffEngine(
            IrConformanceDiffVisitor(
                nodePairEvaluator = { _, _, _ -> emptyList() },
                childAlignmentStrategy = SequentialChildAlignmentStrategy()
            )
        ).diff(figmaRoot, composeIncompatibleRoot)
        assertTrue(incompatibleDiagnostics.any { it.ruleId == RuleIds.MISSING_NODE_ERROR })
        assertTrue(incompatibleDiagnostics.any { it.ruleId == RuleIds.EXTRA_NODE_WARNING })
    }

    /**
     * Verifies that descending through a single-child `isOverlay` wrapper (`Fixed Bottom Bar`)
     * merges the outer wrapper's padding into the descended row so matching padding passes with
     * 0 errors and mismatched padding is caught as `PADDING_START_MISMATCH`.
     */
    @Test
    fun `merges outer padding on single-child overlay descent for R2 validation`() {
        val figmaBottomRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:188",
            name = "BottomRow",
            spacing = IrValue.Known(Spacing.Uniform(12f)),
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val figmaBottomOverlay = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:187",
            name = "Fixed Bottom Bar",
            isOverlay = true,
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 16f, endDp = 16f, bottomDp = 0f)),
            children = listOf(figmaBottomRow)
        )
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:2",
            name = "Shopping",
            children = listOf(figmaBottomOverlay)
        )

        val matchingFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 16f, endDp = 16f, bottomDp = 0f)),
            spacing = IrValue.Known(Spacing.Uniform(12f)),
            children = listOf(text("Quick Add"), text("Finish"))
        )
        val matchingScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            children = listOf(matchingFooter)
        )
        val rules = CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        val engine = ConformanceDiffEngine(
            IrConformanceDiffVisitor(
                nodePairEvaluator = { figma, compose, context -> rules.evaluate(figma, compose, context) },
                childAlignmentStrategy = SequentialChildAlignmentStrategy()
            )
        )

        assertTrue(engine.diff(figmaRoot, matchingScaffold).isEmpty())

        val mismatchedFooter = matchingFooter.copy(
            padding = IrValue.Known(PaddingValues(topDp = 10f, startDp = 24f, endDp = 16f, bottomDp = 0f))
        )
        val mismatchedDiagnostics = engine.diff(figmaRoot, matchingScaffold.copy(children = listOf(mismatchedFooter)))
        assertEquals(1, mismatchedDiagnostics.size)
        assertEquals(RuleIds.PADDING_START_MISMATCH, mismatchedDiagnostics.single().ruleId)
    }

    /**
     * Verifies that matching an unstyled 1-child Figma `Container` wrapper around a `TextNode`
     * against a bare Compose `TextNode` descends into the inner text and triggers R4 color validation.
     */
    @Test
    fun `unwraps unstyled 1-child Figma text wrapper in sequential alignment to run R4 color validation`() {
        val figmaTitle = TextNode(
            text = "Shopping Mode",
            fontSizeSp = IrValue.Known(22f),
            color = IrValue.Known(ColorValue.Literal("#FF7E1E80"))
        )
        val figmaTitleWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:227",
            name = "Container",
            children = listOf(figmaTitle)
        )
        val figmaBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:218",
            name = "AppBar",
            children = listOf(figmaTitleWrapper)
        )

        val composeBarMatched = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "CenterAlignedTopAppBar", role = ContainerRole.TOP_APP_BAR,
            children = listOf(
                TextNode(
                    text = "Shopping Mode",
                    fontSizeSp = IrValue.Known(22f),
                    color = IrValue.Known(ColorValue.Literal("#FF7E1E80"))
                )
            )
        )
        val composeBarColorMismatch = composeBarMatched.copy(
            children = listOf(
                TextNode(
                    text = "Shopping Mode",
                    fontSizeSp = IrValue.Known(22f),
                    color = IrValue.Known(ColorValue.Literal("#FF000000"))
                )
            )
        )

        val rules = CompositeRuleEngine(TopologyRule(), StyleTokenRule())
        val engine = ConformanceDiffEngine(
            IrConformanceDiffVisitor(
                nodePairEvaluator = { figma, compose, context -> rules.evaluate(figma, compose, context) },
                childAlignmentStrategy = SequentialChildAlignmentStrategy()
            )
        )

        assertTrue(engine.diff(figmaBar, composeBarMatched).isEmpty())

        val mismatchDiagnostics = engine.diff(figmaBar, composeBarColorMismatch)
        assertEquals(1, mismatchDiagnostics.size)
        assertEquals(RuleIds.TEXT_COLOR_MISMATCH, mismatchDiagnostics.single().ruleId)
    }

    /**
     * Verifies that confirmed surface shadow layers (`shadowLayerIds`) are excluded from child
     * alignment and child counts on any container (such as a single-child icon button), while an
     * unconfirmed visible layer is still reported missing.
     */
    @Test
    fun `excludes confirmed shadowLayerIds from single-child button alignment while reporting unconfirmed layers`() {
        val shadowRect = LeafNode(LeafKind.GENERIC, id = "1:378", name = "Button:shadow", isOverlay = true)
        val iconWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:379",
            name = "Container",
            children = listOf(LeafNode(LeafKind.ICON, id = "1:380", name = "Icon"))
        )
        val figmaButton = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:377",
            name = "Button - Add Item",
            children = listOf(shadowRect, iconWrapper)
        )
        val figmaRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "1:370",
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(figmaButton)
        )
        val composeBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box", role = ContainerRole.LAYOUT,
            children = listOf(LeafNode(LeafKind.IMAGE, name = "Image"))
        )
        val composeRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(composeBox)
        )

        val rules = CompositeRuleEngine(TopologyRule(), StyleTokenRule())
        val engine = ConformanceDiffEngine(
            IrConformanceDiffVisitor(nodePairEvaluator = { figma, compose, ctx -> rules.evaluate(figma, compose, ctx) })
        )
        val confirmedHints = LayoutMatchHints(
            designSections = mapOf(
                "1:377" to DesignSectionHints(null, isUndecoratedFrame = false, shadowLayerIds = setOf("1:378")),
                "1:379" to DesignSectionHints(null, isUndecoratedFrame = true)
            )
        )

        assertTrue(engine.diff(figmaRow, composeRow, ValidationContext(run = RunScope(matchHints = confirmedHints))).isEmpty())

        val unconfirmedHints = LayoutMatchHints(
            designSections = mapOf("1:379" to DesignSectionHints(null, isUndecoratedFrame = true))
        )
        val unconfirmedDiagnostics = engine.diff(figmaButton, composeBox, ValidationContext(run = RunScope(matchHints = unconfirmedHints)))
        assertTrue(unconfirmedDiagnostics.any {
            it.ruleId == RuleIds.MISSING_NODE_ERROR && it.figmaNodeId == "1:378"
        })
    }

    /**
     * Verifies that a styled outer Figma container wrapping a single undecorated zero-padded inner
     * container folds cleanly against a flat Compose container while preserving outer padding, style,
     * and mismatch detection, and leaving 2-layer Compose containers (e.g. Card { Row { ... } }) unfolded.
     */
    @Test
    fun `folds single-child structural Figma Container wrapper only when matching flat Compose container`() {
        val engine = ConformanceDiffEngine(
            CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        )
        val bg = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF")))
        val figmaOuter = ContainerNode(
            id = "1:340",
            name = "Section",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues.all(16f)),
            style = StyleProperties(background = bg),
            children = listOf(
                ContainerNode(
                    id = "1:341",
                    name = "Container",
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    spacing = IrValue.Known(Spacing.Uniform(12f)),
                    padding = IrValue.Known(PaddingValues()),
                    children = listOf(text("Total"), text("$20"))
                )
            )
        )
        val flatComposeRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            spacing = IrValue.Known(Spacing.Uniform(12f)),
            padding = IrValue.Known(PaddingValues.all(16f)),
            style = StyleProperties(background = bg),
            children = listOf(text("Total"), text("$20")),
            sourceLocation = SourceLocation("Screen.kt", 10, 5)
        )

        assertTrue(engine.diff(figmaOuter, flatComposeRow).isEmpty())

        val mismatchedFlatCompose = flatComposeRow.copy(padding = IrValue.Known(PaddingValues.all(8f)))
        val paddingErrors = engine.diff(figmaOuter, mismatchedFlatCompose)
        assertTrue(paddingErrors.any { it.ruleId == RuleIds.PADDING_START_MISMATCH })

        val twoLayerCompose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card", role = ContainerRole.SURFACE,
            padding = IrValue.Known(PaddingValues.all(16f)),
            style = StyleProperties(background = bg),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    spacing = IrValue.Known(Spacing.Uniform(12f)),
                    children = listOf(text("Total"), text("$20"))
                )
            )
        )
        assertTrue(engine.diff(figmaOuter, twoLayerCompose).isEmpty())
    }

    /**
     * Verifies that a single-child inner Figma container carrying real padding or background is
     * never folded silently into its parent.
     */
    @Test
    fun `does not fold inner Figma container with non-zero padding or background`() {
        val engine = ConformanceDiffEngine(
            CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        )
        val figmaOuter = ContainerNode(
            id = "outer:1",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues.all(8f)),
            children = listOf(
                ContainerNode(
                    id = "inner:1",
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    padding = IrValue.Known(PaddingValues.all(12f)),
                    children = listOf(text("A"), text("B"))
                )
            )
        )
        val flatComposeRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues.all(8f)),
            children = listOf(text("A"), text("B")),
            sourceLocation = SourceLocation("Screen.kt", 10, 5)
        )

        val diagnostics = engine.diff(figmaOuter, flatComposeRow)
        assertTrue(diagnostics.any { it.ruleId == RuleIds.TOPOLOGY_DIRECTION_MISMATCH })
    }

    /**
     * Verifies that an unstyled zero-padded outer Figma container folds cleanly into its styled inner
     * container when matching a flat Compose container, preserving inner styling checks.
     */
    @Test
    fun `folds unstyled zero-padded outer Figma wrapper into styled inner container`() {
        val engine = ConformanceDiffEngine(
            CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        )
        val innerBg = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFEEDDCC")))
        val figmaWrapper = ContainerNode(
            id = "outer:wrap",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues()),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG)),
            children = listOf(
                ContainerNode(
                    id = "inner:card",
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    spacing = IrValue.Known(Spacing.Uniform(8f)),
                    padding = IrValue.Known(PaddingValues.all(10f)),
                    style = StyleProperties(background = innerBg),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(200f))),
                    children = listOf(text("A"), text("B"))
                )
            )
        )
        val composeRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            padding = IrValue.Known(PaddingValues.all(10f)),
            style = StyleProperties(background = innerBg),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(200f))),
            children = listOf(text("A"), text("B"))
        )

        assertTrue(engine.diff(figmaWrapper, composeRow).isEmpty())
    }

    /**
     * Verifies end-to-end that [IrConformanceDiffVisitor] extracts root viewport width from Figma
     * and propagates it to nested scrollable containers, accepting 390dp FIXED while rejecting 200dp FIXED.
     */
    @Test
    fun `propagates root viewport dimensions to nested scrollable sizing evaluation`() {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(SizingConstraintRule())))
        val figmaRoot = ContainerNode(
            id = "root:1",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(390f)),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            children = listOf(
                ContainerNode(
                    id = "main:390",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FIXED(390f)),
                        vertical = IrValue.Known(SizingRule.HUG)
                    ),
                    children = listOf(text("Top"))
                ),
                ContainerNode(
                    id = "narrow:200",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FIXED(200f)),
                        vertical = IrValue.Known(SizingRule.HUG)
                    ),
                    children = listOf(text("Bottom"))
                )
            )
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(1f))),
                vertical = IrValue.Known(SizingRule.FILL(IrValue.Known(1f)))
            ),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "LazyColumn", role = ContainerRole.LAZY_LIST,
                    scroll = ScrollBehavior(),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(1f))),
                        vertical = IrValue.Known(SizingRule.FILL(IrValue.Known(1f)))
                    ),
                    children = listOf(text("Top"))
                ),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "LazyColumn", role = ContainerRole.LAZY_LIST,
                    scroll = ScrollBehavior(),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(1f))),
                        vertical = IrValue.Known(SizingRule.FILL(IrValue.Known(1f)))
                    ),
                    children = listOf(text("Bottom"))
                )
            )
        )

        val diagnostics = engine.diff(figmaRoot, composeRoot)
        assertEquals(1, diagnostics.size)
        assertEquals(RuleIds.SIZING_HORIZONTAL_MISMATCH, diagnostics.single().ruleId)
        assertEquals("narrow:200", diagnostics.single().figmaNodeId)
    }

    /**
     * Verifies that a centered ABSOLUTE Figma overlay wrapping an undecorated frame and title Text
     * pairs cleanly against CenterAlignedTopAppBar's Text title while still reporting R4 text color
     * or vertical padding mismatches, and without unwrapping styled overlay pills.
     */
    @Test
    fun `matches undecorated ABSOLUTE title overlay wrapper in TopAppBar while rejecting styled pills`() {
        val engine = ConformanceDiffEngine(
            CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        )
        val expectedColor = IrValue.Known(ColorValue.Literal("#FF111111"))
        val wrongColor = IrValue.Known(ColorValue.Literal("#FF990000"))
        val titleOverlay = ContainerNode(
            id = "1:414",
            name = "TitleOverlay",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            isOverlay = true,
            children = listOf(
                ContainerNode(
                    id = "1:415",
                    name = "HeadingFrame",
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    children = listOf(
                        TextNode(text = "Grocery List", fontSizeSp = IrValue.Known(22f), color = expectedColor)
                    )
                )
            )
        )
        val figmaTopBar = ContainerNode(
            id = "1:402",
            name = "TopBar",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 0f)),
            children = listOf(
                LeafNode(LeafKind.ICON, id = "1:403", name = "Back"),
                titleOverlay
            )
        )
        val unknownInset = IrValue.Unknown("Material TopAppBar horizontal inset is managed by Material 3")
        val composeTopBar = ContainerNode(
            name = "CenterAlignedTopAppBar", role = ContainerRole.TOP_APP_BAR,
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(
                PaddingValues()
                    .withContribution(PaddingEdge.START, unknownInset)
                    .withContribution(PaddingEdge.END, unknownInset)
            ),
            children = listOf(
                LeafNode(LeafKind.ICON, name = "Back"),
                TextNode(text = "Grocery List", fontSizeSp = IrValue.Known(22f), color = expectedColor)
            )
        )
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "1:414" to DesignSectionHints(null, isUndecoratedFrame = true),
                "1:415" to DesignSectionHints(null, isUndecoratedFrame = true)
            )
        )

        assertTrue(engine.diff(figmaTopBar, composeTopBar, ValidationContext(run = RunScope(matchHints = hints))).isEmpty())

        val wrongColorComposeBar = composeTopBar.copy(
            children = listOf(
                LeafNode(LeafKind.ICON, name = "Back"),
                TextNode(text = "Grocery List", fontSizeSp = IrValue.Known(22f), color = wrongColor)
            )
        )
        val colorErrors = engine.diff(figmaTopBar, wrongColorComposeBar, ValidationContext(run = RunScope(matchHints = hints)))
        assertTrue(colorErrors.any { it.ruleId == RuleIds.TEXT_COLOR_MISMATCH })

        val styledOverlay = titleOverlay.copy(
            id = "1:999",
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFEEDDFF"))))
        )
        val styledFigmaBar = figmaTopBar.copy(children = listOf(LeafNode(LeafKind.ICON), styledOverlay))
        val styledErrors = engine.diff(styledFigmaBar, composeTopBar, ValidationContext(run = RunScope(matchHints = hints)))
        assertTrue(styledErrors.any { it.ruleId == RuleIds.MISSING_NODE_ERROR || it.ruleId == RuleIds.NODE_TYPE_MISMATCH })
    }

    /**
     * Verifies that a Figma root with HUG sizing falls back to `DesignSectionHints.widthDp`/`heightDp`
     * from `absoluteBoundingBox` when validating nested full-FILL scrollable containers.
     */
    @Test
    fun `falls back to root bounding-box hints when Figma root uses HUG sizing`() {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(listOf(SizingConstraintRule())))
        val figmaRoot = ContainerNode(
            id = "1:231",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            children = listOf(
                ContainerNode(
                    id = "1:232",
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FIXED(390f)),
                        vertical = IrValue.Known(SizingRule.HUG)
                    ),
                    children = listOf(text("Row"))
                )
            )
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold", role = ContainerRole.SCAFFOLD,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(1f))),
                vertical = IrValue.Known(SizingRule.FILL(IrValue.Known(1f)))
            ),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "LazyColumn", role = ContainerRole.LAZY_LIST,
                    scroll = ScrollBehavior(),
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL(IrValue.Known(1f))),
                        vertical = IrValue.Known(SizingRule.FILL(IrValue.Known(1f)))
                    ),
                    children = listOf(text("Row"))
                )
            )
        )
        val hints = LayoutMatchHints(
            designSections = mapOf("1:231" to DesignSectionHints(null, false, widthDp = 390f, heightDp = 844f))
        )

        assertTrue(engine.diff(figmaRoot, composeRoot, ValidationContext(run = RunScope(matchHints = hints))).isEmpty())
    }

    /**
     * Verifies that Compose `Card`/`Surface` wrapping an unstyled `Row`/`Column` folds in diffing
     * against a flat Figma surface with combined padding, while preserving 2-to-2 matching when Figma
     * also uses a styled inner container.
     */
    @Test
    fun `folds Card wrapping unstyled Row in diffing while keeping 2-layer styled Figma pairs intact`() {
        val engine = ConformanceDiffEngine(
            CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        )
        val bg1 = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF1E1822")))
        val bg2 = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF2B2233")))
        val figmaFlat = ContainerNode(
            id = "summary:flat",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(12f)),
            padding = IrValue.Known(PaddingValues.all(16f)),
            style = StyleProperties(background = bg1),
            children = listOf(text("Expected"), text("Start"))
        )
        val composeCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card", role = ContainerRole.SURFACE,
            style = StyleProperties(background = bg1),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    spacing = IrValue.Known(Spacing.Uniform(12f)),
                    padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 8f)),
                    children = listOf(text("Expected"), text("Start"))
                )
            )
        )

        val foldedDiagnostics = engine.diff(figmaFlat, composeCard)
        assertEquals(
            setOf(RuleIds.PADDING_TOP_MISMATCH, RuleIds.PADDING_BOTTOM_MISMATCH),
            foldedDiagnostics.map { it.ruleId }.toSet()
        )

        val figmaTwoLayer = ContainerNode(
            id = "outer:2",
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = bg1),
            children = listOf(
                ContainerNode(
                    id = "inner:2",
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    style = StyleProperties(background = bg2),
                    children = listOf(text("A"))
                )
            )
        )
        val composeTwoLayer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Card", role = ContainerRole.SURFACE,
            style = StyleProperties(background = bg1),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    style = StyleProperties(background = bg2),
                    children = listOf(text("A"))
                )
            )
        )

        assertTrue(engine.diff(figmaTwoLayer, composeTwoLayer).isEmpty())
    }

    /**
     * Verifies that transparent TopAppBar icon buttons (`Box(padding) -> IconButton/IconToggleButton -> Box(bg, size)`)
     * unwrap in diffing to match Figma visual buttons, skip cleanly when optional and absent, and keep
     * bare `IconButton { Icon }` unfolded.
     */
    @Test
    fun `folds TopAppBar inset Box and transparent IconButton around visual control and skips optional absent slot`() {
        val engine = ConformanceDiffEngine(
            CompositeRuleEngine(TopologyRule(), SpacingToleranceRule(), SizingConstraintRule(), StyleTokenRule())
        )
        val backBg = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF221E25")))
        val favBg = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#3332A097")))
        val figmaBack = ContainerNode(
            id = "1:403",
            name = "Button - Back to Home",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            style = StyleProperties(background = backBg),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(40f)),
                vertical = IrValue.Known(SizingRule.FIXED(40f))
            ),
            children = listOf(LeafNode(LeafKind.ICON))
        )
        val figmaFav = ContainerNode(
            id = "1:629",
            name = "Overlay",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            style = StyleProperties(background = favBg),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(32f)),
                vertical = IrValue.Known(SizingRule.FIXED(32f))
            ),
            children = listOf(LeafNode(LeafKind.ICON))
        )
        val figmaTopBar = ContainerNode(
            id = "1:402",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(figmaBack, text("Grocery List"), figmaFav)
        )

        val composeBackSlot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box", role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues(startDp = 12f)),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "IconButton", role = ContainerRole.ICON_BUTTON,
                    children = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.STACK),
                            name = "Box", role = ContainerRole.LAYOUT,
                            style = StyleProperties(background = backBg),
                            constraints = SizingConstraints(
                                horizontal = IrValue.Known(SizingRule.FIXED(40f)),
                                vertical = IrValue.Known(SizingRule.FIXED(40f))
                            ),
                            children = listOf(LeafNode(LeafKind.ICON))
                        )
                    )
                )
            )
        )
        val composeFavSlot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box", role = ContainerRole.LAYOUT,
            isOptional = true,
            padding = IrValue.Known(PaddingValues(endDp = 8f)),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "IconToggleButton", role = ContainerRole.ICON_BUTTON,
                    children = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.STACK),
                            name = "Box", role = ContainerRole.LAYOUT,
                            style = StyleProperties(background = favBg),
                            constraints = SizingConstraints(
                                horizontal = IrValue.Known(SizingRule.FIXED(32f)),
                                vertical = IrValue.Known(SizingRule.FIXED(32f))
                            ),
                            children = listOf(LeafNode(LeafKind.ICON))
                        )
                    )
                )
            )
        )
        val composeTopBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "CenterAlignedTopAppBar", role = ContainerRole.TOP_APP_BAR,
            children = listOf(composeBackSlot, text("Grocery List"), composeFavSlot)
        )

        assertTrue(engine.diff(figmaTopBar, composeTopBar).isEmpty())

        val figmaWithoutFav = figmaTopBar.copy(children = listOf(figmaBack, text("Shopping Mode")))
        val composeShoppingBar = composeTopBar.copy(children = listOf(composeBackSlot, text("Shopping Mode"), composeFavSlot))
        assertTrue(engine.diff(figmaWithoutFav, composeShoppingBar).isEmpty())
    }

    /**
     * Verifies that [countSharedKnownTexts] finds matching labels up to depth 6–8
     * (e.g. inside `Column -> Card -> Column -> Row -> Row -> Box -> Text`).
     */
    @Test
    fun `countSharedKnownTexts scans nested Material hierarchies up to depth 8`() {
        val deepCompose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    name = "Card", role = ContainerRole.SURFACE,
                    children = listOf(
                        ContainerNode(
                            direction = IrValue.Known(LayoutDirection.VERTICAL),
                            name = "Column", role = ContainerRole.LAYOUT,
                            children = listOf(
                                ContainerNode(
                                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                                    name = "Row", role = ContainerRole.LAYOUT,
                                    children = listOf(
                                        ContainerNode(
                                            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                                            name = "Row", role = ContainerRole.LAYOUT,
                                            children = listOf(
                                                ContainerNode(
                                                    direction = IrValue.Known(LayoutDirection.STACK),
                                                    name = "Box", role = ContainerRole.LAYOUT,
                                                    children = listOf(text("Add item..."))
                                                )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )
        val shallowFigma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Add item..."))
        )

        assertEquals(1, countSharedKnownTexts(shallowFigma, deepCompose))
    }

    /**
     * A custom top bar marked as a navigation region folds its slot boxes while its children are paired.
     * The action still pairs with the design accessory when its label changed, so no accessory is missing.
     */
    @ParameterizedTest
    @ValueSource(strings = ["Next", "Continue"])
    fun `pairs a bar action whose label changed`(label: String) {
        val figma = ContainerNode(
            name = "Left, Title, Right",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(
                ContainerNode(name = "Left Accessory", direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Cancel"))),
                ContainerNode(name = "Title", direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Question 1"))),
                ContainerNode(name = "Right Accessory", direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Next")))
            )
        )
        val weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))
        fun slot(placement: CounterAlignment, content: LayoutNode) = ContainerNode(
            name = "Box", role = ContainerRole.LAYOUT,
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(placement)),
            constraints = SizingConstraints(weight = weight),
            children = listOf(content)
        )
        val spinner = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(LeafNode(name = "CircularProgressIndicator"))
        )
        val action = ContainerNode(name = "Row", role = ContainerRole.LAYOUT, direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text(label).copy(textSourceKind = TextSourceKind.LITERAL)))
        val bar = ContainerNode(
            name = "Row", role = ContainerRole.LAYOUT,
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(
                slot(CounterAlignment.START, ContainerNode(name = "Row", role = ContainerRole.LAYOUT, direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Cancel")))),
                slot(CounterAlignment.CENTER, text("Question 1")),
                slot(CounterAlignment.END, ChoiceNode(listOf(ChoiceBranch(listOf(spinner)), ChoiceBranch(listOf(action)))))
            )
        )
        val hints = ComposeMatchHintsBuilder().apply { markNavigationRegion(bar, NavigationRegion.TOP) }.build()
        val engine = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule(), StyleTokenRule()))

        val diagnostics = engine.diff(figma, bar, ValidationContext(run = RunScope(matchHints = LayoutMatchHints(compose = hints))))

        assertEquals(emptyList(), diagnostics.filter { it.ruleId == "MISSING_NODE_ERROR" }.map { it.figmaNodeName })
    }

    /**
     * A design accessory that fills a 56dp row with 9dp top and bottom padding and centred content
     * sits where a hugging Compose child centred by `verticalAlignment = CenterVertically` sits.
     * A background makes the filled height visible, so the vertical values are compared again.
     */
    @ParameterizedTest
    @CsvSource(
        "false, ''",
        "true, 'PADDING_TOP_MISMATCH PADDING_BOTTOM_MISMATCH SIZING_VERTICAL_MISMATCH'"
    )
    fun `treats a centred filling child as a hugging child in a centred row`(hasBackground: Boolean, expectedRules: String) {
        val (figma, compose) = centredAccessoryPair(hasBackground = hasBackground, composeStartDp = 17f)

        val diagnostics = centredAccessoryEngine.diff(figma, compose, ValidationContext())

        assertEquals(
            expectedRules.split(" ").filter { it.isNotEmpty() },
            diagnostics.map { it.ruleId }.filter { it in verticalPlacementRules }
        )
    }

    /**
     * The centred accessory still has its start padding compared, because the row places it horizontally.
     */
    @Test
    fun `keeps the start padding of a centred filling child`() {
        val (figma, compose) = centredAccessoryPair(hasBackground = false, composeStartDp = 9f)

        val diagnostics = centredAccessoryEngine.diff(figma, compose, ValidationContext())

        assertEquals(listOf("PADDING_START_MISMATCH"), diagnostics.map { it.ruleId }.filter { it.startsWith("PADDING_") })
    }

    /**
     * A design accessory with a fixed height equal to the measured 56dp row is placed like one that
     * fills the row, so it is compared with the hugging, centred Compose child the same way.
     */
    @ParameterizedTest
    @CsvSource(
        "56, ''",
        "40, 'PADDING_TOP_MISMATCH PADDING_BOTTOM_MISMATCH SIZING_VERTICAL_MISMATCH'"
    )
    fun `treats a centred child as filling when its fixed height is the row's measured height`(heightDp: Float, expectedRules: String) {
        val (figma, compose) = centredAccessoryPair(false, composeStartDp = 17f, designHeight = SizingRule.FIXED(heightDp))
        val hints = LayoutMatchHints(designBounds = mapOf("bar" to DesignBounds(0f, 0f, 200f, 56f)))

        val diagnostics = centredAccessoryEngine.diff(figma, compose, ValidationContext(run = RunScope(matchHints = hints)))

        assertEquals(
            expectedRules.split(" ").filter { it.isNotEmpty() },
            diagnostics.map { it.ruleId }.filter { it in verticalPlacementRules }
        )
    }

    /**
     * A design row that hugs its only child is as tall as that child, so the child does not fill a
     * height set by something else. Its height and vertical padding are compared with the hugging
     * Compose child, as for a design button that alone makes its row 40dp tall.
     */
    @Test
    fun `compares the height of a centred child that alone sets its hugging row's height`() {
        val (figma, compose) = centredAccessoryPair(
            false, composeStartDp = 17f, designHeight = SizingRule.FIXED(56f), designRowHeight = SizingRule.HUG
        )
        val hints = LayoutMatchHints(
            designBounds = mapOf("bar" to DesignBounds(0f, 0f, 200f, 56f), "accessory" to DesignBounds(0f, 0f, 80f, 56f))
        )

        val diagnostics = centredAccessoryEngine.diff(figma, compose, ValidationContext(run = RunScope(matchHints = hints)))

        assertEquals(
            listOf("PADDING_TOP_MISMATCH", "PADDING_BOTTOM_MISMATCH", "SIZING_VERTICAL_MISMATCH"),
            diagnostics.map { it.ruleId }.filter { it in verticalPlacementRules }
        )
    }

    private val verticalPlacementRules = setOf("PADDING_TOP_MISMATCH", "PADDING_BOTTOM_MISMATCH", "SIZING_VERTICAL_MISMATCH")

    private val centredAccessoryEngine = ConformanceDiffEngine(
        CompositeRuleEngine(listOf(SpacingToleranceRule(), SizingConstraintRule()))
    )

    /**
     * Builds a 56dp design row with a filling, vertically centred accessory and the matching Compose
     * `Row(verticalAlignment = CenterVertically)` with a hugging accessory.
     */
    private fun centredAccessoryPair(
        hasBackground: Boolean,
        composeStartDp: Float,
        designHeight: SizingRule = SizingRule.FILL(),
        designRowHeight: SizingRule = SizingRule.FIXED(56f)
    ): Pair<ContainerNode, ContainerNode> {
        val rowSize = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(200f)),
            vertical = IrValue.Known(SizingRule.FIXED(56f))
        )
        val centred = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.CENTER))
        val designAccessory = ContainerNode(
            id = "accessory",
            name = "Accessory",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = centred,
            padding = IrValue.Known(PaddingValues(topDp = 9f, startDp = 17f, bottomDp = 9f)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG), vertical = IrValue.Known(designHeight)),
            style = if (hasBackground) {
                StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF"))))
            } else StyleProperties(),
            children = listOf(text("Done"))
        )
        val composeAccessory = ContainerNode(
            name = "Row", role = ContainerRole.LAYOUT,
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = centred,
            padding = IrValue.Known(PaddingValues(startDp = composeStartDp)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG), vertical = IrValue.Known(SizingRule.HUG)),
            children = listOf(text("Done"))
        )
        val figma = ContainerNode(
            id = "bar",
            name = "Bar",
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = centred,
            constraints = rowSize.copy(vertical = IrValue.Known(designRowHeight)),
            children = listOf(designAccessory)
        )
        val compose = ContainerNode(
            name = "Row", role = ContainerRole.LAYOUT,
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = centred,
            constraints = rowSize,
            children = listOf(composeAccessory)
        )
        return figma to compose
    }

    /**
     * A settings cell built as `Column { Row { Text("Name") }; HorizontalDivider() }` pairs with a design
     * cell whose frame draws the separator as a stroke under it: no direction, child-count or node-type
     * messages, and the divider's thickness is compared with the stroke width.
     */
    @ParameterizedTest
    @CsvSource("0.5, ''", "2, BORDER_WIDTH_MISMATCH")
    fun `compares a cell divider with the design cell's stroke`(thicknessDp: Float, expectedRules: String) {
        val design = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "content",
            style = StyleProperties(
                border = IrValue.Known(
                    BorderStroke(IrValue.Known(0.5f), IrValue.Known(ColorValue.Literal("#5C3C3C43")), setOf(PaddingEdge.BOTTOM))
                )
            ),
            children = listOf(
                ContainerNode(
                    IrValue.Known(LayoutDirection.HORIZONTAL),
                    id = "inner",
                    children = listOf(TextNode("Name", IrValue.Known(17f), id = "label"))
                )
            )
        )
        val compose = ContainerNode(
            IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(
                ContainerNode(
                    IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    children = listOf(TextNode("Name", IrValue.Known(17f), textSourceKind = TextSourceKind.LITERAL))
                ),
                LeafNode(
                    LeafKind.DIVIDER,
                    name = "HorizontalDivider",
                    constraints = SizingConstraints(
                        horizontal = IrValue.Known(SizingRule.FILL()),
                        vertical = IrValue.Known(SizingRule.FIXED(thicknessDp))
                    )
                )
            )
        )
        val engine = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule(), StyleTokenRule()))

        val diagnostics = engine.diff(design, compose)

        assertEquals(expectedRules.split(" ").filter { it.isNotEmpty() }, diagnostics.map { it.ruleId })
    }

    /**
     * Verifies that the one icon in a design frame without Auto Layout pairs with the one Compose
     * `Icon`, although their names differ. With a second design icon the pairing stays open.
     */
    @ParameterizedTest(name = "design icons={0} -> paired={1}")
    @CsvSource("1, true", "2, false")
    fun `pairs the only icon of a free-positioned design frame with the only Compose icon`(
        designIcons: Int,
        paired: Boolean
    ) {
        val icons = (1..designIcons).map { LeafNode(kind = LeafKind.ICON, id = "icon$it", name = "Drawing $it") }
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "TabItem",
            children = icons + text("Home")
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(LeafNode(kind = LeafKind.ICON, name = "Icon"), text("Home"))
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule())).diff(figma, compose)

        assertEquals(paired, diagnostics.none { it.ruleId == "EXTRA_NODE_WARNING" })
    }

    /**
     * Verifies that a design frame without Auto Layout and a Compose box that each hold one container
     * pair those containers, e.g. a badge's inner circle and the inner `Box`. A second design child
     * leaves the pairing open.
     */
    @ParameterizedTest(name = "extra design child={0} -> paired={1}")
    @CsvSource("false, true", "true, false")
    fun `pairs the only container of a free-positioned design frame with the only Compose container`(
        extraChild: Boolean,
        paired: Boolean
    ) {
        val inner = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Ellipse 7",
            children = listOf(LeafNode(kind = LeafKind.ICON, name = "Symbol"))
        )
        val extra = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Ring",
            children = listOf(LeafNode(kind = LeafKind.GENERIC, name = "Shape"))
        )
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Badge",
            children = if (extraChild) listOf(inner, extra) else listOf(inner)
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box", role = ContainerRole.LAYOUT,
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.STACK),
                    name = "Box", role = ContainerRole.LAYOUT,
                    children = listOf(LeafNode(kind = LeafKind.ICON, name = "Icon"))
                )
            )
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule())).diff(figma, compose)

        assertEquals(paired, diagnostics.none { it.ruleId == "EXTRA_NODE_WARNING" })
    }

    /**
     * Verifies that the only text of a free-positioned design frame pairs with the only Compose text
     * read from data, so a changed font size is reported as a font-size difference. With a second
     * design text the pairing stays open.
     */
    @ParameterizedTest(name = "design texts={0} -> rules={1}")
    @CsvSource("1, FONT_SIZE_MISMATCH", "2, EXTRA_NODE_WARNING;MISSING_NODE_ERROR;MISSING_NODE_ERROR")
    fun `pairs the only text of a free-positioned design frame with the only Compose text`(
        designTexts: Int,
        expectedRules: String
    ) {
        val labels = (1..designTexts).map { text("Label $it", sizeSp = 10f) }
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "TabItem",
            children = listOf(LeafNode(kind = LeafKind.ICON, name = "Drawing")) + labels
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(
                LeafNode(kind = LeafKind.ICON, name = "Icon"),
                text("label", sizeSp = 13f).copy(textSourceKind = TextSourceKind.EXPRESSION)
            )
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule(), StyleTokenRule())).diff(figma, compose)

        assertEquals(expectedRules.split(';').sorted(), diagnostics.map { it.ruleId }.filter { it != "CHILD_COUNT_MISMATCH" }.sorted())
    }

    /**
     * Verifies that a padded Compose `Row` is opened against a design group of plain layers without known
     * bounds, e.g. `Text, Icon` side by side with an unnamed icon, so its children pair with the layers. With
     * bounds, the layers form a row section instead. A padded `Column` stays closed, as loose layers can form a
     * vertical section for it.
     */
    @ParameterizedTest(name = "padded {0} -> paired={1}")
    @CsvSource("HORIZONTAL, true", "VERTICAL, false")
    fun `opens a padded row against a group of plain design layers`(direction: LayoutDirection, paired: Boolean) {
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Group 14",
            children = listOf(text("Question"), LeafNode(kind = LeafKind.ICON), text("Footer"))
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(direction),
                    name = "Row", role = ContainerRole.LAYOUT,
                    padding = IrValue.Known(PaddingValues(startDp = 20f, endDp = 20f)),
                    children = listOf(LeafNode(kind = LeafKind.ICON, name = "Icon"), text("Question"))
                ),
                text("Footer")
            )
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule())).diff(figma, compose)

        assertEquals(paired, diagnostics.none { it.ruleId == "EXTRA_NODE_WARNING" })
    }

    /**
     * Verifies that the one line in a design group without Auto Layout pairs with the one Compose
     * divider, also when the divider sits in a padded box, e.g.
     * `HorizontalDivider(Modifier.padding(start = 20.dp))`. With a second design line the pairing stays open.
     */
    @ParameterizedTest(name = "design lines={0} -> paired={1}")
    @CsvSource("1, true", "2, false")
    fun `pairs the only line of a free-positioned design group with a padded Compose divider`(
        designLines: Int,
        paired: Boolean
    ) {
        val lines = (1..designLines).map { LeafNode(kind = LeafKind.DIVIDER, id = "line$it", name = "Line 3") }
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Group 14",
            children = listOf(text("Question")) + lines
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(
                text("Question"),
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.STACK),
                    padding = IrValue.Known(PaddingValues(startDp = 20f)),
                    children = listOf(
                        LeafNode(
                            kind = LeafKind.DIVIDER, name = "HorizontalDivider",
                            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                        )
                    )
                )
            )
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule())).diff(figma, compose)

        assertEquals(paired, diagnostics.none { it.ruleId == "EXTRA_NODE_WARNING" })
    }

    /**
     * Verifies that a design card drawn behind the rows of a list is compared with the fill of each
     * Compose loop item, e.g. `items(list) { Column(Modifier.background(Color.White)) { ... } }`.
     */
    @ParameterizedTest(name = "card fill {0} -> rules={1}")
    @CsvSource("#FFFFFFFF, ''", "#FFF2F2F7, BACKGROUND_COLOR_MISMATCH")
    fun `compares a design card fill with the fill of each loop item`(cardFill: String, expectedRules: String) {
        val row = { label: String ->
            ContainerNode(
                direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
                name = "Row $label",
                children = listOf(text(label), LeafNode(kind = LeafKind.ICON, name = "Drawing"))
            )
        }
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Screen",
            children = listOf(
                ContainerNode(
                    direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
                    name = "Group 19",
                    style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(cardFill)))),
                    children = listOf(row("First"), row("Second"))
                ),
                text("Footer")
            )
        )
        val item = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFFFF")))),
            children = listOf(text("item.title").copy(textSourceKind = TextSourceKind.EXPRESSION), LeafNode(kind = LeafKind.ICON, name = "Icon"))
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(RepeatNode(nodes = listOf(item)), text("Footer"))
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(StyleTokenRule())).diff(figma, compose)

        assertEquals(expectedRules.split(' ').filter { it.isNotEmpty() }, diagnostics.map { it.ruleId })
    }

    /**
     * Verifies that a padded `Row` in a loop item is compared with the distance between its loose design
     * layers and the painted card behind the list. The design card starts at x 0 and ends at x 337, the
     * 11dp status glyph starts at x 20 and the 9dp chevron ends at x 315, so the design insets are 20dp
     * and 22dp. A glyph may sit anywhere in the 20dp Compose icon box, so 14dp is accepted, while 32dp
     * is reported. Without a painted card the row padding has no reference and is not compared.
     */
    @ParameterizedTest(name = "card fill {0}, row padding {1}dp -> rules={2}")
    @CsvSource(
        "#FFFFFFFF, 20, ''",
        "#FFFFFFFF, 14, ''",
        "#FFFFFFFF, 32, PADDING_END_MISMATCH PADDING_START_MISMATCH",
        ", 32, ''"
    )
    fun `compares a loop row padding with the distance from the painted card`(
        cardFill: String?,
        rowPaddingDp: Float,
        expectedRules: String
    ) {
        val fill = cardFill?.let { StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal(it)))) }
        // Two design rows, each a group of loose layers, with bounds 56dp apart.
        val rows = (0..1).map { index ->
            ContainerNode(
                direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
                id = "row$index",
                name = "Group 14",
                children = listOf(
                    TextNode("How many?", IrValue.Known(16f), id = "text$index"),
                    LeafNode(kind = LeafKind.DIVIDER, id = "line$index", name = "Line 3"),
                    LeafNode(kind = LeafKind.ICON, id = "status$index"),
                    LeafNode(kind = LeafKind.ICON, id = "chevron$index")
                )
            )
        }
        val card = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            id = "card",
            name = "Group 19",
            style = fill ?: StyleProperties(),
            children = rows
        )
        val figma = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            name = "Screen",
            children = listOf(card, text("Footer"))
        )
        val icon = LeafNode(
            kind = LeafKind.ICON,
            name = "Icon",
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(20f)),
                vertical = IrValue.Known(SizingRule.FIXED(20f))
            )
        )
        val item = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            style = fill ?: StyleProperties(),
            children = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    name = "Row", role = ContainerRole.LAYOUT,
                    padding = IrValue.Known(PaddingValues(startDp = rowPaddingDp, endDp = rowPaddingDp)),
                    children = listOf(
                        icon,
                        TextNode("question.text", IrValue.Known(16f), textSourceKind = TextSourceKind.EXPRESSION),
                        icon
                    )
                ),
                LeafNode(kind = LeafKind.DIVIDER, name = "HorizontalDivider")
            )
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(RepeatNode(nodes = listOf(item)), text("Footer"))
        )
        val rowBounds = (0..1).flatMap { index ->
            val top = index * 56f
            listOf(
                "row$index" to DesignBounds(20f, top, 337f, top + 56f),
                "text$index" to DesignBounds(57f, top + 18f, 200f, top + 38f),
                "line$index" to DesignBounds(20f, top + 55f, 337f, top + 56f),
                "status$index" to DesignBounds(20f, top + 20f, 31f, top + 36f),
                "chevron$index" to DesignBounds(306f, top + 20f, 315f, top + 36f)
            )
        }
        val hints = LayoutMatchHints(designBounds = mapOf("card" to DesignBounds(0f, 0f, 337f, 112f)) + rowBounds)

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(SpacingToleranceRule()))
            .diff(figma, compose, ValidationContext(run = RunScope(matchHints = hints)))

        assertEquals(
            expectedRules.split(' ').filter { it.isNotEmpty() },
            diagnostics.map { it.ruleId }.filter { it.startsWith("PADDING_") }.sorted()
        )
    }

    /**
     * Verifies that each check run starts with its own not-compared list, so a reused context
     * does not carry values from an earlier run.
     */
    @Test
    fun `check gives each run its own not-compared list`() {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(StyleTokenRule()))
        val context = ValidationContext()
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(TextNode(text = "Title", fontSizeSp = IrValue.Known(16f), color = IrValue.Known(ColorValue.Literal("#FF000000")), id = "1:2")),
            id = "1:1"
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                TextNode(
                    text = "Title",
                    fontSizeSp = IrValue.Known(16f),
                    color = IrValue.Known(ColorValue.TokenRef(name = "onSurface")),
                    sourceLocation = SourceLocation("Screen.kt", 12, 9)
                )
            ),
            sourceLocation = SourceLocation("Screen.kt", 10, 5)
        )

        val first = engine.check(figma, compose, context)
        val second = engine.check(figma, compose, context)

        assertTrue(first.notCompared.any { it.property == "text color" }, first.notCompared.toString())
        assertEquals(first.notCompared, second.notCompared)
    }

    /**
     * A design picture without a Compose partner is not compared when the Compose container has a
     * modifier Alanna could not read, e.g. `Box(Modifier.artworkLayer(R.drawable.bike, ...)) { Text("30% Off") }`,
     * and neither is the child count. With a readable modifier chain, the picture is missing.
     */
    @ParameterizedTest(name = "unread modifier {0}")
    @ValueSource(booleans = [true, false])
    fun `does not report a picture that an unread modifier may draw`(hasUnreadModifier: Boolean) {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule()))
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(LeafNode(LeafKind.IMAGE, id = "1:2"), TextNode("30% Off", IrValue.Known(24f), id = "1:3")),
            id = "1:1"
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(TextNode("30% Off", IrValue.Known(24f))),
            sourceLocation = SourceLocation("Screen.kt", 10, 5),
            hasUnreadModifier = hasUnreadModifier
        )

        val report = engine.check(figma, compose, ValidationContext())

        val ruleIds = report.diagnostics.map { it.ruleId }.toSet()
        val reported = setOf("MISSING_NODE_ERROR", "CHILD_COUNT_MISMATCH").intersect(ruleIds)
        assertEquals(if (hasUnreadModifier) emptySet() else setOf("MISSING_NODE_ERROR", "CHILD_COUNT_MISMATCH"), reported)
    }

    /**
     * `Card(Modifier.widthIn(max = 280.dp)) { Column { ... } }` accepts a design width inside the bound
     * and still reports a wider design, just like a `Column` with the same modifier.
     */
    @ParameterizedTest(name = "design width {0}dp")
    @CsvSource("250, false", "300, true")
    fun `compares a design width with the width bound of a surface around a column`(designWidthDp: Float, isReported: Boolean) {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(SizingConstraintRule()))
        val texts = listOf(text("Title"), text("Subtitle"))
        val vertical = IrValue.Known(LayoutDirection.VERTICAL)
        val figma = ContainerNode(
            direction = vertical,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(designWidthDp))),
            children = texts
        )
        val compose = ContainerNode(
            name = "Card",
            role = ContainerRole.SURFACE,
            direction = vertical,
            constraints = SizingConstraints(maxWidth = IrValue.Known(DimensionValue.Literal(280f))),
            children = listOf(ContainerNode(name = "Column", role = ContainerRole.LAYOUT, direction = vertical, children = texts))
        )

        // The card sits inside a screen, because the size of the screen root itself is not compared.
        val screen = ContainerNode(direction = vertical)
        val report = engine.check(
            screen.copy(children = listOf(text("Heading"), figma)),
            screen.copy(children = listOf(text("Heading"), compose)),
            ValidationContext()
        )

        assertEquals(isReported, report.diagnostics.any { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH })
    }

    /**
     * `Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(text, textAlign = TextAlign.Center) }` draws
     * its text where a filling design text with CENTER alignment is drawn. A column that places its children at the
     * start does not, and neither does a text whose own lines are aligned to the end.
     */
    @ParameterizedTest(name = "column {0}, text {1} -> reported {2}")
    @CsvSource("CENTER, CENTER, false", "START, CENTER, true", "CENTER, END, true")
    fun `accepts a filling design text placed by its Compose column`(
        columnAlignment: CounterAlignment,
        textAlign: TextAlign,
        isReported: Boolean
    ) {
        val engine = ConformanceDiffEngine(CompositeRuleEngine(SizingConstraintRule()))
        val body = text("Body").copy(textAlign = IrValue.Known(textAlign))
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                text("Heading"),
                text("Body").copy(
                    textAlign = IrValue.Known(TextAlign.CENTER),
                    constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
                )
            )
        )
        val compose = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(counter = IrValue.Known(columnAlignment)),
            children = listOf(text("Heading"), body)
        )

        val report = engine.check(figma, compose, ValidationContext())

        assertEquals(isReported, report.diagnostics.any { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH })
    }

    /**
     * Verifies that a floating action button inside a nested `Scaffold` (when the screen root also
     * holds an open modal sheet/dialog) is hoisted to root level so it pairs with the design's root
     * overlay FAB without leaving an extra node inside `Scaffold` or a missing FAB at root.
     */
    @Test
    fun `hoists FAB from nested Scaffold to screen root alongside open overlay`() {
        val figmaContent = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Content",
            children = listOf(text("Title"), text("Body"))
        )
        val figmaFab = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ExtendedFloatingActionButton",
            isOverlay = true,
            children = listOf(text("Create"))
        )
        val figmaSheet = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "ModalBottomSheet",
            isOverlay = true,
            children = listOf(text("Sheet"))
        )
        val figmaRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Screen",
            children = listOf(figmaContent, figmaFab, figmaSheet)
        )

        val composeFab = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ExtendedFloatingActionButton",
            role = ContainerRole.FLOATING_ACTION_BUTTON,
            children = listOf(text("Create"))
        )
        val composeScaffold = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Scaffold",
            role = ContainerRole.SCAFFOLD,
            children = listOf(text("Title"), text("Body"), composeFab)
        )
        val composeSheet = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "ModalBottomSheet",
            isOverlay = true,
            children = listOf(text("Sheet"))
        )
        val composeRoot = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Screen",
            children = listOf(composeScaffold, composeSheet)
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule())).diff(figmaRoot, composeRoot)

        assertTrue(
            diagnostics.none { it.ruleId == RuleIds.MISSING_NODE_ERROR || it.ruleId == RuleIds.EXTRA_NODE_WARNING },
            "Expected nested Scaffold FAB to pair with root overlay without missing/extra errors: $diagnostics"
        )
    }

    /**
     * A single weight takes all the remaining space whatever its value is, e.g. `Modifier.weight(3f)` for the text
     * after an icon. With two weights the values decide how the space is shared.
     */
    @ParameterizedTest(name = "other weight in design {0}, in code {1} -> {2} mismatches")
    @CsvSource("false, false, 0", "true, true, 1", "false, true, 1")
    fun `compares the value of a weight only when weights share the space`(
        designHasOther: Boolean,
        codeHasOther: Boolean,
        mismatches: Int
    ) {
        fun weighted(value: Float) = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(value), IrValue.Known(true))))
        fun row(labelWeight: Float, hasOther: Boolean) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(
                text("Icon").copy(constraints = if (hasOther) weighted(1f) else SizingConstraints()),
                text("My family").copy(constraints = weighted(labelWeight))
            )
        )

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(SizingConstraintRule()))
            .diff(row(labelWeight = 1f, designHasOther), row(labelWeight = 3f, codeHasOther))

        assertEquals(mismatches, diagnostics.count { it.ruleId == RuleIds.LAYOUT_WEIGHT_MISMATCH })
    }

    /**
     * A centred column that hugs its texts shows them in the same place as a filling design layer when its parent
     * centres it too. Otherwise the texts stand at another place, or the column's background has another width.
     */
    @ParameterizedTest(name = "parent {0}, column {1}, own alignment {2}, painted {3} -> {4} mismatches")
    @CsvSource(
        "CENTER, CENTER, false, false, 0",
        "START, CENTER, false, false, 1",
        "CENTER, START, false, false, 1",
        "CENTER, CENTER, true, false, 1",
        "CENTER, CENTER, false, true, 1"
    )
    fun `accepts a hugging centred column only when its parent centres it`(
        parentAlignment: CounterAlignment,
        columnAlignment: CounterAlignment,
        hasSelfAlignment: Boolean,
        isPainted: Boolean,
        mismatches: Int
    ) {
        val paint = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#3A233D"))))
        fun column(alignment: CounterAlignment, children: List<LayoutNode>) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(counter = IrValue.Known(alignment)),
            children = children
        )
        val info = column(CounterAlignment.CENTER, listOf(text("Version 2.4.0"), text("User ID")))
            .copy(style = if (isPainted) paint else StyleProperties())
        val designInfo = info.copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val composeInfo = info.copy(
            alignment = Alignment(counter = IrValue.Known(columnAlignment)),
            constraints = SizingConstraints(hasSelfAlignment = hasSelfAlignment)
        )
        val title = text("Settings")

        val diagnostics = ConformanceDiffEngine(CompositeRuleEngine(SizingConstraintRule())).diff(
            column(CounterAlignment.CENTER, listOf(title, designInfo)),
            column(parentAlignment, listOf(title, composeInfo))
        )

        assertEquals(mismatches, diagnostics.count { it.ruleId == RuleIds.SIZING_HORIZONTAL_MISMATCH })
    }

    /**
     * Rows of a loop inside a loop are compared with the inner loop's template, so an equal design has no findings
     * and a deviation in a later row of a group is found.
     */
    @ParameterizedTest(name = "last row {0}sp -> {1} findings")
    @CsvSource("14, 0", "20, 1")
    fun `compares every row of a loop inside a loop`(lastRowSizeSp: Float, expectedFindings: Int) {
        fun column(vararg nodes: LayoutNode) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = nodes.toList())
        fun row(label: String, sizeSp: Float = 14f) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text(label, sizeSp)))
        val figma = column(text("One", 18f), row("a"), row("b"), text("Two", 18f), row("c"), row("d", lastRowSizeSp))
        val compose = column(
            RepeatNode(listOf(text("title", 18f), RepeatNode(listOf(row("label")), count = IrValue.Unknown())), count = IrValue.Unknown())
        )

        val findings = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule(), StyleTokenRule())).diff(figma, compose)

        assertEquals(expectedFindings, findings.size, findings.toString())
    }

    /**
     * An unnamed column of texts pairs with the design's named text layer. An icon that only the design has is
     * skipped and reported once, and an icon on both sides gives no findings.
     */
    @ParameterizedTest(name = "icon in code: {0}")
    @CsvSource("false, true", "true, false")
    fun `pairs unnamed text column past an icon only the design has`(hasIcon: Boolean, expectsMissingIcon: Boolean) {
        fun row(vararg nodes: LayoutNode) =
            ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = nodes.toList())
        val icon = LeafNode(kind = LeafKind.ICON)
        val designTexts = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Content",
            children = listOf(text("Title"), text("Details"))
        )
        val figma = row(icon, designTexts, text("Now"))
        // The code reads its texts from data, so only the structure can pair the two columns.
        val codeTexts = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf("item.title", "item.details").map { text(it).copy(textSourceKind = TextSourceKind.EXPRESSION) }
        )
        val time = text("item.time").copy(textSourceKind = TextSourceKind.EXPRESSION)
        val compose = if (hasIcon) row(icon, codeTexts, time) else row(codeTexts, time)

        val structure = ConformanceDiffEngine(CompositeRuleEngine(StyleTokenRule())).diff(figma, compose)
            .filter { it.ruleId == RuleIds.MISSING_NODE_ERROR || it.ruleId == RuleIds.EXTRA_NODE_WARNING }

        assertEquals(if (expectsMissingIcon) listOf(RuleIds.MISSING_NODE_ERROR) else emptyList(), structure.map { it.ruleId })
    }
}
