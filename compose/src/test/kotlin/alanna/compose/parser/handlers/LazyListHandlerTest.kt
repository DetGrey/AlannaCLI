package alanna.compose.parser.handlers

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [LazyListHandler], verifying Single Template Extraction across `LazyColumn` and `LazyRow`.
 */
@ExtendWith(PsiTestExtension::class)
class LazyListHandlerTest {

    private val handler = LazyListHandler()

    /**
     * Checks that the handler uses reverse layout for the default arrangement only.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "LazyColumn() | START",
            "LazyColumn(reverseLayout = false) | START",
            "LazyRow(Modifier, state, padding, true) | END",
            "LazyColumn(reverseLayout = reverse) | END",
            "LazyColumn(reverseLayout = enabled()) | ",
            "LazyRow(reverseLayout = true, horizontalArrangement = Arrangement.Center) | CENTER"
        ]
    )
    fun `uses reverse layout for the default arrangement only`(
        listCall: String,
        placement: PrimaryAlignment?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "AlignmentScreen.kt", """
            @Composable
            fun AlignmentScreen() {
                val reverse = true
                $listCall { item { Text("Item") } }
            }
        """)

        assertEquals(placement.knownOrUnknown("reverseLayout value could not be read"), assertIs<ContainerNode>(root).alignment.primary)
    }

    /**
     * Checks that the handler transforms scrollable list into ContainerNode with corresponding direction.
     */
    @ParameterizedTest(name = "transforms {0} into ContainerNode with direction {1}")
    @CsvSource(
        "LazyColumn, VERTICAL",
        "LazyRow, HORIZONTAL"
    )
    fun `transforms scrollable list into ContainerNode with corresponding direction`(
        calleeName: String,
        expectedDirection: LayoutDirection,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName {
                    item {
                        Text("Item")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(expectedDirection, container.direction.knownValue())
        assertEquals(1, container.children.size)
        val text = assertIs<TextNode>(container.children[0])
        assertEquals("Item", text.text)
    }

    /**
     * Checks that the handler wires arrangement parameter into container spacing for both vertical and horizontal lists.
     */
    @ParameterizedTest(name = "wires {1} on {0} into container spacing")
    @CsvSource(
        "LazyColumn, verticalArrangement",
        "LazyRow, horizontalArrangement"
    )
    fun `wires arrangement parameter into container spacing for both vertical and horizontal lists`(
        calleeName: String,
        arrangementArg: String,
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, "$calleeName($arrangementArg = Arrangement.spacedBy(16.dp)) {}").single()

        val container = assertIs<ContainerNode>(root)
        assertEquals(Spacing.Uniform(16f), container.spacing.knownValue())
    }

    /**
     * Checks that the handler extracts single template item from items collection declaration.
     */
    @ParameterizedTest(name = "extracts single template item from items collection in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `extracts single template item from items collection declaration`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}ItemsScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}ItemsScreen() {
                $calleeName {
                    items(listOf("A", "B", "C")) { item ->
                        Text(item)
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children[0])
        assertIs<TextNode>(repeatNode.nodes.single())
    }

    /**
     * Checks that the handler extracts an integer repetition count from items count parameter resolving local variables.
     */
    @ParameterizedTest(name = "extracts repeat count from items(count = N) in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `extracts repeat count from items count resolving local variables`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}CountScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}CountScreen() {
                val totalItems = 5
                $calleeName {
                    items(count = totalItems) {
                        Text("List Item")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children[0])
        val count = assertIs<IrValue.Known<*>>(repeatNode.count)
        assertEquals(5, count.value)
    }

    /**
     * Checks that the handler extracts both header item and templated items in sequential order.
     */
    @ParameterizedTest(name = "extracts header item and templated items in sequential order in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `extracts both header item and templated items in sequential order`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}CompositeListScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}CompositeListScreen() {
                $calleeName {
                    item {
                        Text("List Title")
                    }
                    items(listOf("1", "2")) {
                        Text("List Row")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(2, container.children.size)
        val header = assertIs<TextNode>(container.children[0])
        val repeatNode = assertIs<RepeatNode>(container.children[1])
        val row = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals("List Title", header.text)
        assertEquals("List Row", row.text)
    }

    /**
     * Checks that the handler extracts contentPadding parameter on scrollable list.
     */
    @ParameterizedTest(name = "extracts contentPadding parameter on {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `extracts contentPadding parameter on scrollable list`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, "$calleeName(contentPadding = PaddingValues(16.dp)) {}").single()

        val container = assertIs<ContainerNode>(root)
        assertEquals(PaddingValues.all(16f), container.scrollContentInsets.knownValue())
    }

    /**
     * Verifies that the line of a written `contentPadding` is kept, and that a list without one has no line.
     */
    @ParameterizedTest(name = "contentPadding [{0}] is located on line {1}")
    @CsvSource("'contentPadding = PaddingValues(16.dp)', 5", "'reverseLayout = false', ")
    fun `records the line of contentPadding`(argument: String, expectedLine: Int?, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(tempDir, "PaddedList.kt", """
            @Composable
            fun PaddedList() {
                LazyColumn(
                    modifier = Modifier,
                    $argument
                ) { item { Text("Item") } }
            }
        """)

        assertEquals(expectedLine, assertIs<ContainerNode>(root).scroll?.insetsLocation?.line)
    }

    /**
     * Checks that the handler maps a single conditional item without an else branch into an optional child.
     */
    @ParameterizedTest(name = "maps conditional item in {0} into optional child")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `maps single conditional item into child marked with isOptional true`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}SingleIfScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}SingleIfScreen(showAdmin: Boolean) {
                $calleeName {
                    if (showAdmin) {
                        item {
                            Text("Admin Section")
                        }
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val textNode = assertIs<TextNode>(container.children[0])
        assertTrue(textNode.isOptional)
        assertEquals("Admin Section", textNode.text)
    }

    /**
     * Checks that the handler maps an if-else choice between item and items into a ChoiceNode.
     */
    @ParameterizedTest(name = "maps if-else branch between item and items in {0} into ChoiceNode")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `maps if-else branch between item and items into ChoiceNode`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}IfElseScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}IfElseScreen(isEmpty: Boolean) {
                $calleeName {
                    if (isEmpty) {
                        item {
                            Text("Empty State")
                        }
                    } else {
                        items(listOf("1", "2")) { book ->
                            Text("Book Card")
                        }
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val choice = assertIs<ChoiceNode>(container.children[0])
        assertFalse(choice.isOptional)
        assertEquals(2, choice.branches.size)

        val emptyText = assertIs<TextNode>(choice.branches[0].nodes.single())
        assertEquals("Empty State", emptyText.text)

        val repeatNode = assertIs<RepeatNode>(choice.branches[1].nodes.single())
        val bookText = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals("Book Card", bookText.text)
    }

    /**
     * Checks that multiple conditional items in a single branch without an else create a ChoiceNode with an empty alternative.
     */
    @ParameterizedTest(name = "maps multiple conditional items in single branch into ChoiceNode in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `maps multiple conditional items in single branch into ChoiceNode with empty alternative`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}MultiItemIfScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}MultiItemIfScreen(expanded: Boolean) {
                $calleeName {
                    if (expanded) {
                        item { Text("Item 1") }
                        item { Text("Item 2") }
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val choice = assertIs<ChoiceNode>(container.children[0])
        assertEquals(2, choice.branches.size)
        assertEquals(2, choice.branches[0].nodes.size)
        assertTrue(choice.branches[1].nodes.isEmpty())
    }

    /**
     * Checks that direct and conditional items maintain declaration order in the list.
     */
    @ParameterizedTest(name = "preserves declaration order across direct and conditional lazy items in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `preserves declaration order across direct and conditional lazy items`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}OrderedListScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}OrderedListScreen(showAdmin: Boolean) {
                $calleeName {
                    item { Text("Header") }
                    if (showAdmin) {
                        item { Text("Admin") }
                    }
                    item { Text("Footer") }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(3, container.children.size)
        val header = assertIs<TextNode>(container.children[0])
        val admin = assertIs<TextNode>(container.children[1])
        val footer = assertIs<TextNode>(container.children[2])

        assertEquals("Header", header.text)
        assertFalse(header.isOptional)

        assertEquals("Admin", admin.text)
        assertTrue(admin.isOptional)

        assertEquals("Footer", footer.text)
        assertFalse(footer.isOptional)
    }

    /**
     * Checks that itemsIndexed inside a conditional branch extracts template correctly.
     */
    @ParameterizedTest(name = "extracts template item from itemsIndexed inside conditional branch in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `extracts template item from itemsIndexed inside conditional branch`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}ItemsIndexedScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.foundation.lazy.itemsIndexed
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}ItemsIndexedScreen(hasItems: Boolean) {
                $calleeName {
                    if (hasItems) {
                        itemsIndexed(listOf("A", "B")) { index, item ->
                            Text(item)
                        }
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children[0])
        assertTrue(repeatNode.isOptional)
        assertIs<TextNode>(repeatNode.nodes.single())
    }

    /**
     * Checks that a nested lazy list resets and establishes its own scope without leakage across orientations.
     */
    @ParameterizedTest(name = "extracts nested {1} inside {0} without scope leakage")
    @CsvSource(
        "LazyColumn, LazyRow, VERTICAL, HORIZONTAL",
        "LazyRow, LazyColumn, HORIZONTAL, VERTICAL"
    )
    fun `extracts nested lazy list without scope leakage`(
        outerCallee: String,
        innerCallee: String,
        expectedOuterDirection: LayoutDirection,
        expectedInnerDirection: LayoutDirection,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "Nested${outerCallee}Screen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$outerCallee
            import androidx.compose.foundation.lazy.$innerCallee
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun Nested${outerCallee}Screen() {
                $outerCallee {
                    item {
                        Text("Category")
                        $innerCallee {
                            items(listOf("1", "2")) {
                                Text("Row Item")
                            }
                        }
                    }
                }
            }
            """
        )

        val outerContainer = assertIs<ContainerNode>(root)
        assertEquals(expectedOuterDirection, outerContainer.direction.knownValue())
        assertEquals(2, outerContainer.children.size)

        val categoryText = assertIs<TextNode>(outerContainer.children[0])
        assertEquals("Category", categoryText.text)

        val innerContainer = assertIs<ContainerNode>(outerContainer.children[1])
        assertEquals(expectedInnerDirection, innerContainer.direction.knownValue())
        assertEquals(1, innerContainer.children.size)
        val repeatNode = assertIs<RepeatNode>(innerContainer.children[0])
        val rowItem = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals("Row Item", rowItem.text)
    }

    /**
     * Checks that same-named item call outside lazy list scope does not emit UI nodes across standard containers.
     */
    @ParameterizedTest(name = "ignores lowercase item call outside lazy list inside {0}")
    @ValueSource(strings = ["Column", "Row", "Box"])
    fun `ignores lowercase item call outside lazy list scope`(
        containerName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "OutsideScope${containerName}Screen.kt",
            """
            package test
            import androidx.compose.foundation.layout.$containerName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun OutsideScope${containerName}Screen() {
                $containerName {
                    item {
                        Text("Should be ignored")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(0, container.children.size)
    }

    /**
     * Checks that the handler inlines intra-file helper extension functions on LazyListScope.
     */
    @ParameterizedTest(name = "inlines intra-file helper extension function in {0}")
    @ValueSource(strings = ["LazyColumn", "LazyRow"])
    fun `inlines intra-file helper extension function on lazy list scope`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}HelperScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.foundation.lazy.LazyListScope
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}HelperScreen() {
                $calleeName {
                    item { Text("Header") }
                    adminSection()
                }
            }

            @Composable
            private fun LazyListScope.adminSection() {
                item { Text("Inlined Admin") }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(2, container.children.size)
        val header = assertIs<TextNode>(container.children[0])
        val admin = assertIs<TextNode>(container.children[1])
        assertEquals("Header", header.text)
        assertEquals("Inlined Admin", admin.text)
    }

    /**
     * Verifies that lazy grid and staggered grid composables extract direction, arrangement/spacing,
     * contentPadding, and lazy item templates as a lazy container.
     */
    @ParameterizedTest(name = "transforms {0} with direction {1}")
    @CsvSource(
        "LazyVerticalGrid, VERTICAL",
        "LazyHorizontalGrid, HORIZONTAL",
        "LazyVerticalStaggeredGrid, VERTICAL",
        "LazyHorizontalStaggeredGrid, HORIZONTAL"
    )
    fun `transforms lazy grid and staggered grid into lazy ContainerNode`(
        calleeName: String,
        expectedDirection: LayoutDirection,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val gridDimArg = if (expectedDirection == LayoutDirection.VERTICAL) "columns" else "rows"
        val spacingArg = when (calleeName) {
            "LazyVerticalStaggeredGrid" -> "verticalItemSpacing = 12.dp"
            "LazyHorizontalStaggeredGrid" -> "horizontalItemSpacing = 12.dp"
            "LazyVerticalGrid" -> "verticalArrangement = Arrangement.spacedBy(12.dp)"
            else -> "horizontalArrangement = Arrangement.spacedBy(12.dp)"
        }
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.PaddingValues
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    $gridDimArg = GridCells.Fixed(2),
                    contentPadding = PaddingValues(16.dp),
                    $spacingArg
                ) {
                    item { Text("Promo Banner") }
                    itemsIndexed(listOf("A", "B")) { _, item ->
                        Text(item)
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(expectedDirection, container.direction.knownValue())
        assertTrue(container.isScrollable)
        assertTrue(container.isLazyContainer)
        assertEquals(Spacing.Uniform(12f), container.spacing.knownValue())
        assertEquals(PaddingValues.all(16f), container.scrollContentInsets.knownValue())
        assertEquals(2, container.children.size)
        assertEquals("Promo Banner", assertIs<TextNode>(container.children[0]).text)
        assertIs<RepeatNode>(container.children[1])
    }

    /**
     * Checks that lazy lists get the lazy list role and lazy grids get the lazy grid role.
     */
    @ParameterizedTest
    @CsvSource(
        "LazyColumn, LAZY_LIST",
        "LazyRow, LAZY_LIST",
        "LazyVerticalGrid, LAZY_GRID",
        "LazyHorizontalGrid, LAZY_GRID",
        "LazyVerticalStaggeredGrid, LAZY_GRID",
        "LazyHorizontalStaggeredGrid, LAZY_GRID"
    )
    fun `gives lazy lists and grids their own roles`(calleeName: String, expected: ContainerRole, psi: PsiTestEnvironment) {
        val container = assertIs<ContainerNode>(psi.handleCall(handler, "$calleeName {}").single())

        assertEquals(expected, container.role)
    }

    /**
     * Verifies that a project `LazyListScope` extension function in a sibling file is inlined into
     * the enclosing `LazyColumn`'s children.
     */
    @Test
    fun `inlines LazyListScope extension function from sibling file`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val pkgDir = Files.createDirectories(tempDir.resolve("src/main/kotlin/com/example/ui"))
        Files.writeString(
            pkgDir.resolve("MealContent.kt"),
            """
            package com.example.ui
            import androidx.compose.foundation.lazy.LazyListScope
            import androidx.compose.material3.Text

            fun LazyListScope.mealPlanItems() {
                item { Text("Date") }
                item { Text("Meal type") }
            }
            """.trimIndent()
        )
        val parsed = psi.createAndParse(
            pkgDir,
            "MealScreen.kt",
            """
            package com.example.ui
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.runtime.Composable

            @Composable
            fun MealScreen() {
                LazyColumn {
                    mealPlanItems()
                }
            }
            """
        )
        val transformer = ComposeIrTransformer(externalComposableResolver = ExternalComposableResolver(psi.parser))
        val root = assertIs<ContainerNode>(
            transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3)
        )

        assertEquals(2, root.children.size)
        assertEquals("Date", assertIs<TextNode>(root.children[0]).text)
        assertEquals("Meal type", assertIs<TextNode>(root.children[1]).text)
    }

    /**
     * Verifies that `LazyVerticalGrid` and `LazyHorizontalGrid` extract fixed column/row counts
     * (literals and constants) and cross-axis spacing into `ContainerNode.grid`, while adaptive
     * cells resolve to `IrValue.Unknown`.
     */
    @ParameterizedTest(name = "{0}({1}) -> expectedSpan={2}")
    @CsvSource(
        "LazyVerticalGrid, 'columns = GridCells.Fixed(3)', 3",
        "LazyVerticalGrid, 'columns = GridCells.Fixed(COLS)', 4",
        "LazyHorizontalGrid, 'rows = GridCells.Fixed(2)', 2",
        "LazyVerticalGrid, 'columns = GridCells.Adaptive(120.dp)', "
    )
    fun `extracts grid span count and cross-axis spacing for lazy grids`(
        calleeName: String,
        spanArg: String,
        expectedSpan: Int?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val crossArg = if (calleeName == "LazyVerticalGrid") {
            "horizontalArrangement = Arrangement.spacedBy(12.dp)"
        } else {
            "verticalArrangement = Arrangement.spacedBy(12.dp)"
        }
        val root = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "GridScreen.kt",
                """
                package test
                import androidx.compose.foundation.layout.Arrangement
                import androidx.compose.foundation.lazy.grid.GridCells
                import androidx.compose.foundation.lazy.grid.$calleeName
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable
                import androidx.compose.ui.unit.dp

                private const val COLS = 4

                @Composable
                fun GridScreen() {
                    $calleeName($spanArg, $crossArg) {
                        item { Text("A") }
                    }
                }
                """
            )
        )

        val grid = root.grid
        assertTrue(grid != null)
        assertEquals(expectedSpan, grid.spanCount.knownValue())
        if (expectedSpan == null) {
            assertIs<IrValue.Unknown>(grid.spanCount)
        }
        assertEquals(Spacing.Uniform(12f), grid.crossAxisSpacing.knownValue())
    }

    /** A sticky header is drawn once, like `item { ... }`, while `items(...)` gives a repeat. */
    @Test
    fun `reads stickyHeader as a single item before the repeated rows`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(tempDir, "HeaderScreen.kt", """
            @Composable
            fun HeaderScreen(rows: List<String>) {
                LazyColumn {
                    stickyHeader { Text("Section") }
                    items(rows) { row -> Text(row) }
                }
            }
        """)

        val (header, rows) = assertIs<ContainerNode>(root).children

        assertEquals("Section", assertIs<TextNode>(header).text)
        assertIs<RepeatNode>(rows)
    }

    /**
     * A `LazyListScope` lambda passed to another composable holds list items when that composable calls it
     * directly in its list.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["content()", "content.invoke()"])
    fun `reads items from a list content lambda passed as a parameter`(
        slotCall: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "SlotListScreen.kt", """
            @Composable
            fun SlotListScreen(rows: List<String>) {
                ListFrame {
                    item { Text("First") }
                    items(rows) { row -> Text(row) }
                }
            }

            @Composable
            private fun ListFrame(content: LazyListScope.() -> Unit) {
                LazyColumn { $slotCall }
            }
        """)

        val (first, rows) = assertIs<ContainerNode>(root).children

        assertEquals("First", assertIs<TextNode>(first).text)
        assertIs<RepeatNode>(rows)
    }

    /** A lambda called inside `item { ... }` holds ordinary content, so its own `item` calls declare nothing. */
    @Test
    fun `does not read list items from a lambda called inside an item`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(tempDir, "ItemSlotScreen.kt", """
            @Composable
            fun ItemSlotScreen() {
                ItemFrame {
                    Text("Shown")
                    item { Text("Not a list item") }
                }
            }

            @Composable
            private fun ItemFrame(content: @Composable () -> Unit) {
                LazyColumn { item { content() } }
            }
        """)

        assertEquals(listOf("Shown"), assertIs<ContainerNode>(root).children.map { (it as? TextNode)?.text })
    }
}
