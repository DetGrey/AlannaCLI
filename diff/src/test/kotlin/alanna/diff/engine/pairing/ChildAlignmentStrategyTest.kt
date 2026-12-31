package alanna.diff.engine.pairing

import alanna.core.ir.Alignment
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.DesignBounds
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
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
import alanna.diff.engine.folding.foldSingleChildComposeContainer
import alanna.diff.engine.folding.normalizeFigmaIconBoxContainer
import alanna.diff.engine.folding.unwrapUnstyledFigmaLeafWrapper
import alanna.diff.shared.contentAboveBackdrop
import alanna.diff.shared.drawsNothing
import alanna.diff.shared.isBackdropLayer
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Tests sibling-level alignment independently of traversal and diagnostic formatting.
 */
class ChildAlignmentStrategyTest {
    private val strategy = SequentialChildAlignmentStrategy()

    /** Keeps differently oriented groups paired only when their fixed label and icon identify the pair. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `uses a template prefix and graphic to identify a direction change`(sharedLabel: Boolean) {
        val label = if (sharedLabel) "Potential deals: 35" else "Current balance: 35"
        val template = TextNode("Potential deals: \$amount", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION)
        val icon = LeafNode(kind = LeafKind.ICON)
        val figma = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(icon, TextNode(label, IrValue.Absent)))
        val compose = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(icon, template))
        val hints = ComposeMatchHintsBuilder().apply { recordTextPrefix(template.text, "Potential deals: ") }

        val result = strategy.alignWithMetadata(
            figmaChildren = listOf(figma),
            composeChildren = listOf(compose),
            figmaDirection = IrValue.Known(LayoutDirection.VERTICAL),
            matchHints = LayoutMatchHints(compose = hints.build())
        )

        assertEquals(sharedLabel, result.steps.any { it is ChildAlignmentStep.MatchedPair })
    }

    /** Fixed words anchor the deals label after a leading icon-to-text difference. */
    @ParameterizedTest
    @ValueSource(strings = ["4", "12"])
    fun `aligns an interpolated label without pulling in the preceding icon`(count: String) {
        val symbol = TextNode("New", IrValue.Known(14f))
        val symbolFrame = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(symbol))
        val label = TextNode("$count deals found", IrValue.Known(14f))
        val icon = LeafNode(kind = LeafKind.ICON)
        val template = TextNode("\$deals deals found", IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION)
        val review = TextNode("Review", IrValue.Known(14f))
        val hints = ComposeMatchHintsBuilder().apply { recordTextSuffix(template.text, " deals found") }

