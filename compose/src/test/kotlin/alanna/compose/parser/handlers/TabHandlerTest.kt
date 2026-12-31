package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.fixedDpOrNull
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Unit tests for [TabHandler], verifying the minimum heights and padding of `Tab` and the equal
 * tab widths of `SecondaryTabRow` in Material 3 1.4.0.
 */
@ExtendWith(PsiTestExtension::class)
class TabHandlerTest {

    /** Transforms a screen whose root is [call] and returns the root container. */
    private fun transform(psi: PsiTestEnvironment, tempDir: Path, call: String): ContainerNode =
        assertIs<ContainerNode>(
            psi.createAndTransform(tempDir, "TabScreen.kt", """
                @Composable
                fun TabScreen() {
                    $call
                }
            """)
        )

    /** A tab with text is 48dp tall, and 72dp with an icon and a text. A content tab has no minimum. */
    @ParameterizedTest(name = "{0} -> min height {1}")
    @CsvSource(
        delimiter = ';',
        value = [
            "Tab(selected = true, onClick = {}, text = { Text(\"All\") }); 48",
            "Tab(selected = true, onClick = {}, text = { Text(\"All\") }, icon = { Icon(Icons.Default.Home, null) }); 72",
            "Tab(selected = true, onClick = {}) { Text(\"All\") }; "
        ]
    )
    fun `sets the tab minimum height from its slots`(call: String, minHeightDp: Float?, psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val tab = transform(psi, tempDir, call)

        assertEquals(minHeightDp, tab.constraints.minHeight.knownValue()?.valueDp?.knownValue())
    }

    /** The tab text has 16dp at each side. */
    @Test
    fun `gives the tab text 16dp at the sides`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val tab = transform(psi, tempDir, "Tab(selected = true, onClick = {}, text = { Text(\"All\") })")

