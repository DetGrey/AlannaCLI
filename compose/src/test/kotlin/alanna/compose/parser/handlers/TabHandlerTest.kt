package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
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
}
