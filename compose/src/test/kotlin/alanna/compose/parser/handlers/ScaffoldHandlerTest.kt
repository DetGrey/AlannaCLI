package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PaddingEdge
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SizingRule
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [ScaffoldHandler], verifying slot unpacking (topBar, content, bottomBar, floatingActionButton)
 * into a canonical vertical container.
 */
@ExtendWith(PsiTestExtension::class)
class ScaffoldHandlerTest {

    /**
     * Verifies that only the children of the bottom bar slot carry its role.
     */
    @Test
    fun `marks bottom bar children with their Scaffold role`(psi: PsiTestEnvironment) {
        val call = psi.parseCall(
            """Scaffold(topBar = { Text("Header") }, bottomBar = { Text("Footer") }) { Text("Body") }"""
        )
        val location = SourceLocation("Screen.kt", 1, 1)
        val hints = ComposeMatchHintsBuilder()
        val context = TransformContext(
            filePath = Path.of("Screen.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { block, _ ->
                block.statements.filterIsInstance<KtCallExpression>().map { text ->
                    val label = text.valueArguments.single().getArgumentExpression()?.text.orEmpty().trim('"')
                    TextNode(text = label, fontSizeSp = IrValue.Absent)
                }
            },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> location },
            matchHints = hints,
            material3 = TEST_MATERIAL3
        )
        val scaffold = assertIs<ContainerNode>(
            ScaffoldHandler().handle(call, location, context).single()
        )

