package alanna.diff.rules

import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SourceLocation
import alanna.core.ir.SpacerContribution
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.DiagnosticSeverity
import alanna.diff.engine.ProjectedSectionSpacing
import alanna.diff.engine.PairScope
import alanna.diff.engine.RunScope
import alanna.diff.engine.ValidationContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [SpacingToleranceRule] (Rule 2), verifying spacing comparison across `Uniform`,
 * `Variable`, `Token`, and `WithSpacers`, four-edge [PaddingValues] comparison, scrollable
 * `scrollContentInsets` reconciliation, configurable dp tolerance, `Unknown` skipping, and
 * precise `spacingLocations` / `paddingLocations` source traceability (FR-08, NFR-03, NFR-07).
 */
class SpacingToleranceRuleTest {

    private val rule = SpacingToleranceRule()
    private val defaultContext = ValidationContext()

    private fun twoItems(): List<TextNode> = listOf(
        TextNode(text = "First", fontSizeSp = IrValue.Known(14f)),
        TextNode(text = "Second", fontSizeSp = IrValue.Known(14f))
    )

    /**
     * Builds a vertical Figma container with two text children unless other values are given.
     */
    private fun figmaContainer(
        spacing: IrValue<Spacing> = IrValue.Known(Spacing.Uniform(0f)),
        padding: IrValue<PaddingValues> = IrValue.Known(PaddingValues()),
        scrollContentInsets: IrValue<PaddingValues> = IrValue.Absent,
        children: List<LayoutNode> = twoItems(),
        id: String = "2:10",
        name: String = "FigmaContainer"
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        spacing = spacing,
        padding = padding,
        scrollContentInsets = scrollContentInsets,
        children = children,
        id = id,
        name = name
    )

    /**
     * Builds a vertical Compose `Column` with two text children unless other values are given.
     */
    private fun composeContainer(
        spacing: IrValue<Spacing> = IrValue.Known(Spacing.Uniform(0f)),
        padding: IrValue<PaddingValues> = IrValue.Known(PaddingValues()),
        scrollContentInsets: IrValue<PaddingValues> = IrValue.Absent,
        spacingLocations: List<SourceLocation> = emptyList(),
        paddingLocations: Map<PaddingEdge, List<SourceLocation>> = emptyMap(),
        children: List<LayoutNode> = twoItems(),
        isScrollable: Boolean = false,
        line: Int = 20
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        spacing = spacing,
        padding = padding,
        scrollContentInsets = scrollContentInsets,
        spacingLocations = spacingLocations,
        paddingLocations = paddingLocations,
        children = children,
        isScrollable = isScrollable,
        name = "Column", role = ContainerRole.LAYOUT,
        sourceLocation = SourceLocation("Screen.kt", line, 5)
    )

    /** A projected section compares the complete sibling gap, including the list's own spacing. */
    @ParameterizedTest
    @ValueSource(floats = [20f, 28f])
    fun `checks the projected gap before a section`(composeTop: Float) {
        val figma = figmaContainer(id = "5:1", padding = IrValue.Known(PaddingValues(topDp = 16f)))
        val compose = composeContainer(padding = IrValue.Known(PaddingValues(topDp = composeTop)))
        val context = ValidationContext(pair = PairScope(sectionSpacing = ProjectedSectionSpacing(mapOf("5:1" to 24f), 4f)))

        val diagnostics = rule.evaluate(figma, compose, context)

        assertEquals(if (composeTop == 20f) emptyList() else listOf("SPACING_MISMATCH"), diagnostics.map { it.ruleId })
    }
    /**
     * Verifies that non-container node pairs produce no spacing or padding diagnostics.
     */
    @Test
    fun `ignores non-container node pairs`() {
        val figma = LeafNode(kind = LeafKind.ICON, id = "1:2", name = "Icon")
        val compose = LeafNode(kind = LeafKind.ICON, sourceLocation = SourceLocation("Screen.kt", 10, 5))

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that uniform container spacing respects configurable `ValidationContext.toleranceDp`
     * across exact matches, inclusive boundaries, and exceeding discrepancies (FR-08).
     */
    @ParameterizedTest(name = "uniform spacing expected={0}dp actual={1}dp tol={2}dp -> expectError={3}")
    @CsvSource(
        "16.0, 16.0, 1.0, false",
        "16.0, 17.0, 1.0, false",
        "16.0, 15.0, 1.0, false",
        "16.0, 18.0, 1.0, true",
        "16.0, 16.5, 0.0, true",
        "16.0, 18.0, 2.0, false"
    )
    fun `validates uniform spacing using configured dp tolerance`(
        expectedDp: Float,
        actualDp: Float,
        toleranceDp: Float,
        expectError: Boolean
    ) {
        val figma = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(expectedDp)))
        val compose = composeContainer(spacing = IrValue.Known(Spacing.Uniform(actualDp)))

