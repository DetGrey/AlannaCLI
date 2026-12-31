package alanna.diff.engine.folding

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
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.diff.testutils.text
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * Unit tests for diff-time folding of navigation shells, bar slots, edge dividers, text boxes and edge insets. The separate fold rules are tested in [FoldRulesTest].
 */
class WrapperFoldingTest {

    private val shellPaint = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#F9F9F9")))

    /** Builds a design shell named after [region] whose only child is a horizontal row. */
    private fun shell(region: NavigationRegion, row: ContainerNode) = ContainerNode(
        id = "shell",
        name = if (region == NavigationRegion.TOP) "TopNavigation" else "TabBar",
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        style = StyleProperties(background = shellPaint),
        children = listOf(row)
    )

    private val designRow = ContainerNode(
        id = "row",
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        children = listOf(TextNode("Home", IrValue.Known(10f)))
    )

    private val composeRow = ContainerNode(
        name = "Row", role = ContainerRole.LAYOUT,
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        children = listOf(TextNode("Home", IrValue.Known(10f)))
    )

    /** Builds hints that mark [composeRow] as [region]. */
    private fun hintsFor(region: NavigationRegion?): LayoutMatchHints {
        val builder = ComposeMatchHintsBuilder()
        if (region != null) builder.markNavigationRegion(composeRow, region)
        return LayoutMatchHints(compose = builder.build())
    }

    /**
     * A top or bottom shell pairs its row with a Compose row of the same region and keeps the shell's paint.
     */
    @ParameterizedTest
    @EnumSource(NavigationRegion::class)
    fun `projects the navigation row for top and bottom bars`(region: NavigationRegion) {
        val projected = unwrapOrFoldFigmaWrapper(shell(region, designRow), composeRow, hintsFor(region))

        assertEquals("row", projected.id)
        assertEquals(shellPaint, projected.style.background)
    }

    /**
     * A shell whose region differs from the Compose row's region is not projected onto its row.
     * Only the generic single-child fold can still apply, which keeps the shell's identity.
     */
    @Test
    fun `does not project the row when the Compose row is another navigation region`() {
        val design = shell(NavigationRegion.BOTTOM, designRow)

        val result = unwrapOrFoldFigmaWrapper(design, composeRow, hintsFor(NavigationRegion.TOP))

        assertEquals("shell", result.id)
    }

    /**
     * The row's own paint wins over the shell's paint, so a changed row colour is still compared.
     */
    @Test
    fun `keeps the row's own background when it has one`() {
        val rowPaint = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF0000")))
        val paintedRow = designRow.copy(style = StyleProperties(background = rowPaint))

        val projected = unwrapOrFoldFigmaWrapper(
            shell(NavigationRegion.TOP, paintedRow), composeRow, hintsFor(NavigationRegion.TOP)
        )

        assertEquals(rowPaint, projected.style.background)
    }

    /**
     * The shell's own inset moves onto the projected row and adds to the row's padding,
     * like `Row(Modifier.padding(top = 8.dp, start = 24.dp))` in Compose.
     */
    @ParameterizedTest
    @CsvSource("8, 0, 8, 0", "8, 24, 8, 24", "0, 24, 0, 24")
    fun `moves the shell padding onto the projected row`(shellTop: Float, rowStart: Float, expectedTop: Float, expectedStart: Float) {
        val row = designRow.copy(padding = IrValue.Known(PaddingValues(startDp = rowStart)))
        val design = shell(NavigationRegion.BOTTOM, row).copy(padding = IrValue.Known(PaddingValues(topDp = shellTop)))

        val projected = assertIs<ContainerNode>(
            unwrapOrFoldFigmaWrapper(design, composeRow, hintsFor(NavigationRegion.BOTTOM))
        )

        assertEquals(PaddingValues(topDp = expectedTop, startDp = expectedStart), projected.padding.knownValue())
    }

