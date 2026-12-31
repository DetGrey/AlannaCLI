package alanna.diff.rules

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
import alanna.core.ir.DimensionValue
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.shared.DiagnosticSeverity
import alanna.diff.shared.PairScope
import alanna.diff.shared.ParentScope
import alanna.diff.shared.RuleIds
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [TopologyRule] (Rule 1), covering container direction, visible child count
 * ranges (`isOptional`, [ChoiceNode], [RepeatNode]), primary/counter alignment, and [FlowLayout]
 * validation with dp tolerance and Unknown skipping (FR-08, NFR-07).
 */
class TopologyRuleTest {

    private val rule = TopologyRule()
    private val defaultContext = ValidationContext()

    private fun text(
        label: String = "Item",
        optional: Boolean = false
    ): TextNode = TextNode(
        text = label,
        fontSizeSp = IrValue.Known(14f),
        isOptional = optional
    )

    /**
     * Builds a Figma container with the given direction, alignment, children and flow settings.
     */
    private fun figmaContainer(
        direction: IrValue<LayoutDirection> = IrValue.Known(LayoutDirection.VERTICAL),
        alignment: Alignment = Alignment(),
        children: List<LayoutNode> = emptyList(),
        flow: FlowLayout? = null,
        id: String = "1:42",
        name: String = "FigmaContainer"
    ): ContainerNode = ContainerNode(
        direction = direction,
        alignment = alignment,
        children = children,
        flow = flow,
        id = id,
        name = name
    )

    /**
     * Builds a Compose container with the given direction, alignment, children and flow settings,
     * and a source location.
     */
    private fun composeContainer(
        direction: IrValue<LayoutDirection> = IrValue.Known(LayoutDirection.VERTICAL),
        alignment: Alignment = Alignment(),
        children: List<LayoutNode> = emptyList(),
        flow: FlowLayout? = null,
        name: String = "Column",
        line: Int = 20,
        role: ContainerRole? = ContainerRole.LAYOUT
    ): ContainerNode = ContainerNode(
        direction = direction,
        alignment = alignment,
        children = children,
        flow = flow,
        name = name,
        role = role,
        sourceLocation = SourceLocation("Screen.kt", line, 5)
    )