        val aligned = strategy.alignWithMetadata(
            figmaChildren = listOf(symbolFrame, label, review),
            composeChildren = listOf(icon, template, review),
            figmaDirection = IrValue.Known(LayoutDirection.HORIZONTAL),
            matchHints = LayoutMatchHints(compose = hints.build())
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedFigma(symbol),
                ChildAlignmentStep.UnmatchedCompose(icon),
                ChildAlignmentStep.MatchedPair(label, template),
                ChildAlignmentStep.MatchedPair(review, review)
            ),
            aligned.steps
        )
    }

    /** Treats the centered Box as the content layout of the Material surface. */
    @Test
    fun `folds centered Box inside a Surface without losing its icon placement`() {
        val icon = LeafNode(kind = LeafKind.ICON)
        val box = ContainerNode(
            name = "Box", role = ContainerRole.LAYOUT,
            direction = IrValue.Known(LayoutDirection.STACK),
            alignment = Alignment(IrValue.Known(PrimaryAlignment.CENTER), IrValue.Known(CounterAlignment.CENTER)),
            children = listOf(icon)
        )
        val surface = ContainerNode(name = "Surface", role = ContainerRole.SURFACE, direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(box))

        val folded = assertIs<ContainerNode>(foldSingleChildComposeContainer(surface))

        assertEquals(box.copy(name = "Surface", role = ContainerRole.SURFACE), folded)
    }
    /**
     * Verifies that one extra sibling does not shift subsequent same-type pairs.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("semanticCases")
    fun `realigns same type siblings using their direct signals`(
        signal: String,
        figma: LayoutNode,
        extra: LayoutNode,
        matched: LayoutNode
    ) {
        val tail = TextNode("Footer", IrValue.Known(14f))

        val steps = strategy.align(listOf(figma, tail), listOf(extra, matched, tail))

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedCompose(extra),
                ChildAlignmentStep.MatchedPair(figma, matched),
                ChildAlignmentStep.MatchedPair(tail, tail)
            ),
            steps,
            signal
        )
    }

    /**
     * Verifies that a stronger Figma neighbor identifies a missing Compose sibling.
     */
    @Test
    fun `realigns after a missing middle text node`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val subtitle = title.copy(text = "Subtitle")
        val save = title.copy(text = "Save")

        val steps = strategy.align(listOf(title, subtitle, save), listOf(title, save))

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(title, title),
                ChildAlignmentStep.UnmatchedFigma(subtitle),
                ChildAlignmentStep.MatchedPair(save, save)
            ),
            steps
        )
    }

    /**
     * Verifies that equal-strength neighbors preserve compatible positions.
     */
    @Test
    fun `keeps position when both lookahead matches are equally strong`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val save = title.copy(text = "Save")

        val steps = strategy.align(listOf(title, save), listOf(save, title))

        assertEquals(
            listOf(ChildAlignmentStep.MatchedPair(title, save), ChildAlignmentStep.MatchedPair(save, title)),
            steps
        )
    }

    /**
     * Verifies that an incompatible pair without positional support produces two unmatched steps.
     */
    @Test
    fun `reports unmatched nodes when incompatible positions have no supporting neighbor`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val image = LeafNode(LeafKind.IMAGE)
        val icon = LeafNode(LeafKind.ICON)
        val card = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL))

        val steps = strategy.align(listOf(title, image), listOf(icon, card))

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedFigma(title),
                ChildAlignmentStep.UnmatchedCompose(icon),
                ChildAlignmentStep.TypeMismatch(image, card)
            ),
            steps
        )
    }

    /**
     * Verifies that an optional node with contradictory text does not consume the Figma position.
     */
    @Test
    fun `skips an optional text node that names a different element`() {
        val save = TextNode("Save", IrValue.Known(14f), name = "Label")
        val help = save.copy(text = "Help", isOptional = true)

        val steps = strategy.align(listOf(save), listOf(help))

        assertEquals(
            listOf(ChildAlignmentStep.SkippedOptionalCompose(help), ChildAlignmentStep.UnmatchedFigma(save)),
            steps
        )
    }

    /**
     * Verifies that matching optional text and text with unavailable content can both be paired.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `matches an optional sibling with matching or unresolved text`(literal: Boolean) {
        val title = TextNode("Screen Title", IrValue.Known(14f))
        val compose = if (literal) {
            title.copy(text = " screen title ", isOptional = true)
        } else {
            title.copy(text = "screenTitle", textSourceKind = TextSourceKind.EXPRESSION, isOptional = true)
        }

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(title, compose)), strategy.align(listOf(title), listOf(compose)))
    }

    /**
     * Verifies that a pending control node cannot supply a lookahead candidate before it is resolved.
     */
    @Test
    fun `does not use an unexpanded choice as a lookahead sibling`() {
        val title = TextNode("Title", IrValue.Known(14f))
        val help = title.copy(text = "Help")
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(title)), ChoiceBranch(emptyList())))

        val steps = strategy.align(listOf(title), listOf(help, choice))

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(title, help)), steps)
    }

    /**
     * Verifies that a wide list of choices and repeats reserves the remaining required slots.
     */
    @Test
    fun `aligns wide lists of choices and repeats without losing later siblings`() {
        val icon = LeafNode(LeafKind.ICON)
        val label = TextNode("Item", IrValue.Known(14f))
        val repeat = RepeatNode(listOf(icon), count = IrValue.Known(1))
        val choice = ChoiceNode(listOf(ChoiceBranch(listOf(label))))
        val repetitions = 10_000
        val figma = List(repetitions * 2) { if (it % 2 == 0) icon else label }
        val compose = List(repetitions * 2) { if (it % 2 == 0) repeat else choice }

        val steps = strategy.align(figma, compose)

        val expected = List(repetitions * 2) {
            if (it % 2 == 0) ChildAlignmentStep.MatchedRepeat(repeat, listOf(listOf(icon)))
            else ChildAlignmentStep.MatchedPair(label, label)
        }
        assertEquals(expected, steps)
    }

    /**
     * Verifies that non-visual residual Spacer leaves are ignored during alignment so they
     * never produce EXTRA_NODE_WARNING or shift adjacent siblings.
     */
    @Test
    fun `ignores residual Spacer leaves without emitting extra node steps`() {
        val title = TextNode("Header", IrValue.Known(16f))
        val spacer = LeafNode(LeafKind.SPACER, name = "Spacer")
        val footer = TextNode("Footer", IrValue.Known(14f))

        val steps = strategy.align(
            figmaChildren = listOf(title, footer),
            composeChildren = listOf(spacer, title, spacer, footer),
            figmaDirection = IrValue.Known(LayoutDirection.VERTICAL)
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(title, title),
                ChildAlignmentStep.MatchedPair(footer, footer)
            ),
            steps
        )
    }

    /**
     * Verifies that Auto Layout sequential alignment refuses to pair incompatible containers
     * with different directions and zero shared text, preventing cascading child errors.
     */
    @Test
    fun `prevents blind container pairing on incompatible Auto Layout directions`() {
        val figmaTopNav = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Top Navigation",
            children = listOf(TextNode("Choose Seats", IrValue.Known(18f)))
        )
        val composeScrollCol = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(
                TextNode("Screen", IrValue.Known(14f)),
                TextNode("Seats", IrValue.Known(14f)),
                TextNode("Buy", IrValue.Known(14f))
            )
        )

        val steps = strategy.align(
            figmaChildren = listOf(figmaTopNav),
            composeChildren = listOf(composeScrollCol),
            figmaDirection = IrValue.Known(LayoutDirection.VERTICAL)
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedFigma(figmaTopNav),
                ChildAlignmentStep.UnmatchedCompose(composeScrollCol)
            ),
            steps
        )
    }

    /**
     * Verifies that non-AutoLayout Figma frames (Unknown direction) match z-ordered sections
     * deterministically by semantic overlap without pairing a content column with a background leaf wrapper.
     */
    @Test
    fun `aligns z-ordered siblings in non-AutoLayout frames without pairing content Column with BG`() {
        val figmaBg = ContainerNode(
            direction = IrValue.Unknown(),
            name = "BG",
            children = listOf(LeafNode(LeafKind.IMAGE, name = "Rectangle 474"))
        )
        val figmaTopNav = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Top Navigation",
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)))
        )
        val composeTopBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)))
        )
        val composeContentCol = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(
                TextNode("Catalog", IrValue.Known(16f)),
                TextNode("Items", IrValue.Known(14f)),
                TextNode("Bottom", IrValue.Known(14f))
            )
        )

        val steps = strategy.align(
            figmaChildren = listOf(figmaBg, figmaTopNav),
            composeChildren = listOf(composeContentCol, composeTopBar),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedCompose(composeContentCol),
                ChildAlignmentStep.MatchedPair(figmaTopNav, composeTopBar),
                ChildAlignmentStep.UnmatchedFigma(figmaBg)
            ),
            steps
        )
    }

    /**
     * Verifies that non-AutoLayout Figma frames unwrap nested multi-section Compose wrappers
     * (e.g. scroll Column -> LazyVerticalStaggeredGrid) up to 2 levels when inner children match Figma siblings.
     */
    @Test
    fun `unwraps nested Compose scroll and lazy wrappers in non-AutoLayout frames`() {
        val topNav = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Top Navigation",
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)))
        )
        val categories = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Categories",
            children = listOf(TextNode("Road", IrValue.Known(14f)))
        )
        val promoCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Top Card",
            children = listOf(TextNode("30% Off", IrValue.Known(16f)))
        )
        val items = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Items",
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(TextNode("Bike A", IrValue.Known(14f)))),
                ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(TextNode("Bike B", IrValue.Known(14f))))
            )
        )
        val repeatProducts = RepeatNode(
            nodes = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), children = listOf(TextNode("Bike", IrValue.Known(14f))))
            ),
            count = IrValue.Unknown("dynamic")
        )
        val bottomBar = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Tab Bar",
            children = listOf(TextNode("Discover", IrValue.Known(12f)))
        )

        val gridWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyVerticalStaggeredGrid", role = ContainerRole.LAZY_GRID,
            children = listOf(promoCard, categories, repeatProducts)
        )
        val scrollWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            scroll = ScrollBehavior(),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(topNav, gridWrapper)
        )

        val result = strategy.alignWithMetadata(
            figmaChildren = listOf(categories, items, promoCard, topNav, bottomBar),
            composeChildren = listOf(scrollWrapper, bottomBar),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertTrue(result.unwrappedComposeWrappers)
        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(topNav, topNav),
                ChildAlignmentStep.MatchedPair(promoCard, promoCard),
                ChildAlignmentStep.MatchedPair(categories, categories),
                ChildAlignmentStep.MatchedPair(items, repeatProducts),
                ChildAlignmentStep.MatchedPair(bottomBar, bottomBar)
            ),
            result.steps
        )
    }

    /**
     * Verifies fallback unwrapping of a single-section wrapper container (e.g. top-bar padding Column
     * wrapping only Spacer + TopBar) against a remaining unmatched Figma section.
     */
    @Test
    fun `unwraps remaining single-section wrapper when an inner child matches a leftover Figma sibling`() {
        val topNav = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Top Navigation",
            children = listOf(TextNode("My Shopping Cart", IrValue.Known(18f)))
        )
        val innerRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(TextNode("My Shopping Cart", IrValue.Known(18f)))
        )
        val singleChildWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(LeafNode(LeafKind.SPACER, name = "Spacer"), innerRow)
        )
        val footer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Footer",
            children = listOf(TextNode("Checkout", IrValue.Known(16f)))
        )

        val result = strategy.alignWithMetadata(
            figmaChildren = listOf(topNav, footer),
            composeChildren = listOf(singleChildWrapper, footer),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertTrue(result.unwrappedComposeWrappers)
        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(topNav, innerRow),
                ChildAlignmentStep.MatchedPair(footer, footer)
            ),
            result.steps
        )
    }

    /**
     * Verifies that standard Compose Canvas pairs with pure graphic Figma containers in non-AutoLayout
     * frames, while refusing to pair Canvas with a container holding TextNodes.
     */
    @Test
    fun `pairs Canvas with pure graphic Figma container but skips containers holding text`() {
        val pureGraphicGroup = ContainerNode(
            direction = IrValue.Unknown(),
            name = "BG",
            children = listOf(
                LeafNode(LeafKind.IMAGE, name = "Ellipse 1"),
                LeafNode(LeafKind.IMAGE, name = "Ellipse 2")
            )
        )
        val textGroup = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Banner",
            children = listOf(
                LeafNode(LeafKind.IMAGE, name = "Shape"),
                TextNode("Sale", IrValue.Known(14f))
            )
        )
        val canvas = LeafNode(LeafKind.GENERIC, name = "Canvas", isFreeDrawing = true)

        val matchedSteps = strategy.align(
            figmaChildren = listOf(textGroup, pureGraphicGroup),
            composeChildren = listOf(canvas),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )
        val textOnlySteps = strategy.align(
            figmaChildren = listOf(textGroup),
            composeChildren = listOf(canvas),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(pureGraphicGroup, canvas),
                ChildAlignmentStep.UnmatchedFigma(textGroup)
            ),
            matchedSteps
        )
        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedCompose(canvas),
                ChildAlignmentStep.UnmatchedFigma(textGroup)
            ),
            textOnlySteps
        )
    }

    /**
     * Verifies that Auto Layout frames (Known direction) do not use the free-layout unwrapping of
     * Compose wrapper containers. Opening a plain container in order is tested separately.
     */
    @Test
    fun `does not flag unwrapped Compose wrappers on Auto Layout frames`() {
        val header = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Header",
            children = listOf(TextNode("Title", IrValue.Known(16f)))
        )
        val footer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Footer",
            children = listOf(TextNode("Action", IrValue.Known(16f)))
        )
        val wrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(header, footer)
        )

        val result = strategy.alignWithMetadata(
            figmaChildren = listOf(header, footer),
            composeChildren = listOf(wrapper),
            figmaDirection = IrValue.Known(LayoutDirection.VERTICAL)
        )

        assertFalse(result.unwrappedComposeWrappers)
    }

    /**
     * Verifies that an empty decorative dot RepeatNode does not claim a multi-child text-bearing
     * Figma container (such as Mobile Tickets) inside a non-AutoLayout screen.
     */
    @Test
    fun `prevents empty dot repeat from claiming multi-child text container`() {
        val mobileTicketCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(LeafNode(LeafKind.IMAGE), TextNode("Dune Part Two", IrValue.Known(16f)))
        )
        val mobileTickets = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Mobile Tickets",
            children = listOf(mobileTicketCard, mobileTicketCard.copy(), mobileTicketCard.copy())
        )
        val emptyDotRepeat = RepeatNode(
            nodes = listOf(ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), children = emptyList())),
            count = IrValue.Unknown("dynamic")
        )

        val steps = strategy.align(
            figmaChildren = listOf(mobileTickets),
            composeChildren = listOf(emptyDotRepeat),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedRepeat(emptyDotRepeat, emptyList()),
                ChildAlignmentStep.UnmatchedFigma(mobileTickets)
            ),
            steps
        )
    }

    /**
     * Verifies that wrapped RepeatNode matching ranks containers by structural item similarity rather
     * than raw child count so product cards prefer Products over a larger Categories container.
     */
    @Test
    fun `prefers structurally matching product container over larger category container for RepeatNode`() {
        val categories = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Categories",
            children = List(5) {
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    children = listOf(LeafNode(LeafKind.ICON), TextNode("Cat $it", IrValue.Known(12f)))
                )
            }
        )
        val products = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Products",
            children = List(3) {
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(
                        LeafNode(LeafKind.IMAGE),
                        TextNode("Bike $it", IrValue.Known(14f)),
                        TextNode("$999", IrValue.Known(12f))
                    )
                )
            }
        )
        val productCardRepeat = RepeatNode(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.VERTICAL),
                    children = listOf(
                        LeafNode(LeafKind.IMAGE),
                        TextNode("title", textSourceKind = TextSourceKind.EXPRESSION, fontSizeSp = IrValue.Known(14f)),
                        TextNode("price", textSourceKind = TextSourceKind.EXPRESSION, fontSizeSp = IrValue.Known(12f))
                    )
                )
            ),
            count = IrValue.Unknown("dynamic")
        )

        val steps = strategy.align(
            figmaChildren = listOf(categories, products),
            composeChildren = listOf(productCardRepeat),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(products, productCardRepeat),
                ChildAlignmentStep.UnmatchedFigma(categories)
            ),
            steps
        )
    }

    /**
     * Verifies that flat-sibling RepeatNode fallback stops before swallowing unrelated sections
     * whose layout direction and structure fall below the repeat item similarity threshold.
     */
    @Test
    fun `prevents flat-sibling repeat fallback from swallowing unrelated vertical sections`() {
        val bottomCard = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Bottom Card",
            children = listOf(
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(TextNode("Date", IrValue.Known(12f)))),
                LeafNode(LeafKind.IMAGE),
                TextNode("Total", IrValue.Known(16f)),
                ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(TextNode("Buy", IrValue.Known(14f))))
            )
        )
        val seatLegendRepeat = RepeatNode(
            nodes = listOf(
                ContainerNode(
                    direction = IrValue.Known(LayoutDirection.HORIZONTAL),
                    children = listOf(
                        ContainerNode(direction = IrValue.Known(LayoutDirection.STACK), children = emptyList()),
                        TextNode("Available", IrValue.Known(12f))
                    )
                )
            ),
            count = IrValue.Unknown("dynamic")
        )

        val steps = strategy.align(
            figmaChildren = listOf(bottomCard),
            composeChildren = listOf(seatLegendRepeat),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedRepeat(seatLegendRepeat, emptyList()),
                ChildAlignmentStep.UnmatchedFigma(bottomCard)
            ),
            steps
        )
    }

    /**
     * Verifies hybrid Auto Layout overlay alignment: `isOverlay` children (such as sticky headers
     * or fixed bottom bars) match semantically against `ChoiceNode` slots regardless of z-order,
     * while remaining non-overlay children stay strictly sequential.
     */
    @Test
    fun `aligns ABSOLUTE overlay children semantically while keeping AUTO flow siblings sequential`() {
        val figmaMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Main",
            children = listOf(TextNode("Apples", IrValue.Known(14f)))
        )
        val figmaSecondFlow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Summary",
            children = listOf(TextNode("Total", IrValue.Known(14f)))
        )
        val figmaBottomOverlay = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Fixed Bottom Bar",
            isOverlay = true,
            children = listOf(TextNode("Quick Add", IrValue.Known(14f)), TextNode("Finish", IrValue.Known(14f)))
        )
        val figmaHeaderOverlay = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Header",
            isOverlay = true,
            children = listOf(TextNode("Shopping Mode", IrValue.Known(18f)))
        )

        val composeTopBar = figmaHeaderOverlay.copy(isOverlay = false, name = "CenterAlignedTopAppBar")
        val composePlanningMain = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(TextNode("Plan Item", IrValue.Known(14f)))
        )
        val composeShoppingMain = figmaMain.copy(name = "LazyColumn")
        val composePlanningFooter = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            children = listOf(TextNode("Add Item", IrValue.Known(14f)))
        )
        val composeShoppingFooter = figmaBottomOverlay.copy(isOverlay = false, name = "Row")

        val steps = strategy.align(
            figmaChildren = listOf(figmaMain, figmaSecondFlow, figmaBottomOverlay, figmaHeaderOverlay),
            composeChildren = listOf(
                composeTopBar,
                ChoiceNode(listOf(ChoiceBranch(listOf(composePlanningMain)), ChoiceBranch(listOf(composeShoppingMain)))),
                figmaSecondFlow,
                ChoiceNode(listOf(ChoiceBranch(listOf(composePlanningFooter)), ChoiceBranch(listOf(composeShoppingFooter))))
            ),
            figmaDirection = IrValue.Known(LayoutDirection.VERTICAL)
        )

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(figmaHeaderOverlay, composeTopBar),
                ChildAlignmentStep.MatchedPair(figmaBottomOverlay, composeShoppingFooter),
                ChildAlignmentStep.MatchedPair(figmaMain, composeShoppingMain),
                ChildAlignmentStep.MatchedPair(figmaSecondFlow, figmaSecondFlow)
            ),
            steps
        )
    }

    /**
     * Verifies that a multi-child generic wrapper (`Column`) unwraps in unordered (non-AutoLayout)
     * alignment when its inner container (`Row`) strictly outscores the wrapper on the wrapper's best
     * Figma match (`Top Navigation`).
     */
    @Test
    fun `unwraps generic multi-child Column wrapper when inner Row outscores it on Top Navigation`() {
        val figmaTopNav = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Top Navigation",
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)), LeafNode(LeafKind.ICON))
        )
        val figmaBg = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "BG",
            children = listOf(LeafNode(LeafKind.IMAGE))
        )
        val composeTopRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)), LeafNode(LeafKind.ICON))
        )
        val composeGrid = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyVerticalStaggeredGrid", role = ContainerRole.LAZY_GRID,
            children = listOf(TextNode("Road", IrValue.Known(14f)))
        )
        val composeColumnWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(composeTopRow, composeGrid)
        )

        val result = strategy.alignWithMetadata(
            figmaChildren = listOf(figmaBg, figmaTopNav),
            composeChildren = listOf(composeColumnWrapper),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertTrue(result.unwrappedComposeWrappers)
        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(figmaTopNav, composeTopRow),
                ChildAlignmentStep.UnmatchedCompose(composeGrid),
                ChildAlignmentStep.UnmatchedFigma(figmaBg)
            ),
            result.steps
        )
    }

    /**
     * Verifies that a genuine `Column` vs `Row` direction mismatch (containing no stronger inner
     * container) is NOT unwrapped and stays paired so TopologyRule still reports the error.
     */
    @Test
    fun `keeps leaf-only Column paired against Figma Row in unordered container so direction mismatch is preserved`() {
        val figmaRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Top Navigation",
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)), LeafNode(LeafKind.ICON))
        )
        val figmaBg = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "BG",
            children = listOf(LeafNode(LeafKind.IMAGE))
        )
        val composeColumn = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "Column", role = ContainerRole.LAYOUT,
            children = listOf(TextNode("Choose Your Bike", IrValue.Known(20f)), LeafNode(LeafKind.ICON))
        )

        val result = strategy.alignWithMetadata(
            figmaChildren = listOf(figmaBg, figmaRow),
            composeChildren = listOf(composeColumn),
            figmaDirection = IrValue.Unknown("No Auto Layout")
        )

        assertFalse(result.unwrappedComposeWrappers)
        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(figmaRow, composeColumn),
                ChildAlignmentStep.UnmatchedFigma(figmaBg)
            ),
            result.steps
        )
    }

    /**
     * Verifies that [unwrapUnstyledFigmaLeafWrapper] exposes an inner `TextNode` inside an
     * unstyled, zero-padded Figma container wrapper for both unordered matching and matching against
     * a bare Compose `TextNode`, while leaving `Container <-> Container` pairs and styled/padded
     * Figma wrappers untouched.
     */
    @Test
    fun `unwraps unstyled Figma leaf wrappers for bare TextNode in unordered alignment and preserves containers`() {
        val innerTitle = TextNode("Apply", IrValue.Known(16f))
        val unstyledTextWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Container",
            children = listOf(innerTitle)
        )
        val styledTextWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Pill",
            style = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FF000000")))),
            children = listOf(TextNode("PillLabel", IrValue.Known(14f)))
        )
        val paddedTextWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Padded",
            padding = IrValue.Known(PaddingValues.all(8f)),
            children = listOf(TextNode("PaddedLabel", IrValue.Known(14f)))
        )
        val composeApply = TextNode("Apply", IrValue.Known(16f))
        val composeContainer = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(TextNode("Inside", IrValue.Known(14f)))
        )

        val unorderedResult = strategy.alignWithMetadata(
            figmaChildren = listOf(unstyledTextWrapper),
            composeChildren = listOf(composeApply),
            figmaDirection = IrValue.Unknown("no Auto Layout")
        )
        assertEquals(listOf(ChildAlignmentStep.MatchedPair(innerTitle, composeApply)), unorderedResult.steps)

        assertEquals(unstyledTextWrapper, unwrapUnstyledFigmaLeafWrapper(unstyledTextWrapper, composeContainer))
        assertEquals(styledTextWrapper, unwrapUnstyledFigmaLeafWrapper(styledTextWrapper, TextNode("PillLabel", IrValue.Known(14f))))
        assertEquals(paddedTextWrapper, unwrapUnstyledFigmaLeafWrapper(paddedTextWrapper, TextNode("PaddedLabel", IrValue.Known(14f))))
    }

    /**
     * Verifies that [unwrapUnstyledFigmaLeafWrapper] unwraps a Figma leaf wrapper with unknown
     * corner radius and elevation when [DesignSectionHints.isUndecoratedFrame] is true, while
     * leaving clipping or decorated frames (`isUndecoratedFrame == false`) intact.
     */
    @Test
    fun `unwraps Figma leaf wrapper with unknown corner and elevation only when DesignSectionHints confirms undecorated frame`() {
        val innerIcon = LeafNode(LeafKind.ICON, id = "1:380", name = "Icon")
        val undecoratedWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            id = "1:379",
            name = "Container",
            style = StyleProperties(
                cornerRadius = IrValue.Known(CornerRadius.all(0f)),
                elevationDp = IrValue.Unknown("Figma effects do not specify Compose elevation")
            ),
            children = listOf(innerIcon)
        )
        val clippingWrapper = undecoratedWrapper.copy(id = "1:375")
        val composeImage = LeafNode(LeafKind.IMAGE, name = "Image")
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "1:379" to DesignSectionHints(verticalBounds = null, isUndecoratedFrame = true),
                "1:375" to DesignSectionHints(verticalBounds = null, isUndecoratedFrame = false)
            )
        )

        assertEquals(innerIcon, unwrapUnstyledFigmaLeafWrapper(undecoratedWrapper, composeImage, hints))
        assertEquals(clippingWrapper, unwrapUnstyledFigmaLeafWrapper(clippingWrapper, composeImage, hints))
    }

    /**
     * Verifies that single-child Figma HORIZONTAL and VERTICAL containers pair with a single-child
     * Compose STACK (`Box`), while multi-child containers still fail alignment on direction mismatch.
     */
    @ParameterizedTest(name = "pairs single-child {0} Figma container with single-child STACK Box")
    @ValueSource(strings = ["HORIZONTAL", "VERTICAL"])
    fun `pairs single-child Auto Layout container with single-child Compose Box`(
        figmaDirectionName: String
    ) {
        val figmaDir = LayoutDirection.valueOf(figmaDirectionName)
        val figmaButton = ContainerNode(
            direction = IrValue.Known(figmaDir),
            name = "Button - Add Item",
            children = listOf(LeafNode(LeafKind.ICON))
        )
        val composeBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box", role = ContainerRole.LAYOUT,
            children = listOf(LeafNode(LeafKind.IMAGE))
        )

        val steps = strategy.align(listOf(figmaButton), listOf(composeBox))

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(figmaButton, composeBox)), steps)
    }

    /**
     * Verifies that a multi-child HORIZONTAL Figma container without shared text is never paired
     * with a Compose STACK Box.
     */
    @Test
    fun `rejects pairing multi-child HORIZONTAL container with Compose STACK Box`() {
        val figmaRow = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "ButtonGroup",
            children = listOf(LeafNode(LeafKind.ICON), LeafNode(LeafKind.IMAGE))
        )
        val composeBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box", role = ContainerRole.LAYOUT,
            children = listOf(LeafNode(LeafKind.ICON), LeafNode(LeafKind.IMAGE))
        )

        val steps = strategy.align(listOf(figmaRow), listOf(composeBox))

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedFigma(figmaRow),
                ChildAlignmentStep.UnmatchedCompose(composeBox)
            ),
            steps
        )
    }

    /**
     * Verifies asymmetric leaf compatibility: Figma ICON matches Compose IMAGE, while Figma IMAGE
     * remains incompatible with Compose ICON and exact ICON-to-ICON pairs win lookahead.
     */
    @Test
    fun `pairs Figma ICON with Compose IMAGE asymmetrically while prioritizing exact ICON matches`() {
        val figmaIcon = LeafNode(LeafKind.ICON)
        val figmaImage = LeafNode(LeafKind.IMAGE)
        val composeImage = LeafNode(LeafKind.IMAGE)
        val composeIcon = LeafNode(LeafKind.ICON)

        assertEquals(
            listOf(ChildAlignmentStep.MatchedPair(figmaIcon, composeImage)),
            strategy.align(listOf(figmaIcon), listOf(composeImage))
        )
        assertEquals(
            listOf(ChildAlignmentStep.TypeMismatch(figmaImage, composeIcon)),
            strategy.align(listOf(figmaImage), listOf(composeIcon))
        )
        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedCompose(composeImage),
                ChildAlignmentStep.MatchedPair(figmaIcon, composeIcon)
            ),
            strategy.align(listOf(figmaIcon), listOf(composeImage, composeIcon))
        )
    }

    /**
     * Verifies that an undecorated single-child icon frame with small optical padding (<= 6dp)
     * unwraps to the inner icon and adopts the outer icon box size, whereas larger padding stays wrapped.
     */
    @Test
    fun `unwraps icon frame with small optical padding and preserves outer icon box dimensions`() {
        val innerIcon = LeafNode(LeafKind.ICON, name = "Calendar")
        val opticalWrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "icon:outer",
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 3f, verticalDp = 2f)),
            children = listOf(innerIcon)
        )
        val largePaddingWrapper = opticalWrapper.copy(
            id = "icon:padded",
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 12f, verticalDp = 2f))
        )
        val composeIcon = LeafNode(
            kind = LeafKind.ICON,
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                vertical = IrValue.Known(SizingRule.FIXED(24f))
            )
        )
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "icon:outer" to DesignSectionHints(null, isUndecoratedFrame = true, widthDp = 24f, heightDp = 24f),
                "icon:padded" to DesignSectionHints(null, isUndecoratedFrame = true, widthDp = 40f, heightDp = 24f)
            )
        )

        val unwrapped = unwrapUnstyledFigmaLeafWrapper(opticalWrapper, composeIcon, hints)
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), unwrapped.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), unwrapped.constraints.vertical)

        val kept = unwrapUnstyledFigmaLeafWrapper(largePaddingWrapper, composeIcon, hints)
        assertEquals(largePaddingWrapper, kept)
    }

    /**
     * Once an icon frame's padding is folded into a fixed size, equal padding on both sides of an axis
     * becomes `CENTER` on that axis, so the icon stays where the padding put it. Uneven padding keeps
     * the frame's own alignment.
     */
    @ParameterizedTest(name = "start {0}dp, end {1}dp -> primary {2}")
    @CsvSource("2, 2, CENTER", "3, 3, CENTER", "0, 4, kept")
    fun `centres a folded icon frame on each axis with equal padding`(startDp: Float, endDp: Float, expectedPrimary: String) {
        val figmaIconFrame = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "icon:box",
            padding = IrValue.Known(PaddingValues(topDp = 2f, startDp = startDp, bottomDp = 2f, endDp = endDp)),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.HUG), vertical = IrValue.Known(SizingRule.HUG)),
            children = listOf(LeafNode(LeafKind.ICON, name = "Buy"))
        )
        val composeIconBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                vertical = IrValue.Known(SizingRule.FIXED(24f))
            ),
            children = listOf(LeafNode(LeafKind.IMAGE, name = "Image"))
        )
        val hints = LayoutMatchHints(
            designSections = mapOf("icon:box" to DesignSectionHints(null, isUndecoratedFrame = true, widthDp = 24f, heightDp = 24f))
        )

        val normalized = normalizeFigmaIconBoxContainer(figmaIconFrame, composeIconBox, hints)

        val expected = if (expectedPrimary == "kept") figmaIconFrame.alignment.primary else IrValue.Known(PrimaryAlignment.valueOf(expectedPrimary))
        assertEquals(
            Alignment(primary = expected, counter = IrValue.Known(CounterAlignment.CENTER)),
            normalized.alignment
        )
    }

    /**
     * Verifies that an undecorated HUG Figma icon frame with optical padding normalizes to a
     * zero-padded FIXED container when paired with a Compose `Box(FIXED) { Image }`, and that a
     * non-AutoLayout GENERIC track container unwraps to its GENERIC child for a generic leaf.
     */
    @Test
    fun `normalizes Figma optical-padding icon box for Compose Box and unwraps generic track wrapper`() {
        val figmaIconFrame = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            id = "icon:box",
            padding = IrValue.Known(PaddingValues.symmetric(horizontalDp = 3f, verticalDp = 2f)),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.HUG),
                vertical = IrValue.Known(SizingRule.HUG)
            ),
            children = listOf(LeafNode(LeafKind.ICON, name = "Calendar"))
        )
        val composeIconBox = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(24f)),
                vertical = IrValue.Known(SizingRule.FIXED(24f))
            ),
            children = listOf(LeafNode(LeafKind.IMAGE, name = "Image"))
        )
        val hints = LayoutMatchHints(
            designSections = mapOf(
                "icon:box" to DesignSectionHints(null, isUndecoratedFrame = true, widthDp = 24f, heightDp = 24f)
            )
        )

        val normalized = normalizeFigmaIconBoxContainer(figmaIconFrame, composeIconBox, hints)
        assertEquals(IrValue.Known(PaddingValues()), normalized.padding)
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), normalized.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), normalized.constraints.vertical)

        val figmaTrack = ContainerNode(
            direction = IrValue.Unknown("No Auto Layout"),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FIXED(6f))
            ),
            children = listOf(LeafNode(LeafKind.GENERIC, name = "Fill"))
        )
        val composeProgress = LeafNode(LeafKind.GENERIC, name = "LinearProgressIndicator")
        val unwrappedTrack = unwrapUnstyledFigmaLeafWrapper(figmaTrack, composeProgress, hints)
        assertEquals(IrValue.Known(SizingRule.FILL()), unwrappedTrack.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(6f)), unwrappedTrack.constraints.vertical)
    }

    companion object {
        /**
         * Supplies direct signals for each concrete node category.
         */
        @JvmStatic
        fun semanticCases(): List<Arguments> {
            val title = TextNode("Save", IrValue.Known(14f), name = "Primary Action")
            val card = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), name = "Card", role = ContainerRole.SURFACE)
            val icon = LeafNode(LeafKind.ICON)

            return listOf(
                Arguments.of("text over layer name", title, title.copy(text = "Cancel"), title.copy(text = " save ", name = "Button Label")),
                Arguments.of("container name over direction", card, card.copy(name = "Banner"), card.copy(name = " card ", direction = IrValue.Known(LayoutDirection.HORIZONTAL))),
                Arguments.of("specific leaf kind over generic", icon, icon.copy(kind = LeafKind.GENERIC), icon),
                Arguments.of("leaf names within the same kind", icon.copy(name = "Save"), icon.copy(name = "Cancel"), icon.copy(name = " save "))
            )
        }
    }

    /**
     * Verifies that a generic Compose `Row` holding a loop (`Row { repeat(4) { Box() } }`) pairs with a
     * named Figma container of four items, because the loop's item count is not fixed. The same `Row`
     * with one static child still does not pair, as its child count differs by more than two.
     */
    @ParameterizedTest(name = "Row with repeat={0} pairs with 4-step Figma container")
    @ValueSource(booleans = [true, false])
    fun `pairs a generic Row holding a repeat with a named Figma container regardless of child count`(hasRepeat: Boolean) {
        val title = TextNode("On its way", IrValue.Known(24f))
        val caption = TextNode("Step 3 of 4", IrValue.Known(12f))
        val step = ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Step")
        val figmaProgress = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Progress",
            children = List(4) { step }
        )
        val box = ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", role = ContainerRole.LAYOUT)
        val composeRow = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row", role = ContainerRole.LAYOUT,
            children = listOf(if (hasRepeat) RepeatNode(listOf(box), count = IrValue.Unknown()) else box)
        )

        val steps = strategy.align(listOf(title, figmaProgress, caption), listOf(title, composeRow, caption))

        assertEquals(hasRepeat, ChildAlignmentStep.MatchedPair(figmaProgress, composeRow) in steps)
    }

    /** Builds a vertical container named [name] holding one text per entry in [texts]. */
    private fun textColumn(name: String, vararg texts: String, isOverlay: Boolean = false, isOptional: Boolean = false) =
        ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = name,
            isOverlay = isOverlay,
            isOptional = isOptional,
            children = texts.map { TextNode(it, IrValue.Known(14f)) }
        )

    /**
     * A Compose `ModalBottomSheet` with no design overlay does not take the place of a flow sibling.
     * It is skipped when shown under a condition and reported as extra otherwise.
     */
    @ParameterizedTest(name = "optional sheet {0}")
    @ValueSource(booleans = [true, false])
    fun `keeps a Compose sheet without a design overlay out of the flow pairing`(isOptional: Boolean) {
        val page = textColumn("Week page", "Monday")
        val sheet = textColumn("ModalBottomSheet", "Edit", isOverlay = true, isOptional = isOptional)

        val steps = strategy.align(listOf(page), listOf(sheet, page))

        val unpaired = if (isOptional) ChildAlignmentStep.SkippedOptionalCompose(sheet) else ChildAlignmentStep.UnmatchedCompose(sheet)
        assertEquals(listOf(ChildAlignmentStep.MatchedPair(page, page), unpaired), steps)
    }

    /** A sheet does not pair with a flow sibling, even one that holds the same texts. */
    @Test
    fun `does not pair a Compose sheet with a design flow sibling`() {
        val actions = textColumn("Actions", "Edit", "Delete")
        val sheet = textColumn("ModalBottomSheet", "Edit", "Delete", isOverlay = true, isOptional = true)

        val steps = strategy.align(listOf(actions), listOf(sheet))

        assertEquals(listOf(ChildAlignmentStep.UnmatchedFigma(actions), ChildAlignmentStep.SkippedOptionalCompose(sheet)), steps)
    }

    /** A sheet pairs with the design overlay that shows the same content. */
    @Test
    fun `pairs a Compose sheet with a design overlay`() {
        val page = textColumn("Week page", "Monday")
        val designSheet = textColumn("Action sheet", "Edit", "Delete", isOverlay = true)
        val sheet = textColumn("ModalBottomSheet", "Edit", "Delete", isOverlay = true, isOptional = true)

        val steps = strategy.align(listOf(page, designSheet), listOf(page, sheet))

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(designSheet, sheet), ChildAlignmentStep.MatchedPair(page, page)), steps)
    }

    private val topBar = textColumn("Top app bar", "Shopping list")
    private val bottomBar = textColumn("Bottom bar", "Add to list")

    /** Design `Content` frame with five category sections. */
    private fun designContent(direction: LayoutDirection = LayoutDirection.VERTICAL) = ContainerNode(
        direction = IrValue.Known(direction),
        name = "Content",
        children = List(5) { textColumn("Category", "Fruits") }
    )

    /**
     * Compose `LazyColumn { Header(); when (state) { Loading -> {}; Content -> items(list) { ... } } }`,
     * with [alwaysShown] as an extra literal text outside the `when`.
     */
    private fun composeList(alwaysShown: String? = null, branchText: String? = null): ContainerNode {
        val item = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), name = "Column",
            children = listOf(TextNode("category.name", IrValue.Known(14f), textSourceKind = TextSourceKind.EXPRESSION)))
        val loaded = listOfNotNull<LayoutNode>(
            RepeatNode(listOf(item), count = IrValue.Unknown("runtime list")),
            branchText?.let { TextNode(it, IrValue.Known(14f)) }
        )
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            name = "LazyColumn",
            role = ContainerRole.LAZY_LIST,
            children = listOfNotNull(
                ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), name = "Column",
                    children = listOfNotNull(alwaysShown?.let { TextNode(it, IrValue.Known(14f)) })),
                ChoiceNode(listOf(ChoiceBranch(emptyList()), ChoiceBranch(loaded)))
            )
        )
    }

    /**
     * The only design and Compose containers left between two paired bars are compared,
     * also when Compose's only literal text sits in a `when` branch, e.g. `Text("1 item")`.
     */
    @ParameterizedTest(name = "text in a branch: {0}")
    @ValueSource(booleans = [false, true])
    fun `pairs the lone leftover containers between paired neighbours`(hasBranchText: Boolean) {
        val content = designContent()
        val list = composeList(branchText = if (hasBranchText) "1 item" else null)

        val steps = strategy.align(listOf(topBar, content, bottomBar), listOf(topBar, list, bottomBar))

        assertEquals(
            listOf(
                ChildAlignmentStep.MatchedPair(topBar, topBar),
                ChildAlignmentStep.MatchedPair(content, list),
                ChildAlignmentStep.MatchedPair(bottomBar, bottomBar)
            ),
            steps
        )
    }

    /** `if (rows.isNotEmpty()) LazyColumn { ... }` is compared with the only design container at its place. */
    @Test
    fun `pairs an optional list with the lone leftover design container`() {
        val content = designContent()
        val list = composeList().copy(isOptional = true)

        val steps = strategy.align(listOf(topBar, content, bottomBar), listOf(topBar, list, bottomBar))

        assertEquals(ChildAlignmentStep.MatchedPair(content, list), steps[1])
    }

    /**
     * An optional list stays skipped when the design has no layer left for it, when it is drawn above the page,
     * or when it is a plain container without a loop.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["no design layer", "overlay", "no loop"])
    fun `keeps an optional container skipped when it is not the list in the design`(case: String) {
        val content = designContent()
        val list = composeList().copy(isOptional = true)
        val message = TextNode("Something went wrong", IrValue.Known(14f))
        val optionalMessage = ChoiceNode(listOf(ChoiceBranch(emptyList()), ChoiceBranch(listOf(message))))
        val optional = when (case) {
            "overlay" -> list.copy(isOverlay = true)
            "no loop" -> list.copy(role = ContainerRole.LAYOUT, children = List(5) { optionalMessage })
            else -> list
        }
        val design = if (case == "no design layer") listOf(topBar, bottomBar) else listOf(topBar, content, bottomBar)

        val steps = strategy.align(design, listOf(topBar, optional, bottomBar))

        assertTrue(ChildAlignmentStep.SkippedOptionalCompose(optional) in steps)
    }

    /** Two design containers left over against one Compose container do not show which one is meant. */
    @Test
    fun `does not pair leftovers when the gap holds two design containers`() {
        val content = designContent()
        val list = composeList()
        val summary = designContent().copy(name = "Summary")

        val steps = strategy.align(listOf(topBar, content, summary, bottomBar), listOf(topBar, list, bottomBar))

        assertFalse(ChildAlignmentStep.MatchedPair(content, list) in steps)
        assertFalse(ChildAlignmentStep.MatchedPair(summary, list) in steps)
    }

    /** Leftovers stay apart when their directions differ or Compose always shows other texts. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["direction", "always-shown text"])
    fun `does not pair leftover containers that conflict`(case: String) {
        val content = if (case == "direction") designContent(LayoutDirection.HORIZONTAL) else designContent()
        val list = if (case == "direction") composeList() else composeList(alwaysShown = "Weekly totals")

        val steps = strategy.align(listOf(topBar, content, bottomBar), listOf(topBar, list, bottomBar))

        assertFalse(ChildAlignmentStep.MatchedPair(content, list) in steps)
    }

    private val weekHeader = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = "Week header",
        children = listOf(TextNode("Week view", IrValue.Known(14f)), LeafNode(LeafKind.ICON))
    )
    private val weekPage = ContainerNode(
        IrValue.Known(LayoutDirection.VERTICAL),
        name = "Week page",
        children = listOf(TextNode("Mon 14", IrValue.Known(14f)), TextNode("Tue 15", IrValue.Known(14f)))
    )
    private val composeHeader = weekHeader.copy(name = "Row", role = ContainerRole.LAYOUT)
    private val composePage = weekPage.copy(name = "Column", role = ContainerRole.LAYOUT)

    private fun plainColumn(
        padding: IrValue<PaddingValues> = IrValue.Known(PaddingValues()),
        style: StyleProperties = StyleProperties()
    ) = ContainerNode(
        IrValue.Known(LayoutDirection.VERTICAL),
        padding = padding,
        style = style,
        name = "Column",
        role = ContainerRole.LAYOUT,
        children = listOf(composeHeader, composePage)
    )

    /** A plain `Column { Row(); Column() }` is opened when its children fit two design siblings in order. */
    @Test
    fun `opens a plain container whose children fit consecutive design siblings`() {
        val steps = strategy.align(listOf(weekHeader, weekPage), listOf(plainColumn()))

        assertEquals(
            listOf(ChildAlignmentStep.MatchedPair(weekHeader, composeHeader), ChildAlignmentStep.MatchedPair(weekPage, composePage)),
            steps
        )
    }

    /** A container that paints, or a design with one sibling, keeps the Compose container whole. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["painted container", "one design sibling"])
    fun `keeps a container whole when it paints or the design has one sibling`(case: String) {
        val paint = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFF"))))
        val column = if (case == "painted container") plainColumn(style = paint) else plainColumn()
        val design = if (case == "painted container") listOf(weekHeader, weekPage) else listOf(weekHeader)

        val steps = strategy.align(design, listOf(column))

        assertEquals(ChildAlignmentStep.MatchedPair(weekHeader, column), steps.first())
    }

    /**
     * The padding of an opened `Column` insets each child on the start and end edges, the first child
     * at the top and the last child at the bottom.
     */
    @ParameterizedTest(name = "child {0}")
    @CsvSource("0, 4, 8, 0, 8", "1, 0, 8, 6, 8")
    fun `moves the opened container padding onto the children it insets`(
        childIndex: Int,
        expectedTop: Float,
        expectedStart: Float,
        expectedBottom: Float,
        expectedEnd: Float
    ) {
        val padding = IrValue.Known(PaddingValues(topDp = 4f, startDp = 8f, bottomDp = 6f, endDp = 8f))

        val steps = strategy.align(listOf(weekHeader, weekPage), listOf(plainColumn(padding = padding)))

        val compose = assertIs<ContainerNode>(assertIs<ChildAlignmentStep.MatchedPair>(steps[childIndex]).compose)
        assertEquals(IrValue.Known(PaddingValues(expectedTop, expectedStart, expectedBottom, expectedEnd)), compose.padding)
    }

    /** Builds a leaf of [kind] with the given sizing on both axes. */
    private fun sizedLeaf(kind: LeafKind, rule: SizingRule) =
        LeafNode(kind, constraints = SizingConstraints(IrValue.Known(rule), IrValue.Known(rule)))

    /**
     * An image or `Canvas` that fills its parent is a background layer, also when a condition shows it.
     * A smaller leaf, a fractional fill or a text is not.
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        "full image, true",
        "full canvas, true",
        "conditional image, true",
        "fixed image, false",
        "half fill, false",
        "full icon, false",
        "text, false"
    )
    fun `recognises background layers`(case: String, expected: Boolean) {
        val fill = SizingRule.FILL(IrValue.Known(1f))
        val node = when (case) {
            "full image" -> sizedLeaf(LeafKind.IMAGE, fill)
            "full canvas" -> sizedLeaf(LeafKind.GENERIC, SizingRule.FILL())
            "conditional image" -> ChoiceNode(
                listOf(ChoiceBranch(listOf(sizedLeaf(LeafKind.IMAGE, fill))), ChoiceBranch(emptyList()))
            )
            "fixed image" -> sizedLeaf(LeafKind.IMAGE, SizingRule.FIXED(40f))
            "half fill" -> sizedLeaf(LeafKind.IMAGE, SizingRule.FILL(IrValue.Known(0.5f)))
            "full icon" -> sizedLeaf(LeafKind.ICON, fill)
            else -> TextNode("Title", IrValue.Known(14f))
        }

        assertEquals(expected, isBackdropLayer(node))
    }

    /**
     * `Box { Image(Modifier.fillMaxSize()); Column { ... } }` gives the `Column`. A background drawn
     * after the content, a second content child or a `Column` parent give no content child.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["backdrop first", "backdrop last", "two content children", "column parent"])
    fun `finds the content above a background layer`(case: String) {
        val backdrop = sizedLeaf(LeafKind.IMAGE, SizingRule.FILL())
        val content = ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), children = listOf(TextNode("Title", IrValue.Known(14f))))
        val (direction, children) = when (case) {
            "backdrop first" -> LayoutDirection.STACK to listOf(backdrop, content)
            "backdrop last" -> LayoutDirection.STACK to listOf(content, backdrop)
            "two content children" -> LayoutDirection.STACK to listOf(backdrop, content, content.copy(name = "Other"))
            else -> LayoutDirection.VERTICAL to listOf(backdrop, content)
        }

        val found = contentAboveBackdrop(ContainerNode(IrValue.Known(direction), children = children))

        assertEquals(if (case == "backdrop first") content else null, found)
    }

    /** A style that only clips draws nothing of its own, while a background does. */
    @ParameterizedTest(name = "clip {0}, background {1} -> {2}")
    @CsvSource("false, false, true", "true, false, true", "true, true, false")
    fun `treats clipping alone as drawing nothing`(clips: Boolean, painted: Boolean, expected: Boolean) {
        val background = if (painted) IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFFFF"))) else IrValue.Absent
        val style = StyleProperties(background = background, clipsContent = clips)

        assertEquals(expected, style.drawsNothing)
    }

    /** Design layers of a screen without Auto Layout, from the top: a promotion card, a category row and a product list. */
    private val freeLayout = IrValue.Unknown("No Auto Layout")
    private val promoCard = ContainerNode(freeLayout, id = "promo", name = "Top Card", children = listOf(TextNode("30% Off", IrValue.Known(24f))))
    private val categories = ContainerNode(
        freeLayout, id = "categories", name = "Categories",
        children = listOf(LeafNode(LeafKind.ICON, name = "Road"), LeafNode(LeafKind.ICON, name = "Mountain"))
    )
    private val products = ContainerNode(
        freeLayout, id = "products", name = "Items",
        children = listOf(ContainerNode(freeLayout, name = "Item 1"), ContainerNode(freeLayout, name = "Item 2"))
    )
    private val placedLayers = LayoutMatchHints(
        designBounds = mapOf(
            "promo" to DesignBounds(0f, 100f, 375f, 300f),
            "categories" to DesignBounds(0f, 320f, 375f, 390f),
            "products" to DesignBounds(0f, 400f, 375f, 800f)
        )
    )

    /** Builds a lazy column with a promotion text, a category row and a product loop. */
    private fun lazyColumn(promoText: String) = ContainerNode(
        IrValue.Known(LayoutDirection.VERTICAL),
        name = "LazyColumn",
        children = listOf(
            ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", children = listOf(TextNode(promoText, IrValue.Known(24f)))),
            ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), name = "Row", children = listOf(RepeatNode(listOf(LeafNode(LeafKind.ICON))))),
            RepeatNode(listOf(ContainerNode(IrValue.Known(LayoutDirection.VERTICAL), name = "Card")))
        )
    )

    /**
     * In a design without Auto Layout, the promotion text pairs the first item with "Top Card", and
     * the row and the loop below it take "Categories" and "Items" by their place in the design.
     * Without a shared text there is no anchor, and the row stays unpaired.
     */
    @ParameterizedTest(name = "promotion text {0} -> row paired {1}")
    @CsvSource("30% Off, true", "Free shipping, false")
    fun `pairs the items of a column by their place in the design`(promoText: String, expectPaired: Boolean) {
        val result = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(products, categories, promoCard),
            composeChildren = listOf(lazyColumn(promoText)),
            figmaDirection = freeLayout,
            matchHints = placedLayers
        )

        val rowPartner = result.steps.filterIsInstance<ChildAlignmentStep.MatchedPair>()
            .firstOrNull { (it.compose as? ContainerNode)?.name == "Row" }?.figma
        assertEquals(if (expectPaired) categories else null, rowPartner)
    }

    /** The product loop is compared with the cards of "Items", also when they sit in a group with one child. */
    @ParameterizedTest(name = "wrapped in a group: {0}")
    @ValueSource(booleans = [false, true])
    fun `compares a loop placed by position with the cards of its list`(isWrapped: Boolean) {
        val list = if (isWrapped) products.copy(children = listOf(ContainerNode(freeLayout, name = "Group 23", children = products.children))) else products

        val result = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(list, categories, promoCard),
            composeChildren = listOf(lazyColumn("30% Off")),
            figmaDirection = freeLayout,
            matchHints = placedLayers
        )

        val loopPartner = result.steps.filterIsInstance<ChildAlignmentStep.MatchedPair>().single { it.compose is RepeatNode }.figma
        assertEquals(products.children, assertIs<ContainerNode>(loopPartner).children)
    }

    /** In a tab bar of custom icons, a `Row` of two icon boxes and the design layer "Icons" share no name or text. */
    @Test
    fun `pairs a row without names or texts with the layer built alike`() {
        val icons = ContainerNode(freeLayout, id = "icons", name = "Icons", children = listOf(LeafNode(LeafKind.ICON), LeafNode(LeafKind.ICON)))
        val glow = ContainerNode(freeLayout, id = "glow", name = "Group 28", children = List(3) { LeafNode(LeafKind.GENERIC) })
        val tabs = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row",
            children = listOf(LeafNode(LeafKind.IMAGE), LeafNode(LeafKind.IMAGE))
        )

        val result = SequentialChildAlignmentStrategy().alignWithMetadata(listOf(glow, icons), listOf(tabs), freeLayout)

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(icons, tabs), ChildAlignmentStep.UnmatchedFigma(glow)), result.steps)
    }

    /** Text read from data above a known heading, e.g. `Column { Text(uiState.title); Text("Select date") }`. */
    private val dataText = TextNode("uiState.title", IrValue.Unknown("Not read"), name = "Text", textSourceKind = TextSourceKind.EXPRESSION)
    private val heading = TextNode("Select date", IrValue.Known(17f))
    private val designTitle = TextNode("Doctor Strange", IrValue.Known(15f), id = "title")
    private val placedTexts = LayoutMatchHints(
        designBounds = mapOf("title" to DesignBounds(0f, 100f, 375f, 120f), "heading" to DesignBounds(0f, 200f, 375f, 220f))
    )

    /** Only a vertical parent draws its children from top to bottom. */
    @ParameterizedTest(name = "parent {0} -> title paired {1}")
    @CsvSource("VERTICAL, true", "STACK, false")
    fun `pairs a text read from data by its place in a paired column`(direction: LayoutDirection, expectPaired: Boolean) {
        val result = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(heading.copy(id = "heading"), designTitle),
            composeChildren = listOf(dataText, heading),
            figmaDirection = freeLayout,
            matchHints = placedTexts,
            composeDirection = IrValue.Known(direction)
        )

        assertEquals(expectPaired, ChildAlignmentStep.MatchedPair(designTitle, dataText) in result.steps)
    }

    /**
     * A container between the text and the paired heading may cover several design layers, so the
     * place of the text above it is not known.
     */
    @Test
    fun `stops pairing by place at a container in a paired column`() {
        val section = ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", children = List(2) { LeafNode(LeafKind.IMAGE) })

        val result = SequentialChildAlignmentStrategy().alignWithMetadata(
            figmaChildren = listOf(heading.copy(id = "heading"), designTitle),
            composeChildren = listOf(dataText, section, heading),
            figmaDirection = freeLayout,
            matchHints = placedTexts,
            composeDirection = IrValue.Known(LayoutDirection.VERTICAL)
        )

        assertTrue(ChildAlignmentStep.UnmatchedFigma(designTitle) in result.steps)
    }

    /** A round button's circle is left out of the design, and is a picture in the code. */
    @Test
    fun `pairs a button that draws its background shape as a picture`() {
        val fill: IrValue<SizingRule> = IrValue.Known(SizingRule.FILL())
        val circle = LeafNode(LeafKind.IMAGE, constraints = SizingConstraints(horizontal = fill, vertical = fill))
        val button = ContainerNode(IrValue.Known(LayoutDirection.STACK), name = "Box", children = listOf(circle, LeafNode(LeafKind.IMAGE)))
        val layer = ContainerNode(freeLayout, id = "button", name = "Ticket button", children = listOf(LeafNode(LeafKind.ICON)))
        val glow = ContainerNode(freeLayout, id = "glow", name = "Group 28", children = List(3) { LeafNode(LeafKind.GENERIC) })
        val hints = LayoutMatchHints(
            designSections = mapOf("button" to DesignSectionHints(null, isUndecoratedFrame = false, shadowLayerIds = setOf("ellipse")))
        )

        val result = SequentialChildAlignmentStrategy().alignWithMetadata(listOf(glow, layer), listOf(button), freeLayout, hints)

        assertEquals(listOf(ChildAlignmentStep.MatchedPair(layer, button), ChildAlignmentStep.UnmatchedFigma(glow)), result.steps)
    }

    /** With more than one image, the design icon could be either of them. */
    @ParameterizedTest(name = "{0} images -> icon paired {1}")
    @CsvSource("1, true", "2, false")
    fun `pairs the only design icon with the only image`(images: Int, expectPaired: Boolean) {
        val icon = LeafNode(LeafKind.ICON, id = "icon", name = "Ticket")
        val composeChildren = List(images) { LeafNode(LeafKind.IMAGE, name = "Image") }

        val result = SequentialChildAlignmentStrategy().alignWithMetadata(listOf(icon), composeChildren, freeLayout)

        assertEquals(expectPaired, result.steps.any { it is ChildAlignmentStep.MatchedPair })
    }

    private fun designButton(name: String, childCount: Int = 1) = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = name,
        children = List(childCount) { TextNode("Text $it", IrValue.Absent) }
    )

    private fun composeButton(isOptional: Boolean = false) = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = "Button",
        role = ContainerRole.TEXT_BUTTON,
        isOptional = isOptional,
        children = listOf(TextNode("label", IrValue.Absent, textSourceKind = TextSourceKind.EXPRESSION))
    )

    private fun countPairs(design: List<LayoutNode>, compose: List<LayoutNode>): Int = strategy.alignWithMetadata(
        figmaChildren = design,
        composeChildren = compose,
        figmaDirection = IrValue.Known(LayoutDirection.HORIZONTAL)
    ).steps.count { it is ChildAlignmentStep.MatchedPair }

    /** Layers named after what a button does pair by place, but only when both sides have equally many buttons. */
    @ParameterizedTest(name = "{0} design layers and {1} buttons -> {2} pairs")
    @CsvSource("1, 1, 1", "2, 2, 2", "2, 1, 0", "1, 2, 0")
    fun `pairs buttons with other names by their place`(designCount: Int, composeCount: Int, expectedPairs: Int) {
        val design = listOf("Dismiss", "Confirm").take(designCount).map { designButton(it) }

        assertEquals(expectedPairs, countPairs(design, List(composeCount) { composeButton() }))
    }

    /** A layer with far more children than the button is another element. */
    @Test
    fun `does not pair by place when the child counts differ too much`() {
        assertEquals(0, countPairs(listOf(designButton("Summary", childCount = 4)), listOf(composeButton())))
    }

    /** An optional button may be missing from the design, so the number of buttons is not known. */
    @Test
    fun `does not pair by place when a later sibling is optional`() {
        val design = listOf(designButton("Dismiss"), designButton("Confirm"))

        val pairs = countPairs(design, listOf(composeButton(), composeButton(isOptional = true)))

        assertEquals(0, pairs)
    }

    /** A name that ends with the same words is enough, also when the design has more siblings than the code. */
    @ParameterizedTest(name = "{0} -> {1} pairs")
    @CsvSource("Button/Primary, 1", "Button row, 0")
    fun `pairs a component with a more exact name for it`(designName: String, expectedPairs: Int) {
        val design = listOf(designButton(designName), designButton("Note"))

        assertEquals(expectedPairs, countPairs(design, listOf(composeButton())))
    }

    private val divider = LeafNode(LeafKind.DIVIDER, name = "HorizontalDivider")

    private fun tagRow(name: String) = ContainerNode(
        IrValue.Known(LayoutDirection.HORIZONTAL),
        name = name,
        role = ContainerRole.LAYOUT,
        children = listOf("One", "Two").map { TextNode(it, IrValue.Absent) }
    )

    private fun dividedColumn(vararg children: LayoutNode) = ContainerNode(
        IrValue.Known(LayoutDirection.VERTICAL),
        name = "Column",
        role = ContainerRole.LAYOUT,
        children = children.toList()
    )

    private fun alignInColumn(design: List<LayoutNode>, compose: LayoutNode): List<ChildAlignmentStep> =
        strategy.alignWithMetadata(design, listOf(compose), IrValue.Known(LayoutDirection.VERTICAL)).steps

    /** The design draws the row without lines, so the row is compared and each line is reported. */
    @Test
    fun `pairs the content between dividers and reports the dividers`() {
        val design = tagRow("Tag options")
        val row = tagRow("Row")

        val steps = alignInColumn(listOf(design), dividedColumn(divider, row, divider))

        assertEquals(
            listOf(
                ChildAlignmentStep.UnmatchedCompose(divider),
                ChildAlignmentStep.MatchedPair(design, row),
                ChildAlignmentStep.UnmatchedCompose(divider)
            ),
            steps
        )
    }

    /** A line in the design, a second element or a painted column means that the column is more than its lines. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["design border", "design divider", "two rows", "painted column", "no divider"])
    fun `keeps a column with dividers whole`(case: String) {
        val border = StyleProperties(border = IrValue.Known(BorderStroke(IrValue.Known(1f), IrValue.Absent)))
        val paint = StyleProperties(background = IrValue.Known(BackgroundStyle.Solid(ColorValue.Literal("#FFFF0000"))))
        val row = tagRow("Row")
        val design = tagRow("Tag options").let { if (case == "design border") it.copy(style = border) else it }
        val column = when (case) {
            "two rows" -> dividedColumn(divider, row, row)
            "painted column" -> dividedColumn(divider, row).copy(style = paint)
            "no divider" -> dividedColumn(row)
            else -> dividedColumn(divider, row, divider)
        }

        val steps = alignInColumn(if (case == "design divider") listOf(design, divider) else listOf(design), column)

        assertFalse(steps.any { it is ChildAlignmentStep.MatchedPair && it.compose == row }, "Steps: $steps")
    }

    /**
     * A wrapper is opened when one of its children is found in the design by name or text. Its other children can
     * then be paired by how they are built, e.g. a picture and a name next to a caption. A wrapper with a divider
     * that the design lacks has no such child and stays closed.
     */
    @ParameterizedTest(name = "same caption={0} -> row paired {0}")
    @ValueSource(booleans = [true, false])
    fun `pairs by structure inside a wrapper that has a match`(hasSameCaption: Boolean) {
        val designPerson = ContainerNode(
            direction = IrValue.Unknown("no Auto Layout"),
            name = "Frame 7",
            children = listOf(LeafNode(LeafKind.IMAGE), TextNode("Anna", IrValue.Known(12f)))
        )
        val composePerson = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "Row",
            role = ContainerRole.LAYOUT,
            children = listOf(LeafNode(LeafKind.IMAGE), TextNode("name", IrValue.Known(12f), textSourceKind = TextSourceKind.EXPRESSION))
        )
        val wrapper = ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            name = "Box",
            role = ContainerRole.LAYOUT,
            children = listOf(if (hasSameCaption) TextNode("Beach", IrValue.Known(16f)) else LeafNode(LeafKind.DIVIDER), composePerson)
        )

        val steps = strategy.alignWithMetadata(
            figmaChildren = listOf(TextNode("Beach", IrValue.Known(16f)), designPerson),
            composeChildren = listOf(wrapper),
            figmaDirection = IrValue.Unknown("no Auto Layout")
        ).steps

        assertEquals(hasSameCaption, ChildAlignmentStep.MatchedPair(designPerson, composePerson) in steps)
    }
}
