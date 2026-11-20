package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.RepeatNode
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

/**
 * Unit tests for [LazyListHandler], verifying Single Template Extraction across `LazyColumn` and `LazyRow`.
 */
@ExtendWith(PsiTestExtension::class)
class LazyListHandlerTest {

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

        assertEquals(placement.knownOrUnknown(), assertInstanceOf(ContainerNode::class.java, root).alignment.primary)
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(expectedDirection, container.direction.knownValue())
        assertEquals(1, container.children.size)
        val text = assertInstanceOf(TextNode::class.java, container.children[0])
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}SpacingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun ${calleeName}SpacingScreen() {
                $calleeName($arrangementArg = Arrangement.spacedBy(16.dp)) {
                    item {
                        Text("Header")
                    }
                }
            }
            """
        )

        val container = assertInstanceOf(ContainerNode::class.java, root)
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        val repeatNode = assertInstanceOf(RepeatNode::class.java, container.children[0])
        assertInstanceOf(TextNode::class.java, repeatNode.nodes.single())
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        val repeatNode = assertInstanceOf(RepeatNode::class.java, container.children[0])
        val count = assertInstanceOf(IrValue.Known::class.java, repeatNode.count)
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(2, container.children.size)
        val header = assertInstanceOf(TextNode::class.java, container.children[0])
        val repeatNode = assertInstanceOf(RepeatNode::class.java, container.children[1])
        val row = assertInstanceOf(TextNode::class.java, repeatNode.nodes.single())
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}PaddingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.PaddingValues
            import androidx.compose.foundation.lazy.$calleeName
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun ${calleeName}PaddingScreen() {
                $calleeName(contentPadding = PaddingValues(16.dp)) {
                    item { Text("Padded list item") }
                }
            }
            """
        )

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(PaddingValues.all(16f), container.scrollContentInsets.knownValue())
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        val textNode = assertInstanceOf(TextNode::class.java, container.children[0])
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        val choice = assertInstanceOf(ChoiceNode::class.java, container.children[0])
        assertFalse(choice.isOptional)
        assertEquals(2, choice.branches.size)

        val emptyText = assertInstanceOf(TextNode::class.java, choice.branches[0].nodes.single())
        assertEquals("Empty State", emptyText.text)

        val repeatNode = assertInstanceOf(RepeatNode::class.java, choice.branches[1].nodes.single())
        val bookText = assertInstanceOf(TextNode::class.java, repeatNode.nodes.single())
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        val choice = assertInstanceOf(ChoiceNode::class.java, container.children[0])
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(3, container.children.size)
        val header = assertInstanceOf(TextNode::class.java, container.children[0])
        val admin = assertInstanceOf(TextNode::class.java, container.children[1])
        val footer = assertInstanceOf(TextNode::class.java, container.children[2])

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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        val repeatNode = assertInstanceOf(RepeatNode::class.java, container.children[0])
        assertTrue(repeatNode.isOptional)
        assertInstanceOf(TextNode::class.java, repeatNode.nodes.single())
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

        val outerContainer = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(expectedOuterDirection, outerContainer.direction.knownValue())
        assertEquals(2, outerContainer.children.size)

        val categoryText = assertInstanceOf(TextNode::class.java, outerContainer.children[0])
        assertEquals("Category", categoryText.text)

        val innerContainer = assertInstanceOf(ContainerNode::class.java, outerContainer.children[1])
        assertEquals(expectedInnerDirection, innerContainer.direction.knownValue())
        assertEquals(1, innerContainer.children.size)
        val repeatNode = assertInstanceOf(RepeatNode::class.java, innerContainer.children[0])
        val rowItem = assertInstanceOf(TextNode::class.java, repeatNode.nodes.single())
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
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

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(2, container.children.size)
        val header = assertInstanceOf(TextNode::class.java, container.children[0])
        val admin = assertInstanceOf(TextNode::class.java, container.children[1])
        assertEquals("Header", header.text)
        assertEquals("Inlined Admin", admin.text)
    }
}
