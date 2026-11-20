package alanna.compose.parser.handlers

import alanna.core.ir.knownValue
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingValues
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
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
        assertEquals(expectedDirection, container.direction)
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
    @Test
    fun `extracts single template item from items collection declaration`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ItemsScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ItemsScreen() {
                LazyColumn {
                    items(listOf("A", "B", "C")) { item ->
                        Text(item)
                    }
                }
            }
            """
        )

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(1, container.children.size)
        assertInstanceOf(TextNode::class.java, container.children[0])
    }

    /**
     * Checks that the handler extracts both header item and templated items in sequential order.
     */
    @Test
    fun `extracts both header item and templated items in sequential order`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CompositeListScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun CompositeListScreen() {
                LazyColumn {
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
        val row = assertInstanceOf(TextNode::class.java, container.children[1])
        assertEquals("List Title", header.text)
        assertEquals("List Row", row.text)
    }

    /**
     * Checks that the handler extracts contentPadding parameter on LazyColumn.
     */
    @Test
    fun `extracts contentPadding parameter on LazyColumn`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LazyColumnPaddingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.PaddingValues
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun LazyColumnPaddingScreen() {
                LazyColumn(contentPadding = PaddingValues(16.dp)) {
                    item { Text("Padded list item") }
                }
            }
            """
        )

        val container = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(PaddingValues.all(16f), container.scrollContentInsets.knownValue())
    }
}
