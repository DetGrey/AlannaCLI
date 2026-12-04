package alanna.figma.model

/**
 * Loads the root document from a synthetic Figma nodes response bundled with the tests.
 *
 * @param fileName Fixture file in the test resources screens directory.
 * @param nodeId Root node ID to extract from the response.
 * @return The decoded root document.
 */
internal fun loadFigmaScreenFixture(fileName: String, nodeId: String): FigmaNode {
    val resource = checkNotNull(FigmaJsonParser::class.java.getResource("/screens/$fileName")) {
        "Missing Figma screen fixture: $fileName"
    }
    return FigmaJsonParser.extractDocument(resource.readText(), nodeId)
}