        val diagnostics = rule.evaluate(figma, compose, ValidationContext(run = RunScope(toleranceDp = toleranceDp)))

        if (expectError) {
            assertEquals(1, diagnostics.size)
            val finding = diagnostics.single()
            assertEquals(SpacingToleranceRule.SPACING_MISMATCH, finding.ruleId)
            assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that non-scrollable containers with zero or one child skip uniform spacing checks,
     * avoiding false positives on single-child Figma AutoLayout buttons/frames with default itemSpacing (NFR-07).
     */
    @Test
    fun `skips uniform spacing on non-scrollable containers with zero or one child`() {
        val singleChild = listOf(TextNode(text = "OK", fontSizeSp = IrValue.Known(14f)))
        val figmaButton = figmaContainer(
            spacing = IrValue.Known(Spacing.Uniform(10f)),
            children = singleChild
        )
        val composeButton = composeContainer(
            spacing = IrValue.Known(Spacing.Uniform(0f)),
            children = singleChild
        )

        val diagnostics = rule.evaluate(figmaButton, composeButton, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that scrollable containers (such as LazyColumn) still validate uniform spacing
     * even when Compose contains only a single RepeatNode template child.
     */
    @Test
    fun `validates uniform spacing on scrollable container even with single RepeatNode template`() {
        val figmaList = figmaContainer(
            spacing = IrValue.Known(Spacing.Uniform(16f)),
            children = listOf(TextNode(text = "Item 1", fontSizeSp = IrValue.Known(14f)))
        )
        val composeList = composeContainer(
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(RepeatNode(nodes = listOf(TextNode(text = "Item", fontSizeSp = IrValue.Known(14f))))),
            isScrollable = true
        )

        val diagnostics = rule.evaluate(figmaList, composeList, defaultContext)

        assertEquals(1, diagnostics.size)
        assertEquals(SpacingToleranceRule.SPACING_MISMATCH, diagnostics.single().ruleId)
        assertEquals("16dp", diagnostics.single().expected)
        assertEquals("8dp", diagnostics.single().actual)
    }

    /**
     * Verifies that spacing checks are skipped silently when either side is Unknown or Absent
     * (e.g. Figma SPACE_BETWEEN or non-AutoLayout frames, NFR-07).
     */
    @Test
    fun `skips spacing validation when either side is Unknown or Absent`() {
        val figmaAbsent = figmaContainer(spacing = IrValue.Absent)
        val composeKnown = composeContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        assertTrue(rule.evaluate(figmaAbsent, composeKnown, defaultContext).isEmpty())

        val figmaKnown = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        val composeUnknown = composeContainer(spacing = IrValue.Unknown("Dynamic spacing"))
        assertTrue(rule.evaluate(figmaKnown, composeUnknown, defaultContext).isEmpty())
    }

    /**
     * Verifies that Spacing.Token evaluates resolved dp values and skips unresolved Unknown tokens.
     */
    @Test
    fun `resolves Spacing Token and skips unresolved Unknown spacing tokens`() {
        val spacingLoc = SourceLocation("Screen.kt", 18, 28)
        val figma = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        val resolvedCompose = composeContainer(
            spacing = IrValue.Known(
                Spacing.Token(DimensionValue.TokenRef("AppSpacing.sm", resolvedDp = IrValue.Known(8f)))
            ),
            spacingLocations = listOf(spacingLoc)
        )
        val unresolvedCompose = composeContainer(
            spacing = IrValue.Known(
                Spacing.Token(DimensionValue.TokenRef("AppSpacing.dynamic", resolvedDp = IrValue.Unknown("Dynamic")))
            )
        )

        val mismatch = rule.evaluate(figma, resolvedCompose, defaultContext)
        assertEquals(1, mismatch.size)
        val finding = mismatch.single()
        assertEquals(SpacingToleranceRule.SPACING_MISMATCH, finding.ruleId)
        assertEquals("16dp", finding.expected)
        assertEquals("8dp", finding.actual)
        assertEquals(spacingLoc, finding.sourceLocation)

        assertTrue(rule.evaluate(figma, unresolvedCompose, defaultContext).isEmpty())
    }

    /**
     * Verifies that Spacing.Variable compares each declared gap individually and reports only
     * the gaps outside dp tolerance.
     */
    @Test
    fun `validates Spacing Variable per gap`() {
        val figma = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        val compose = composeContainer(
            spacing = IrValue.Known(Spacing.Variable(listOf(16f, 24f, 15.5f)))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SpacingToleranceRule.SPACING_MISMATCH, finding.ruleId)
        assertEquals("16dp", finding.expected)
        assertEquals("24dp", finding.actual)
        assertTrue(finding.message.contains("gap 1"))
    }

    /**
     * Verifies that Spacing.WithSpacers sums base arrangement spacing and Spacer contributions via
     * gapDp(index) and attaches the matching SpacerContribution sourceLocation (NFR-03).
     */
    @Test
    fun `validates Spacing WithSpacers per gap using SpacerContribution sourceLocation`() {
        val spacer1Loc = SourceLocation("Screen.kt", 25, 9)
        val spacer2Loc = SourceLocation("Screen.kt", 27, 9)
        val figma = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        val compose = composeContainer(
            spacing = IrValue.Known(
                Spacing.WithSpacers(
                    base = IrValue.Known(Spacing.Uniform(4f)),
                    gaps = listOf(
                        listOf(SpacerContribution(8f, spacer1Loc)),  // 4 + 8 + 4 = 16dp (matches)
                        listOf(SpacerContribution(16f, spacer2Loc))  // 4 + 16 + 4 = 24dp (mismatch)
                    )
                )
            ),
            spacingLocations = listOf(spacer1Loc, spacer2Loc)
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SpacingToleranceRule.SPACING_MISMATCH, finding.ruleId)
        assertEquals("16dp", finding.expected)
        assertEquals("24dp", finding.actual)
        assertEquals(spacer2Loc, finding.sourceLocation)
    }

    /**
     * Verifies that WithSpacers falls back to container spacingLocations when a SpacerContribution
     * has a null sourceLocation.
     */
    @Test
    fun `falls back to spacingLocations when SpacerContribution lacks sourceLocation`() {
        val spacingLoc = SourceLocation("Screen.kt", 31, 9)
        val figma = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        val compose = composeContainer(
            spacing = IrValue.Known(
                Spacing.WithSpacers(
                    base = IrValue.Known(Spacing.Uniform(0f)),
                    gaps = listOf(listOf(SpacerContribution(24f, sourceLocation = null)))
                )
            ),
            spacingLocations = listOf(spacingLoc)
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        assertEquals(spacingLoc, diagnostics.single().sourceLocation)
    }

    /**
     * Verifies that WithSpacers gaps backed by an Unknown base spacing skip safely without errors.
     */
    @Test
    fun `skips WithSpacers gap when base spacing is Unknown`() {
        val figma = figmaContainer(spacing = IrValue.Known(Spacing.Uniform(16f)))
        val compose = composeContainer(
            spacing = IrValue.Known(
                Spacing.WithSpacers(
                    base = IrValue.Unknown("Unreadable base arrangement"),
                    gaps = listOf(listOf(SpacerContribution(8f)))
                )
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertTrue(diagnostics.isEmpty())
    }

    /**
     * Verifies that deviations on each individual PaddingEdge emit the matching edge-specific
     * ruleId with the exact edge SourceLocation from paddingLocations (NFR-03).
     */
    @ParameterizedTest(name = "reports padding mismatch on edge {0}")
    @EnumSource(PaddingEdge::class)
    fun `emits edge-specific PADDING mismatch with paddingLocations sourceLocation`(edge: PaddingEdge) {
        val edgeLoc = SourceLocation("Screen.kt", 14 + edge.ordinal, 13)
        val figmaPadding = PaddingValues().withContribution(edge, IrValue.Known(DimensionValue.Literal(24f)))
        val composePadding = PaddingValues().withContribution(edge, IrValue.Known(DimensionValue.Literal(12f)))

        val figma = figmaContainer(padding = IrValue.Known(figmaPadding), id = "5:1", name = "PaddedBox")
        val compose = composeContainer(
            padding = IrValue.Known(composePadding),
            paddingLocations = mapOf(edge to listOf(edgeLoc))
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        val expectedRuleId = when (edge) {
            PaddingEdge.TOP -> SpacingToleranceRule.PADDING_TOP_MISMATCH
            PaddingEdge.START -> SpacingToleranceRule.PADDING_START_MISMATCH
            PaddingEdge.BOTTOM -> SpacingToleranceRule.PADDING_BOTTOM_MISMATCH
            PaddingEdge.END -> SpacingToleranceRule.PADDING_END_MISMATCH
        }
        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(expectedRuleId, finding.ruleId)
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertEquals("24dp", finding.expected)
        assertEquals("12dp", finding.actual)
        assertEquals(edgeLoc, finding.sourceLocation)
        assertEquals("5:1", finding.figmaNodeId)
        assertEquals("PaddedBox", finding.figmaNodeName)
    }

    /**
     * Verifies that padding edge comparison respects `ValidationContext.toleranceDp` (FR-08).
     */
    @ParameterizedTest(name = "padding expected={0}dp actual={1}dp tol={2}dp -> expectError={3}")
    @CsvSource(
        "16.0, 16.0, 1.0, false",
        "16.0, 17.0, 1.0, false",
        "16.0, 15.0, 1.0, false",
        "16.0, 17.5, 1.0, true",
        "16.0, 16.5, 0.0, true"
    )
    fun `validates padding edge delta using configured dp tolerance`(
        expectedDp: Float,
        actualDp: Float,
        toleranceDp: Float,
        expectError: Boolean
    ) {
        val figma = figmaContainer(padding = IrValue.Known(PaddingValues(topDp = expectedDp)))
        val compose = composeContainer(padding = IrValue.Known(PaddingValues(topDp = actualDp)))

        val diagnostics = rule.evaluate(figma, compose, ValidationContext(run = RunScope(toleranceDp = toleranceDp)))

        if (expectError) {
            assertEquals(1, diagnostics.size)
            assertEquals(SpacingToleranceRule.PADDING_TOP_MISMATCH, diagnostics.single().ruleId)
        } else {
            assertTrue(diagnostics.isEmpty())
        }
    }

    /**
     * Verifies that an Unknown token contribution on one edge skips only that edge while other
     * known edges continue to be validated accurately.
     */
    @Test
    fun `validates known padding edges while skipping edge with unresolved Unknown token`() {
        val figma = figmaContainer(padding = IrValue.Known(PaddingValues(topDp = 16f, bottomDp = 16f)))
        val compose = composeContainer(
            padding = IrValue.Known(
                PaddingValues(
                    topDp = 0f,
                    bottomDp = 8f,
                    contributions = mapOf(
                        PaddingEdge.TOP to listOf(
                            IrValue.Known(DimensionValue.TokenRef("Dimens.dynamic", resolvedDp = IrValue.Unknown("Dynamic")))
                        )
                    )
                )
            )
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        assertEquals(SpacingToleranceRule.PADDING_BOTTOM_MISMATCH, diagnostics.single().ruleId)
        assertEquals("16dp", diagnostics.single().expected)
        assertEquals("8dp", diagnostics.single().actual)
    }

    /**
     * Verifies that padding comparison is skipped when either container padding is Unknown or Absent.
     */
    @Test
    fun `skips padding comparison when either side is Unknown or Absent`() {
        val figmaAbsent = figmaContainer(padding = IrValue.Absent)
        val composeKnown = composeContainer(padding = IrValue.Known(PaddingValues.all(16f)))
        assertTrue(rule.evaluate(figmaAbsent, composeKnown, defaultContext).isEmpty())

        val figmaKnown = figmaContainer(padding = IrValue.Known(PaddingValues.all(16f)))
        val composeUnknown = composeContainer(padding = IrValue.Unknown("Unreadable padding"))
        assertTrue(rule.evaluate(figmaKnown, composeUnknown, defaultContext).isEmpty())
    }

    /**
     * Verifies that scrollable Compose containers combine `padding + scrollContentInsets` when
     * Figma places list insets inside `figma.padding` (`scrollContentInsets = Absent`).
     */
    @Test
    fun `combines Compose padding and scrollContentInsets against Figma padding on scrollable containers`() {
        val figma = figmaContainer(padding = IrValue.Known(PaddingValues.all(16f)))
        val matchingLazyList = composeContainer(
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 8f, verticalDp = 0f)),
            scrollContentInsets = IrValue.Known(PaddingValues.symmetric(horizontalDp = 8f, verticalDp = 16f)),
            isScrollable = true
        )
        val mismatchedLazyList = composeContainer(
            padding = IrValue.Known(PaddingValues()),
            scrollContentInsets = IrValue.Known(PaddingValues(topDp = 8f, startDp = 16f, bottomDp = 16f, endDp = 16f)),
            isScrollable = true
        )

        assertTrue(rule.evaluate(figma, matchingLazyList, defaultContext).isEmpty())

        val diagnostics = rule.evaluate(figma, mismatchedLazyList, defaultContext)
        assertEquals(1, diagnostics.size)
        assertEquals(SpacingToleranceRule.PADDING_TOP_MISMATCH, diagnostics.single().ruleId)
        assertEquals("16dp", diagnostics.single().expected)
        assertEquals("8dp", diagnostics.single().actual)
    }

    /** Keeps an outer viewport's padding separate from the insets of its grouped content. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `compares only outer padding on a viewport with a separate design content frame`(autoLayout: Boolean) {
        val direction = if (autoLayout) IrValue.Known(LayoutDirection.VERTICAL) else IrValue.Unknown("No Auto Layout")
        val content = ContainerNode(direction = direction, id = "content")
        val figma = figmaContainer(children = listOf(content), id = "viewport")
        val compose = composeContainer(
            scrollContentInsets = IrValue.Known(PaddingValues.symmetric(horizontalDp = 16f)),
            isScrollable = true
        )
        val context = ValidationContext(run = RunScope(matchHints = LayoutMatchHints(designSections = mapOf(
            "viewport" to DesignSectionHints(null, false, widthDp = 390f),
            "content" to DesignSectionHints(null, true, widthDp = 390f)
        ))))

        assertEquals(emptyList(), rule.evaluate(figma, compose, context))
    }

    /**
     * Verifies that scrollable Compose containers with Unknown `scrollContentInsets` skip
     * combined padding checks cleanly without false positives (NFR-07).
     */
    @Test
    fun `skips scrollable padding comparison when Compose scrollContentInsets is Unknown`() {
        val figma = figmaContainer(padding = IrValue.Known(PaddingValues.all(16f)))
        val compose = composeContainer(
            padding = IrValue.Known(PaddingValues()),
            scrollContentInsets = IrValue.Unknown("Unreadable contentPadding"),
            isScrollable = true
        )

        assertTrue(rule.evaluate(figma, compose, defaultContext).isEmpty())
    }

    /**
     * Verifies that when both Figma and Compose provide Known `scrollContentInsets`, both outer
     * padding and scroll content insets are evaluated independently.
     */
    @Test
    fun `validates padding and scrollContentInsets separately when both sides provide Known scrollContentInsets`() {
        val figma = figmaContainer(
            padding = IrValue.Known(PaddingValues(startDp = 16f)),
            scrollContentInsets = IrValue.Known(PaddingValues(bottomDp = 24f))
        )
        val compose = composeContainer(
            padding = IrValue.Known(PaddingValues(startDp = 8f)),
            scrollContentInsets = IrValue.Known(PaddingValues(bottomDp = 12f)),
            isScrollable = true,
            line = 42
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(2, diagnostics.size)
        assertEquals(SpacingToleranceRule.PADDING_START_MISMATCH, diagnostics[0].ruleId)
        assertEquals("16dp", diagnostics[0].expected)
        assertEquals("8dp", diagnostics[0].actual)

        assertEquals(SpacingToleranceRule.SCROLL_INSET_BOTTOM_MISMATCH, diagnostics[1].ruleId)
        assertEquals("24dp", diagnostics[1].expected)
        assertEquals("12dp", diagnostics[1].actual)
        assertEquals(SourceLocation("Screen.kt", 42, 5), diagnostics[1].sourceLocation)
    }

    /**
     * Verifies which line a padding finding on a scrollable container points at: the padding modifier on the
     * edge, else the `contentPadding` that is drawn as padding, else the container.
     */
    @ParameterizedTest(name = "modifier={0} contentPadding={1} -> line {2}")
    @CsvSource("true, true, 31", "false, true, 33", "false, false, 30")
    fun `points padding finding at contentPadding when no modifier pads the edge`(
        hasModifier: Boolean,
        hasContentPadding: Boolean,
        expectedLine: Int
    ) {
        val figma = figmaContainer(padding = IrValue.Known(PaddingValues(startDp = 24f)))
        val compose = composeContainer(
            padding = IrValue.Known(PaddingValues(startDp = if (hasModifier) 4f else 0f)),
            paddingLocations = if (hasModifier) mapOf(PaddingEdge.START to listOf(SourceLocation("Screen.kt", 31, 9))) else emptyMap(),
            scrollContentInsets = if (hasContentPadding) IrValue.Known(PaddingValues(startDp = 8f)) else IrValue.Absent,
            isScrollable = true,
            line = 30
        ).copy(scrollInsetsLocation = if (hasContentPadding) SourceLocation("Screen.kt", 33, 9) else null)

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(expectedLine, diagnostics.single().sourceLocation?.line)
    }

    /**
     * Verifies that a scroll inset finding points at the `contentPadding` argument.
     */
    @Test
    fun `points scroll inset finding at contentPadding`() {
        val figma = figmaContainer(scrollContentInsets = IrValue.Known(PaddingValues(bottomDp = 24f)))
        val location = SourceLocation("Screen.kt", 33, 9)
        val compose = composeContainer(scrollContentInsets = IrValue.Known(PaddingValues(bottomDp = 12f)), isScrollable = true)
            .copy(scrollInsetsLocation = location)

        assertEquals(location, rule.evaluate(figma, compose, defaultContext).single().sourceLocation)
    }

    /**
     * Verifies end-to-end execution of SpacingToleranceRule inside CompositeRuleEngine and
     * ConformanceDiffEngine across nested containers.
     */
    @Test
    fun `evaluates nested containers when registered in CompositeRuleEngine and ConformanceDiffEngine`() {
        val childPaddingLoc = SourceLocation("ProfileScreen.kt", 28, 22)
        val figmaRoot = figmaContainer(
            id = "1:1",
            name = "Screen",
            children = listOf(
                figmaContainer(
                    spacing = IrValue.Known(Spacing.Uniform(12f)),
                    padding = IrValue.Known(PaddingValues(startDp = 16f)),
                    id = "1:2",
                    name = "HeaderRow"
                )
            )
        )
        val composeRoot = composeContainer(
            line = 10,
            children = listOf(
                composeContainer(
                    spacing = IrValue.Known(Spacing.Uniform(12f)),
                    padding = IrValue.Known(PaddingValues(startDp = 8f)),
                    paddingLocations = mapOf(PaddingEdge.START to listOf(childPaddingLoc)),
                    line = 27
                )
            )
        )

        val engine = ConformanceDiffEngine(CompositeRuleEngine(SpacingToleranceRule()))
        val diagnostics = engine.diff(figmaRoot, composeRoot)

        assertEquals(1, diagnostics.size)
        val finding = diagnostics.single()
        assertEquals(SpacingToleranceRule.PADDING_START_MISMATCH, finding.ruleId)
        assertEquals("1:2", finding.figmaNodeId)
        assertEquals("HeaderRow", finding.figmaNodeName)
        assertEquals(childPaddingLoc, finding.sourceLocation)
    }

    /**
     * Verifies that residual dynamic/flex Spacer leaves suppress false R2 mismatches only on
     * the affected edge or inter-child spacing while still validating unaffected edges.
     */
    @Test
    fun `skips spacing and affected edge padding when residual dynamic Spacer is present`() {
        val spacer = LeafNode(kind = LeafKind.SPACER, name = "Spacer")
        val figma = figmaContainer(
            spacing = IrValue.Known(Spacing.Uniform(20f)),
            padding = IrValue.Known(PaddingValues(topDp = 24f, bottomDp = 16f)),
            children = twoItems()
        )
        val compose = composeContainer(
            spacing = IrValue.Known(Spacing.Uniform(0f)),
            padding = IrValue.Known(PaddingValues(topDp = 0f, bottomDp = 8f)),
            children = listOf(spacer, twoItems()[0], spacer, twoItems()[1])
        )

        val diagnostics = rule.evaluate(figma, compose, defaultContext)

        assertEquals(1, diagnostics.size)
        assertEquals(SpacingToleranceRule.PADDING_BOTTOM_MISMATCH, diagnostics.single().ruleId)
    }

    /**
     * Verifies that large uniform Figma spacing (>= 24dp) simulating `SPACE_BETWEEN` is accepted
     * when Compose uses `SPACE_BETWEEN` or a weighted push child, while smaller gaps or non-flex
     * Compose rows still emit `SPACING_MISMATCH`.
     */
    @ParameterizedTest(name = "figmaGap={0}dp, composePrimary={1}, weighted={2} -> {3} spacing mismatches")
    @CsvSource(
        "61, SPACE_BETWEEN, false, 0",
        "48, START, true, 0",
        "24, SPACE_BETWEEN, false, 0",
        "23, SPACE_BETWEEN, false, 1",
        "16, SPACE_BETWEEN, false, 1",
        "61, START, false, 1"
    )
    fun `allows large Figma itemSpacing simulating SPACE_BETWEEN when Compose distributes children`(
        figmaGapDp: Float,
        composePrimary: PrimaryAlignment,
        weighted: Boolean,
        expectedMismatches: Int
    ) {
        val figma = figmaContainer(
            spacing = IrValue.Known(Spacing.Uniform(figmaGapDp)),
            children = twoItems()
        )
        val firstChild = if (weighted) {
            TextNode(
                text = "Left",
                fontSizeSp = IrValue.Known(14f),
                constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))))
            )
        } else {
            twoItems()[0]
        }
        val compose = composeContainer(
            spacing = IrValue.Known(Spacing.Uniform(0f)),
            children = listOf(firstChild, twoItems()[1])
        ).copy(alignment = Alignment(primary = IrValue.Known(composePrimary)))

        val mismatches = rule.evaluate(figma, compose, defaultContext)
            .count { it.ruleId == SpacingToleranceRule.SPACING_MISMATCH }

        assertEquals(expectedMismatches, mismatches)
    }
}
