package alanna.compose.parser.resources

import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals

/**
 * Tests typeface family resolution from the OpenType metadata in local Android resources.
 */
class AndroidFontResourcesTest {
    /**
     * Uses the typographic name for different face names, and skips unreadable or conflicting resources.
     */
    @ParameterizedTest
    @CsvSource("Inter, Inter", "Other,", "invalid,", ",")
    fun `resolves a family only when all font resources agree`(
        secondFamily: String?,
        expected: String?,
        @TempDir root: Path
    ) {
        val main = root.resolve("app/src/main")
        val fonts = Files.createDirectories(main.resolve("res/font"))
        val sources = Files.createDirectories(main.resolve("java"))
        Files.write(fonts.resolve("example_regular.ttf"), openTypeNames("Inter", null))
        if (secondFamily != null) {
            val data = if (secondFamily == "invalid") ByteArray(3) else openTypeNames("Different Legacy Name", secondFamily)
            Files.write(fonts.resolve("example_medium.ttf"), data)
        }

        val resources = AndroidFontResources(sources.resolve("Example.kt"))

        assertEquals(expected, resources.resolveFamily(setOf("example_regular", "example_medium")))
    }

    /**
     * Builds an SFNT directory containing only the name table needed by the reader.
     */
    private fun openTypeNames(legacy: String, preferred: String?): ByteArray {
        val names = listOfNotNull(1 to legacy, preferred?.let { 16 to it })
        val encoded = names.map { (_, label) -> label.toByteArray(Charsets.UTF_16BE) }
        val nameTableOffset = 28
        val stringsOffset = 6 + names.size * 12
        val tableSize = stringsOffset + encoded.sumOf { it.size }
        val font = ByteBuffer.allocate(nameTableOffset + tableSize)
        font.putInt(0x00010000).putShort(1)
        font.position(12)
        font.putInt(0x6E616D65).putInt(0).putInt(nameTableOffset).putInt(tableSize)
        font.putShort(0).putShort(names.size.toShort()).putShort(stringsOffset.toShort())
        var storageOffset = 0
        for ((index, name) in names.withIndex()) {
            val byteCount = encoded[index].size
            font.putShort(3).putShort(1).putShort(0x0409).putShort(name.first.toShort())
            font.putShort(byteCount.toShort()).putShort(storageOffset.toShort())
            storageOffset += byteCount
        }
        for (bytes in encoded) font.put(bytes)
        return font.array()
    }
}
