package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.NavigationRegion
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Tests of how conditions, branches and loops in a composable become optional nodes, [ChoiceNode] and [RepeatNode].
 * They go through [ComposeIrTransformer], because [ControlFlowParser] is an internal part of it.
 */
@ExtendWith(PsiTestExtension::class)
class ControlFlowParserTest {

    /** A fixed false flag removes the hidden child and leaves the next sibling in place. */
    @ParameterizedTest
    @ValueSource(strings = ["false", "hidden"])
    fun `omits AnimatedVisibility content when the flag is false`(
        argument: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "VisibilityScreen.kt",
            """
            package test

            @Composable
            fun VisibilityScreen() {
                val hidden = false
                AnimatedVisibility(visible = $argument) { Text("Hidden") }
                Text("Still here")
            }
            """.trimIndent()
        )

        assertEquals("Still here", assertIs<TextNode>(root).text)
    }

    /** Retains both settled states when visibility is supplied by the app at runtime. */
    @Test
    fun `keeps both alternatives for runtime AnimatedVisibility`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "VisibilityScreen.kt",
            """
            package test

            @Composable
            fun VisibilityScreen(expanded: Boolean) {
                AnimatedVisibility(expanded) { Text("Details") }
            }
            """.trimIndent()
        )

        val alternatives = assertIs<ChoiceNode>(root).branches.map { branch ->
            branch.nodes.map { assertIs<TextNode>(it).text }
        }
        assertEquals(listOf(listOf("Details"), emptyList()), alternatives)
    }

    /**
     * Checks that the transformer extracts single template instance across loop variants into parent container.
     */
    @ParameterizedTest(name = "extracts template child from {0} loop")
    @CsvSource(
        delimiter = '|',
        value = [
            "listOf(\"Alice\", \"Bob\").forEach { name -> Text(text = name) } | name     | KNOWN   | 2",
            "names.map { name -> Text(text = name) }                       | name     | UNKNOWN | 0",
            "names.mapIndexed { index, name -> Text(text = name) }         | name     | UNKNOWN | 0",
            "for (item in listOf(\"A\", \"B\")) { Text(text = item) }          | item     | KNOWN   | 2",
            "repeat(3) { Text(text = \"repeated\") }                           | repeated | KNOWN   | 3",
            "repeat(0) { Text(text = \"zero\") }                               | zero     | KNOWN   | 0"
        ]
    )
    fun `extracts single template instance across loop variants into parent container`(
        loopCode: String,
        expectedText: String,
        countKind: String,
        expectedCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LoopScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LoopScreen() {
                Column {
                    $loopCode
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children.first())
        if (countKind == "KNOWN") {
            val count = assertIs<IrValue.Known<*>>(repeatNode.count)
            assertEquals(expectedCount, count.value)
        } else {
            assertIs<IrValue.Unknown>(repeatNode.count)
        }
        val child = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals(expectedText, child.text)
    }

    /**
     * Checks that a loop over an enum's constants repeats once per declared constant,
     * while a loop over another property of the same name stays unknown.
     */
    @ParameterizedTest(name = "{0} gives count {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Tab.entries.forEach { tab -> Text(text = tab.name) }  | 3",
            "Tab.values().forEach { tab -> Text(text = tab.name) } | 3",
            "Holder.entries.forEach { tab -> Text(text = tab) }    | -1"
        ]
    )
    fun `counts the constants of an iterated enum`(
        loopCode: String,
        expectedCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "TabScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.Text

            enum class Tab { Home, Search, Settings }

            object Holder { val entries = listOf("A") }

            @Composable
            fun TabScreen() {
                Row {
                    $loopCode
                }
            }
            """
        )

        val repeatNode = assertIs<RepeatNode>(assertIs<ContainerNode>(root).children.single())

        if (expectedCount >= 0) {
            assertEquals(IrValue.Known(expectedCount), repeatNode.count)
        } else {
            assertIs<IrValue.Unknown>(repeatNode.count)
        }
    }

    /**
     * Checks that a loop yielding no UI nodes does not emit a RepeatNode.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["repeat(3) { val x = it * 2 }", "val labels = names.map { it.uppercase() }", "names.map { it.uppercase() }"])
    fun `loop yielding no UI nodes emits no RepeatNode`(
        loopCode: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "NoUiLoopScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun NoUiLoopScreen() {
                Column {
                    $loopCode
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertTrue(container.children.isEmpty())
    }

    /**
     * Checks that the transformer resolves local variable declarations when extracting repeat counts.
     */
    @Test
    fun `resolves local variable declarations when extracting repeat counts`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LocalRepeatScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LocalRepeatScreen() {
                val repeatTimes = 4
                Column {
                    repeat(repeatTimes) {
                        Text(text = "Repeated")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val repeatNode = assertIs<RepeatNode>(container.children.first())
        val count = assertIs<IrValue.Known<*>>(repeatNode.count)
        assertEquals(4, count.value)
        val child = assertIs<TextNode>(repeatNode.nodes.single())
        assertEquals("Repeated", child.text)
    }

    /**
     * Checks that the transformer maps if-else expression into ChoiceNode with both alternative branches.
     */
    @Test
    fun `maps if-else expression into ChoiceNode with both alternative branches`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "IfElseScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun IfElseScreen(isEditing: Boolean) {
                Column {
                    if (isEditing) {
                        Text(text = "Edit Mode")
                        Text(text = "Form")
                    } else {
                        Text(text = "View Mode")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val choice = assertIs<ChoiceNode>(container.children.first())
        assertFalse(choice.isOptional)
        assertEquals(
            listOf(listOf("Edit Mode", "Form"), listOf("View Mode")),
            choice.branches.map { branch -> branch.nodes.map { assertIs<TextNode>(it).text } }
        )
    }

    /**
     * `if (showBar) CatalogBottomBar()` gives an optional bar that is still marked as the bottom bar,
     * so it can be matched with a design "Tab Bar".
     */
    @Test
    fun `keeps the bottom bar mark on a bar shown by a condition`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val parsed = psi.createAndParse(
            tempDir,
            "OptionalBarScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.Text

            @Composable
            fun OptionalBarScreen(showBar: Boolean) {
                Column {
                    Text("Body")
                    if (showBar) CatalogBottomBar()
                }
            }

            @Composable
            fun CatalogBottomBar() {
                Row { Text("Home") }
            }
            """.trimIndent()
        )
        val hints = ComposeMatchHintsBuilder()

        val root = psi.transformer.transform(parsed, psi.resolver.resolve(parsed), matchHints = hints, material3 = TEST_MATERIAL3)

        val bar = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.last())
        assertEquals(true to NavigationRegion.BOTTOM, bar.isOptional to hints.build().navigationRegion(bar))
    }

    /**
     * Checks that the transformer maps single if statement into child nodes marked with isOptional true.
     */
    @Test
    fun `maps single if statement into child nodes marked with isOptional true`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "SingleIfScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun SingleIfScreen(hasError: Boolean) {
                Column {
                    if (hasError) {
                        Text(text = "Error message")
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val textNode = assertIs<TextNode>(container.children.first())
        assertTrue(textNode.isOptional)
        assertEquals("Error message", textNode.text)
    }

    /**
     * Checks that the transformer maps when expression into ChoiceNode with branches for each entry.
     */
    @Test
    fun `maps when expression into ChoiceNode with branches for each entry`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "WhenScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun WhenScreen(state: Int) {
                Column {
                    when (state) {
                        1 -> Text(text = "Step 1")
                        2 -> Text(text = "Step 2")
                        else -> {}
                    }
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(1, container.children.size)
        val choice = assertIs<ChoiceNode>(container.children.first())
        assertFalse(choice.isOptional)
        assertEquals(
            listOf(listOf("Step 1"), listOf("Step 2"), emptyList()),
            choice.branches.map { branch -> branch.nodes.map { assertIs<TextNode>(it).text } }
        )
    }

    /**
     * Checks that the transformer keeps multiple nodes under one shared condition.
     */
    @ParameterizedTest
    @ValueSource(strings = ["if (present)", "value?.let"])
    fun `keeps multiple nodes under one shared condition`(
        condition: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "GroupedScreen.kt", """
            @Composable
            fun GroupedScreen(present: Boolean, value: String?) {
                $condition {
                    Text("First")
                    if (present) Text("Nested")
                }
            }
        """)

        val choice = assertIs<ChoiceNode>(root)
        val branches = choice.branches.map { branch ->
            branch.nodes.map { node -> assertIs<TextNode>(node).let { it.text to it.isOptional } }
        }
        assertEquals(listOf(listOf("First" to false, "Nested" to true), emptyList()), branches)
    }

    /**
     * Checks that the transformer preserves the position of an explicit empty if alternative.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = ';',
        value = [
            "if (present) Text(value) else {}; 1; 0",
            "if (present) {} else Text(value); 0; 1"
        ]
    )
    fun `preserves the position of an explicit empty if alternative`(
        expression: String,
        thenCount: Int,
        elseCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "EmptyBranchScreen.kt", """
            @Composable
            fun EmptyBranchScreen(present: Boolean, value: String) {
                $expression
            }
        """)

        val choice = assertIs<ChoiceNode>(root)
        assertEquals(listOf(thenCount, elseCount), choice.branches.map { it.nodes.size })
    }

    /**
     * Checks that the transformer makes a single safe let child optional and skips nonvisual let content.
     */
    @Test
    fun `makes a single safe let child optional and skips nonvisual let content`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "SafeLetScreen.kt", """
            @Composable
            fun SafeLetScreen(value: String?) {
                value?.let { println(it) }
                value?.let { Text(it) }
            }
        """)

        assertTrue(assertIs<TextNode>(root).isOptional)
    }

    /**
     * Checks that the transformer nests guard continuations and keeps preceding UI outside the choice.
     */
    @Test
    fun `nests guard continuations and keeps preceding UI outside the choice`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "GuardScreen.kt", """
            @Composable
            fun GuardScreen(loading: Boolean, missing: Boolean) {
                Scaffold(content = {
                    Text("Header")
                    if (loading) {
                        Text("Loading")
                        return@Scaffold
                    }
                    if (missing) return@Scaffold
                    Text("Main")
                })
            }
        """)

        val children = assertIs<ContainerNode>(root).children
        val loading = assertIs<ChoiceNode>(children[1])
        val missing = assertIs<ChoiceNode>(loading.branches[1].nodes.single())
        val alternatives = listOf(
            listOf(children[0]),
            loading.branches[0].nodes,
            missing.branches[0].nodes,
            missing.branches[1].nodes
        )
        assertEquals(
            listOf(listOf("Header"), listOf("Loading"), emptyList(), listOf("Main")),
            alternatives.map { nodes -> nodes.map { assertIs<TextNode>(it).text } }
        )
    }

    /**
     * Checks that the transformer keeps the outer continuation after a return targeting an inner lambda.
     */
    @Test
    fun `keeps the outer continuation after a return targeting an inner lambda`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "InnerReturnScreen.kt", """
            @Composable
            fun InnerReturnScreen(skip: Boolean) {
                Column {
                    if (skip) {
                        Box inner@ {
                            Text("Inner")
                            return@inner
                        }
                    }
                    Text("Main")
                }
            }
        """)

        val children = assertIs<ContainerNode>(root).children
        assertEquals("Main" to false, assertIs<TextNode>(children.last()).let { it.text to it.isOptional })
    }

    /**
     * Checks that the transformer keeps alert dialog visual slots together under the original condition.
     */
    @Test
    fun `keeps alert dialog visual slots together under the original condition`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "DialogScreen.kt", """
            @Composable
            fun DialogScreen(show: Boolean) {
                if (show) {
                    AlertDialog(
                        onDismissRequest = { DismissEvent() },
                        title = { Text("Title") },
                        text = { Text("Body") },
                        dismissButton = { Text("Cancel") },
                        confirmButton = { Text("Confirm") }
                    )
                }
            }
        """)

        val dialog = assertIs<ContainerNode>(root)
        val actions = assertIs<ContainerNode>(dialog.children.last())
        val slotTexts = listOf(dialog.children.dropLast(1), actions.children).map { nodes ->
            nodes.map { assertIs<TextNode>(it).text }
        }
        assertEquals(true to listOf(listOf("Title", "Body"), listOf("Cancel", "Confirm")), dialog.isOptional to slotTexts)
    }

    /**
     * Verifies that `if (uiState.isLoading)` marks the loading branch with `isLoading = true`.
     */
    @Test
    fun `marks loading branch on ChoiceBranch for isLoading condition`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "LoadingBranchScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LoadingBranchScreen(isLoading: Boolean) {
                Column {
                    if (isLoading) {
                        Box {}
                    } else {
                        Text("Loaded")
                    }
                }
            }
            """
        )

        val choice = assertIs<ChoiceNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(2, choice.branches.size)
        assertTrue(choice.branches[0].isLoading)
        assertFalse(choice.branches[1].isLoading)
    }

    /**
     * Verifies that loops over static integer ranges and static collection literals resolve their
     * exact repetition count on the emitted [RepeatNode].
     */
    @ParameterizedTest(name = "{0} -> count {1}")
    @CsvSource(
        "for (i in 0..2) { Text(\"A\") }, 3",
        "for (i in 0 until 3) { Text(\"A\") }, 3",
        "for (i in 0..<4) { Text(\"A\") }, 4",
        "(1..3).forEach { Text(\"A\") }, 3",
        "listOf(\"a\" to 1).forEach { Text(\"A\") }, 1",
        "arrayOf(1).forEach { Text(\"A\") }, 1",
        "emptyList<String>().forEach { Text(\"A\") }, 0"
    )
    fun `extracts static repetition count from ranges and static collection literals`(
        loopStatement: String,
        expectedCount: Int,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "StaticLoopScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun StaticLoopScreen() {
                Column {
                    $loopStatement
                }
            }
            """
        )

        val repeat = assertIs<RepeatNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(IrValue.Known(expectedCount), repeat.count)
    }

    /**
     * Verifies that `listOf("a", "b")` counts multiple elements in `forEach` and `LazyColumn.items`,
     * while spread calls (`listOf(*items)`) and dynamic collections remain unknown.
     */
    @Test
    fun `counts multi-element listOf in loops and keeps spread or dynamic collections unknown`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ListLoopScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ListLoopScreen(dynamic: Array<String>) {
                val fixed = listOf("a", "b", "c")
                Column {
                    fixed.forEach { Text(it) }
                    listOf(*dynamic).forEach { Text(it) }
                    LazyColumn {
                        items(listOf("x", "y")) { Text(it) }
                    }
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(3), assertIs<RepeatNode>(column.children[0]).count)
        assertIs<IrValue.Unknown>(assertIs<RepeatNode>(column.children[1]).count)
        val lazyList = assertIs<ContainerNode>(column.children[2])
        assertEquals(IrValue.Known(2), assertIs<RepeatNode>(lazyList.children.single()).count)
    }
}
