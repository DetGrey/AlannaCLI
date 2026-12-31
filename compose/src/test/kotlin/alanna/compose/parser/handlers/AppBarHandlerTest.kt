package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [AppBarHandler], verifying slot unpacking for top app bars and item container extraction
 * for navigation bars.
 */
@ExtendWith(PsiTestExtension::class)
class AppBarHandlerTest {

    private val handler = AppBarHandler()

    /**
     * Checks that the handler transforms single-row TopAppBar variants into horizontal container with sequential navigation, title, and actions.
     */
    @ParameterizedTest(name = "transforms {0} with navigation, title, and actions")
    @ValueSource(strings = ["CenterAlignedTopAppBar", "TopAppBar"])
    fun `transforms TopAppBar variants into horizontal container with sequential navigation, title, and actions`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    navigationIcon = { Icon() },
                    title = { Text("App Title") },
                    actions = { Icon() }
                )
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals(calleeName, bar.name)
        assertEquals(LayoutDirection.HORIZONTAL, bar.direction.knownValue())
        assertEquals(IrValue.Known(SizingRule.FILL()), bar.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(64f)), bar.constraints.vertical)
        assertEquals(IrValue.Known(CounterAlignment.CENTER), bar.alignment.counter)
        if (calleeName == "CenterAlignedTopAppBar") {
            assertEquals(IrValue.Known(PrimaryAlignment.SPACE_BETWEEN), bar.alignment.primary)
        } else {
            assertIs<IrValue.Unknown>(bar.alignment.primary)
        }
        assertEquals(3, bar.children.size)

        val navIcon = assertIs<LeafNode>(bar.children[0])
        val titleText = assertIs<TextNode>(bar.children[1])
        val actionIcon = assertIs<LeafNode>(bar.children[2])

        assertEquals("Icon", navIcon.name)
        assertEquals("App Title", titleText.text)
        assertEquals("Icon", actionIcon.name)
    }

    /**
     * Verifies that `MediumTopAppBar` and `LargeTopAppBar` map into two-row vertical containers
     * with an upper horizontal action row, expanded title below, and Material 3 heights (112dp / 152dp).
     */
    @ParameterizedTest(name = "transforms {0} into two-row vertical bar with height {1}dp")
    @CsvSource(
        "MediumTopAppBar, 112.0",
        "LargeTopAppBar, 152.0"
    )
    fun `transforms MediumTopAppBar and LargeTopAppBar into two-row vertical container`(
        calleeName: String,
        expectedHeightDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    navigationIcon = { Icon() },
                    title = { Text("Expanded Title") },
                    actions = { Icon() }
                )
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals(calleeName, bar.name)
        assertEquals(LayoutDirection.VERTICAL, bar.direction.knownValue())
        assertEquals(IrValue.Known(SizingRule.FILL()), bar.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(expectedHeightDp)), bar.constraints.vertical)
        assertEquals(2, bar.children.size)

        val actionRow = assertIs<ContainerNode>(bar.children[0])
        assertEquals(LayoutDirection.HORIZONTAL, actionRow.direction.knownValue())
        assertEquals(2, actionRow.children.size)
        val title = assertIs<TextNode>(bar.children[1])
        assertEquals("Expanded Title", title.text)
    }

    /**
     * Checks that the handler transforms NavigationBar and maps NavigationBarItem into vertical item containers.
     */
    @Test
    fun `transforms NavigationBar and maps NavigationBarItem into vertical item containers`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "NavBarScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.NavigationBar
            import androidx.compose.material3.NavigationBarItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun NavBarScreen() {
                NavigationBar {
                    NavigationBarItem(
                        icon = { Icon() },
                        label = { Text("Home") },
                        selected = true,
                        onClick = {}
                    )
                    NavigationBarItem(
                        icon = { Icon() },
                        label = { Text("Settings") },
                        selected = false,
                        onClick = {}
                    )
                }
            }
            """
        )

        val navBar = assertIs<ContainerNode>(root)
        assertEquals("NavigationBar", navBar.name)
        assertEquals(LayoutDirection.HORIZONTAL, navBar.direction.knownValue())
        assertEquals(IrValue.Known(SizingRule.FILL()), navBar.constraints.horizontal)
        assertEquals(0f, navBar.padding.knownValue()?.effectiveDp(PaddingEdge.START)?.knownValue())
        assertEquals(0f, navBar.padding.knownValue()?.effectiveDp(PaddingEdge.END)?.knownValue())
        assertEquals(2, navBar.children.size)

        val homeItem = assertIs<ContainerNode>(navBar.children[0])
        assertEquals("NavigationBarItem", homeItem.name)
        assertEquals(LayoutDirection.VERTICAL, homeItem.direction.knownValue())
        assertEquals(2, homeItem.children.size)
        assertIs<LeafNode>(homeItem.children[0])
        val homeLabel = assertIs<TextNode>(homeItem.children[1])
        assertEquals("Home", homeLabel.text)

        val settingsItem = assertIs<ContainerNode>(navBar.children[1])
        assertEquals("NavigationBarItem", settingsItem.name)
        assertEquals(LayoutDirection.VERTICAL, settingsItem.direction.knownValue())
        assertEquals(2, settingsItem.children.size)
        val settingsLabel = assertIs<TextNode>(settingsItem.children[1])
        assertEquals("Settings", settingsLabel.text)
    }

    /**
     * Checks that an explicit horizontal sizing modifier overrides the default full-width FILL constraint
     * on Material 3 app bars.
     */
    @Test
    fun `explicit width modifier overrides default FILL constraint on TopAppBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "NarrowTopBarScreen.kt",
            """
            package test
            import androidx.compose.material3.CenterAlignedTopAppBar
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun NarrowTopBarScreen() {
                CenterAlignedTopAppBar(
                    modifier = Modifier.width(200.dp),
                    title = { Text("Title") }
                )
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(SizingRule.FIXED(200f)), bar.constraints.horizontal)
    }

    /**
     * Checks that an explicit vertical height modifier overrides the default `64 dp` Material 3
     * height on `CenterAlignedTopAppBar`.
     */
    @Test
    fun `explicit height modifier overrides default 64dp height on CenterAlignedTopAppBar`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "TallTopBarScreen.kt",
            """
            package test
            import androidx.compose.material3.CenterAlignedTopAppBar
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun TallTopBarScreen() {
                CenterAlignedTopAppBar(
                    modifier = Modifier.height(72.dp),
                    title = { Text("Title") }
                )
            }
            """
        )

        val bar = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(SizingRule.FIXED(72f)), bar.constraints.vertical)
    }

    /**
     * Checks that TopAppBar variants mark Material-managed horizontal padding (START/END) as Unknown
     * while keeping TOP/BOTTOM concrete 0dp, and combine cleanly with explicit vertical Modifier.padding.
     */
    @Test
    fun `marks TopAppBar horizontal padding Unknown while preserving concrete vertical padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val defaultBarRoot = psi.createAndTransform(
            tempDir,
            "DefaultPaddingTopBarScreen.kt",
            """
            package test
            import androidx.compose.material3.CenterAlignedTopAppBar
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun DefaultPaddingTopBarScreen() {
                CenterAlignedTopAppBar(title = { Text("Title") })
            }
            """
        )

        val defaultBar = assertIs<ContainerNode>(defaultBarRoot)
        val defaultPadding = assertIs<alanna.core.ir.PaddingValues>(defaultBar.padding.knownValue())
        assertEquals(IrValue.Known(0f), defaultPadding.effectiveDp(PaddingEdge.TOP))
        assertEquals(IrValue.Known(0f), defaultPadding.effectiveDp(PaddingEdge.BOTTOM))
        assertTrue(defaultPadding.effectiveDp(PaddingEdge.START) is IrValue.Unknown)
        assertTrue(defaultPadding.effectiveDp(PaddingEdge.END) is IrValue.Unknown)

        val paddedBarRoot = psi.createAndTransform(
            tempDir,
            "VerticalPaddingTopBarScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.TopAppBar
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun VerticalPaddingTopBarScreen() {
                TopAppBar(
                    modifier = Modifier.padding(vertical = 8.dp),
                    title = { Text("Title") }
                )
            }
            """
        )

        val paddedBar = assertIs<ContainerNode>(paddedBarRoot)
        val padded = assertIs<alanna.core.ir.PaddingValues>(paddedBar.padding.knownValue())
        assertEquals(IrValue.Known(8f), padded.effectiveDp(PaddingEdge.TOP))
        assertEquals(IrValue.Known(8f), padded.effectiveDp(PaddingEdge.BOTTOM))
        assertTrue(padded.effectiveDp(PaddingEdge.START) is IrValue.Unknown)
        assertTrue(padded.effectiveDp(PaddingEdge.END) is IrValue.Unknown)
    }

    /**
     * Checks that the gap between navigation icon, title, and actions is unknown, because Material 3
     * places the top app bar slots with its own insets.
     */
    @Test
    fun `marks TopAppBar slot spacing as managed by Material`(psi: PsiTestEnvironment) {
        val root = psi.handleCall(handler, """TopAppBar(navigationIcon = { Icon() }, title = { Text("App Title") })""").single()

        val bar = assertIs<ContainerNode>(root)
        assertIs<IrValue.Unknown>(bar.spacing)
    }

    /**
     * Checks that top app bars get the top app bar role and bottom bars get no role.
     */
    @ParameterizedTest
    @CsvSource(
        "TopAppBar, TOP_APP_BAR",
        "CenterAlignedTopAppBar, TOP_APP_BAR",
        "MediumTopAppBar, TOP_APP_BAR",
        "LargeTopAppBar, TOP_APP_BAR",
        "BottomAppBar, ",
        "NavigationBar, "
    )
    fun `gives only top app bars the TOP_APP_BAR role`(calleeName: String, expected: ContainerRole?, psi: PsiTestEnvironment) {
        val container = assertIs<ContainerNode>(psi.handleCall(handler, "$calleeName {}").single())

        assertEquals(expected, container.role)
    }

    /**
     * Checks that `NavigationBar` gets its Material 3 default 80dp minimum height and `surfaceContainer` background.
     */
    @Test
    fun `gives NavigationBar 80dp minimum height and surfaceContainer default background`(psi: PsiTestEnvironment) {
        val bar = assertIs<ContainerNode>(psi.handleCall(handler, "NavigationBar {}").single())

        assertEquals(IrValue.Known(SizingRule.HUG), bar.constraints.vertical)
        assertEquals(IrValue.Known(alanna.core.ir.DimensionValue.Literal(80f)), bar.constraints.minHeight)
        assertEquals(
            BackgroundStyle.Solid(ColorValue.TokenRef("surfaceContainer")),
            bar.style.background.knownValue()
        )
    }

    /**
     * Checks that an explicit `containerColor` on `NavigationBar` overrides the default `surfaceContainer` role.
     */
    @Test
    fun `reads explicit containerColor on NavigationBar`(psi: PsiTestEnvironment) {
        val bar = assertIs<ContainerNode>(
            psi.handleCall(handler, "NavigationBar(containerColor = Color(0xFF112233)) {}").single()
        )

        assertEquals(
            BackgroundStyle.Solid(ColorValue.Literal("#FF112233")),
            bar.style.background.knownValue()
        )
    }

    /**
     * Checks that `NavigationBarItem` inside a `forEach` loop is still parsed as a `NavigationBarItem`
     * container inside a `RepeatNode`.
     */
    @Test
    fun `parses NavigationBarItem inside a forEach loop`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LoopedNavBarScreen.kt",
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.NavigationBar
            import androidx.compose.material3.NavigationBarItem
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            enum class TabItem { Home, Profile }

            @Composable
            fun LoopedNavBarScreen() {
                NavigationBar {
                    TabItem.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = true,
                            onClick = {},
                            icon = { Icon() },
                            label = { Text("Tab") }
                        )
                    }
                }
            }
            """
        )

        val navBar = assertIs<ContainerNode>(root)
        val repeat = assertIs<alanna.core.ir.RepeatNode>(navBar.children.single())
        assertEquals(IrValue.Known(2), repeat.count)
        val item = assertIs<ContainerNode>(repeat.nodes.single())
        assertEquals("NavigationBarItem", item.name)
        assertEquals(LayoutDirection.VERTICAL, item.direction.knownValue())
        assertEquals(2, item.children.size)
    }

    /**
     * Verifies that `TopAppBar` keeps `START` primary alignment when no `actions` are provided.
     */
    @Test
    fun `keeps START primary alignment on TopAppBar without actions`(psi: PsiTestEnvironment) {
        val bar = assertIs<ContainerNode>(
            psi.handleCall(AppBarHandler(), """TopAppBar(title = { Text("A") })""").single()
        )

        assertEquals(IrValue.Known(PrimaryAlignment.START), bar.alignment.primary)
    }

    /**
     * Verifies that `MediumTopAppBar` and `LargeTopAppBar` mark vertical primary alignment as unknown.
     */
    @ParameterizedTest(name = "{0} marks vertical primary alignment unknown")
    @ValueSource(strings = ["MediumTopAppBar", "LargeTopAppBar"])
    fun `marks vertical primary alignment unknown on two-row top app bars`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val bar = assertIs<ContainerNode>(
            psi.handleCall(AppBarHandler(), """$calleeName(title = { Text("Title") })""").single()
        )

        assertIs<IrValue.Unknown>(bar.alignment.primary)
    }

    /**
     * Verifies that `AppBarRow` and `AppBarColumn` extract visible DSL item icons in the matching
     * direction and append `overflowIndicator` when `maxItemCount` caps the list.
     */
    @Test
    fun `extracts AppBarRow and AppBarColumn DSL items with overflow indicator`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "AppBarRowScreen.kt",
                """
                package test
                import androidx.compose.material3.AppBarRow
                import androidx.compose.material3.Icon
                import androidx.compose.material3.IconButton
                import androidx.compose.runtime.Composable

                @Composable
                fun AppBarRowScreen() {
                    AppBarRow(
                        maxItemCount = 2,
                        overflowIndicator = { IconButton(onClick = {}) { Icon() } }
                    ) {
                        clickableItem(onClick = {}, icon = { Icon() }, label = "Share")
                        clickableItem(onClick = {}, icon = { Icon() }, label = "History")
                        clickableItem(onClick = {}, icon = { Icon() }, label = "Favorites")
                    }
                }
                """
            )
        )
        assertEquals(LayoutDirection.HORIZONTAL, row.direction.knownValue())
        assertEquals(2, row.children.size)
        assertEquals("Icon", assertIs<ContainerNode>(row.children[0]).children.single().name)
        assertEquals("IconButton", assertIs<ContainerNode>(row.children[1]).name)

        val column = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "AppBarColumnScreen.kt",
                """
                package test
                import androidx.compose.material3.AppBarColumn
                import androidx.compose.material3.Icon
                import androidx.compose.runtime.Composable

                @Composable
                fun AppBarColumnScreen() {
                    AppBarColumn {
                        clickableItem(onClick = {}, icon = { Icon() }, label = "Crop")
                        toggleableItem(checked = false, onCheckedChange = {}, icon = { Icon() }, label = "Filter")
                    }
                }
                """
            )
        )
        assertEquals(LayoutDirection.VERTICAL, column.direction.knownValue())
        assertEquals(2, column.children.size)
    }

    /**
     * Verifies that an unstyled `AppBarRow` inside `TopAppBar.actions` is flattened directly into
     * the top app bar's horizontal children.
     */
    @Test
    fun `flattens inline AppBarRow inside TopAppBar actions`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val bar = assertIs<ContainerNode>(
            psi.createAndTransform(
                tempDir,
                "TopBarAppBarRowScreen.kt",
                """
                package test
                import androidx.compose.material3.AppBarRow
                import androidx.compose.material3.Icon
                import androidx.compose.material3.Text
                import androidx.compose.material3.TopAppBar
                import androidx.compose.runtime.Composable

                @Composable
                fun TopBarAppBarRowScreen() {
                    TopAppBar(
                        title = { Text("Shop") },
                        actions = {
                            AppBarRow {
                                clickableItem(onClick = {}, icon = { Icon() }, label = "Share")
                                clickableItem(onClick = {}, icon = { Icon() }, label = "History")
                            }
                        }
                    )
                }
                """
            )
        )

        assertEquals(3, bar.children.size)
        assertEquals("Shop", assertIs<TextNode>(bar.children[0]).text)
        assertEquals(listOf("IconButton", "IconButton"), bar.children.drop(1).map { it.name })
    }

    /**
     * Material 3 shows a clickable item in an `IconButton` and a toggleable item in an `IconToggleButton`, while a
     * custom item shows its content as it is.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "clickableItem(onClick = {}, icon = { Icon() }, label = \"Share\") | IconButton",
            "toggleableItem(checked = false, onCheckedChange = {}, icon = { Icon() }, label = \"Pin\") | IconToggleButton",
            "customItem(appbarContent = { Icon() }, menuContent = {}) | Icon"
        ]
    )
    fun `reads the button that Material puts around an item`(
        item: String,
        expected: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val column = assertIs<ContainerNode>(psi.createAndTransform(tempDir, "Tools.kt", screen("AppBarColumn { $item }")))

        assertEquals(expected, column.children.single().name)
    }

    /** The button around an item is the same as a written `IconButton`, apart from its place in the file. */
    @Test
    fun `gives an item the size of an icon button`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val item = "clickableItem(onClick = {}, icon = { Icon() }, label = \"Share\")"
        val column = assertIs<ContainerNode>(
            psi.createAndTransform(tempDir, "Tools.kt", screen("AppBarColumn { $item; customItem(appbarContent = { IconButton(onClick = {}) { Icon() } }, menuContent = {}) }"))
        )

        assertEquals(column.children.last().constraints, column.children.first().constraints)
    }

    private fun screen(call: String): String = """
        @Composable
        fun Tools() {
            $call
        }
    """

    /** Transforms a screen whose root is the `BottomAppBar` in [call]. */
    private fun bottomAppBar(call: String, psi: PsiTestEnvironment, tempDir: Path): ContainerNode =
        assertIs<ContainerNode>(
            psi.createAndTransform(tempDir, "BottomBarScreen.kt", """
                @Composable
                fun BottomBarScreen() {
                    $call
                }
            """)
        )

    /** `BottomAppBar` has a fixed height, a background and content placed from the start. */
    @Test
    fun `gives BottomAppBar the Material height, background and arrangement`(psi: PsiTestEnvironment) {
        val bar = assertIs<ContainerNode>(psi.handleCall(handler, "BottomAppBar {}").single())

        assertEquals(IrValue.Known(SizingRule.FIXED(80f)), bar.constraints.vertical)
        assertEquals(IrValue.Known(PrimaryAlignment.START), bar.alignment.primary)
        assertEquals(BackgroundStyle.Solid(ColorValue.TokenRef("surfaceContainer")), bar.style.background.knownValue())
    }

    /** The end padding grows by 12dp with a floating action button, also when `contentPadding` is given. */
    @ParameterizedTest(name = "{0} -> start {1}, top {2}, end {3}, bottom {4}")
    @CsvSource(
        delimiter = '|',
        value = [
            "BottomAppBar { Text(\"A\") } | 4 | 4 | 4 | 0",
            "BottomAppBar(actions = { Text(\"A\") }) | 4 | 4 | 4 | 0",
            "BottomAppBar(actions = { Text(\"A\") }, floatingActionButton = { Text(\"F\") }) | 4 | 4 | 16 | 0",
            "BottomAppBar(contentPadding = PaddingValues(8.dp)) { Text(\"A\") } | 8 | 8 | 8 | 8",
            "BottomAppBar(actions = { Text(\"A\") }, floatingActionButton = { Text(\"F\") }, contentPadding = PaddingValues(8.dp)) | 8 | 8 | 20 | 8"
        ]
    )
    fun `reads the padding of BottomAppBar`(
        call: String, startDp: Float, topDp: Float, endDp: Float, bottomDp: Float, psi: PsiTestEnvironment, @TempDir tempDir: Path
    ) {
        val padding = bottomAppBar(call, psi, tempDir).padding.knownValue()

        assertEquals(listOf(startDp, topDp, endDp, bottomDp), padding?.let { listOf(it.startDp, it.topDp, it.endDp, it.bottomDp) })
    }

    /** The actions fill the free width in a row of their own, so the button ends up at the end of the bar. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "BottomAppBar(actions = { Text(\"A\"); Text(\"B\") }, floatingActionButton = { Text(\"F\") })",
            "BottomAppBar({ Text(\"A\"); Text(\"B\") }, floatingActionButton = { Text(\"F\") })"
        ]
    )
    fun `reads both the actions and the button of BottomAppBar`(call: String, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val (actions, button) = bottomAppBar(call, psi, tempDir).children

        assertEquals(listOf("A", "B"), assertIs<ContainerNode>(actions).children.map { assertIs<TextNode>(it).text })
        assertEquals(1f, assertIs<ContainerNode>(actions).constraints.weight.knownValue()?.value?.knownValue())
        assertEquals("F", assertIs<TextNode>(button).text)
    }

    /** Without a button there is nothing to push to the end, so the actions sit directly in the bar. */
    @Test
    fun `places the actions directly in a BottomAppBar without a button`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val bar = bottomAppBar("BottomAppBar(actions = { Text(\"A\"); Text(\"B\") })", psi, tempDir)

        assertEquals(listOf("A", "B"), bar.children.map { assertIs<TextNode>(it).text })
    }

    /**
     * Verifies that all four top app bar variants default to Material 3's `surface` container color,
     * extract explicit `containerColor` from `colors`, and mark unreadable `colors` as unknown.
     */
    @ParameterizedTest(name = "{0} reads default and explicit containerColor")
    @ValueSource(strings = ["TopAppBar", "CenterAlignedTopAppBar", "MediumTopAppBar", "LargeTopAppBar"])
    fun `extracts default surface and explicit containerColor on top app bars`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val defaultBar = assertIs<ContainerNode>(
            psi.handleCall(handler, "$calleeName(title = { Text(\"Home\") })").single()
        )
        assertEquals(
            BackgroundStyle.Solid(ColorValue.TokenRef("surface")),
            defaultBar.style.background.knownValue()
        )

        val explicitBar = assertIs<ContainerNode>(
            psi.handleCall(
                handler,
                "$calleeName(title = { Text(\"Home\") }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF112233)))"
            ).single()
        )
        assertEquals(
            BackgroundStyle.Solid(ColorValue.Literal("#FF112233")),
            explicitBar.style.background.knownValue()
        )

        val unknownBar = assertIs<ContainerNode>(
            psi.handleCall(handler, "$calleeName(title = { Text(\"Home\") }, colors = customColors)").single()
        )
        assertIs<IrValue.Unknown>(unknownBar.style.background)
    }
}