        assertEquals(16f to 16f, tab.padding.knownValue()?.let { it.startDp to it.endDp })
    }

    /** `SecondaryTabRow` is a row that gives each tab weight 1, so the tabs share the width equally. */
    @Test
    fun `gives each tab in a SecondaryTabRow an equal share`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val row = transform(psi, tempDir, """
            SecondaryTabRow(selectedTabIndex = 0) {
                Tab(selected = true, onClick = {}, text = { Text("All") })
                Tab(selected = false, onClick = {}, text = { Text("Saved") })
            }
        """)

        assertEquals(
            IrValue.Known(LayoutDirection.HORIZONTAL) to listOf(1f, 1f),
            row.direction to row.children.map { it.constraints.weight.knownValue()?.value?.knownValue() }
        )
    }

    /**
     * Verifies that fixed tab row variants distribute equal weight across tabs.
     */
    @ParameterizedTest(name = "{0} gives each tab equal weight")
    @org.junit.jupiter.params.provider.ValueSource(strings = ["TabRow", "PrimaryTabRow", "SecondaryTabRow"])
    fun `gives each tab equal weight across fixed tab row variants`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = transform(psi, tempDir, """
            $calleeName(selectedTabIndex = 0) {
                Tab(selected = true, onClick = {}, text = { Text("Week") })
                Tab(selected = false, onClick = {}, text = { Text("Month") })
            }
        """)

        assertEquals(calleeName, row.name)
        assertEquals(ContainerRole.TAB_ROW, row.role)
        assertEquals(listOf(1f, 1f), row.children.map { it.constraints.weight.knownValue()?.value?.knownValue() })
    }

    /**
     * Verifies that scrollable tab row variants preserve natural tab widths and read explicit edgePadding.
     */
    @ParameterizedTest(name = "{0} preserves natural tab width and reads edgePadding")
    @org.junit.jupiter.params.provider.ValueSource(strings = ["ScrollableTabRow", "PrimaryScrollableTabRow", "SecondaryScrollableTabRow"])
    fun `preserves natural tab widths and reads edgePadding on scrollable tab rows`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = transform(psi, tempDir, """
            $calleeName(selectedTabIndex = 0, edgePadding = 16.dp) {
                Tab(selected = true, onClick = {}, text = { Text("All") })
                Tab(selected = false, onClick = {}, text = { Text("Favorites") })
            }
        """)

        assertEquals(calleeName, row.name)
        assertEquals(ContainerRole.TAB_ROW, row.role)
        assertEquals(listOf<Float?>(null, null), row.children.map { it.constraints.weight.knownValue()?.value?.knownValue() })
        assertEquals(16f to 16f, row.padding.knownValue()?.let { it.startDp to it.endDp })
    }

    /** A tab in a scrollable row is as wide as its content, but at least 90dp unless `minTabWidth` is given. */
    @ParameterizedTest(name = "{0}{1} -> {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "'' | Tab(selected = true, onClick = {}, text = { Text(\"All\") }) | 90",
            "', minTabWidth = 40.dp' | Tab(selected = true, onClick = {}, text = { Text(\"All\") }) | 40",
            "'' | titles.forEach { Tab(selected = true, onClick = {}, text = { Text(it) }) } | 90"
        ]
    )
    fun `lets a scrollable tab follow its content`(
        argument: String,
        tabs: String,
        minWidthDp: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = transform(psi, tempDir, "PrimaryScrollableTabRow(selectedTabIndex = 0$argument) { $tabs }")
        val child = row.children.single()
        val tab = if (child is RepeatNode) child.nodes.single() else child

        assertEquals(
            IrValue.Known(SizingRule.HUG) to IrValue.Known(DimensionValue.Literal(minWidthDp)),
            tab.constraints.horizontal to tab.constraints.minWidth
        )
    }

    /**
     * Verifies that `LeadingIconTab` emits a centered horizontal row with icon before text,
     * 16dp horizontal padding, and 48dp minimum height.
     */
    @Test
    fun `parses LeadingIconTab as horizontal row with icon before text`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val tab = transform(psi, tempDir, """
            LeadingIconTab(
                selected = true,
                onClick = {},
                icon = { Icon() },
                text = { Text("Dinner") }
            )
        """)

        assertEquals("LeadingIconTab", tab.name)
        assertEquals(LayoutDirection.HORIZONTAL, tab.direction.knownValue())
        assertEquals(16f to 16f, tab.padding.knownValue()?.let { it.startDp to it.endDp })
        assertEquals(IrValue.Known(DimensionValue.Literal(48f)), tab.constraints.minHeight)
        assertEquals(2, tab.children.size)
    }

    /**
     * Verifies that fixed and scrollable tab rows carry Material 3's default 48dp minimum height.
     */
    @ParameterizedTest(name = "{0} sets 48dp minHeight")
    @org.junit.jupiter.params.provider.ValueSource(strings = ["PrimaryTabRow", "PrimaryScrollableTabRow"])
    fun `sets default 48dp minimum height on tab rows`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = transform(psi, tempDir, """
            $calleeName(selectedTabIndex = 0) {
                Tab(selected = true, onClick = {}, text = { Text("All") })
            }
        """)

        assertEquals(IrValue.Known(DimensionValue.Literal(48f)), row.constraints.minHeight)
    }

    /** Every tab row gives its tabs the height of the highest one, which is not known. A written height still counts. */
    @ParameterizedTest(name = "{0} with \"{1}\" -> {2}")
    @CsvSource(
        "SecondaryTabRow, '', ",
        "SecondaryScrollableTabRow, '', ",
        "SecondaryTabRow, 'modifier = Modifier.height(60.dp),', 60"
    )
    fun `reads the height of a tab from its row`(
        calleeName: String,
        argument: String,
        heightDp: Float?,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val row = transform(psi, tempDir, """
            $calleeName(selectedTabIndex = 0) { Tab(selected = true, onClick = {}, $argument text = { Text("All") }) }
        """)

        assertEquals(heightDp, row.children.single().constraints.vertical.fixedDpOrNull())
    }
}