        val matchHints = hints.build()
        assertEquals(listOf("Footer"), scaffold.children.filter(matchHints::isBottomBar).map { assertIs<TextNode>(it).text })
    }

    /** Resolves horizontal content padding when the Scaffold declares zero horizontal window insets. */
    @Test
    fun `reads zero Scaffold side insets through the content lambda`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "InsetScreen.kt",
            """
            package test

            @Composable
            fun InsetScreen() {
                Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { innerPadding ->
                    Column(Modifier.padding(innerPadding)) { Text("Body") }
                }
            }
            """.trimIndent()
        )
        val column = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(
            listOf(0f, 0f),
            listOf(PaddingEdge.START, PaddingEdge.END).map { column.padding.knownValue()?.effectiveDp(it)?.knownValue() }
        )
    }
    /**
     * Checks that the handler transforms Scaffold into a vertical container with topBar, content, and bottomBar.
     */
    @Test
    fun `transforms Scaffold into vertical ContainerNode with sequential slot layout`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "MainScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun MainScaffoldScreen() {
                Scaffold(
                    topBar = { Text("Top Header") },
                    bottomBar = { Text("Bottom Navigation") }
                ) {
                    Text("Main Body")
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        assertEquals("Scaffold", scaffold.name)
        assertEquals(LayoutDirection.VERTICAL, scaffold.direction.knownValue())
        assertEquals(3, scaffold.children.size)

        val topBarNode = assertIs<TextNode>(scaffold.children[0])
        val contentNode = assertIs<TextNode>(scaffold.children[1])
        val bottomBarNode = assertIs<TextNode>(scaffold.children[2])

        assertEquals("Top Header", topBarNode.text)
        assertEquals("Main Body", contentNode.text)
        assertEquals("Bottom Navigation", bottomBarNode.text)
    }

    /**
     * Checks that the handler extracts floatingActionButton slot sequentially after bottomBar.
     */
    @Test
    fun `extracts floatingActionButton slot sequentially after bottomBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FabScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun FabScaffoldScreen() {
                Scaffold(
                    floatingActionButton = { Text("FAB") }
                ) {
                    Text("Body")
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        assertEquals(2, scaffold.children.size)

        val contentNode = assertIs<TextNode>(scaffold.children[0])
        val fabNode = assertIs<TextNode>(scaffold.children[1])

        assertEquals("Body", contentNode.text)
        assertEquals("FAB", fabNode.text)
    }

    /**
     * Checks that the handler transforms Scaffold with only primary content when all optional slots are omitted.
     */
    @Test
    fun `transforms Scaffold with only primary content when optional slots are omitted`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "MinimalScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun MinimalScaffoldScreen() {
                Scaffold {
                    Text("Only Content")
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        assertEquals("Scaffold", scaffold.name)
        assertEquals(LayoutDirection.VERTICAL, scaffold.direction.knownValue())
        assertEquals(
            SizingConstraints(
                horizontal = IrValue.Known(SizingRule.FILL()),
                vertical = IrValue.Known(SizingRule.FILL())
            ),
            scaffold.constraints
        )
        assertEquals(1, scaffold.children.size)

        val contentNode = assertIs<TextNode>(scaffold.children[0])
        assertEquals("Only Content", contentNode.text)
    }

    /**
     * Checks that a scaffold call gets the scaffold role.
     */
    @Test
    fun `gives a scaffold the SCAFFOLD role`(psi: PsiTestEnvironment) {
        val container = assertIs<ContainerNode>(psi.handleCall(ScaffoldHandler(), "Scaffold {}").single())

        assertEquals(ContainerRole.SCAFFOLD, container.role)
    }

    /**
     * Verifies that `BottomSheetScaffold` extracts `topBar`, primary `content`, and `sheetContent`
     * as an overlay container.
     */
    @Test
    fun `extracts BottomSheetScaffold with sheetContent overlay`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "BottomSheetScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.BottomSheetScaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun BottomSheetScaffoldScreen() {
                BottomSheetScaffold(
                    topBar = { Text("Stats") },
                    sheetContent = { Text("Weekly goals") }
                ) {
                    Text("Body")
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        assertEquals("BottomSheetScaffold", scaffold.name)
        assertEquals(ContainerRole.SCAFFOLD, scaffold.role)
        assertEquals(3, scaffold.children.size)
        assertEquals("Stats", assertIs<TextNode>(scaffold.children[0]).text)
        assertEquals("Body", assertIs<TextNode>(scaffold.children[1]).text)
        val sheet = assertIs<ContainerNode>(scaffold.children[2])
        assertEquals("BottomSheetScaffoldSheet", sheet.name)
        assertEquals(true, sheet.isOverlay)
        assertEquals("Weekly goals", assertIs<TextNode>(sheet.children.single()).text)
    }

    /**
     * Verifies that a `BottomSheetScaffold` nested directly inside `Scaffold` is flattened so its
     * top bar, body, bottom bar, and overlay sheet sit at screen level in order.
     */
    @Test
    fun `flattens nested BottomSheetScaffold into enclosing Scaffold`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "NestedScaffoldScreen.kt",
            """
            package test
            import androidx.compose.material3.BottomSheetScaffold
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun NestedScaffoldScreen() {
                Scaffold(bottomBar = { Text("Nav") }) {
                    BottomSheetScaffold(
                        topBar = { Text("Stats") },
                        sheetContent = { Text("Goals") }
                    ) {
                        Text("Body")
                    }
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        assertEquals(4, scaffold.children.size)
        assertEquals("Stats", assertIs<TextNode>(scaffold.children[0]).text)
        assertEquals("Body", assertIs<TextNode>(scaffold.children[1]).text)
        assertEquals("Nav", assertIs<TextNode>(scaffold.children[2]).text)
        val sheet = assertIs<ContainerNode>(scaffold.children[3])
        assertEquals(true, sheet.isOverlay)
    }

    /** A layout around the snackbar host is only drawn with a message too, so it is optional as well. */
    @Test
    fun `reads the snackbarHost slot as an optional overlay after the content`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(tempDir, "SnackbarScreen.kt", """
            @Composable
            fun SnackbarScreen() {
                Scaffold(snackbarHost = { Box { SnackbarHost(state) { Text("Saved") } } }) { Text("Body") }
            }
        """)

        val (body, snackbar) = assertIs<ContainerNode>(root).children

        assertEquals(false to false, body.isOptional to body.isOverlay)
        assertEquals(true to true, snackbar.isOptional to snackbar.isOverlay)
    }
}
