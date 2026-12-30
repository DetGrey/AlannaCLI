package alanna.diff.engine.scoring

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

/**
 * Tests when a design layer name and a Compose name are read as names for the same component.
 */
class NodeLabelsTest {

    /** The last words of a name say what the component is. The words before them only describe it. */
    @ParameterizedTest(name = "{0} and {1} -> {2}")
    @CsvSource(
        "Top app bar, CenterAlignedTopAppBar, true",
        "Primary button, Button, true",
        "Button/Primary, Button, true",
        "TabRow (Week / Month), TabRow, true",
        "FAB menu, ExpandedFABMenu, true",
        "Button row, Button, false",
        "Confirm, Button, false",
        "Toolbar, Bar, false",
        "Text, HeadingText, false",
        "Card/Text, HeadingText, false",
        "(Week), TabRow, false",
        "'', Button, false"
    )
    fun `compares the last words of two names`(figmaLabel: String, composeLabel: String, expected: Boolean) {
        assertEquals(expected, namesSameComponent(figmaLabel, composeLabel))
    }
}