    /**
     * Verifies that non-container node pairs produce no topology diagnostics.
     */
    @Test
    fun `ignores non-container node pairs`() {
        val figmaLeaf = LeafNode(kind = LeafKind.ICON, id = "1:2", name = "Star")
        val composeLeaf = LeafNode(kind = LeafKind.ICON, sourceLocation = SourceLocation("Screen.kt", 10, 5))

        val diagnostics = rule.evaluate(figmaLeaf, composeLeaf, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that matching known container directions produce no diagnostics across all direction values.
     */
    @ParameterizedTest(name = "accepts matching direction {0}")
    @EnumSource(LayoutDirection::class)
    fun `accepts matching known container directions`(direction: LayoutDirection) {
        val figma = figmaContainer(direction = IrValue.Known(direction))
        val compose = composeContainer(direction = IrValue.Known(direction))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that disagreeing known container directions emit TOPOLOGY_DIRECTION_MISMATCH as ERROR
     * with Figma traceability and Compose source location.
     */
    @ParameterizedTest(name = "reports direction mismatch for Figma {0} vs Compose {1}")
    @CsvSource(
        "VERTICAL, HORIZONTAL",
        "HORIZONTAL, VERTICAL",
        "VERTICAL, STACK",
        "HORIZONTAL, STACK",
        "STACK, VERTICAL"
    )
    fun `emits TOPOLOGY_DIRECTION_MISMATCH when known directions disagree`(
        figmaDir: LayoutDirection,
        composeDir: LayoutDirection
    ) {
        val figma = figmaContainer(direction = IrValue.Known(figmaDir), id = "3:10", name = "Header")
        val compose = composeContainer(direction = IrValue.Known(composeDir), line = 15)

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(RuleIds.TOPOLOGY_DIRECTION_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertEquals(figmaDir.name, finding.expected)
        assertEquals(composeDir.name, finding.actual)
        assertEquals("3:10", finding.figmaNodeId)
        assertEquals("Header", finding.figmaNodeName)
        assertEquals(SourceLocation("Screen.kt", 15, 5), finding.sourceLocation)
    }

    /**
     * Verifies that an Unknown container direction on Figma (frame without Auto Layout) or Compose
     * is skipped silently without emitting a direction error (NFR-07).
     */
    @Test
    fun `skips direction validation when Figma container lacks Auto Layout`() {
        val figma = figmaContainer(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            alignment = Alignment.ABSENT
        )
        val compose = composeContainer(direction = IrValue.Known(LayoutDirection.VERTICAL))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that Compose containers with fewer or more fixed children than Figma emit
     * CHILD_COUNT_MISMATCH as ERROR.
     */
    @ParameterizedTest(name = "Figma {0} children vs Compose {1} fixed children emits CHILD_COUNT_MISMATCH")
    @CsvSource(
        "3, 2",
        "1, 3",
        "2, 0"
    )
    fun `emits CHILD_COUNT_MISMATCH when fixed child counts differ`(
        figmaCount: Int,
        composeCount: Int
    ) {
        val figma = figmaContainer(children = List(figmaCount) { text("F$it") })
        val compose = composeContainer(children = List(composeCount) { text("C$it") })

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(RuleIds.CHILD_COUNT_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertEquals(figmaCount.toString(), finding.expected)
        assertEquals(composeCount.toString(), finding.actual)
    }

    /**
     * Verifies that optional Compose children expand the valid child-count range to allow both
     * presence and absence while still flagging counts outside that interval.
     */
    @Test
    fun `accounts for optional Compose children in valid child count range`() {
        val compose = composeContainer(
            children = listOf(text("Title"), text("Badge", optional = true))
        )

        assertTrue(rule.evaluate(figmaContainer(children = listOf(text("Title"))), compose, defaultContext).isEmpty())
        assertTrue(
            rule.evaluate(
                figmaContainer(children = listOf(text("Title"), text("Badge"))),
                compose,
                defaultContext
            ).isEmpty()
        )

        val tooMany = rule.evaluate(
            figmaContainer(children = listOf(text("A"), text("B"), text("C"))),
            compose,
            defaultContext
        )
        assertEquals(1, tooMany.size)
        assertEquals(RuleIds.CHILD_COUNT_MISMATCH, tooMany.single().ruleId)
        assertEquals("3", tooMany.single().expected)
        assertEquals("1..2", tooMany.single().actual)
    }

    /**
     * Verifies that ChoiceNode branches (empty, single-node, multi-node, and optional choices)
     * contribute their min..max child counts accurately.
     */
    @Test
    fun `accounts for multi-node and empty ChoiceNode branches in child count range`() {
        val choice = ChoiceNode(
            branches = listOf(
                ChoiceBranch(emptyList()),
                ChoiceBranch(listOf(text("Headline"), text("Subtitle")))
            )
        )
        val compose = composeContainer(children = listOf(choice, text("Footer")))

        // Valid range is 1..3 (0+1 up to 2+1)
        assertTrue(rule.evaluate(figmaContainer(children = listOf(text("Footer"))), compose, defaultContext).isEmpty())
        assertTrue(
            rule.evaluate(
                figmaContainer(children = listOf(text("Headline"), text("Subtitle"), text("Footer"))),
                compose,
                defaultContext
            ).isEmpty()
        )

        val tooFew = rule.evaluate(figmaContainer(children = emptyList()), compose, defaultContext)
        assertEquals(1, tooFew.size)
        assertEquals(RuleIds.CHILD_COUNT_MISMATCH, tooFew.single().ruleId)
        assertEquals("0", tooFew.single().expected)
        assertEquals("1..3", tooFew.single().actual)
    }

    /**
     * Verifies that a RepeatNode with a statically known count computes exact multiplied child counts.
     */
    @Test
    fun `accounts for RepeatNode with statically known iteration count`() {
        val repeat = RepeatNode(
            nodes = listOf(text("Label"), LeafNode(kind = LeafKind.ICON)),
            count = IrValue.Known(3)
        )
        val compose = composeContainer(children = listOf(repeat))

        assertTrue(rule.evaluate(figmaContainer(children = List(6) { text("Item$it") }), compose, defaultContext).isEmpty())

        val mismatch = rule.evaluate(figmaContainer(children = List(4) { text("Item$it") }), compose, defaultContext)
        assertEquals(1, mismatch.size)
        assertEquals(RuleIds.CHILD_COUNT_MISMATCH, mismatch.single().ruleId)
        assertEquals("4", mismatch.single().expected)
        assertEquals("6", mismatch.single().actual)
    }

    /**
     * Verifies that a dynamic RepeatNode (Unknown count) allows any count at or above required
     * sibling count while still catching missing required siblings.
     */
    @Test
    fun `allows unbounded upper count for dynamic RepeatNode while enforcing required sibling minimum`() {
        val dynamicLoop = RepeatNode(
            nodes = listOf(text("RowItem")),
            count = IrValue.Unknown("Dynamic list size")
        )
        val compose = composeContainer(children = listOf(text("Header"), dynamicLoop, text("Footer")))

        // Minimum is 2 (Header + Footer), upper bound is unbounded
        assertTrue(rule.evaluate(figmaContainer(children = List(2) { text("N$it") }), compose, defaultContext).isEmpty())
        assertTrue(rule.evaluate(figmaContainer(children = List(10) { text("N$it") }), compose, defaultContext).isEmpty())

        val belowMinimum = rule.evaluate(figmaContainer(children = listOf(text("OnlyOne"))), compose, defaultContext)
        assertEquals(1, belowMinimum.size)
        assertEquals(RuleIds.CHILD_COUNT_MISMATCH, belowMinimum.single().ruleId)
        assertEquals("1", belowMinimum.single().expected)
        assertEquals("2+", belowMinimum.single().actual)
    }

    /**
     * Verifies that disagreeing primary and counter alignments emit separate axis-specific ERROR
     * diagnostics when both sides are Known and container directions match.
     */
    @Test
    fun `emits separate primary and counter alignment mismatches when both axes disagree`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = listOf(text("A"), text("B"))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.END)
            ),
            children = listOf(text("A"), text("B"))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(2, diagnostics.size)
        assertEquals(RuleIds.ALIGNMENT_PRIMARY_MISMATCH, diagnostics[0].ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[0].severity)
        assertEquals("SPACE_BETWEEN", diagnostics[0].expected)
        assertEquals("START", diagnostics[0].actual)

        assertEquals(RuleIds.ALIGNMENT_COUNTER_MISMATCH, diagnostics[1].ruleId)
        assertEquals(DiagnosticSeverity.ERROR, diagnostics[1].severity)
        assertEquals("CENTER", diagnostics[1].expected)
        assertEquals("END", diagnostics[1].actual)
    }

    /**
     * Verifies that alignment is skipped when both Figma and Compose containers have no children,
     * because alignment has no visual effect on an empty container.
     */
    @Test
    fun `skips alignment checks when both containers have no children`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.CENTER)
            )
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.START)
            )
        )

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * Verifies that Unknown or Absent alignment axes are skipped silently (NFR-07).
     */
    @Test
    fun `skips alignment comparison when either side is Unknown or Absent`() {
        val figma = figmaContainer(
            alignment = Alignment(
                primary = IrValue.Unknown("Unreadable primary alignment"),
                counter = IrValue.Absent
            )
        )
        val compose = composeContainer(
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.END)
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that alignment validation is skipped when container directions disagree, avoiding
     * swapped-axis false positives between vertical and horizontal containers (NFR-07).
     */
    @Test
    fun `skips alignment checks when container directions disagree`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.CENTER),
                counter = IrValue.Known(CounterAlignment.END)
            )
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.START)
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        assertEquals(RuleIds.TOPOLOGY_DIRECTION_MISMATCH, diagnostics.single().ruleId)
    }

    /**
     * Verifies that FlowLayout lineSpacing respects ValidationContext.toleranceDp (FR-08) across
     * exact matches, boundary deltas, and exceeding discrepancies.
     */
    @ParameterizedTest(name = "lineSpacing expected={0}dp actual={1}dp tol={2}dp -> expectError={3}")
    @CsvSource(
        "12.0, 12.0, 1.0, false",
        "12.0, 13.0, 1.0, false",
        "12.0, 11.0, 1.0, false",
        "12.0, 14.0, 1.0, true",
        "12.0, 12.5, 0.0, true"
    )
    fun `validates FlowLayout lineSpacing using configured dp tolerance`(
        expectedLineSpacingDp: Float,
        actualLineSpacingDp: Float,
        toleranceDp: Float,
        expectError: Boolean
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(expectedLineSpacingDp)))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(actualLineSpacingDp))),
            name = "FlowRow"
        )

        val diagnostics = rule.evaluate(figma, compose, ValidationContext(run = RunScope(toleranceDp = toleranceDp)))

        if (expectError) {
            assertEquals(1, diagnostics.size)
            assertEquals(RuleIds.FLOW_LINE_SPACING_MISMATCH, diagnostics.single().ruleId)
            assertEquals(DiagnosticSeverity.ERROR, diagnostics.single().severity)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that the invisible part of a chip's touch target counts as distance between the lines: a chip is drawn
     * 32dp high and takes up 48dp.
     */
    @ParameterizedTest(name = "design gap {0}dp, touch target {1}dp -> expectError={2}")
    @CsvSource("16, 48, false", "0, 48, true", "0, 32, false", "16, 32, true")
    fun `adds the touch target to FlowLayout lineSpacing`(designGapDp: Float, touchTargetDp: Float, expectError: Boolean) {
        val chip = composeContainer().copy(
            constraints = SizingConstraints(
                minHeight = IrValue.Known(DimensionValue.Literal(32f)),
                minimumInteractiveSizeDp = IrValue.Known(touchTargetDp)
            )
        )

        assertEquals(expectError, hasLineSpacingError(designGapDp, listOf(RepeatNode(nodes = listOf(chip)))))
    }

    /** The distance is only known when all children have the same extra height. */
    @Test
    fun `does not add a touch target when a child has none`() {
        val chip = composeContainer().copy(
            constraints = SizingConstraints(
                minHeight = IrValue.Known(DimensionValue.Literal(32f)),
                minimumInteractiveSizeDp = IrValue.Known(48f)
            )
        )

        assertTrue(hasLineSpacingError(designGapDp = 16f, children = listOf(chip, composeContainer())))
    }

    /** Compares a `FlowRow` without spacing between its lines with a design that has [designGapDp]. */
    private fun hasLineSpacingError(designGapDp: Float, children: List<LayoutNode>): Boolean {
        fun flow(gapDp: Float) = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(gapDp)))
        val figma = figmaContainer(IrValue.Known(LayoutDirection.HORIZONTAL), children = children, flow = flow(designGapDp))
        val compose = composeContainer(IrValue.Known(LayoutDirection.HORIZONTAL), children = children, flow = flow(0f))
        return rule.evaluate(figma, compose, defaultContext).any { it.ruleId == RuleIds.FLOW_LINE_SPACING_MISMATCH }
    }

    /**
     * Verifies that FlowLayout lineSpacing supports resolved Spacing.Token values and skips
     * unresolved Unknown tokens cleanly.
     */
    @Test
    fun `resolves Spacing Token in FlowLayout lineSpacing and skips unresolved tokens`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(16f)))
        )
        val resolvedCompose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(
                lineSpacing = IrValue.Known(
                    Spacing.Token(DimensionValue.TokenRef("Spacing.small", resolvedDp = IrValue.Known(8f)))
                )
            ),
            name = "FlowRow"
        )
        val unresolvedCompose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(
                lineSpacing = IrValue.Known(
                    Spacing.Token(DimensionValue.TokenRef("Spacing.dynamic", resolvedDp = IrValue.Unknown("Dynamic")))
                )
            ),
            name = "FlowRow"
        )

        val mismatch = rule.evaluate(figma, resolvedCompose, defaultContext)
        assertEquals(1, mismatch.size)
        assertEquals(RuleIds.FLOW_LINE_SPACING_MISMATCH, mismatch.single().ruleId)
        assertEquals("16dp", mismatch.single().expected)
        assertEquals("8dp", mismatch.single().actual)

        assertTrue(rule.evaluate(figma, unresolvedCompose, defaultContext).isEmpty())
    }

    /**
     * Verifies that a Figma FlowLayout matched against a non-wrapping Compose container emits
     * FLOW_LAYOUT_MISMATCH as ERROR.
     */
    @Test
    fun `emits FLOW_LAYOUT_MISMATCH when Figma specifies FlowLayout but Compose does not`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(8f)))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = null,
            name = "Row"
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(RuleIds.FLOW_LAYOUT_MISMATCH, finding.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertEquals("FlowLayout", finding.expected)
        assertEquals("Row", finding.actual)
    }

    /**
     * Verifies that a Compose FlowRow/FlowColumn compared against a Figma container with flow == null
     * does not emit a false FLOW_LAYOUT_MISMATCH while still validating direction and alignment (NFR-07).
     */
    @Test
    fun `skips flow presence error when Figma flow is null while still validating direction`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = null
        )
        val composeMatchingDir = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(8f))),
            name = "FlowRow"
        )
        val composeWrongDir = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            flow = FlowLayout(lineSpacing = IrValue.Known(Spacing.Uniform(8f))),
            name = "FlowColumn"
        )

        assertTrue(rule.evaluate(figma, composeMatchingDir, defaultContext).isEmpty())

        val dirMismatch = rule.evaluate(figma, composeWrongDir, defaultContext)
        assertEquals(1, dirMismatch.size)
        assertEquals(RuleIds.TOPOLOGY_DIRECTION_MISMATCH, dirMismatch.single().ruleId)
    }

    /**
     * Verifies end-to-end execution of TopologyRule inside CompositeRuleEngine and ConformanceDiffEngine
     * across nested containers.
     */
    @Test
    fun `evaluates nested containers when registered in CompositeRuleEngine and ConformanceDiffEngine`() {
        val figmaRoot = figmaContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:1",
            name = "Screen",
            children = listOf(
                figmaContainer(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
                    id = "1:2",
                    name = "ActionRow",
                    children = listOf(text("Go"))
                )
            )
        )
        val composeRoot = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column",
            line = 10,
            children = listOf(
                composeContainer(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    alignment = Alignment(counter = IrValue.Known(CounterAlignment.START)),
                    name = "Row",
                    line = 14,
                    children = listOf(text("Go"))
                )
            )
        )

        val engine = ConformanceDiffEngine(CompositeRuleEngine(TopologyRule()))
        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(RuleIds.ALIGNMENT_COUNTER_MISMATCH, finding.ruleId)
        assertEquals("1:2", finding.figmaNodeId)
        assertEquals("ActionRow", finding.figmaNodeName)
        assertEquals(SourceLocation("Screen.kt", 14, 5), finding.sourceLocation)
    }

    /**
     * Verifies that non-visual residual Spacer leaves are excluded from Compose child-count range checks.
     */
    @Test
    fun `excludes residual Spacer leaves from visible Compose child count range`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Top"), text("Bottom"))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(
                LeafNode(kind = LeafKind.SPACER, name = "Spacer"),
                text("Top"),
                LeafNode(kind = LeafKind.SPACER, name = "Spacer"),
                text("Bottom")
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)
        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that CHILD_COUNT_MISMATCH is skipped only on the non-AutoLayout parent context flagged
     * with skipChildCountCheck = true, and that ValidationContext.withParent resets the flag for children.
     */
    @Test
    fun `skips CHILD_COUNT_MISMATCH when skipChildCountCheck is true and resets flag in child context`() {
        val figma = figmaContainer(
            direction = IrValue.Unknown("No Auto Layout"),
            children = listOf(text("A"), text("B"), text("C"), text("D"))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("OnlyOne"))
        )

        val skippedDiagnostics = rule.evaluate(figma, compose, defaultContext.copy(pair = PairScope(skipChildCountCheck = true)))
        val childContext = defaultContext.copy(pair = PairScope(skipChildCountCheck = true)).withParent(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            containerLabel = "Child",
            siblingCount = 1
        )
        val childDiagnostics = rule.evaluate(
            figmaContainer(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(text("A"), text("B"))),
            compose,
            childContext
        )

        assertTrue(skippedDiagnostics.isEmpty())
        assertEquals(listOf(RuleIds.CHILD_COUNT_MISMATCH), childDiagnostics.map { it.ruleId })
    }

    /**
     * Verifies that single-child containers do not emit TOPOLOGY_DIRECTION_MISMATCH when the
     * direction cannot move the child: a Compose STACK (`Box`) against a linear container, and a
     * `Row { X() }` against a VERTICAL container with one child (or the other way round).
     */
    @ParameterizedTest(name = "skips direction mismatch for single-child {0} vs {1}")
    @CsvSource(
        "HORIZONTAL, STACK", "VERTICAL, STACK", "STACK, HORIZONTAL", "STACK, VERTICAL",
        "HORIZONTAL, VERTICAL", "VERTICAL, HORIZONTAL"
    )
    fun `skips TOPOLOGY_DIRECTION_MISMATCH for single-child containers`(
        figmaDir: LayoutDirection,
        composeDir: LayoutDirection
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(figmaDir),
            children = listOf(LeafNode(kind = LeafKind.ICON))
        )
        val compose = composeContainer(
            direction = IrValue.Known(composeDir),
            children = listOf(LeafNode(kind = LeafKind.IMAGE))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that multi-child containers still report TOPOLOGY_DIRECTION_MISMATCH when paired
     * with a Compose STACK (`Box`) or with the other linear direction.
     */
    @ParameterizedTest(name = "reports direction mismatch for multi-child {0} vs {1}")
    @CsvSource("HORIZONTAL, STACK", "VERTICAL, STACK", "HORIZONTAL, VERTICAL")
    fun `reports TOPOLOGY_DIRECTION_MISMATCH for multi-child containers with another direction`(
        figmaDir: LayoutDirection,
        composeDir: LayoutDirection
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(figmaDir),
            children = listOf(text("First"), text("Second"))
        )
        val compose = composeContainer(
            direction = IrValue.Known(composeDir),
            children = listOf(text("First"), text("Second"))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(listOf(RuleIds.TOPOLOGY_DIRECTION_MISMATCH), diagnostics.map { it.ruleId })
    }

    /**
     * Verifies that alignment validation swaps physical horizontal and vertical axes when pairing
     * a single-child HORIZONTAL Figma container with a single-child Compose STACK (`Box`).
     */
    @ParameterizedTest(name = "HORIZONTAL({0},{1}) vs Box({2},{3}) -> {4}")
    @CsvSource(
        delimiter = '|',
        value = [
            "END | START | START | END | ",
            "CENTER | CENTER | CENTER | CENTER | ",
            "START | END | START | CENTER | ALIGNMENT_PRIMARY_MISMATCH,ALIGNMENT_COUNTER_MISMATCH"
        ]
    )
    fun `compares physical axes when pairing single-child HORIZONTAL container with STACK Box`(
        figmaPrimary: PrimaryAlignment,
        figmaCounter: CounterAlignment,
        composePrimaryVertical: PrimaryAlignment,
        composeCounterHorizontal: CounterAlignment,
        expectedRules: String?
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(IrValue.Known(figmaPrimary), IrValue.Known(figmaCounter)),
            children = listOf(LeafNode(kind = LeafKind.ICON))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(IrValue.Known(composePrimaryVertical), IrValue.Known(composeCounterHorizontal)),
            children = listOf(LeafNode(kind = LeafKind.IMAGE))
        )

        val actualRules = rule.evaluate(figma, compose, defaultContext).map { it.ruleId }
        val expected = expectedRules?.split(",")?.filter { it.isNotBlank() }.orEmpty()

        assertEquals(expected, actualRules)
    }

    /**
     * Verifies that a single-child HORIZONTAL design container and a single-child Compose `Column`
     * compare alignment on the same physical axis: the design's primary (horizontal) alignment with
     * the column's counter alignment, and the design's counter (vertical) alignment with the column's
     * primary alignment.
     */
    @ParameterizedTest(name = "HORIZONTAL({0},{1}) vs Column({2},{3}) -> {4}")
    @CsvSource(
        delimiter = '|',
        value = [
            "END | CENTER | CENTER | END | ",
            "START | START | SPACE_BETWEEN | START | ",
            "START | END | CENTER | CENTER | ALIGNMENT_PRIMARY_MISMATCH,ALIGNMENT_COUNTER_MISMATCH"
        ]
    )
    fun `compares physical axes when pairing single-child HORIZONTAL container with a Column`(
        figmaPrimary: PrimaryAlignment,
        figmaCounter: CounterAlignment,
        composePrimaryVertical: PrimaryAlignment,
        composeCounterHorizontal: CounterAlignment,
        expectedRules: String?
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(IrValue.Known(figmaPrimary), IrValue.Known(figmaCounter)),
            children = listOf(LeafNode(kind = LeafKind.ICON))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(IrValue.Known(composePrimaryVertical), IrValue.Known(composeCounterHorizontal)),
            children = listOf(LeafNode(kind = LeafKind.IMAGE))
        )

        val actualRules = rule.evaluate(figma, compose, defaultContext).map { it.ruleId }

        assertEquals(expectedRules?.split(",")?.filter { it.isNotBlank() }.orEmpty(), actualRules)
    }

    /**
     * Verifies that a loop that is the only Compose child still counts as several children, so a
     * `Column { items.forEach { ... } }` against a HORIZONTAL design container reports the direction.
     */
    @Test
    fun `reports TOPOLOGY_DIRECTION_MISMATCH when the only Compose child is a loop`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(text("First"))
        )
        val compose = composeContainer(children = listOf(RepeatNode(listOf(text("First")))))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(RuleIds.TOPOLOGY_DIRECTION_MISMATCH, diagnostics.first().ruleId)
    }

    /**
     * Verifies that Compose `START` with a weighted push child matches Figma `SPACE_BETWEEN`
     * when at least two visible children exist, and still flags `START` without weight. A `Box` has no
     * axis to push along, so a weight does not count there.
     */
    @ParameterizedTest(name = "weighted push={0} in multi-child {1} vs SPACE_BETWEEN -> {2} alignment mismatches")
    @CsvSource("true, HORIZONTAL, 0", "false, HORIZONTAL, 1", "true, STACK, 1")
    fun `treats START container with weighted push child as equivalent to Figma SPACE_BETWEEN`(
        hasWeight: Boolean,
        direction: LayoutDirection,
        expectedMismatches: Int
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(direction),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)),
            children = listOf(text("Left"), text("Right"))
        )
        val leftChild = if (hasWeight) {
            TextNode(
                text = "Left",
                fontSizeSp = IrValue.Known(14f),
                constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))))
            )
        } else {
            text("Left")
        }
        val compose = composeContainer(
            direction = IrValue.Known(direction),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START)),
            children = listOf(leftChild, text("Right"))
        )

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that `SPACE_BETWEEN` on a single-child container is treated as equivalent to `START`,
     * whereas a two-child container without weight still flags the mismatch.
     */
    @ParameterizedTest(name = "{0} child(ren) with SPACE_BETWEEN vs START -> {1} alignment mismatches")
    @CsvSource("1, 0", "2, 1")
    fun `treats single-child SPACE_BETWEEN as equivalent to START`(
        childCount: Int,
        expectedMismatches: Int
    ) {
        val children = List(childCount) { index -> text("Item $index") }
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)),
            children = children
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START)),
            children = children
        )

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that primary alignment mismatches are skipped when both containers hug their
     * content on the primary axis, and still reported when they fill the primary axis.
     */
    @ParameterizedTest(name = "primary HUG={0} with END vs START -> {1} mismatches")
    @CsvSource("true, 0", "false, 1")
    fun `skips primary alignment mismatch when both containers hug the primary axis`(
        hugPrimary: Boolean,
        expectedMismatches: Int
    ) {
        val sizing = if (hugPrimary) IrValue.Known(SizingRule.HUG) else IrValue.Known(SizingRule.FILL())
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.END)),
            children = listOf(text("A"), text("B"))
        ).copy(constraints = SizingConstraints(horizontal = sizing))
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START)),
            children = listOf(text("A"), text("B"))
        ).copy(constraints = SizingConstraints(horizontal = sizing))

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * A weighted `Column` in a `Row` is only as tall as its content, so its vertical alignment moves
     * nothing. In a `Column` the weight sets the height, and the alignment is still compared.
     */
    @ParameterizedTest(name = "weighted Column in a {0} parent -> {1} mismatches")
    @CsvSource("HORIZONTAL, 0", "VERTICAL, 1", "STACK, 1")
    fun `ignores primary alignment of a weighted column only when the weight sets its width`(
        parentDirection: LayoutDirection,
        expectedMismatches: Int
    ) {
        val children = listOf(text("Label"), text("Value"))
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START)),
            children = children
        ).copy(constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG)))
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER)),
            children = children
        ).copy(constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))))
        val context = ValidationContext(parent = ParentScope(direction = IrValue.Known(parentDirection)))

        val mismatches = rule.evaluate(figma, compose, context)
            .count { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that counter alignment is skipped on a counter-HUG Row when all visible children
     * share the same fixed height, and flagged when child heights differ.
     */
    @ParameterizedTest(name = "second child height {0}dp in HUG Row -> {1} counter mismatches")
    @CsvSource("36, 0", "24, 1")
    fun `skips counter alignment mismatch when counter-HUG children have identical fixed sizes`(
        secondHeightDp: Float,
        expectedMismatches: Int
    ) {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)),
            children = listOf(text("A"), text("B"))
        ).copy(constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG)))
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.START)),
            children = listOf(
                LeafNode(LeafKind.GENERIC, constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(36f)))),
                LeafNode(LeafKind.GENERIC, constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(secondHeightDp))))
            )
        )

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == RuleIds.ALIGNMENT_COUNTER_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }

    /**
     * Verifies that a single-child HORIZONTAL SPACE_BETWEEN+CENTER container matches a STACK Box
     * with START+START without alignment mismatches.
     */
    @Test
    fun `treats single-child HORIZONTAL SPACE_BETWEEN and CENTER as equivalent to STACK START`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN),
                counter = IrValue.Known(CounterAlignment.CENTER)
            ),
            children = listOf(text("HEADING"))
        ).copy(constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.HUG)))
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(
                primary = IrValue.Known(PrimaryAlignment.START),
                counter = IrValue.Known(CounterAlignment.START)
            ),
            children = listOf(text("HEADING"))
        )

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * `Box { Text(text, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }` draws its text where a design frame
     * that centres a hugging text does. A text that hugs its width stays at the start of the box, and a text with
     * another alignment is drawn somewhere else, so both are still reported.
     */
    @ParameterizedTest(name = "design {0}, text {1} {2} -> {3}")
    @CsvSource(
        "VERTICAL, FILL, CENTER, ''",
        "HORIZONTAL, FILL, CENTER, ''",
        "VERTICAL, HUG, CENTER, ALIGNMENT_COUNTER_MISMATCH",
        "VERTICAL, FILL, END, ALIGNMENT_COUNTER_MISMATCH",
        "HORIZONTAL, FILL, END, ALIGNMENT_PRIMARY_MISMATCH"
    )
    fun `accepts a full-width text that aligns its own lines like the design container`(
        designDirection: LayoutDirection,
        textWidth: String,
        textAlign: TextAlign,
        expectedRule: String
    ) {
        val isRow = designDirection == LayoutDirection.HORIZONTAL
        val figma = figmaContainer(
            direction = IrValue.Known(designDirection),
            alignment = Alignment(
                primary = IrValue.Known(if (isRow) PrimaryAlignment.CENTER else PrimaryAlignment.START),
                counter = IrValue.Known(if (isRow) CounterAlignment.START else CounterAlignment.CENTER)
            ),
            children = listOf(text("Log in"))
        )
        val width = if (textWidth == "FILL") SizingRule.FILL() else SizingRule.HUG
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.START)),
            children = listOf(
                text("Log in").copy(
                    textAlign = IrValue.Known(textAlign),
                    constraints = SizingConstraints(horizontal = IrValue.Known(width))
                )
            )
        )

        val actualRules = rule.evaluate(figma, compose, defaultContext).map { it.ruleId }

        assertEquals(listOf(expectedRule).filter { it.isNotBlank() }, actualRules)
    }

    /**
     * A full-width text can only add a match. A design frame that places its text at the start still matches a box
     * that does the same, although the text centres its lines. The text alignment itself is compared elsewhere.
     */
    @Test
    fun `keeps a matching container alignment when a full-width text aligns its lines differently`() {
        val start = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.START))
        val centered = text("Log in").copy(
            textAlign = IrValue.Known(TextAlign.CENTER),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL()))
        )
        val figma = figmaContainer(IrValue.Known(LayoutDirection.VERTICAL), alignment = start, children = listOf(centered))
        val compose = composeContainer(IrValue.Known(LayoutDirection.STACK), alignment = start, children = listOf(centered))

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * A design row whose only child fills one axis gives the same drawing whatever its alignment on
     * that axis. A 281x44 row with a 281x44 child skips the check; a smaller child keeps it.
     */
    @ParameterizedTest(name = "{0} axis, child {1}dp -> {2}")
    @CsvSource(
        "counter, 44, ''",
        "counter, 20, ALIGNMENT_COUNTER_MISMATCH",
        "primary, 281, ''",
        "primary, 200, ALIGNMENT_PRIMARY_MISMATCH"
    )
    fun `skips an alignment on an axis the only child fills in the design`(axis: String, childSize: Float, expectedRule: String) {
        val child = text("Label").copy(id = "child")
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.CENTER)),
            children = listOf(child)
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = if (axis == "counter") {
                Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.START))
            } else {
                Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.CENTER))
            },
            children = listOf(text("Label"))
        )
        val childBounds = if (axis == "counter") DesignBounds(0f, 0f, 281f, childSize) else DesignBounds(0f, 0f, childSize, 44f)
        val context = ValidationContext(
            run = RunScope(
                matchHints = LayoutMatchHints(designBounds = mapOf("1:42" to DesignBounds(0f, 0f, 281f, 44f), "child" to childBounds))
            )
        )

        val actualRules = rule.evaluate(figma, compose, context).map { it.ruleId }

        assertEquals(listOf(expectedRule).filter { it.isNotBlank() }, actualRules)
    }

    /**
     * Every child of a design row fills its height, so the vertical alignment cannot move them. Two
     * 40dp buttons in a 40dp row skip the check; a 20dp child leaves free space and keeps it.
     */
    @ParameterizedTest(name = "second child {0}dp tall -> {1}")
    @CsvSource("40, ''", "20, ALIGNMENT_COUNTER_MISMATCH")
    fun `skips counter alignment when every design child fills the counter axis`(secondHeight: Float, expectedRule: String) {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.START)),
            children = listOf(text("New").copy(id = "first"), text("Edit").copy(id = "second"))
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.CENTER)),
            children = listOf(text("New"), text("Edit"))
        )
        val context = ValidationContext(
            run = RunScope(
                matchHints = LayoutMatchHints(
                    designBounds = mapOf(
                        "1:42" to DesignBounds(0f, 0f, 290f, 40f),
                        "first" to DesignBounds(0f, 0f, 139f, 40f),
                        "second" to DesignBounds(147f, 0f, 290f, secondHeight)
                    )
                )
            )
        )

        val actualRules = rule.evaluate(figma, compose, context).map { it.ruleId }

        assertEquals(listOf(expectedRule).filter { it.isNotBlank() }, actualRules)
    }

    /**
     * Design children that are wider than the space and begin at its start cannot be moved by the alignment, e.g.
     * 336dp wide items in a 300dp drawer with 12dp padding. A child that begins elsewhere keeps the check.
     */
    @ParameterizedTest(name = "child from {0}dp to {1}dp -> {2}")
    @CsvSource("12, 348, ''", "-18, 318, ALIGNMENT_COUNTER_MISMATCH", "12, 200, ALIGNMENT_COUNTER_MISMATCH")
    fun `skips counter alignment when the design child is wider than the space`(left: Float, right: Float, expectedRule: String) {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.CENTER)),
            children = listOf(text("Family").copy(id = "item"))
        ).copy(padding = IrValue.Known(PaddingValues.all(12f)))
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(CounterAlignment.START)),
            children = listOf(text("Family"))
        ).copy(padding = IrValue.Known(PaddingValues.all(12f)))
        val bounds = mapOf("1:42" to DesignBounds(0f, 0f, 300f, 752f), "item" to DesignBounds(left, 12f, right, 68f))
        val context = ValidationContext(run = RunScope(matchHints = LayoutMatchHints(designBounds = bounds)))

        val actualRules = rule.evaluate(figma, compose, context).map { it.ruleId }

        assertEquals(listOf(expectedRule).filter { it.isNotBlank() }, actualRules)
    }

    /**
     * A design child that fills the primary axis, like a title with `layoutGrow: 1` in a top bar, takes
     * all free space, so `SPACE_BETWEEN` and `START` place the children the same. A hugging title keeps
     * the check.
     */
    @ParameterizedTest(name = "title fills={0} -> {1}")
    @CsvSource("true, ''", "false, ALIGNMENT_PRIMARY_MISMATCH")
    fun `skips primary alignment when a design child fills the primary axis`(fills: Boolean, expectedRule: String) {
        val title = text("Title").copy(
            constraints = SizingConstraints(
                horizontal = IrValue.Known(if (fills) SizingRule.FILL() else SizingRule.HUG)
            )
        )
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.START)),
            children = listOf(text("Back"), title, text("More"))
        ).copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)),
            children = listOf(text("Back"), text("Title"), text("More"))
        ).copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))

        val actualRules = rule.evaluate(figma, compose, defaultContext).map { it.ruleId }

        assertEquals(listOf(expectedRule).filter { it.isNotBlank() }, actualRules)
    }

    /**
     * Builds a 300dp wide design row with three 60dp children that start at [starts], and a Compose
     * row with [arrangement] whose arrangement argument is on line 7.
     */
    private fun sharedSpaceRows(arrangement: PrimaryAlignment, starts: List<Float>): Triple<ContainerNode, ContainerNode, ValidationContext> {
        val ids = starts.indices.map { "child$it" }
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = ids.map { text(it).copy(id = it) }
        )
        val compose = composeContainer(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            alignment = Alignment(primary = IrValue.Known(arrangement)),
            children = ids.map { text(it) }
        ).copy(spacingLocations = listOf(SourceLocation("Screen.kt", 7, 9)))
        val bounds = mapOf("1:42" to DesignBounds(0f, 0f, 300f, 40f)) +
            ids.zip(starts).associate { (id, start) -> id to DesignBounds(start, 0f, start + 60f, 40f) }
        return Triple(figma, compose, ValidationContext(run = RunScope(matchHints = LayoutMatchHints(designBounds = bounds))))
    }

    /**
     * `SpaceEvenly` needs the same gap at the edges and between the children, and `SpaceAround`
     * half a gap at the edges. The design gaps are measured from the child positions.
     */
    @ParameterizedTest(name = "{0} with children at {1} -> {2}")
    @CsvSource(
        delimiter = ';',
        value = [
            "SPACE_EVENLY; 30,120,210; ",
            "SPACE_EVENLY; 10,120,230; 'SPACE_EVENLY(30dp)'",
            "SPACE_AROUND; 20,120,220; ",
            "SPACE_AROUND; 10,120,230; 'SPACE_AROUND(edges 20dp, between 40dp)'"
        ]
    )
    fun `compares shared free space with the design gaps`(arrangement: PrimaryAlignment, starts: String, actual: String?) {
        val (figma, compose, context) = sharedSpaceRows(arrangement, starts.split(",").map { it.toFloat() })

        val diagnostics = rule.evaluate(figma, compose, context).filter { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(actual?.let(::listOf).orEmpty(), diagnostics.map { it.actual })
    }

    /** A mismatch lists the measured gaps and points at the arrangement argument. */
    @Test
    fun `reports the design gaps at the arrangement line`() {
        val (figma, compose, context) = sharedSpaceRows(PrimaryAlignment.SPACE_EVENLY, listOf(10f, 120f, 230f))

        val finding = rule.evaluate(figma, compose, context).single { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals("edges 10dp/10dp, between 50dp/50dp" to 7, finding.expected to finding.sourceLocation?.line)
    }

    /**
     * The padding of the design only says where its children lie, so it is part of the measured edge gaps. The padding
     * in the code is not shared out by the arrangement. A design padding larger than the measured gap comes from an outer
     * frame that was folded into the container.
     */
    @ParameterizedTest(name = "design padding {0}, code padding {1} -> {2}")
    @CsvSource("30, 0, ", "0, 0, ", "0, 6, SPACE_EVENLY(27dp)", "40, 0, SPACE_EVENLY(35dp)", "40, 10, ")
    fun `measures shared free space inside the padding of the code`(designPadding: Float, codePadding: Float, actual: String?) {
        val (figma, compose, context) = sharedSpaceRows(PrimaryAlignment.SPACE_EVENLY, listOf(30f, 120f, 210f))
        val padded = { node: ContainerNode, dp: Float -> node.copy(padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = dp))) }

        val findings = rule.evaluate(padded(figma, designPadding), padded(compose, codePadding), context)
            .filter { it.ruleId == RuleIds.ALIGNMENT_PRIMARY_MISMATCH }

        assertEquals(listOfNotNull(actual), findings.map { it.actual })
    }

    /** Without design positions, the shared free space is recorded as not compared. */
    @Test
    fun `notes shared free space as not compared without design positions`() {
        val (figma, compose, _) = sharedSpaceRows(PrimaryAlignment.SPACE_AROUND, listOf(20f, 120f, 220f))
        val context = ValidationContext()

        rule.evaluate(figma, compose, context)

        assertEquals(listOf("primary alignment"), context.run.notCompared.values().map { it.property })
    }

    /**
     * Verifies that `GRID_SPAN_COUNT_MISMATCH` is reported at `spanLocation` when fixed grid
     * columns differ, skipped when Compose uses an unknown/adaptive span, and cross-axis spacing
     * mismatches are reported as `SPACING_MISMATCH`.
     */
    @Test
    fun `validates lazy grid span count and cross-axis spacing`() {
        val figma = figmaContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("A"), text("B"), text("C"))
        ).copy(
            grid = alanna.core.ir.GridLayout(
                spanCount = IrValue.Known(3),
                crossAxisSpacing = IrValue.Known(Spacing.Uniform(8f))
            )
        )
        val composeMismatch = composeContainer(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(RepeatNode(nodes = listOf(text(""))))
        ).copy(
            role = ContainerRole.LAZY_GRID,
            grid = alanna.core.ir.GridLayout(
                spanCount = IrValue.Known(2),
                crossAxisSpacing = IrValue.Known(Spacing.Uniform(16f)),
                spanLocation = SourceLocation("Grid.kt", 12, 9)
            )
        )

        val diagnostics = rule.evaluate(figma, composeMismatch, defaultContext)
        val spanFinding = diagnostics.single { it.ruleId == RuleIds.GRID_SPAN_COUNT_MISMATCH }
        assertEquals("3", spanFinding.expected)
        assertEquals("2", spanFinding.actual)
        assertEquals(12, spanFinding.sourceLocation?.line)
        assertTrue(diagnostics.any { it.ruleId == RuleIds.SPACING_MISMATCH && it.expected == "8dp" && it.actual == "16dp" })

        val adaptiveCompose = composeMismatch.copy(
            grid = alanna.core.ir.GridLayout(
                spanCount = IrValue.Unknown("Adaptive"),
                crossAxisSpacing = IrValue.Known(Spacing.Uniform(8f))
            )
        )
        assertTrue(rule.evaluate(figma, adaptiveCompose, defaultContext).none { it.ruleId == RuleIds.GRID_SPAN_COUNT_MISMATCH })
    }

    /**
     * A bottom sheet centres its handle itself, and the content fills the width, so `CENTER` in the design and the
     * default `START` in the code look the same. Without the handle, or when the content has room to move, the
     * difference is seen.
     */
    @ParameterizedTest(name = "handle={0}, content fills={1} -> reported={2}")
    @CsvSource("true, true, false", "false, true, true", "true, false, true")
    fun `centred alignment does not count when only the drag handle has room`(
        hasHandle: Boolean,
        contentFills: Boolean,
        isReported: Boolean
    ) {
        val width = if (contentFills) IrValue.Known(SizingRule.FILL()) else IrValue.Known(SizingRule.HUG)
        val content = figmaContainer(children = listOf(text("Edit"))).copy(constraints = SizingConstraints(horizontal = width))
        val handle = LeafNode(LeafKind.CONTROL, isDragHandle = hasHandle)
        val figma = figmaContainer(alignment = Alignment(counter = IrValue.Known(CounterAlignment.CENTER)), children = listOf(handle, content))
        val compose = composeContainer(
            alignment = Alignment(counter = IrValue.Known(CounterAlignment.START)),
            children = listOf(handle, composeContainer(children = listOf(text("Edit"))))
        )

        val rules = rule.evaluate(figma, compose, defaultContext).map { it.ruleId }

        assertEquals(isReported, RuleIds.ALIGNMENT_COUNTER_MISMATCH in rules)
    }
}
