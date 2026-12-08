package alanna.core.ir

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

/**
 * Unit tests for [NavigationRegion.fromLabel], which reads top and bottom bars from layer
 * and composable names.
 */
class NavigationRegionTest {

    /**
     * A name that ends with a bar name is read as that region. A bar item, a part of a bar
     * and other names are not read as a bar. An empty value in the table means `null`.
     */
    @ParameterizedTest(name = "\"{0}\" is read as {1}")
    @CsvSource(
        "Top App Bar, TOP",
        "AppTopBar, TOP",
        "Top Navigation, TOP",
        "Toolbar, TOP",
        "BottomAppBar, BOTTOM",
        "Bottom Bar, BOTTOM",
        "TabBar, BOTTOM",
        "Navigation Bar, BOTTOM",
        "TabBar-item, ",
        "TopBarTitle, ",
        "Back Button, ",
        ", "
    )
    fun `reads a navigation region from the end of a name`(label: String?, expected: NavigationRegion?) {
        assertEquals(expected, NavigationRegion.fromLabel(label))
    }
}
