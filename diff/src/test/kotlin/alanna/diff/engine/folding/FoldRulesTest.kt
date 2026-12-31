package alanna.diff.engine.folding

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.ScrollBehavior
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * Tests when each rule in `COMPOSE_FOLD_RULES` and `FIGMA_FOLD_RULES` applies, and when it leaves both layers.
 * The values carried over by a fold are tested in [WrapperFoldingTest] and [DesignKitNormalizationTest].
 */
class FoldRulesTest {

    /**
     * An `IconButton` that only adds a touch target is folded into the painted or sized control inside it.
     */
    @ParameterizedTest
    @MethodSource("iconButtonControls")
    fun `folds a transparent icon button into its control`(control: ContainerNode) {
        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(iconButton(control)))

        assertEquals(control.role to control.children, folded.role to folded.children)
    }

    /**
     * An `IconButton` that paints, pads or has a size itself, or that holds a plain `Box`, keeps its layer.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("keptIconButtons")
    fun `keeps an icon button that is more than a touch target`(case: String, button: ContainerNode) {
        assertSame<LayoutNode>(button, foldSingleChildComposeContainer(button), case)
    }

    /** `Column(Modifier.padding(8.dp)) { Row(Modifier.fillMaxWidth()) { ... } }` is drawn as one padded row. */
    @Test
    fun `folds a padded column around a row that fills it`() {
        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(paddedColumn(FILLING_ROW), ROW_LAYOUT))

        assertEquals(
            FILLING_ROW.copy(padding = IrValue.Known(PaddingValues.all(8f))),
            folded
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptPaddedColumns")
    fun `keeps a column around a row`(case: String, column: ContainerNode, design: ContainerNode) {
        assertSame<LayoutNode>(column, foldSingleChildComposeContainer(column, design), case)
    }

    /** `LazyRow { item { Row(spacedBy(8.dp)) { for (...) ... } } }` draws one row of items with 8dp between them. */
    @ParameterizedTest
    @EnumSource(ContainerRole::class, names = ["LAZY_LIST", "LAYOUT"])
    fun `folds a list around the row that holds its loop`(role: ContainerRole) {
        val list = loopRow().copy(role = role, spacing = IrValue.Absent, children = listOf(loopRow()))

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(list))

        assertEquals(loopRow().copy(role = role), folded)
    }

    /** The outer row places the inner one, so its placement along the row is the one that shows. */
    @Test
    fun `keeps the placement of the row around a loop row`() {
        val centered = Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER))
        val outer = loopRow().copy(spacing = IrValue.Absent, alignment = centered, children = listOf(loopRow()))

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(outer))

        assertEquals(centered, folded.alignment)
    }

    /** An inner row that is seen, turns the items or holds more than the loop is a layer of its own. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("ownLoopLayers")
    fun `keeps a list around a row that is a layer of its own`(case: String, inner: ContainerNode) {
        val list = loopRow().copy(role = ContainerRole.LAZY_LIST, children = listOf(inner))

        assertSame<LayoutNode>(list, foldSingleChildComposeContainer(list), case)
    }

    /**
     * A plain frame inside a padded card adds nothing, so its children move up to the card.
     */
    @Test
    fun `folds a neutral inner frame into the frame around it`() {
        val card = frame(PAINT, PaddingValues.all(16f), frame(StyleProperties(), PaddingValues(), TITLE, SUBTITLE))

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(card, column(TITLE, SUBTITLE)))

        assertEquals(listOf<LayoutNode>(TITLE, SUBTITLE), folded.children)
    }

    /**
     * One painted card in a plain frame is the only item of a loop, so the frame pairs with the column around it.
     */
    @Test
    fun `keeps a frame around the only item of a loop`() {
        val card = frame(PAINT, PaddingValues.all(16f), TITLE, SUBTITLE)
        val meals = frame(StyleProperties(), PaddingValues(), card)

        assertSame<LayoutNode>(meals, foldSingleChildFigmaContainer(meals, column(RepeatNode(listOf(card)))))
    }

    /**
     * A plain or sideways loop item is not the card in the design, and a painted column is the card itself.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("columnsWithoutLoopedCard")
    fun `folds a frame around a card that the code does not loop over`(case: String, compose: ContainerNode) {
        val card = frame(PAINT, PaddingValues.all(16f), TITLE, SUBTITLE)
        val list = frame(StyleProperties(), PaddingValues(), card)

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(list, compose), case)

        assertEquals(listOf<LayoutNode>(TITLE, SUBTITLE), folded.children)
    }

    /**
     * An inner frame that paints is a layer of its own, and so is one whose padding would be added to the
     * padding that the outer frame already has.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("ownLayers")
    fun `keeps an inner frame that is a layer of its own`(case: String, inner: ContainerNode) {
        val card = frame(PAINT, PaddingValues.all(16f), inner)

        assertSame<LayoutNode>(card, foldSingleChildFigmaContainer(card, column(TITLE, SUBTITLE)), case)
    }

    /**
     * Two state layers with padding on different edges are folded, so the padding is only counted once.
     */
    @Test
    fun `folds two state layers with padding on different edges`() {
        val button = buttonWithStateLayers(PaddingValues.symmetric(verticalDp = 8f))

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(button, column(TITLE)))

        assertEquals(IrValue.Known(PaddingValues.symmetric(horizontalDp = 16f, verticalDp = 8f)), folded.padding)
    }

    /**
     * Two state layers that draw nothing are only visible as space, so their padding on the same edges is added
     * together, e.g. 16dp + 8dp at the sides is 24dp.
     */
    @Test
    fun `adds the padding of two state layers on the same edges`() {
        val button = buttonWithStateLayers(PaddingValues.symmetric(horizontalDp = 8f))

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(button, column(TITLE)))

        assertEquals(IrValue.Known(PaddingValues.symmetric(horizontalDp = 24f)), folded.padding)
    }

    /**
     * A second layer that paints is visible, so its padding is not added to the state layer around it.
     */
    @Test
    fun `keeps a painted layer inside a state layer`() {
        val button = buttonWithStateLayers(PaddingValues.symmetric(horizontalDp = 8f), innerStyle = PAINT)

        assertSame<LayoutNode>(button, foldSingleChildFigmaContainer(button, column(TITLE)))
    }

    /** A frame inside the state layer that draws nothing does not hide the text, e.g. `State layer > Contents > Text`. */
    @Test
    fun `folds a state layer around a text in an unpainted frame`() {
        val textFrame = frame(StyleProperties(), PaddingValues(), TITLE).copy(direction = IrValue.Unknown("No Auto Layout"))
        val stateLayer = frame(StyleProperties(), PaddingValues.symmetric(horizontalDp = 16f), textFrame)
        val button = frame(PAINT, PaddingValues(), stateLayer)

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(button, column(TITLE)))

        assertEquals(IrValue.Known(PaddingValues.symmetric(horizontalDp = 16f)), folded.padding)
    }

    /**
     * A state layer that repeats the button's corner radius is folded when the design says it draws nothing, and
     * kept when it is visible.
     */
    @ParameterizedTest(name = "drawsNothing={0}")
    @ValueSource(booleans = [true, false])
    fun `folds a rounded state layer only when it draws nothing`(drawsNothing: Boolean) {
        val rounded = StyleProperties(cornerRadius = IrValue.Known(CornerRadius.all(16f)))
        val stateLayer = frame(rounded, PaddingValues.all(16f), TITLE, SUBTITLE).copy(id = "layer")
        val button = frame(PAINT, PaddingValues(), stateLayer)
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "layer" to DesignSectionHints(null, isUndecoratedFrame = false, drawsNothing = drawsNothing)
            )
        )

        val folded = assertIs<ContainerNode>(foldSingleChildFigmaContainer(button, column(TITLE, SUBTITLE), hints))

        assertEquals(if (drawsNothing) listOf(TITLE, SUBTITLE) else listOf(stateLayer), folded.children)
    }

    /**
     * The design is folded against the folded Compose node, so a padded box around a text and an unstyled
     * design frame around the same text both become the text.
     */
    @Test
    fun `prepareCandidatePair folds the wrappers on both sides`() {
        val box = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.LAYOUT,
            children = listOf(TITLE)
        )
        val design = frame(StyleProperties(), PaddingValues(), frame(StyleProperties(), PaddingValues(), SUBTITLE))

        // Compose is only unwrapped to its text when the design node is a text.
        assertEquals(CandidatePair(SUBTITLE, TITLE), prepareCandidatePair(SUBTITLE, box, LayoutMatchHints()))
        assertEquals(CandidatePair(SUBTITLE, TITLE), prepareCandidatePair(design, TITLE, LayoutMatchHints()))
    }

    companion object {
        private val PAINT = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#F9F9F9"))))
        private val TITLE = TextNode("Title", IrValue.Known(16f))
        private val SUBTITLE = TextNode("Subtitle", IrValue.Known(14f))
        private val FIXED_SIZE = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FIXED(32f)),
            vertical = IrValue.Known(SizingRule.FIXED(32f))
        )
        private val ROW_LAYOUT = layout(LayoutDirection.HORIZONTAL)
        private val COLUMN_LAYOUT = layout(LayoutDirection.VERTICAL)

        private fun layout(direction: LayoutDirection) = ContainerNode(
            IrValue.Known(direction), children = listOf(TITLE, SUBTITLE), role = ContainerRole.LAYOUT
        )

        private fun paddedBox(content: ContainerNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            padding = IrValue.Known(PaddingValues.all(8f)),
            children = listOf(content),
            role = ContainerRole.LAYOUT
        )

        private val FILLING_ROW =
            ROW_LAYOUT.copy(constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FILL())))

        private fun paddedColumn(content: ContainerNode) =
            paddedBox(content).copy(direction = IrValue.Known(LayoutDirection.VERTICAL))

        /** Columns that can place the row, or that the design draws as a layer of its own. */
        @JvmStatic
        fun keptPaddedColumns(): List<Arguments> = listOf(
            arguments("design with a column", paddedColumn(FILLING_ROW), COLUMN_LAYOUT),
            arguments("row that does not fill the width", paddedColumn(ROW_LAYOUT), ROW_LAYOUT),
            arguments("column with a height", paddedColumn(FILLING_ROW).copy(constraints = FIXED_SIZE), ROW_LAYOUT),
            arguments("painted row", paddedColumn(FILLING_ROW.copy(style = PAINT)), ROW_LAYOUT)
        )

        @JvmStatic
        fun keptPaddedBoxes(): List<Arguments> = listOf(
            arguments("design in another direction", paddedBox(ROW_LAYOUT), COLUMN_LAYOUT),
            arguments("box with an unread modifier", paddedBox(ROW_LAYOUT).copy(hasUnreadModifier = true), ROW_LAYOUT),
            arguments("painted layout", paddedBox(ROW_LAYOUT.copy(style = PAINT)), ROW_LAYOUT)
        )

        private fun frame(style: StyleProperties, padding: PaddingValues, vararg children: LayoutNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            style = style,
            padding = IrValue.Known(padding),
            children = children.toList()
        )

        private fun column(vararg children: LayoutNode) = frame(StyleProperties(), PaddingValues(), *children)

        /** Builds `Button(painted) > State-layer(16dp sides) > Content([innerPadding], [innerStyle]) > Text`. */
        private fun buttonWithStateLayers(
            innerPadding: PaddingValues,
            innerStyle: StyleProperties = StyleProperties()
        ) = frame(
            PAINT,
            PaddingValues(),
            frame(
                StyleProperties(),
                PaddingValues.symmetric(horizontalDp = 16f),
                frame(innerStyle, innerPadding, TITLE)
            )
        )

        private fun control(style: StyleProperties = StyleProperties(), constraints: SizingConstraints = SizingConstraints()) =
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.STACK),
                role = ContainerRole.LAYOUT,
                style = style,
                constraints = constraints,
                children = listOf(LeafNode(LeafKind.ICON))
            )

        private fun iconButton(control: ContainerNode) = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.ICON_BUTTON,
            children = listOf(control)
        )

        @JvmStatic
        fun iconButtonControls(): List<Arguments> =
            listOf(arguments(control(style = PAINT)), arguments(control(constraints = FIXED_SIZE)))

        @JvmStatic
        fun keptIconButtons(): List<Arguments> {
            val button = iconButton(control(style = PAINT))
            return listOf(
                arguments("painted button", button.copy(style = PAINT)),
                arguments("padded button", button.copy(padding = IrValue.Known(PaddingValues.all(4f)))),
                arguments("sized button", button.copy(constraints = FIXED_SIZE)),
                arguments("plain content", iconButton(control()))
            )
        }

        private fun loopRow() = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            role = ContainerRole.LAYOUT,
            spacing = IrValue.Known(Spacing.Uniform(8f)),
            children = listOf(RepeatNode(listOf(TITLE)))
        )

        @JvmStatic
        fun ownLoopLayers(): List<Arguments> = listOf(
            arguments("painted", loopRow().copy(style = PAINT)),
            arguments("padded", loopRow().copy(padding = IrValue.Known(PaddingValues.all(8f)))),
            arguments("other direction", loopRow().copy(direction = IrValue.Known(LayoutDirection.VERTICAL))),
            arguments("text beside the loop", loopRow().copy(children = listOf(SUBTITLE, RepeatNode(listOf(TITLE))))),
            arguments("optional", loopRow().copy(isOptional = true))
        )

        @JvmStatic
        fun ownLayers(): List<Arguments> = listOf(
            arguments("painted frame", frame(PAINT, PaddingValues(), TITLE, SUBTITLE)),
            arguments("padded frame in a padded card", frame(StyleProperties(), PaddingValues.all(8f), TITLE, SUBTITLE))
        )

        /** Columns with a loop, where the loop's item is not the painted card in the design. */
        @JvmStatic
        fun columnsWithoutLoopedCard(): List<Arguments> {
            val card = frame(PAINT, PaddingValues.all(16f), TITLE, SUBTITLE)
            return listOf(
                arguments("plain item", column(RepeatNode(listOf(card.copy(style = StyleProperties()))))),
                arguments("sideways item", column(RepeatNode(listOf(card.copy(direction = IrValue.Known(LayoutDirection.HORIZONTAL)))))),
                arguments("painted column", column(RepeatNode(listOf(card))).copy(style = PAINT))
            )
        }
    }

    /**
     * Verifies that a transparent text button unwraps to its sole text child when paired with a
     * design text node, while a decorated text button is kept intact.
     */
    @ParameterizedTest(name = "decorated={0} unwraps={1}")
    @org.junit.jupiter.params.provider.CsvSource("false, true", "true, false")
    fun `unwraps only transparent text button against a design text node`(
        decorated: Boolean,
        expectedUnwrapped: Boolean
    ) {
        val label = TextNode(text = "OK", fontSizeSp = IrValue.Known(14f))
        val button = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            role = ContainerRole.TEXT_BUTTON,
            style = if (decorated) PAINT else StyleProperties(),
            children = listOf(label)
        )

        val folded = foldSingleChildComposeContainer(button, figma = label)

        assertEquals(expectedUnwrapped, folded is TextNode)
    }

    /**
     * Verifies that an undecorated stack holding one text and a conditional branch with an empty
     * alternative unwraps to the text against a design text node, while a required sibling prevents it.
     */
    @ParameterizedTest(name = "hasEmptyAlternative={0} unwraps={1}")
    @org.junit.jupiter.params.provider.CsvSource("true, true", "false, false")
    fun `unwraps undecorated stack with text and optional choice branch against design text`(
        hasEmptyAlternative: Boolean,
        expectedUnwrapped: Boolean
    ) {
        val label = TextNode(text = "Save", fontSizeSp = IrValue.Known(14f))
        val spinner = LeafNode(kind = LeafKind.CONTROL)
        val conditional = ChoiceNode(
            branches = if (hasEmptyAlternative) {
                listOf(ChoiceBranch(listOf(spinner)), ChoiceBranch(emptyList()))
            } else {
                listOf(ChoiceBranch(listOf(spinner)))
            }
        )
        val box = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.LAYOUT,
            children = listOf(label, conditional)
        )

        val folded = foldSingleChildComposeContainer(box, figma = label)

        assertEquals(expectedUnwrapped, folded is TextNode)
    }

    /**
     * Verifies that an overlay `Surface` (such as `Dialog { Surface { Column(...) } }`) folds its
     * unstyled layout body while preserving `isOverlay = true`, whereas a scrollable surface does not fold.
     */
    @ParameterizedTest(name = "scrollable={0} folds={1}")
    @org.junit.jupiter.params.provider.CsvSource("false, true", "true, false")
    fun `folds overlay Surface with unstyled layout body while preserving overlay flag`(
        scrollable: Boolean,
        expectedFolded: Boolean
    ) {
        val body = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            role = ContainerRole.LAYOUT,
            padding = IrValue.Known(PaddingValues.all(24f)),
            children = listOf(TITLE, SUBTITLE)
        )
        val surface = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = ContainerRole.SURFACE,
            style = PAINT,
            isOverlay = true,
            scroll = if (scrollable) ScrollBehavior() else null,
            children = listOf(body)
        )

        val folded = foldSingleChildComposeContainer(surface) as ContainerNode

        assertEquals(true, folded.isOverlay)
        assertEquals(if (expectedFolded) 2 else 1, folded.children.size)
    }

    /**
     * Verifies that a transparent icon button unwraps to its sole icon child against a smaller design
     * icon frame, while preserving the wrapper against a full touch-target frame, explicit size modifier,
     * or decorated container.
     */
    @ParameterizedTest(name = "figmaSize={0}dp, explicitSize={1}, decorated={2} -> unwraps={3}")
    @org.junit.jupiter.params.provider.CsvSource(
        "24, false, false, true",
        "48, false, false, false",
        "24, true,  false, false",
        "24, false, true,  false"
    )
    fun `unwraps transparent icon button only against smaller design icon frame`(
        figmaSizeDp: Float,
        explicitSizeModifier: Boolean,
        decorated: Boolean,
        expectedUnwrapped: Boolean
    ) {
        val icon = LeafNode(
            kind = LeafKind.ICON,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                vertical = IrValue.Known(SizingRule.FIXED(24f))
            )
        )
        val location = if (explicitSizeModifier) SourceLocation("Screen.kt", 10, 5) else null
        val button = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            role = ContainerRole.ICON_BUTTON,
            style = if (decorated) PAINT else StyleProperties(),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(48f)),
                vertical = IrValue.Known(SizingRule.FIXED(48f)),
                widthLocation = location,
                heightLocation = location
            ),
            children = listOf(icon)
        )
        val figma = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(figmaSizeDp)),
                vertical = IrValue.Known(SizingRule.FIXED(figmaSizeDp))
            ),
            children = listOf(LeafNode(kind = LeafKind.ICON))
        )

        val folded = foldSingleChildComposeContainer(button, figma = figma)

        assertEquals(expectedUnwrapped, folded is LeafNode)
    }

    /** `Row { if (canEdit) Icon(...); Icon(...) }` is one icon when the design only draws one. */
    @ParameterizedTest(name = "extra {0}, optional {1} -> unwraps {2}")
    @org.junit.jupiter.params.provider.CsvSource("ICON, true, true", "ICON, false, false", "TEXT, true, false")
    fun `unwraps a row with one required icon when its optional children are icons`(
        extra: String,
        isOptional: Boolean,
        expectedUnwrapped: Boolean
    ) {
        val icon = LeafNode(kind = LeafKind.ICON, name = "Arrow")
        val shown = if (extra == "ICON") LeafNode(kind = LeafKind.ICON, name = "Edit") else TextNode("Edit", IrValue.Absent)
        val branches = listOfNotNull(ChoiceBranch(listOf(shown)), ChoiceBranch(emptyList()).takeIf { isOptional })
        val row = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(ChoiceNode(branches), icon))

        val folded = foldSingleChildComposeContainer(row, figma = LeafNode(kind = LeafKind.ICON))

        assertSame(if (expectedUnwrapped) icon else row, folded)
    }

    /** `Box { if (isEditing) TextField(...) else Text(name) }` is the text when the design draws a text. */
    @ParameterizedTest(name = "{0} with {1} text branch(es) -> unwraps {2}")
    @org.junit.jupiter.params.provider.CsvSource("STACK, 1, true", "STACK, 2, false", "HORIZONTAL, 1, false")
    fun `unwraps a box around a condition with one text branch`(
        direction: LayoutDirection,
        textBranches: Int,
        expectedUnwrapped: Boolean
    ) {
        val name = TextNode("name", IrValue.Known(24f))
        val field = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), style = PAINT)
        val texts = List(textBranches) { ChoiceBranch(listOf(name.copy(text = "name$it"))) }
        val box = ContainerNode(
            IrValue.Known(direction),
            role = ContainerRole.LAYOUT,
            children = listOf(ChoiceNode(listOf(ChoiceBranch(listOf(field))) + texts))
        )

        val folded = foldSingleChildComposeContainer(box, figma = TextNode("Curry", IrValue.Known(24f)))

        assertEquals(expectedUnwrapped, folded is TextNode)
    }

    /**
     * Verifies that an undecorated stack holding an icon and a conditional badge branch unwraps to
     * the icon against a design icon target, while an unconditional badge prevents unwrapping.
     */
    @ParameterizedTest(name = "hasEmptyBadgeBranch={0} -> unwraps={1}")
    @org.junit.jupiter.params.provider.CsvSource("true, true", "false, false")
    fun `unwraps undecorated stack with icon and conditional badge against design icon`(
        hasEmptyBadgeBranch: Boolean,
        expectedUnwrapped: Boolean
    ) {
        val icon = LeafNode(kind = LeafKind.ICON)
        val badge = ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), style = PAINT)
        val badgeSlot = ChoiceNode(
            branches = if (hasEmptyBadgeBranch) {
                listOf(ChoiceBranch(listOf(badge)), ChoiceBranch(emptyList()))
            } else {
                listOf(ChoiceBranch(listOf(badge)))
            }
        )
        val badgedBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            children = listOf(icon, badgeSlot)
        )

        val folded = foldSingleChildComposeContainer(badgedBox, figma = icon)

        assertEquals(expectedUnwrapped, folded is LeafNode)
    }

    /**
     * A surface around one text with its own padding is drawn as one padded frame. Two texts, or a plain styled
     * `Box` instead of a surface, are not that case.
     */
    @ParameterizedTest(name = "role={0} texts={1} folds={2}")
    @org.junit.jupiter.params.provider.CsvSource("SURFACE, 1, true", "SURFACE, 2, false", "LAYOUT, 1, false")
    fun `folds a surface with one padded text`(role: ContainerRole, textCount: Int, expectedFolded: Boolean) {
        val padding = IrValue.Known(PaddingValues.all(8f))
        val paddedText = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            padding = padding,
            children = listOf(TITLE, SUBTITLE).take(textCount)
        )
        val outer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            role = role,
            style = PAINT,
            children = listOf(paddedText)
        )

        val folded = foldSingleChildComposeContainer(outer) as ContainerNode

        assertEquals(expectedFolded, folded.padding == padding && folded.style == PAINT)
    }

    /**
     * `Box(Modifier.padding(8.dp)) { Row { ... } }` is drawn as one padded frame. The box can also be a wrapper
     * without a role, such as `BoxWithConstraints`.
     */
    @ParameterizedTest(name = "role={0}")
    @org.junit.jupiter.params.provider.CsvSource("LAYOUT", "''")
    fun `folds a padded box into the layout inside it`(roleName: String) {
        val box = paddedBox(ROW_LAYOUT).copy(role = ContainerRole.entries.firstOrNull { it.name == roleName })

        val folded = foldSingleChildComposeContainer(box, figma = ROW_LAYOUT) as ContainerNode

        assertEquals(LayoutDirection.HORIZONTAL to box.padding, folded.direction.knownValue() to folded.padding)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keptPaddedBoxes")
    fun `keeps a padded box that is a layer of its own`(case: String, box: ContainerNode, design: ContainerNode) {
        assertSame(box, foldSingleChildComposeContainer(box, figma = design), case)
    }

    /** A component such as `ListItem` with `[Column, optional Badge]` drawn without the badge still has two layers. */
    @Test
    fun `keeps the design row when the code has an optional part beside the column`() {
        val row = ROW_LAYOUT.copy(padding = IrValue.Known(PaddingValues.all(8f)))
        val design = row.copy(children = listOf(COLUMN_LAYOUT))
        val compose = row.copy(role = null, children = listOf(COLUMN_LAYOUT, TITLE.copy(isOptional = true)))

        assertSame(design, foldSingleChildFigmaContainer(design, compose))
    }

    /** Without the row in the code, the design's row around the column adds nothing. */
    @Test
    fun `folds the design row when the code only has the column`() {
        val design = ROW_LAYOUT.copy(children = listOf(COLUMN_LAYOUT))

        val folded = foldSingleChildFigmaContainer(design, COLUMN_LAYOUT) as ContainerNode

        assertEquals(COLUMN_LAYOUT.children, folded.children)
    }
}