    private val weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))

    private val action = ContainerNode(
        name = "Row", role = ContainerRole.LAYOUT,
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        padding = IrValue.Known(PaddingValues(startDp = 9f, endDp = 17f)),
        children = listOf(TextNode("Next", IrValue.Known(17f)))
    )

    /** Builds `Box(Modifier.weight(1f), contentAlignment = CenterEnd) { content }`. */
    private fun slot(content: LayoutNode) = ContainerNode(
        name = "Box", role = ContainerRole.LAYOUT,
        direction = IrValue.Known(LayoutDirection.STACK),
        alignment = Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.END)),
        constraints = SizingConstraints(weight = weight),
        children = listOf(content)
    )

    private val designAction = ContainerNode(
        id = "action",
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        children = listOf(TextNode("Next", IrValue.Known(17f)))
    )

    /**
     * A weighted slot box folds into its action row, which takes the weight and the end placement.
     */
    @Test
    fun `folds a weighted bar slot into its control with the slot placement`() {
        val folded = assertIs<ContainerNode>(
            foldSingleChildComposeContainer(slot(action), designAction, isBarSlot = true)
        )

        assertEquals(
            action.copy(
                constraints = action.constraints.copy(weight = weight),
                alignment = action.alignment.copy(primary = IrValue.Known(PrimaryAlignment.END))
            ),
            folded
        )
    }

    /**
     * Inside a slot, a condition such as `when { loading -> Spinner(); else -> Action() }` folds into
     * the branch that matches the design.
     */
    @Test
    fun `folds a bar slot through the condition branch that matches the design`() {
        val spinner = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            padding = IrValue.Known(PaddingValues(endDp = 17f)),
            children = listOf(LeafNode(name = "CircularProgressIndicator"))
        )
        val choice = ChoiceNode(branches = listOf(ChoiceBranch(listOf(spinner)), ChoiceBranch(listOf(action))))

        val folded = assertIs<ContainerNode>(
            foldSingleChildComposeContainer(slot(choice), designAction, isBarSlot = true)
        )

        assertEquals("Row", folded.name)
    }

    /**
     * The same box outside a bar slot stays a separate container.
     */
    @Test
    fun `keeps the box outside a bar slot`() {
        val box = slot(action)

        assertSame(box, foldSingleChildComposeContainer(box, designAction, isBarSlot = false))
    }

    /** Builds a design cell stroke of 0.5dp on [edges], or on all four edges when [edges] is `null`. */
    private fun cellStroke(edges: Set<PaddingEdge>?) = StyleProperties(
        border = IrValue.Known(
            BorderStroke(IrValue.Known(0.5f), IrValue.Known(ColorValue.Literal("#5C3C3C43")), edges)
        )
    )

    // Design cell content with a 0.5dp line under it and one row, as in `Content { Inner Content { ... } }`.
    private val strokedCell = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        style = cellStroke(setOf(PaddingEdge.BOTTOM)),
        children = listOf(designRow)
    )

    private val divider = LeafNode(
        kind = LeafKind.DIVIDER,
        name = "HorizontalDivider",
        constraints = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FILL()),
            vertical = IrValue.Known(SizingRule.FIXED(0.5f))
        )
    )

    /** Builds `Column { ... }` with the given children. */
    private fun cellColumn(vararg children: LayoutNode, spacing: Float = 0f) = ContainerNode(
        name = "Column", role = ContainerRole.LAYOUT,
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        spacing = IrValue.Known(Spacing.Uniform(spacing)),
        children = children.toList()
    )

    /**
     * `Column { Row(); HorizontalDivider(thickness = 0.5.dp) }` against a design frame with a line on
     * the same edge is compared as the column with a 0.5dp border on that edge, at either end of the column.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `moves an edge divider onto the column as its border`(dividerLast: Boolean) {
        val edge = if (dividerLast) PaddingEdge.BOTTOM else PaddingEdge.TOP
        val column = if (dividerLast) cellColumn(composeRow, divider) else cellColumn(divider, composeRow)
        val border = BorderStroke(IrValue.Known(0.5f), IrValue.Unknown("Divider colour is not read"), setOf(edge))

        val folded = foldEdgeDividerIntoBorder(column, strokedCell.copy(style = cellStroke(setOf(edge))))

        assertEquals(column.copy(children = listOf(composeRow), style = StyleProperties(border = IrValue.Known(border))), folded)
    }

    /**
     * The divider stays a child when the design draws no line, when the design draws a full outline or
     * a line on the other edge, when the counts already match, when the divider sits between two
     * children, or when a gap separates it from the content.
     */
    @ParameterizedTest
    @ValueSource(strings = ["no stroke", "full outline", "other edge", "same count", "middle divider", "spacing"])
    fun `keeps the divider when it is not the design's edge line`(case: String) {
        val (column, design) = when (case) {
            "no stroke" -> cellColumn(composeRow, divider) to strokedCell.copy(style = StyleProperties())
            "full outline" -> cellColumn(composeRow, divider) to strokedCell.copy(style = cellStroke(null))
            "other edge" -> cellColumn(composeRow, divider) to strokedCell.copy(style = cellStroke(setOf(PaddingEdge.TOP)))
            "same count" -> cellColumn(composeRow, divider) to strokedCell.copy(children = listOf(designRow, designRow))
            "middle divider" -> cellColumn(composeRow, divider, composeRow) to strokedCell.copy(children = listOf(designRow, designRow))
            else -> cellColumn(composeRow, divider, spacing = 8f) to strokedCell
        }

        assertSame(column, foldEdgeDividerIntoBorder(column, design))
    }

    private val designMessage = TextNode("Message", IrValue.Known(15f), id = "message")

    private val message = TextNode("Message", IrValue.Known(15f), textAlign = IrValue.Known(TextAlign.CENTER))

    /** Builds `Box(...) { Text("Message") }` with the given padding, style and size. */
    private fun textBox(
        text: TextNode = message,
        padding: PaddingValues = PaddingValues(startDp = 37f, endDp = 37f),
        style: StyleProperties = StyleProperties(),
        constraints: SizingConstraints = SizingConstraints(),
        counter: CounterAlignment = CounterAlignment.START
    ) = ContainerNode(
        name = "Box", role = ContainerRole.LAYOUT,
        direction = IrValue.Known(LayoutDirection.STACK),
        alignment = Alignment(IrValue.Known(PrimaryAlignment.START), IrValue.Known(counter)),
        padding = IrValue.Known(padding),
        style = style,
        constraints = constraints,
        children = listOf(text)
    )

    /**
     * `Box(Modifier.padding(horizontal = 37.dp)) { Text("Message") }` is compared as the text itself.
     */
    @Test
    fun `compares a text inside a box with only side insets as the text`() {
        assertSame(message, foldSingleChildComposeContainer(textBox(), designMessage))
    }

    /**
     * The box stays when it moves the text up or down, paints, or has a height of its own.
     */
    @ParameterizedTest
    @ValueSource(strings = ["top padding", "background", "height"])
    fun `keeps a box that changes how its text is drawn`(case: String) {
        val box = when (case) {
            "top padding" -> textBox(padding = PaddingValues(topDp = 8f, startDp = 37f, endDp = 37f))
            "background" -> textBox(style = StyleProperties(background = shellPaint))
            else -> textBox(padding = PaddingValues(), constraints = SizingConstraints(vertical = IrValue.Known(SizingRule.FIXED(40f))))
        }

        assertSame(box, foldSingleChildComposeContainer(box, designMessage))
    }

    /**
     * A plain `Box(contentAlignment = ...) { Text("Save") }` inside a button is compared as the text,
     * also with an optional loading indicator stacked on top of it.
     */
    @ParameterizedTest(name = "counter {0}, optional layer {1}")
    @CsvSource("START, false", "CENTER, false", "CENTER, true", "END, true")
    fun `compares a text inside a plain box as the text`(counter: CounterAlignment, withOptionalLayer: Boolean) {
        val plain = textBox(padding = PaddingValues(), counter = counter)
        val spinner = LeafNode(kind = LeafKind.GENERIC, isOptional = true)
        val box = if (withOptionalLayer) plain.copy(children = plain.children + spinner) else plain

        assertSame(message, foldSingleChildComposeContainer(box, designMessage))
    }

    /**
     * Optional siblings are only skipped in a `Box`: in a `Column` they would move the text, and a
     * second required layer is not skipped either.
     */
    @ParameterizedTest(name = "keeps {0}")
    @ValueSource(strings = ["column with optional sibling", "box with required second layer"])
    fun `keeps a box whose other layers change the text`(case: String) {
        val plain = textBox(padding = PaddingValues())
        val box = when (case) {
            "column with optional sibling" -> plain.copy(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = plain.children + LeafNode(kind = LeafKind.GENERIC, isOptional = true)
            )
            else -> plain.copy(children = plain.children + LeafNode(kind = LeafKind.GENERIC))
        }

        assertSame(box, foldSingleChildComposeContainer(box, designMessage))
    }

    /**
     * `Box(Modifier.weight(1f), contentAlignment = ...) { Text("Title", maxLines = 1) }` is compared
     * as a filling text with the slot's horizontal placement as its alignment.
     */
    @ParameterizedTest
    @CsvSource("START, START", "CENTER, CENTER", "END, END")
    fun `gives a one-line text in a weighted slot the slot's placement`(counter: CounterAlignment, expected: TextAlign) {
        val title = message.copy(maxLines = IrValue.Known(1))
        val slotBox = textBox(title, PaddingValues(), constraints = SizingConstraints(weight = weight), counter = counter)

        val folded = assertIs<TextNode>(foldSingleChildComposeContainer(slotBox, designMessage))

        assertEquals(title.copy(textAlign = IrValue.Known(expected), constraints = SizingConstraints(weight = weight)), folded)
    }

    /**
     * A text that can wrap keeps its own alignment, so a slot that places it elsewhere stays a box.
     */
    @Test
    fun `keeps a slot whose placement differs from its wrapping text's alignment`() {
        val slotBox = textBox(padding = PaddingValues(), constraints = SizingConstraints(weight = weight), counter = CounterAlignment.END)

        assertSame(slotBox, foldSingleChildComposeContainer(slotBox, designMessage))
    }

    /** Builds a container in [direction] whose edge inset sits on [padding] and holds [children]. */
    private fun linear(direction: LayoutDirection, padding: PaddingValues?, vararg children: LayoutNode) = ContainerNode(
        direction = IrValue.Known(direction),
        padding = padding?.let { IrValue.Known(it) } ?: IrValue.Absent,
        children = children.toList()
    )

    private fun insetOn(edge: String, dp: Float) = when (edge) {
        "START" -> PaddingValues(startDp = dp)
        "END" -> PaddingValues(endDp = dp)
        "TOP" -> PaddingValues(topDp = dp)
        else -> PaddingValues(bottomDp = dp)
    }

    private val label = TextNode("Label", IrValue.Known(17f))

    /**
     * A design row whose edge child holds a 16dp inset is compared as the row holding it, when the
     * Compose row has `padding(end = 16.dp)` itself. The same holds for the other main-axis edges.
     */
    @ParameterizedTest
    @CsvSource("HORIZONTAL, START", "HORIZONTAL, END", "VERTICAL, TOP", "VERTICAL, BOTTOM")
    fun `moves an edge child's inset onto the design container`(direction: LayoutDirection, edge: String) {
        val leading = edge == "START" || edge == "TOP"
        val edgeChild = linear(direction, insetOn(edge, 16f), label)
        val design = if (leading) linear(direction, null, edgeChild, label) else linear(direction, null, label, edgeChild)
        val compose = linear(direction, insetOn(edge, 16f), label, label)

        val moved = moveEdgeChildInsetToParent(design, compose, roundingDp = 0.5f)

        val movedChild = edgeChild.copy(padding = IrValue.Known(PaddingValues()))
        val expectedChildren = if (leading) listOf(movedChild, label) else listOf(label, movedChild)
        assertEquals(design.copy(padding = IrValue.Known(insetOn(edge, 16f)), children = expectedChildren), moved)
    }

    /**
     * The inset stays on the child when the child paints, when the Compose edge child holds the
     * inset too, when the design row already has padding on that edge, or when the insets differ.
     */
    @ParameterizedTest
    @ValueSource(strings = ["painted child", "compose child inset", "padded parent", "other inset"])
    fun `keeps an edge child's inset when moving it changes the comparison`(case: String) {
        val edgeChild = linear(LayoutDirection.HORIZONTAL, insetOn("END", 16f), label)
        val composeEdge = linear(LayoutDirection.HORIZONTAL, if (case == "compose child inset") insetOn("END", 16f) else null, label)
        val design = when (case) {
            "painted child" -> linear(LayoutDirection.HORIZONTAL, null, label, edgeChild.copy(style = StyleProperties(background = shellPaint)))
            "padded parent" -> linear(LayoutDirection.HORIZONTAL, insetOn("END", 4f), label, edgeChild)
            else -> linear(LayoutDirection.HORIZONTAL, null, label, edgeChild)
        }
        val composeInset = if (case == "other inset") 24f else 16f
        val compose = linear(LayoutDirection.HORIZONTAL, insetOn("END", composeInset), label, composeEdge)

        assertSame(design, moveEdgeChildInsetToParent(design, compose, roundingDp = 0.5f))
    }

    /**
     * Folding `Card { Row(Modifier.heightIn(min = 84.dp)) }` keeps the row's minimum height and touch
     * target on the folded container, because the card itself sets no height.
     */
    @Test
    fun `keeps the inner height bounds when folding a surface into its row`() {
        val bounds = SizingConstraints(
            minHeight = IrValue.Known(DimensionValue.Literal(84f)),
            minimumInteractiveSizeDp = IrValue.Known(48f)
        )
        val row = ContainerNode(
            name = "Row",
            role = ContainerRole.LAYOUT,
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = bounds,
            children = listOf(label)
        )
        val card = ContainerNode(
            name = "Card",
            role = ContainerRole.SURFACE,
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(row)
        )

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(card))

        assertEquals(bounds.copy(horizontal = IrValue.Known(SizingRule.FILL())), folded.constraints)
    }

    /** Builds `Card { Column { ... } }` with the given constraints on each of the two layers. */
    private fun cardAroundColumn(card: SizingConstraints, column: SizingConstraints) = ContainerNode(
        name = "Card",
        role = ContainerRole.SURFACE,
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        constraints = card,
        children = listOf(
            ContainerNode(
                name = "Column",
                role = ContainerRole.LAYOUT,
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                constraints = column,
                children = listOf(label)
            )
        )
    )

    /**
     * Folding `Card(Modifier.widthIn(min = 112.dp, max = 280.dp)) { Column { ... } }` keeps the width
     * bounds, no matter which of the two layers declares them.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `keeps the width bounds when folding a surface into its column`(boundsOnCard: Boolean) {
        val bounds = SizingConstraints(
            minWidth = IrValue.Known(DimensionValue.Literal(112f)),
            maxWidth = IrValue.Known(DimensionValue.Literal(280f))
        )
        val card = if (boundsOnCard) {
            cardAroundColumn(card = bounds, column = SizingConstraints())
        } else {
            cardAroundColumn(card = SizingConstraints(), column = bounds)
        }

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(card))

        assertEquals(bounds, folded.constraints)
    }

    /**
     * The folded container takes each size's source line from the layer that sets the size, so a finding
     * points at the modifier that has to change. Here the card sets the width and the column the height.
     */
    @Test
    fun `takes each size location from the layer that sets the size`() {
        val card = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(200f)),
            widthLocation = SourceLocation("Screen.kt", 10, 9)
        )
        val column = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(180f)),
            vertical = IrValue.Known(SizingRule.FIXED(90f)),
            widthLocation = SourceLocation("Screen.kt", 20, 13),
            heightLocation = SourceLocation("Screen.kt", 21, 13)
        )

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(cardAroundColumn(card, column)))

        assertEquals(
            card.widthLocation to column.heightLocation,
            folded.constraints.widthLocation to folded.constraints.heightLocation
        )
    }

    private val expandHeader = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = "Row",
        role = ContainerRole.LAYOUT,
        children = listOf(TextNode("Pantry staples", IrValue.Known(14f)), LeafNode(LeafKind.ICON))
    )

    private fun expandableSection(optionalChild: LayoutNode) = ContainerNode(
        IrValue.Known(LayoutDirection.VERTICAL),
        name = "Column",
        role = ContainerRole.LAYOUT,
        children = listOf(expandHeader, optionalChild)
    )

    private val collapsedDesign = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = "Pantry staples",
        children = listOf(TextNode("Pantry staples", IrValue.Known(14f)), LeafNode(LeafKind.ICON))
    )

    /**
     * A section with `if (expanded) FlowRow { ... }` is compared as its header row when the design
     * draws it collapsed, also when the design wraps the row in a section frame.
     */
    @ParameterizedTest(name = "design wrapped in a section frame: {0}")
    @ValueSource(booleans = [false, true])
    fun `folds an expandable section into its header for a collapsed design`(isWrapped: Boolean) {
        val chips = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), isOptional = true, children = listOf(TextNode("Salt", IrValue.Known(14f))))
        val design = if (isWrapped) collapsedDesign.copy(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(collapsedDesign)) else collapsedDesign

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(expandableSection(chips), design))

        assertEquals(expandHeader.children, folded.children)
    }

    /** A row with `if (showDivider) Divider()` stays whole when the design also draws the divider. */
    @Test
    fun `keeps a section whole when the design draws its optional child`() {
        val divider = LeafNode(LeafKind.DIVIDER, isOptional = true)
        val section = expandableSection(divider)
        val design = collapsedDesign.copy(children = collapsedDesign.children + LeafNode(LeafKind.DIVIDER))

        assertSame(section, foldSingleChildComposeContainer(section, design))
    }

    /**
     * `Card { Box { Image(Modifier.fillMaxSize()); Column(Modifier.padding(16.dp)) { ... } } }` is
     * compared as the card with the column's layout. An image that does not fill the box is content,
     * and the card stays as written.
     */
    @ParameterizedTest(name = "image fills the box: {0}")
    @ValueSource(booleans = [true, false])
    fun `folds a surface past its background image`(imageFills: Boolean) {
        val imageSize = if (imageFills) SizingRule.FILL() else SizingRule.FIXED(40f)
        val image = LeafNode(LeafKind.IMAGE, constraints = SizingConstraints(IrValue.Known(imageSize), IrValue.Known(imageSize)))
        val body = ContainerNode(
            IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues(topDp = 16f, bottomDp = 16f, startDp = 16f, endDp = 16f)),
            children = listOf(TextNode("Lunch", IrValue.Known(14f)), TextNode("Pasta", IrValue.Known(12f)))
        )
        val layers = ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", role = ContainerRole.LAYOUT, children = listOf(image, body))
        val card = ContainerNode(
            IrValue.Known(LayoutDirection.STACK),
            name = "Card", role = ContainerRole.SURFACE,
            style = StyleProperties(background = shellPaint),
            children = listOf(layers)
        )

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(card, designRow))

        assertEquals(if (imageFills) body.children else listOf(image, body), folded.children)
    }

    /**
     * An undecorated padded outer Figma wrapper around a styled horizontal component (such as
     * `SearchBarWrapper(VERTICAL, padding=16dp) -> SearchBar(HORIZONTAL)`) folds onto the inner
     * component with combined padding, while still letting differing padding be reported.
     */
    @Test
    fun `folds undecorated padded outer Figma wrapper onto inner styled container with combined padding`() {
        val innerBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(startDp = 12f, endDp = 12f)),
            style = StyleProperties(background = shellPaint),
            children = listOf(LeafNode(LeafKind.ICON), TextNode("Search", IrValue.Known(16f)))
        )
        val outerWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f, topDp = 8f, bottomDp = 8f)),
            children = listOf(innerBar)
        )
        val composeBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f, topDp = 8f, bottomDp = 8f)),
            style = StyleProperties(background = shellPaint),
            children = listOf(LeafNode(LeafKind.ICON), TextNode("Search", IrValue.Known(16f)))
        )

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(outerWrapper, composeBar))

        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), folded.direction)
        assertEquals(shellPaint, folded.style.background)
        val combined = assertIs<PaddingValues>(folded.padding.knownValue())
        assertEquals(IrValue.Known(28f), combined.effectiveDp(PaddingEdge.START))
        assertEquals(IrValue.Known(28f), combined.effectiveDp(PaddingEdge.END))
        assertEquals(IrValue.Known(8f), combined.effectiveDp(PaddingEdge.TOP))
        assertEquals(IrValue.Known(8f), combined.effectiveDp(PaddingEdge.BOTTOM))
    }

    /**
     * A padded outer Figma wrapper is NOT folded when the inner component does not improve the
     * direction match against Compose, e.g. `Frame(VERTICAL, padding=16) -> Field(HORIZONTAL)`
     * paired with `ExposedDropdownMenuBox(STACK, padding=16) -> [Field, Menu]`.
     */
    @Test
    fun `keeps padded outer Figma wrapper when folding does not improve direction match`() {
        val figmaField = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f, topDp = 12f, bottomDp = 12f)),
            style = StyleProperties(background = shellPaint),
            children = listOf(TextNode("English", IrValue.Known(16f)), LeafNode(LeafKind.ICON))
        )
        val figmaWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f)),
            children = listOf(figmaField)
        )
        val composeField = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            style = StyleProperties(background = shellPaint),
            children = listOf(TextNode("English", IrValue.Known(16f)), LeafNode(LeafKind.ICON))
        )
        val composeMenu = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            isOverlay = true,
            isOptional = true,
            children = listOf(TextNode("Danish", IrValue.Known(16f)))
        )
        val exposedDropdownBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f)),
            children = listOf(composeField, composeMenu)
        )

        assertSame(figmaWrapper, foldSingleChildFigmaContainer(figmaWrapper, exposedDropdownBox))
    }

    /**
     * A styled plain layout container (such as `Box(Modifier.background(...))`) wrapping a single
     * unstyled `Column(Modifier.padding(16.dp))` folds into one container with combined padding and
     * the outer style, while preserving genuine two-layer Figma designs.
     */
    @Test
    fun `folds styled Box wrapping unstyled padded Column into a single container`() {
        val innerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column",
            role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues(topDp = 16f, bottomDp = 16f, startDp = 16f, endDp = 16f)),
            children = listOf(TextNode("Title", IrValue.Known(16f)), TextNode("Subtitle", IrValue.Known(14f)))
        )
        val styledBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box",
            role = ContainerRole.LAYOUT,
            style = StyleProperties(background = shellPaint),
            children = listOf(innerColumn)
        )
        val singleLayerDesign = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = shellPaint),
            padding = IrValue.Known(PaddingValues(topDp = 16f, bottomDp = 16f, startDp = 16f, endDp = 16f)),
            children = listOf(TextNode("Title", IrValue.Known(16f)), TextNode("Subtitle", IrValue.Known(14f)))
        )

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(styledBox, singleLayerDesign))

        assertEquals(IrValue.Known(LayoutDirection.VERTICAL), folded.direction)
        assertEquals(shellPaint, folded.style.background)
        assertEquals(innerColumn.padding, folded.padding)
        assertEquals(innerColumn.children, folded.children)
    }

    /**
     * A 3-layer Design Kit structure (`SearchBarWrapper(pad=16/8) -> SearchBar(bg, pad=0) -> state-layer(pad=16)`)
     * folds all the way through the `state-layer` even after inheriting wrapper padding on hop 1.
     */
    @Test
    fun `folds state-layer inside styled component after folding padded outer Figma wrapper`() {
        val stateLayer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f)),
            children = listOf(LeafNode(LeafKind.ICON), TextNode("Search", IrValue.Known(16f)))
        )
        val searchBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            style = StyleProperties(background = shellPaint),
            children = listOf(stateLayer)
        )
        val wrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f, topDp = 8f, bottomDp = 8f)),
            children = listOf(searchBar)
        )
        val composeBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            padding = IrValue.Known(PaddingValues(startDp = 16f, endDp = 16f, topDp = 8f, bottomDp = 8f)),
            style = StyleProperties(background = shellPaint),
            children = listOf(LeafNode(LeafKind.ICON), TextNode("Search", IrValue.Known(16f)))
        )

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(wrapper, composeBar))

        assertEquals(2, folded.children.size)
        assertEquals(shellPaint, folded.style.background)
    }

    /**
     * A styled `Box` wrapping a `Column` is NOT folded when the paired Figma container has a
     * different direction (e.g. `HORIZONTAL`), avoiding mispaired inner rows.
     */
    @Test
    fun `keeps styled Box wrapping Column unfolded when paired Figma container is HORIZONTAL`() {
        val innerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column",
            role = ContainerRole.LAYOUT,
            children = listOf(TextNode("Title", IrValue.Known(16f)), TextNode("Subtitle", IrValue.Known(14f)))
        )
        val styledBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box",
            role = ContainerRole.LAYOUT,
            style = StyleProperties(background = shellPaint),
            children = listOf(innerColumn)
        )
        val horizontalDesign = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            children = listOf(TextNode("Title", IrValue.Known(16f)), TextNode("Subtitle", IrValue.Known(14f)))
        )

        assertSame(styledBox, foldSingleChildComposeContainer(styledBox, horizontalDesign))
    }

    /**
     * `Text(Modifier.padding(top = 4.dp))` inside a `Column` unwraps to the bare [TextNode] and
     * adds its 4dp inset to the gap after the preceding sibling, while leaving outer edge padding
     * on the first child intact.
     */
    @Test
    fun `folds main-axis padding around a Text child into parent spacing while keeping edge margins`() {
        val email = TextNode("alex@example.com", IrValue.Known(14f))
        val bio = TextNode("Bio text", IrValue.Known(14f))
        val paddedBio = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box",
            role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues(topDp = 4f)),
            children = listOf(bio)
        )
        val column = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column",
            role = ContainerRole.LAYOUT,
            children = listOf(email, paddedBio)
        )

        val folded = foldComposeTextMainAxisMargins(column, column)

        assertEquals(listOf<LayoutNode>(email, bio), folded.children)
        assertEquals(IrValue.Known(Spacing.Uniform(4f)), folded.spacing)

        // Counter-test: top padding on the first child has no preceding sibling and must stay wrapped.
        val edgeColumn = column.copy(children = listOf(paddedBio, email))
        assertSame(edgeColumn, foldComposeTextMainAxisMargins(edgeColumn, edgeColumn))
    }

    /**
     * In `Column { Text("Email", Modifier.padding(horizontal = side())); Text("Bio", Modifier.padding(top = 4.dp)) }`
     * the unknown side inset of the first text says nothing about the margin of the second.
     */
    @Test
    fun `an unreadable side inset on one text does not stop the margin of another text`() {
        val email = textBox("Email", unreadableSideInset)
        val column = linear(LayoutDirection.VERTICAL, null, email, textBox("Bio", PaddingValues(topDp = 4f)))

        val folded = foldComposeTextMainAxisMargins(column, column)

        assertEquals(listOf(email, TextNode("Bio", IrValue.Known(14f))), folded.children)
        assertEquals(IrValue.Known(Spacing.Uniform(4f)), folded.spacing)
    }

    /**
     * Counter-test: a text whose own side inset is unknown keeps its box, so the inset is not lost.
     */
    @Test
    fun `a text with an unreadable side inset keeps its own box`() {
        val email = TextNode("Email", IrValue.Known(14f))
        val column = linear(LayoutDirection.VERTICAL, null, email, textBox("Bio", unreadableSideInset.copy(topDp = 4f)))

        assertSame(column, foldComposeTextMainAxisMargins(column, column))
    }

    private val unreadableSideInset = PaddingValues(
        contributions = mapOf(PaddingEdge.START to listOf(IrValue.Unknown("Padding could not be read")))
    )

    private fun textBox(text: String, padding: PaddingValues) = ContainerNode(
        direction = IrValue.Known(LayoutDirection.STACK),
        padding = IrValue.Known(padding),
        role = ContainerRole.LAYOUT,
        children = listOf(TextNode(text, IrValue.Known(14f)))
    )

    /**
     * A vertical Figma tab row containing `[Tab group, Divider]` unwraps to the tabs inside the
     * group when paired with a Material 3 tab row, which draws the bottom divider automatically.
     */
    @Test
    fun `folds vertical tab row group and trailing divider for Material 3 tab rows`() {
        val tab1 = linear(LayoutDirection.VERTICAL, null, TextNode("All", IrValue.Known(14f)))
        val tab2 = linear(LayoutDirection.VERTICAL, null, TextNode("Saved", IrValue.Known(14f)))
        val tabGroup = ContainerNode(
            direction = IrValue.Unknown("No Auto Layout"),
            children = listOf(tab1, tab2)
        )
        val divider = linear(LayoutDirection.VERTICAL, null, LeafNode(LeafKind.DIVIDER))
        val figmaTabRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = shellPaint),
            children = listOf(tabGroup, divider)
        )
        val composeTabRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            role = ContainerRole.TAB_ROW,
            children = listOf(tab1, tab2)
        )

        val folded = assertIs<ContainerNode>(unwrapOrFoldFigmaWrapper(figmaTabRow, composeTabRow))

        assertEquals(listOf<LayoutNode>(tab1, tab2), folded.children)
        assertEquals(shellPaint, folded.style.background)
        assertEquals(IrValue.Known(LayoutDirection.HORIZONTAL), folded.direction)
    }

    /**
     * A tab group read from a Figma frame always has an unknown elevation. Figma's own metadata decides whether the
     * group is plain and can be opened, or draws something and is kept.
     */
    @ParameterizedTest(name = "undecorated={0}")
    @ValueSource(booleans = [true, false])
    fun `opens a tab group with unknown elevation only when the design frame is undecorated`(undecorated: Boolean) {
        val tabs = listOf("All", "Saved").map { linear(LayoutDirection.VERTICAL, null, TextNode(it, IrValue.Known(14f))) }
        val tabGroup = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            style = StyleProperties(elevationDp = IrValue.Unknown("Figma effects do not specify Compose elevation")),
            id = "tab-group",
            children = tabs
        )
        val figmaTabRow = linear(LayoutDirection.VERTICAL, null, tabGroup, LeafNode(LeafKind.DIVIDER))
        val composeTabRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            role = ContainerRole.TAB_ROW,
            children = tabs
        )
        val hints = LayoutMatchHints(
            designSections = mapOf("tab-group" to DesignSectionHints(null, isUndecoratedFrame = undecorated))
        )

        val folded = assertIs<ContainerNode>(unwrapOrFoldFigmaWrapper(figmaTabRow, composeTabRow, hints))

        assertEquals(if (undecorated) tabs else figmaTabRow.children, folded.children)
    }

    /**
     * A regular horizontal `Row` must not drop a trailing divider in Figma, so a forgotten
     * `HorizontalDivider` is still reported.
     */
    @Test
    fun `keeps group and divider intact for non-TabRow containers`() {
        val item = linear(LayoutDirection.VERTICAL, null, TextNode("Item", IrValue.Known(14f)))
        val group = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(item))
        val divider = LeafNode(LeafKind.DIVIDER)
        val figmaColumn = linear(LayoutDirection.VERTICAL, null, group, divider)
        val composeRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row",
            children = listOf(item)
        )

        assertSame(figmaColumn, unwrapOrFoldFigmaWrapper(figmaColumn, composeRow))
    }

    /**
     * An undecorated, unpadded same-direction `Column` with matching spacing wrapping a `RepeatNode`
     * unwraps directly into the parent `Column` (including inside a `ChoiceBranch`), while a wrapper
     * with different spacing stays intact.
     */
    @Test
    fun `unwraps redundant same-direction RepeatNode wrapper with matching spacing`() {
        val repeat = RepeatNode(nodes = listOf(linear(LayoutDirection.VERTICAL, null, label)))
        val matchingWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAYOUT,
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(repeat)
        )
        val parent = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAYOUT,
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(label, matchingWrapper)
        )

        val flatFigma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(label, ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), style = StyleProperties(background = shellPaint)))
        )
        val folded = foldComposeSameDirectionRepeatWrappers(parent, flatFigma)
        assertEquals(listOf<LayoutNode>(label, repeat), folded.children)

        // Counter-test: different spacing must not be unwrapped.
        val differentSpacing = parent.copy(children = listOf(label, matchingWrapper.copy(spacing = IrValue.Known(Spacing.Uniform(4f)))))
        assertSame(differentSpacing, foldComposeSameDirectionRepeatWrappers(differentSpacing, flatFigma))

        // Counter-test: keep the wrapper when Figma also has an undecorated same-direction list container.
        val wrappedFigma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(label, linear(LayoutDirection.VERTICAL, null, label))
        )
        assertSame(parent, foldComposeSameDirectionRepeatWrappers(parent, wrappedFigma))
    }

    /**
     * Verifies that a 3-layer undecorated design icon wrapper unwraps to the icon leaf and adopts
     * the innermost icon frame size rather than the outermost touch-target frame, while a decorated
     * intermediate layer prevents unwrapping.
     */
    @ParameterizedTest(name = "decoratedMiddle={0} -> unwrapped={1}")
    @CsvSource("false, true", "true, false")
    fun `unwraps 3-layer icon wrapper using innermost icon frame size`(
        decoratedMiddle: Boolean,
        expectedUnwrapped: Boolean
    ) {
        val vector = LeafNode(kind = LeafKind.ICON, id = "vec")
        val iconFrame = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), id = "icon", children = listOf(vector))
        val targetFrame = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            id = "target",
            style = if (decoratedMiddle) StyleProperties(background = shellPaint) else StyleProperties(),
            children = listOf(iconFrame)
        )
        val outerFrame = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), id = "outer", children = listOf(targetFrame))
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "outer" to DesignSectionHints(verticalBounds = null, widthDp = 48f, heightDp = 48f, isUndecoratedFrame = true),
                "target" to DesignSectionHints(verticalBounds = null, widthDp = 40f, heightDp = 40f, isUndecoratedFrame = !decoratedMiddle),
                "icon" to DesignSectionHints(verticalBounds = null, widthDp = 24f, heightDp = 24f, isUndecoratedFrame = true)
            )
        )
        val composeIcon = LeafNode(
            kind = LeafKind.ICON,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                vertical = IrValue.Known(SizingRule.FIXED(24f))
            )
        )

        val result = unwrapUnstyledFigmaLeafWrapper(outerFrame, composeIcon, hints)

        assertEquals(expectedUnwrapped, result is LeafNode)
        if (expectedUnwrapped) {
            val leaf = result as LeafNode
            assertEquals(SizingRule.FIXED(24f), leaf.constraints.horizontal.knownValue())
            assertEquals(SizingRule.FIXED(24f), leaf.constraints.vertical.knownValue())
        }
    }

    /**
     * Verifies that a drawing with a known size takes the size of a square icon frame, and keeps its own size in
     * another frame or when the leaf is not a drawing.
     */
    @ParameterizedTest(name = "{0}x{1}dp frame, drawing={2} -> {3}dp wide")
    @CsvSource("24, 24, true, 24", "24, 40, true, 10", "48, 48, true, 10", "12, 12, true, 10", "24, 24, false, 10")
    fun `a small drawing takes the size of its icon frame`(width: Float, height: Float, isDrawing: Boolean, expected: Float) {
        fun size(w: Float, h: Float) =
            SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(w)), vertical = IrValue.Known(SizingRule.FIXED(h)))
        val arrow = LeafNode(kind = LeafKind.ICON, id = "arrow", constraints = size(10f, 5f))
        val frame = ContainerNode(IrValue.Known(LayoutDirection.STACK), id = "frame", constraints = size(width, height), children = listOf(arrow))
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "frame" to DesignSectionHints(verticalBounds = null, isUndecoratedFrame = true),
                "arrow" to DesignSectionHints(verticalBounds = null, isUndecoratedFrame = false, isVectorDrawing = isDrawing)
            )
        )

        val leaf = unwrapUnstyledFigmaLeafWrapper(frame, LeafNode(kind = LeafKind.ICON), hints) as LeafNode

        assertEquals(SizingRule.FIXED(expected), leaf.constraints.horizontal.knownValue())
    }

    /**
     * Verifies that an undecorated `Column` wrapping an optional bar (absent in Figma) and a
     * `LazyColumn` folds into one `LAZY_LIST` container combining padding while preserving the
     * lazy list's spacing, scroll insets, and children.
     */
    @Test
    fun `folds undecorated layout column around lazy list when optional sibling is absent in design`() {
        val optionalBar = ChoiceNode(
            branches = listOf(
                ChoiceBranch(listOf(ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Selected"))))),
                ChoiceBranch(emptyList())
            )
        )
        val itemTemplate = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("")))
        val lazyList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(16f)),
            scroll = alanna.core.ir.ScrollBehavior(contentInsets = IrValue.Known(PaddingValues(bottomDp = 8f))),
            role = ContainerRole.LAZY_LIST,
            children = listOf(RepeatNode(nodes = listOf(itemTemplate)))
        )
        val outerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            padding = IrValue.Known(PaddingValues(startDp = 8f, endDp = 8f)),
            role = ContainerRole.LAYOUT,
            children = listOf(optionalBar, lazyList)
        )
        val figmaContent = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(16f)),
            padding = IrValue.Known(PaddingValues.all(8f)),
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("First"))),
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Second")))
            )
        )

        val folded = foldSingleChildComposeContainer(outerColumn, figmaContent) as ContainerNode

        assertEquals(ContainerRole.LAZY_LIST, folded.role)
        assertEquals(Spacing.Uniform(16f), folded.spacing.knownValue())
        assertEquals(PaddingValues(startDp = 8f, endDp = 8f), folded.padding.knownValue())
        assertEquals(PaddingValues(bottomDp = 8f), folded.scrollContentInsets.knownValue())
        assertEquals(lazyList.children, folded.children)
    }

    /**
     * Verifies that an undecorated `Column` wrapping an optional bar and a `LazyColumn` is NOT
     * folded when the optional bar is present in Figma, or when the outer `Column` is styled.
     */
    @Test
    fun `does not fold layout column around lazy list when optional sibling matches design or outer is styled`() {
        val bar = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Selected")))
        val optionalBar = ChoiceNode(branches = listOf(ChoiceBranch(listOf(bar)), ChoiceBranch(emptyList())))
        val lazyList = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(16f)),
            scroll = alanna.core.ir.ScrollBehavior(),
            role = ContainerRole.LAZY_LIST,
            children = listOf(RepeatNode(nodes = listOf(text(""))))
        )
        val outerColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAYOUT,
            children = listOf(optionalBar, lazyList)
        )
        val figmaWithBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(bar, text("Row 1"))
        )

        assertSame(outerColumn, foldSingleChildComposeContainer(outerColumn, figmaWithBar))

        val styledOuter = outerColumn.copy(
            style = StyleProperties(background = shellPaint),
            children = listOf(lazyList)
        )
        val figmaWithoutBar = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(text("Row 1")))
        assertSame(styledOuter, foldSingleChildComposeContainer(styledOuter, figmaWithoutBar))
    }

    /**
     * Verifies that an unstyled, unpadded `Box` without fixed size or non-default alignment folds
     * away around a single inner container while preserving outer fill constraints, whereas a
     * fixed-size or non-START-aligned `Box` stays intact.
     */
    @Test
    fun `folds unstyled fill Box around single container but keeps fixed or aligned Box`() {
        val innerField = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = StyleProperties(background = shellPaint),
            children = listOf(text("Date"), text("2026-12-14"))
        )
        val wrapperBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.LAYOUT,
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())),
            children = listOf(innerField)
        )
        val figmaField = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(text("Date"), text("2026-12-14"))
        )

        val folded = foldSingleChildComposeContainer(wrapperBox, figmaField) as ContainerNode
        assertEquals(LayoutDirection.VERTICAL, folded.direction.knownValue())
        assertEquals(SizingRule.FILL(), folded.constraints.horizontal.knownValue())

        val fixedBox = wrapperBox.copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(48f))))
        assertSame(fixedBox, foldSingleChildComposeContainer(fixedBox, figmaField))

        val centeredBox = wrapperBox.copy(alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER)))
        assertSame(centeredBox, foldSingleChildComposeContainer(centeredBox, figmaField))
    }

    /**
     * Verifies that perpendicular undecorated grid rows (including a shorter last row, e.g. 3 + 1)
     * flatten into a single cell list with `grid.spanCount = 3` and cleared equal-column weights,
     * while styled row frames are not flattened.
     */
    @Test
    fun `flattens neutral perpendicular Figma grid rows for lazy grid and keeps styled rows`() {
        val weightedCell = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true)))),
            children = listOf(text("Cell"))
        )
        val row1 = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(weightedCell, weightedCell, weightedCell)
        )
        val row2 = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(weightedCell)
        )
        val figmaGrid = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(row1, row2)
        )
        val composeGrid = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAZY_GRID,
            grid = alanna.core.ir.GridLayout(
                spanCount = IrValue.Known(3),
                crossAxisSpacing = IrValue.Known(Spacing.Uniform(8f))
            )
        )

        val flattened = flattenFigmaGridRows(figmaGrid, composeGrid, LayoutMatchHints())
        assertEquals(4, flattened.children.size)
        assertEquals(3, flattened.grid?.spanCount?.knownValue())
        assertEquals(Spacing.Uniform(8f), flattened.grid?.crossAxisSpacing?.knownValue())
        assertEquals(true, flattened.children.all { it.constraints.weight == IrValue.Absent })

        val styledRowGrid = figmaGrid.copy(children = listOf(row1.copy(style = StyleProperties(background = shellPaint)), row2))
        assertSame(styledRowGrid, flattenFigmaGridRows(styledRowGrid, composeGrid, LayoutMatchHints()))
    }

    /**
     * Verifies that a synthetic padding wrapper around a Box-aligned text
     * (`Text(Modifier.align(...).padding(top = 4.dp, start = 4.dp))`) unwraps to the text when
     * paired with a design text node, while a non-aligned top-padded wrapper does not.
     */
    @Test
    fun `unwraps synthetic self-aligned padded text wrapper against design text`() {
        val innerText = text("1 Tue")
        val alignedWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            padding = IrValue.Known(PaddingValues(topDp = 4f, startDp = 4f)),
            constraints = SizingConstraints(hasSelfAlignment = true),
            children = listOf(innerText)
        )
        val unalignedWrapper = alignedWrapper.copy(constraints = SizingConstraints())

        assertEquals(innerText, foldSingleChildComposeContainer(alignedWrapper, text("1 Tue")))
        assertSame(unalignedWrapper, foldSingleChildComposeContainer(unalignedWrapper, text("1 Tue")))
    }
}
