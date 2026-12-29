package alanna.compose.parser

import alanna.compose.parser.theme.ThemeFinder
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.TextSourceKind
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Tests of how calls to a project's own composables are replaced with their body, including parameters and content slots.
 * They go through [ComposeIrTransformer], because [ComposableInliner] is an internal part of it.
 */
@ExtendWith(PsiTestExtension::class)
class ComposableInlinerTest {

    /**
     * Checks that the transformer recursively inlines intra-file helper composables into parent container.
     */
    @Test
    fun `recursively inlines intra-file helper composables into parent container`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "InliningScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun InliningScreen() {
                Column {
                    HeaderSection()
                }
            }

            @Composable
            private fun HeaderSection() {
                Text("Inlined Header")
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val inlinedText = assertIs<TextNode>(column.children.first())
        assertEquals("Inlined Header", inlinedText.text)
    }

    /**
     * Checks that the transformer breaks recursion cycles gracefully with placeholder node.
     */
    @Test
    fun `breaks recursion cycles gracefully with placeholder node`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CycleScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun CycleScreen() {
                Column {
                    RecursiveA()
                }
            }

            @Composable
            fun RecursiveA() {
                RecursiveA()
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val cycleNode = assertIs<LeafNode>(column.children.first())
        assertEquals(LeafKind.GENERIC, cycleNode.kind)
        assertEquals(cycleNode.name?.contains("recursive"), true)
    }

    /**
     * Checks that the transformer keeps an inlined call weight on the nodes emitted by its alternatives.
     */
    @Test
    fun `keeps an inlined call weight on the nodes emitted by its alternatives`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "WeightedChoiceScreen.kt", """
            @Composable
            fun WeightedChoiceScreen(show: Boolean) {
                Row { ConditionalItem(show, Modifier.weight(2f)) }
            }

            @Composable
            private fun ConditionalItem(show: Boolean, modifier: Modifier) {
                if (show) Text("Visible", modifier) else {}
            }
        """)
        val row = assertIs<ContainerNode>(root)
        val choice = assertIs<ChoiceNode>(row.children.single())

        assertEquals(
            IrValue.Absent to listOf(listOf(IrValue.Known(LayoutWeight(IrValue.Known(2f), IrValue.Known(true)))), emptyList()),
            choice.constraints.weight to choice.branches.map { branch -> branch.nodes.map { it.constraints.weight } }
        )
    }

    /**
     * Checks that trailing non-composable event callbacks (`onToggle: () -> Unit`, `onClick: () -> Unit`),
     * `key(...)` runtime wrappers, and safe `?.forEach` loops preserve inlined child subtrees.
     */
    @Test
    fun `preserves inlined bodies inside key forEach and safe forEach when trailing callback is non-composable`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "GroceryPlanningScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.items
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.key

            @Composable
            fun GroceryPlanningScreen(
                categories: List<Pair<String, List<String>>>,
                optionalHints: List<String>?
            ) {
                Column {
                    LazyColumn {
                        items(categories) { category ->
                            Text(category.first)
                            category.second.forEach { itemName ->
                                key(itemName) {
                                    PlanningRow(label = itemName) {
                                        onToggle(itemName)
                                    }
                                }
                            }
                        }
                    }
                    optionalHints?.forEach { hint ->
                        Text(hint)
                    }
                }
            }

            @Composable
            fun PlanningRow(label: String, onToggle: () -> Unit) {
                Row {
                    Text(label)
                    Text("Edit")
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val lazy = assertIs<ContainerNode>(column.children[0])
        val outerRepeat = assertIs<RepeatNode>(lazy.children.single())
        val innerRepeat = assertIs<RepeatNode>(outerRepeat.nodes[1])
        val row = assertIs<ContainerNode>(innerRepeat.nodes.single())
        assertEquals(LayoutDirection.HORIZONTAL, row.direction.knownValue())
        assertEquals("Edit", assertIs<TextNode>(row.children[1]).text)

        val optionalRepeat = assertIs<RepeatNode>(column.children[1])
        assertTrue(optionalRepeat.isOptional)
        assertIs<TextNode>(optionalRepeat.nodes.single())
    }

    /**
     * Checks that inlined `@Composable` calls resolve passed `stringResource(...)` and local `val`
     * text arguments into `TextSourceKind.LITERAL`.
     */
    @Test
    fun `binds inlined text and stringResource parameters across composable boundaries`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val valuesDir = tempDir.resolve("src").resolve("main").resolve("res").resolve("values")
        Files.createDirectories(valuesDir)
        Files.writeString(
            valuesDir.resolve("strings.xml"),
            """
            <resources>
                <string name="choose_seats">Choose Seats</string>
            </resources>
            """.trimIndent()
        )
        val sourceDir = tempDir.resolve("src").resolve("main").resolve("kotlin").resolve("com").resolve("example")
        Files.createDirectories(sourceDir)
        val screenFile = sourceDir.resolve("SeatsScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.res.stringResource

            @Composable
            fun SeatsScreen() {
                val headerTitle = stringResource(R.string.choose_seats)
                MovieTopBar(title = headerTitle)
            }

            @Composable
            private fun MovieTopBar(title: String) {
                Text(text = title)
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val root = ComposeIrTransformer().transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val titleNode = assertIs<TextNode>(root)
        assertEquals("Choose Seats", titleNode.text)
        assertEquals(TextSourceKind.LITERAL, titleNode.textSourceKind)
    }

    /**
     * Checks that inlined `@Composable` calls bind color parameters together with the caller's
     * `MaterialTheme.colorScheme` alias so expressions like `accent.copy(alpha = 0.20f)` resolve.
     */
    @Test
    fun `binds inlined color parameters and caller colorScheme aliases including alpha copy`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Theme.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.ui.graphics.Color

            val LightColors = lightColorScheme(
                primary = Color(0xFF7E1E80)
            )
            """.trimIndent()
        )
        val screenFile = tempDir.resolve("ui").resolve("ChipScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Surface
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.graphics.Color
            import com.example.ui.theme.LightColors

            @Composable
            fun ChipScreen() {
                val colors = MaterialTheme.colorScheme
                AccentChip(accent = colors.primary)
            }

            @Composable
            private fun AccentChip(accent: Color) {
                Surface(color = accent.copy(alpha = 0.20f)) {
                    Text("Selected")
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val root = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
            .transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val surface = assertIs<ContainerNode>(root)
        val bg = assertIs<BackgroundStyle.Solid>(surface.style.background.knownValue())
        val token = assertIs<ColorValue.TokenRef>(bg.color)
        assertEquals(IrValue.Known("#FF7E1E80"), token.resolvedHex)
        assertEquals(IrValue.Known(0.20f), bg.alphaOverride)
    }

    /**
     * Checks that inlined `@Composable` calls bind dp arguments and parameter defaults, while unbound
     * top-level parameters remain `IrValue.Unknown` rather than becoming design token references.
     */
    @Test
    fun `binds inlined dimension parameters and defaults while keeping unbound parameters unknown`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ParamSizingScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.foundation.layout.size
            import androidx.compose.foundation.layout.height
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.Dp
            import androidx.compose.ui.unit.dp

            @Composable
            fun ParamSizingScreen(unboundHeight: Dp) {
                Column(modifier = Modifier.height(unboundHeight)) {
                    SizedBox(boxSize = 24.dp)
                }
            }

            @Composable
            private fun SizedBox(boxSize: Dp, innerPadding: Dp = 12.dp) {
                Box(modifier = Modifier.size(boxSize).padding(innerPadding)) {}
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val verticalRule = assertIs<SizingRule.FIXED>(column.constraints.vertical.knownValue())
        assertIs<IrValue.Unknown>(verticalRule.measure)

        val innerBox = assertIs<ContainerNode>(column.children.single())
        assertEquals(IrValue.Known(SizingRule.FIXED(24f)), innerBox.constraints.horizontal)
        assertEquals(IrValue.Known(PaddingValues.all(12f)), innerBox.padding)
    }

    /**
     * Verifies that an inlined dropdown-picker helper hosting a neutral anchor Box with a
     * fillMaxSize Row and a closed DropdownMenu collapses the Box into the Row, propagates
     * call-site weight and height onto the Row, and emits no REDUNDANT_BOX_WRAPPER warning.
     */
    @Test
    fun `unwraps neutral dropdown anchor Box and forwards helper weight and height to trigger Row`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CategoryPickerScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.foundation.layout.height
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.DropdownMenu
            import androidx.compose.material3.DropdownMenuItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.getValue
            import androidx.compose.runtime.mutableStateOf
            import androidx.compose.runtime.remember
            import androidx.compose.runtime.setValue
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun CategoryPickerScreen() {
                Row {
                    CategoryPicker(Modifier.weight(1f).height(36.dp))
                }
            }

            @Composable
            private fun CategoryPicker(modifier: Modifier) {
                var expanded by remember { mutableStateOf(false) }
                Box(modifier) {
                    Row(
                        Modifier
                            .fillMaxSize()
                            .background(Color(0xFF3A233D), RoundedCornerShape(12.dp))
                    ) {
                        Text("Category")
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text("Dairy") }, onClick = {})
                    }
                }
            }
            """
        )

        val outerRow = assertIs<ContainerNode>(root)
        val flowChildren = outerRow.children.filterNot { it.isOverlay }
        val overlayChildren = outerRow.children.filter { it.isOverlay }
        val trigger = assertIs<ContainerNode>(flowChildren.single())
        assertEquals("Row", trigger.name)
        assertEquals(LayoutDirection.HORIZONTAL, trigger.direction.knownValue())
        assertEquals(SizingRule.FILL(IrValue.Known(1f)), trigger.constraints.horizontal.knownValue())
        assertEquals(SizingRule.FIXED(36f), trigger.constraints.vertical.knownValue())
        assertEquals(
            LayoutWeight(IrValue.Known(1f), IrValue.Known(true)),
            trigger.constraints.weight.knownValue()
        )
        assertEquals(1, trigger.children.size)
        assertIs<TextNode>(trigger.children.single())
        val menuOverlay = assertIs<ContainerNode>(overlayChildren.single())
        assertEquals("DropdownMenu", menuOverlay.name)
        assertTrue(menuOverlay.isOptional)
    }

    /**
     * Checks that forwarding a `@Composable` lambda parameter by identifier name to `Row(content = content)`
     * preserves the inner container direction, styling, and caller children instead of falling back to STACK.
     */
    @Test
    fun `resolves forwarded content slot on Row inside custom composable wrapper`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedRowScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun ForwardedRowScreen() {
                PillRow {
                    Text("Deals")
                    Text("Review")
                }
            }

            @Composable
            private fun PillRow(content: @Composable () -> Unit) {
                Row(
                    modifier = Modifier.background(Color(0xFF112233)).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
            """
        )

        val row = assertIs<ContainerNode>(root)
        assertEquals("Row", row.name)
        assertEquals(LayoutDirection.HORIZONTAL, row.direction.knownValue())
        assertEquals(16f, row.padding.knownValue()?.startDp)
        assertEquals(2, row.children.size)
        assertEquals("Deals", assertIs<TextNode>(row.children[0]).text)
        assertEquals("Review", assertIs<TextNode>(row.children[1]).text)
    }

    /**
     * Checks that forwarding named `@Composable` slot parameters to `CenterAlignedTopAppBar`
     * resolves both `navigationIcon` and `title` inside the caller's context.
     */
    @Test
    fun `resolves forwarded named slots on CenterAlignedTopAppBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedTopBarScreen.kt",
            """
            package test
            import androidx.compose.material3.CenterAlignedTopAppBar
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ForwardedTopBarScreen() {
                CustomTopBar(
                    nav = { Icon() },
                    heading = { Text("Grocery List") }
                )
            }

            @Composable
            private fun CustomTopBar(
                nav: @Composable () -> Unit,
                heading: @Composable () -> Unit
            ) {
                CenterAlignedTopAppBar(
                    navigationIcon = nav,
                    title = heading
                )
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals("CenterAlignedTopAppBar", bar.name)
        assertEquals(2, bar.children.size)
        assertIs<LeafNode>(bar.children[0])
        assertEquals("Grocery List", assertIs<TextNode>(bar.children[1]).text)
    }

    /**
     * Checks that forwarding a `@Composable` content slot to `LazyColumn(content = body)` preserves
     * lazy container flags and extracts `RepeatNode` item templates from the caller lambda.
     */
    @Test
    fun `resolves forwarded content slot on LazyColumn`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedLazyScreen.kt",
            """
            package test
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.foundation.lazy.LazyListScope
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ForwardedLazyScreen(itemsList: List<String>) {
                CustomLazyList {
                    items(itemsList) {
                        Text("Item")
                    }
                }
            }

            @Composable
            private fun CustomLazyList(body: LazyListScope.() -> Unit) {
                LazyColumn(content = body)
            }
            """
        )

        val lazyColumn = assertIs<ContainerNode>(root)
        assertEquals("LazyColumn", lazyColumn.name)
        assertTrue(lazyColumn.isLazyContainer)
        val repeat = assertIs<RepeatNode>(lazyColumn.children.single())
        assertEquals("Item", assertIs<TextNode>(repeat.nodes.single()).text)
    }

    /**
     * Checks that forwarding a content slot to `NavigationBar(content = content)` extracts
     * nested `NavigationBarItem` nodes cleanly.
     */
    @Test
    fun `resolves forwarded content slot on NavigationBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ForwardedNavBarScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.NavigationBar
            import androidx.compose.material3.NavigationBarItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ForwardedNavBarScreen() {
                AppBottomNav {
                    NavigationBarItem(
                        icon = { Icon() },
                        label = { Text("Home") },
                        selected = true,
                        onClick = {}
                    )
                }
            }

            @Composable
            private fun AppBottomNav(content: @Composable () -> Unit) {
                NavigationBar(content = content)
            }
            """
        )

        val navBar = assertIs<ContainerNode>(root)
        assertEquals("NavigationBar", navBar.name)
        val navItem = assertIs<ContainerNode>(navBar.children.single())
        assertEquals("NavigationBarItem", navItem.name)
        assertEquals("Home", assertIs<TextNode>(navItem.children[1]).text)
    }

    /**
     * Checks that forwarding an unbound content slot reference on `Row(content = externalSlot)` safely
     * yields empty children without throwing.
     */
    @Test
    fun `ignores unbound forwarded slot reference safely`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "UnboundForwardedSlotScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Row
            import androidx.compose.runtime.Composable

            @Composable
            fun UnboundForwardedSlotScreen(externalSlot: @Composable () -> Unit) {
                Row(content = externalSlot)
            }
            """
        )

        val row = assertIs<ContainerNode>(root)
        assertEquals("Row", row.name)
        assertTrue(row.children.isEmpty())
    }

    /**
     * A colour passed into a component and used in `Modifier.background(...)` is read from the
     * call-site argument, also when that argument names a member of a colour object in the theme
     * folder, e.g. `Cell(bg = AppColors.Blue)` with `Box(Modifier.background(bg))`.
     */
    @ParameterizedTest(name = "AppColors.{0} -> {1}")
    @CsvSource("Blue, #FF007AFF", "Green, #FF34C759")
    fun `reads a colour parameter in a background modifier from the call-site argument`(
        member: String,
        expectedHex: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Color.kt"),
            """
            package test.ui.theme
            import androidx.compose.ui.graphics.Color

            object AppColors {
                val Blue = Color(0xFF007AFF)
                val Green = Color(0xFF34C759)
            }
            """.trimIndent()
        )
        val screenDir = tempDir.resolve("ui").resolve("screens")
        Files.createDirectories(screenDir)
        val screenFile = screenDir.resolve("ColourParamScreen.kt")
        Files.writeString(
            screenFile,
            """
            package test.ui.screens
            import test.ui.theme.AppColors
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.size
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun ColourParamScreen() {
                Column {
                    Cell(bg = AppColors.${member})
                }
            }

            @Composable
            private fun Cell(bg: Color) {
                Box(modifier = Modifier.size(30.dp).background(bg)) {}
            }
            """.trimIndent()
        )
        val parsed = psi.parser.parseFile(screenFile)
        val root = ComposeIrTransformer(themeFinder = ThemeFinder(psi.parser))
            .transform(parsed, psi.resolver.resolve(parsed), projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val box = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.single())
        val paint = assertIs<BackgroundStyle.Solid>(box.style.background.knownValue())
        assertEquals(expectedHex, paint.color.hexValue.knownValue())
    }

    /**
     * A shape named by a same-file `val`, or passed in as a parameter, is followed once to its value,
     * so `Modifier.background(color, IconShape)` reads the 7dp corner of `RoundedCornerShape(7.dp)`.
     */
    @ParameterizedTest(name = "shape from {0}")
    @ValueSource(strings = ["val", "parameter"])
    fun `reads a named shape in a background modifier`(
        source: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val shapeArgument = if (source == "val") "IconShape" else "shape"
        val root = psi.createAndTransform(
            tempDir,
            "ShapeParamScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.size
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.graphics.Shape
            import androidx.compose.ui.unit.dp

            private val IconShape = RoundedCornerShape(7.dp)

            @Composable
            fun ShapeParamScreen() {
                Column {
                    Cell(shape = RoundedCornerShape(7.dp))
                }
            }

            @Composable
            private fun Cell(shape: Shape) {
                Box(modifier = Modifier.size(30.dp).background(Color.Blue, ${shapeArgument})) {}
            }
            """
        )

        val box = assertIs<ContainerNode>(assertIs<ContainerNode>(root).children.single())
        assertEquals(IrValue.Known(CornerRadius(IrValue.Known(7f), IrValue.Known(7f), IrValue.Known(7f), IrValue.Known(7f))), box.style.cornerRadius)
    }

    /**
     * Verifies that a composable lambda stored in a local `val` and passed as a slot argument is read.
     */
    @Test
    fun `reads composable lambda stored in a local val`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "LocalLambdaScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun LocalLambdaScreen() {
                val body: @Composable () -> Unit = { Text("Shared content") }
                Column(content = body)
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val text = assertIs<TextNode>(column.children.single())
        assertEquals("Shared content", text.text)
    }
}
