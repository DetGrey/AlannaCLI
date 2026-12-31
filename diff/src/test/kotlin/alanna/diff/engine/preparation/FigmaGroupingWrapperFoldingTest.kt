package alanna.diff.engine.preparation

import alanna.core.ir.Alignment
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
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
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.diff.rules.SpacingToleranceRule
import alanna.diff.rules.TopologyRule
import alanna.diff.shared.ValidationContext
import alanna.diff.testutils.text
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit tests for [foldFigmaGroupingWrappers]: margin-frame folding into sibling gaps and
 * same-direction group flattening, both applied at diff time only.
 */
class FigmaGroupingWrapperFoldingTest {

    private fun column(
        vararg children: LayoutNode,
        spacing: Float = 0f,
        padding: PaddingValues = PaddingValues()
    ): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.VERTICAL),
        spacing = IrValue.Known(Spacing.Uniform(spacing)),
        padding = IrValue.Known(padding),
        children = children.toList()
    )

    private fun row(vararg children: LayoutNode, spacing: Float = 0f): ContainerNode = ContainerNode(
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        spacing = IrValue.Known(Spacing.Uniform(spacing)),
        children = children.toList()
    )

    private fun fold(figma: ContainerNode, compose: ContainerNode): ContainerNode =
        foldFigmaGroupingWrappers(figma, compose, LayoutMatchHints()).container

    /** A top margin on a later child becomes a larger gap that is compared with Compose spacing. */
    @Test
    fun `folds main-axis margin wrapper into the gap before the child`() {
        val a = text("A")
        val b = text("B")
        val figma = column(a, column(b, padding = PaddingValues(topDp = 8f)))
        val compose = column(text("A"), text("B"), spacing = 8f)

        val folded = fold(figma, compose)

        assertEquals(listOf<LayoutNode>(a, b), folded.children)
        assertEquals(IrValue.Known(Spacing.Uniform(8f)), folded.spacing)
    }

    /** Different margins yield one gap per sibling pair. */
    @Test
    fun `builds variable spacing when margins differ`() {
        val figma = column(
            text("A"),
            column(text("B"), padding = PaddingValues(topDp = 8f)),
            column(text("C"), padding = PaddingValues(topDp = 16f))
        )

        val folded = fold(figma, column(text("A"), text("B"), text("C")))

        assertEquals(IrValue.Known(Spacing.Variable(listOf(8f, 16f))), folded.spacing)
    }

    /** A margin before the first child has no gap to join and stays a wrapper. */
    @Test
    fun `keeps start margin on the first child`() {
        val figma = column(column(text("A"), padding = PaddingValues(topDp = 8f)), text("B"))

        assertSame(figma, fold(figma, column(text("A"), text("B"), spacing = 8f)))
    }

    /** Padding on the cross axis is real padding, not a margin. */
    @ParameterizedTest(name = "keeps wrapper with cross-axis padding {0}dp")
    @ValueSource(floats = [4f, 12f])
    fun `keeps wrapper with cross-axis padding`(startDp: Float) {
        val figma = column(text("A"), column(text("B"), padding = PaddingValues(topDp = 8f, startDp = startDp)))

        assertSame(figma, fold(figma, column(text("A"), text("B"), spacing = 8f)))
    }

    /** Compose child padding on the main axis may already express the margin. */
    @Test
    fun `keeps margin wrapper when a Compose child pads the main axis`() {
        val figma = column(text("A"), column(text("B"), padding = PaddingValues(topDp = 8f)))
        val compose = column(text("A"), column(text("B"), padding = PaddingValues(topDp = 8f)))

        assertSame(figma, fold(figma, compose))
    }

    /** Margin wrappers inside a list container are folded and the list is flattened for a loop. */
    @Test
    fun `flattens neutral list container into parent when Compose has a loop`() {
        val heading = text("Heading")
        val item1 = text("Item 1")
        val item2 = text("Item 2")
        val figma = column(
            heading,
            column(
                column(item1, column(item2, padding = PaddingValues(topDp = 8f))),
                padding = PaddingValues(topDp = 8f)
            )
        )
        val compose = column(text("Heading"), RepeatNode(nodes = listOf(text("Row"))), spacing = 8f)

        val folded = fold(figma, compose)

        assertEquals(listOf<LayoutNode>(heading, item1, item2), folded.children)
        assertEquals(IrValue.Known(Spacing.Uniform(8f)), folded.spacing)
    }

    /** Two same-direction sub-rows are flattened when Compose has a flat row with more children. */
    @Test
    fun `flattens same-direction groups when Compose is flat`() {
        val a = text("A")
        val b = text("B")
        val c = text("C")
        val figma = row(row(a, b, spacing = 8f), row(c))
        val compose = row(text("A"), text("B"), text("C"), spacing = 8f)

        val folded = fold(figma, compose)

        assertEquals(listOf<LayoutNode>(a, b, c), folded.children)
    }

    /** Exposes a missing interior label when the surrounding children establish the order. */
    @Test
    fun `exposes a missing interior label in neutral groups`() {
        val first = text("Offer")
        val preceding = text("Deals found")
        val missing = text("Review")
        val following = text("Expand")
        val figma = row(row(first, preceding), row(missing, following))
        val compose = row(first, preceding, following)

        val result = foldFigmaGroupingWrappers(figma, compose, LayoutMatchHints())

        assertSame(missing, result.missingLabel)
    }

    /** Opens the matched group and leaves spacing in a separate price frame available for checking. */
    @Test
    fun `opens a group beside a flexible gap with optional Compose children`() {
        val checkbox = LeafNode(kind = LeafKind.ICON)
        val label = text("Name")
        val price = column(text("15 kr."), padding = PaddingValues(startDp = 8f))
        val figma = row(row(checkbox, label, spacing = 12f), price).copy(
            spacing = IrValue.Absent,
            alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN))
        )
        val compose = row(checkbox, column(text("Store")).copy(isOptional = true), label, text("15 kr.").copy(isOptional = true))

        assertEquals(listOf(checkbox, label, price), fold(figma, compose).children)
    }
    /** A group is left alone when Compose has as many children as the Figma parent. */
    @Test
    fun `keeps groups when Compose has the same child count`() {
        val figma = row(row(text("A"), text("B")), row(text("C")))

        assertSame(figma, fold(figma, row(text("X"), text("Y"))))
    }

    /** A margin on a group's first child contributes to the preceding gap in its parent. */
    @Test
    fun `carries the first child margin across an opened group boundary`() {
        val a = text("A")
        val b = text("B")
        val c = text("C")
        val figma = column(a, column(column(b, padding = PaddingValues(topDp = 8f)), c), spacing = 4f)
        val compose = column(a, b, c)

        assertEquals(IrValue.Known(Spacing.Variable(listOf(12f, 0f))), fold(figma, compose).spacing)
    }
    /** A folded margin still produces a spacing diagnostic when Compose uses a different gap. */
    @Test
    fun `reports a different gap after folding a margin`() {
        val figma = column(text("A"), column(text("B"), padding = PaddingValues(topDp = 8f)))
        val compose = column(text("A"), text("B"), spacing = 12f)

        val diagnostics = SpacingToleranceRule().evaluate(fold(figma, compose), compose, ValidationContext())

        assertEquals("SPACING_MISMATCH", diagnostics.single().ruleId)
    }

    /** Fixed inner gaps survive while the space between groups is left unknown. */
    @Test
    fun `keeps fixed gaps on both sides of flexible space`() {
        val figma = row(row(text("A"), text("B"), spacing = 8f), row(text("C"), text("D"), spacing = 4f))
            .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))
        val compose = row(text("A"), text("B"), text("C"), text("D"))

        assertEquals(IrValue.Known(Spacing.Variable(listOf(8f, null, 4f))), fold(figma, compose).spacing)
    }

    /** A margin remains visible when the gap it would join is flexible. */
    @Test
    fun `keeps an explicit margin beside flexible space`() {
        val figma = column(text("A"), column(text("B"), padding = PaddingValues(topDp = 8f)))
            .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))

        assertSame(figma, fold(figma, column(text("A"), text("B"))))
    }
    /** Flattening keeps the parent alignment available to the topology rule. */
    @Test
    fun `reports flexible distribution versus start after grouping is removed`() {
        val figma = row(row(text("A"), text("B")), row(text("C"), text("D")))
            .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))
        val compose = row(text("A"), text("B"), text("C"), text("D"))

        val diagnostics = TopologyRule().evaluate(fold(figma, compose), compose, ValidationContext())

        assertTrue(diagnostics.any { it.ruleId == "ALIGNMENT_PRIMARY_MISMATCH" })
    }

    /** A fixed list with an unmatched child keeps the original groups. */
    @Test
    fun `keeps groups when the flattened count falls short`() {
        val figma = row(row(text("A"), text("B")), row(text("C")))

        assertSame(figma, fold(figma, row(text("A"), text("B"), text("C"), text("D"))))
    }

    /** Separates a 2-child undecorated trailing group into direct children with preserved gap. */
    @Test
    fun `separates two-child trailing group regardless of text content`() {
        val status = text("Online")
        val badge = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("3")))
        val group = row(status, badge, spacing = 6f).copy(id = "trailing:2", padding = PaddingValues(startDp = 8f).let { IrValue.Known(it) })
        val figma = row(text("Title"), group)
            .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))
        val compose = row(text("Title"), text("Status"), ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), children = listOf(text("Count"))))
        val hints = LayoutMatchHints(mapOf("trailing:2" to DesignSectionHints(null, isUndecoratedFrame = true)))

        val separated = separateTrailingGroup(figma, compose, hints)

        assertEquals(listOf<LayoutNode>(figma.children[0], status, badge), separated.children)
        assertEquals(IrValue.Known(Spacing.Variable(listOf(null, 6f))), separated.spacing)
    }

    private fun fixed(dp: Float) = SizingConstraints(
        horizontal = IrValue.Known(SizingRule.FIXED(dp)),
        vertical = IrValue.Known(SizingRule.FIXED(dp))
    )

    private fun spaceBetweenRow(vararg children: LayoutNode) = row(*children)
        .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))

    /**
     * Keeps the last design frame when it is the partner of the Compose slot, e.g. a 48dp
     * `Next week` frame around a 24dp icon frame against `IconButton { Icon() }`.
     */
    @Test
    fun `keeps a trailing icon button frame that matches the Compose button`() {
        fun designButton(id: String) = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            id = id,
            constraints = fixed(48f),
            children = listOf(
                ContainerNode(IrValue.Unknown("Figma container lacks Auto Layout direction"), constraints = fixed(24f),
                    children = listOf(LeafNode(kind = LeafKind.ICON)))
            )
        )
        fun composeButton() = ContainerNode(
            IrValue.Known(LayoutDirection.HORIZONTAL),
            name = "IconButton",
            constraints = fixed(48f),
            children = listOf(LeafNode(kind = LeafKind.ICON, constraints = fixed(24f)))
        )
        val figma = spaceBetweenRow(designButton("previous"), text("Week 51"), designButton("next"))
        val compose = spaceBetweenRow(composeButton(), text("Week 51"), composeButton())
        val hints = LayoutMatchHints(mapOf("next" to DesignSectionHints(null, isUndecoratedFrame = true)))

        assertSame(figma, separateTrailingGroup(figma, compose, hints))
    }

    /** Still opens a trailing margin frame around a text when Compose has the text directly. */
    @Test
    fun `opens a trailing frame around a text`() {
        val price = text("12 kr")
        val wrapper = ContainerNode(IrValue.Known(LayoutDirection.HORIZONTAL), id = "price", children = listOf(price))
        val figma = spaceBetweenRow(text("Total"), wrapper)
        val compose = spaceBetweenRow(text("Total"), text("12 kr"))
        val hints = LayoutMatchHints(mapOf("price" to DesignSectionHints(null, isUndecoratedFrame = true)))

        assertEquals(listOf<LayoutNode>(figma.children[0], price), separateTrailingGroup(figma, compose, hints).children)
    }

    /** Separates a flat 3+-child trailing group into lead + tail container for RepeatNode tails. */
    @Test
    fun `separates flat multi-child trailing group when Compose nests tail repeat`() {
        val lead = text("12:30")
        val tagA = text("VIP")
        val tagB = text("HD")
        val group = row(lead, tagA, tagB, spacing = 4f).copy(id = "trailing:3")
        val figma = row(text("Movie"), group)
            .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))
        val composeTail = row(RepeatNode(nodes = listOf(text("Tag"))))
        val compose = row(text("Movie"), text("Time"), composeTail)
        val hints = LayoutMatchHints(mapOf("trailing:3" to DesignSectionHints(null, isUndecoratedFrame = true)))

        val separated = separateTrailingGroup(figma, compose, hints)

        assertEquals(3, separated.children.size)
        assertEquals(lead, separated.children[1])
        val tailContainer = separated.children[2] as ContainerNode
        assertEquals(listOf<LayoutNode>(tagA, tagB), tailContainer.children)
    }

    /**
     * Keeps a flat trailing list when both sides already have the same number of children,
     * e.g. `[Header, List]` against `Column { Header(); Column { items.forEach { ... } } }`.
     */
    @Test
    fun `keeps flat trailing group when the child counts already match`() {
        val header = column(text("Question"), text("Hint"))
        val list = column(row(text("A")), row(text("B")), row(text("C"))).copy(id = "trailing:list")
        val figma = column(header, list)
        val compose = column(column(text("Question"), text("Hint")), column(RepeatNode(nodes = listOf(row(text("Answer"))))))
        val hints = LayoutMatchHints(mapOf("trailing:list" to DesignSectionHints(null, isUndecoratedFrame = true)))

        assertSame(figma, separateTrailingGroup(figma, compose, hints))
    }

    /** Leaves a trailing group intact when Compose's trailing types are structurally incompatible. */
    @Test
    fun `keeps trailing group when Compose trailing child types do not match`() {
        val group = row(text("Left"), text("Right"), spacing = 6f).copy(id = "trailing:bad")
        val figma = row(text("Title"), group)
            .copy(spacing = IrValue.Absent, alignment = Alignment(primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN)))
        val compose = row(text("Title"), LeafNode(LeafKind.ICON), LeafNode(LeafKind.ICON))
        val hints = LayoutMatchHints(mapOf("trailing:bad" to DesignSectionHints(null, isUndecoratedFrame = true)))

        assertSame(figma, separateTrailingGroup(figma, compose, hints))
    }

    /**
     * An unpadded horizontal row whose leading child is a padded, undecorated horizontal group
     * (`Ingredient > [Completable list item (padded), trailing icon]`) flattens against a flat
     * Compose `ListItem`, promoting the inner padding while keeping the trailing icon for MISSING reporting.
     */
    @Test
    fun `flattens padded leading same-direction group with outer trailing icon`() {
        val box = ContainerNode(
            direction = IrValue.Known(LayoutDirection.HORIZONTAL),
            constraints = SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FIXED(30f)),
                vertical = IrValue.Known(SizingRule.FIXED(30f))
            )
        )
        val label = text("600 g Chicken breast")
        val innerPadding = PaddingValues(startDp = 16f, topDp = 8f, endDp = 24f, bottomDp = 8f)
        val innerRow = row(box, label, spacing = 16f).copy(
            id = "ing:inner",
            padding = IrValue.Known(innerPadding)
        )
        val trailingIcon = LeafNode(LeafKind.ICON, name = "icon/add_grocery")
        val figma = row(innerRow, trailingIcon, spacing = 8f)
        val compose = row(
            box.copy(direction = IrValue.Known(LayoutDirection.STACK)),
            label,
            spacing = 16f
        ).copy(padding = IrValue.Known(PaddingValues(startDp = 16f, topDp = 8f, endDp = 16f, bottomDp = 8f)))
        val hints = LayoutMatchHints(mapOf("ing:inner" to DesignSectionHints(null, isUndecoratedFrame = true)))

        val folded = foldFigmaGroupingWrappers(figma, compose, hints).container

        assertEquals(listOf<LayoutNode>(box, label, trailingIcon), folded.children)
        assertEquals(IrValue.Known(innerPadding), folded.padding)
        assertEquals(IrValue.Known(Spacing.Variable(listOf(16f, 8f))), folded.spacing)
    }

    /** Two design sections, each with a row and a line below it. */
    private fun designSections(): ContainerNode {
        fun section(label: String) = column(row(text(label), text("3")), LeafNode(LeafKind.DIVIDER), spacing = 4f)
        return column(section("Fruit"), section("Bakery"))
    }

    /** `sections.forEach { Column { Row { ... }; HorizontalDivider() } }` keeps each design section as one layer. */
    @Test
    fun `keeps a group that is one item of the loop`() {
        val figma = designSections()
        val item = column(row(text("name"), text("count")), LeafNode(LeafKind.DIVIDER))

        val folded = fold(figma, column(RepeatNode(nodes = listOf(item))))

        assertEquals(figma.children, folded.children)
    }

    /** A group is still opened when the loop's item is only a part of it, or has other content. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["single row", "other order", "other direction"])
    fun `opens a group that is not one item of the loop`(case: String) {
        val figma = designSections()
        val divider = LeafNode(LeafKind.DIVIDER)
        val item = when (case) {
            "single row" -> row(text("name"), text("count"))
            "other order" -> column(divider, row(text("name"), text("count")))
            else -> column(column(text("name"), text("count")), divider)
        }

        val folded = fold(figma, column(RepeatNode(nodes = listOf(item))))

        assertEquals(figma.children.flatMap { (it as ContainerNode).children }, folded.children)
    }

    /** Two design sections with a heading and two rows each. */
    private fun designSectionsWithRows(): ContainerNode {
        fun section(label: String) = column(text(label), row(text("A"), text("1")), row(text("B"), text("2")), spacing = 4f)
        return column(section("Fruit"), section("Bakery"))
    }

    /** `sections.forEach { Column { Text(it.title); it.rows.forEach { Row { ... } } } }` keeps each design section. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["loop", "loop in a column", "optional text before the loop"])
    fun `keeps a group that is a section with its own loop`(case: String) {
        val figma = designSectionsWithRows()
        val rows = RepeatNode(nodes = listOf(row(text("name"), text("count"))))
        val item = when (case) {
            "loop" -> column(text("title"), rows)
            "loop in a column" -> column(text("title"), column(rows).copy(role = ContainerRole.LAYOUT))
            else -> column(text("title"), text("note").copy(isOptional = true), rows)
        }

        val folded = fold(figma, column(RepeatNode(nodes = listOf(item))))

        assertEquals(figma.children, folded.children)
    }

    /** A group is still opened when the inner loop's items lie in the group's own direction, or another part differs. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["items in the same direction", "icon as heading", "no inner loop"])
    fun `opens a group that is not a section with its own loop`(case: String) {
        val figma = designSectionsWithRows()
        val rows = RepeatNode(nodes = listOf(row(text("name"), text("count"))))
        val item = when (case) {
            "items in the same direction" -> column(text("title"), RepeatNode(nodes = listOf(column(text("name")))))
            "icon as heading" -> column(LeafNode(LeafKind.ICON), rows)
            else -> column(text("title"), row(text("name"), text("count")))
        }

        val folded = fold(figma, column(RepeatNode(nodes = listOf(item))))

        assertEquals(figma.children.flatMap { (it as ContainerNode).children }, folded.children)
    }

    /** A design column with a group that has [groupPadding] around its label and options. */
    private fun designWithPaddedGroup(groupPadding: PaddingValues): ContainerNode =
        column(text("Name"), column(text("Type"), row(text("Visited")), spacing = 4f, padding = groupPadding), spacing = 16f)

    /** `Text("Name"); if (canChoose) { Text("Type"); Row { ... } }`. */
    private fun codeWithCondition(vararg shown: LayoutNode): ContainerNode =
        column(text("Name"), ChoiceNode(listOf(ChoiceBranch(shown.toList()), ChoiceBranch(emptyList()))))

    /** The 8dp above the group is part of the distance to the text before it: 16dp + 8dp. */
    @Test
    fun `opens a group with padding above it when a condition shows its children`() {
        val folded = fold(designWithPaddedGroup(PaddingValues(topDp = 8f)), codeWithCondition(text("Type"), row(text("Visited"))))

        assertEquals(IrValue.Known(Spacing.Variable(listOf(24f, 4f))), folded.spacing)
    }

    /** Padding at the sides moves the children, so the group is a layer of its own. */
    @Test
    fun `keeps a group with padding at its sides`() {
        val figma = designWithPaddedGroup(PaddingValues(startDp = 8f, topDp = 8f))

        assertSame(figma, fold(figma, codeWithCondition(text("Type"), row(text("Visited")))))
    }

    /** The condition shows the same group as the design, so opening it would leave its children without partners. */
    @Test
    fun `keeps a group that the condition shows as a whole`() {
        val figma = designWithPaddedGroup(PaddingValues(topDp = 8f))
        val group = column(text("Type"), row(text("Visited")), spacing = 4f)

        assertEquals(figma.children, fold(figma, codeWithCondition(group, text("Note"))).children)
    }

    /**
     * `Text(); Column(); repeat(2) { Text() }` draws four children. A design with four layers already has one layer
     * for each, so its group stays. With three layers, the group must hold more than one of them.
     */
    @ParameterizedTest(name = "{0} options in the design")
    @ValueSource(ints = [2, 1])
    fun `keeps groups when the code draws as many children as the design`(options: Int) {
        val group = column(text("Password"), text("Help"))
        val figma = column(text("Title"), group, *Array(options) { text("Option") })
        val compose = column(text("Title"), column(text("Password")), RepeatNode(listOf(text("Option")), count = IrValue.Known(2)))

        assertEquals(options == 2, group in fold(figma, compose).children)
    }
}
