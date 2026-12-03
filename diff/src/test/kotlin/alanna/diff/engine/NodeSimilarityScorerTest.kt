package alanna.diff.engine

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.test.assertEquals

/**
 * Tests for label matching in [NodeSimilarityScorer].
 */
class NodeSimilarityScorerTest {

    /**
     * Verifies that a designer's layer name matches the Compose call name when they differ only by
     * case, spaces, hyphens, or underscores, and that different or blank names do not match.
     */
    @ParameterizedTest(name = "''{0}'' vs ''{1}'' -> {2}")
    @CsvSource(
        "Top app bar, TopAppBar, true",
        "top-app-bar, TopAppBar, true",
        "top_app_bar, TopAppBar, true",
        "' Card ', card, true",
        "Top bar, TopAppBar, false",
        "' ', TopAppBar, false",
        "'-', '_', false"
    )
    fun `hasMatchingLabel ignores case and word separators`(figmaLabel: String, composeLabel: String, expected: Boolean) {
        assertEquals(expected, NodeSimilarityScorer.hasMatchingLabel(figmaLabel, composeLabel))
    }
}
