package alanna.compose.parser.resources

import alanna.compose.parser.ProjectSourceLocator
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path

/**
 * Resolves default Android font resources within one source module during a transformation.
 */
class AndroidFontResources internal constructor(sourceFile: Path) {
    private val directory by lazy {
        ProjectSourceLocator.inferEnclosingModuleDir(sourceFile.toAbsolutePath().normalize())
            ?.resolve("src/main/res/font")
    }
    private val families = mutableMapOf<String, String?>()

    /**
     * Resolves a Compose family when every listed resource has the same OpenType family.
     */
    internal fun resolveFamily(resources: Set<String>): String? {
        val fontDir = directory ?: return null
        val names = resources.map { name ->
            if (!families.containsKey(name)) families[name] = readResourceFamily(fontDir, name)
            families[name] ?: return null
        }
        return names.distinct().singleOrNull()
    }

    /** Reads one unambiguous standalone TTF or OTF resource. */
    private fun readResourceFamily(fontDir: Path, name: String): String? {
        val files = listOf("ttf", "otf", "xml", "ttc").map { fontDir.resolve("$name.$it") }
        val file = files.filter { Files.isRegularFile(it) }.singleOrNull() ?: return null
        if (file.fileName.toString().substringAfterLast('.') !in setOf("ttf", "otf")) return null
        return try {
            RandomAccessFile(file.toFile(), "r").use { font ->
                val table = findNameTable(font) ?: return null
                readFamily(font, table)
            }
        } catch (_: IOException) {
            null
        }
    }

    /** Locates the bounded OpenType name table in the SFNT directory. */
    private fun findNameTable(font: RandomAccessFile): NameTable? {
        if (font.readInt() !in setOf(0x00010000, 0x4F54544F)) return null
        val tableCount = font.readUnsignedShort()
        font.seek(12)
        repeat(tableCount) {
            val tag = font.readInt()
            font.skipBytes(4)
            val offset = Integer.toUnsignedLong(font.readInt())
            val size = Integer.toUnsignedLong(font.readInt())
            if (tag == 0x6E616D65 && size >= 6 && offset + size <= font.length()) {
                return NameTable(offset, size)
            }
        }
        return null
    }

    /** Prefers the typographic family name over the legacy family used by some individual weights. */
    private fun readFamily(font: RandomAccessFile, table: NameTable): String? {
        font.seek(table.offset)
        if (font.readUnsignedShort() !in 0..1) return null
        val recordCount = font.readUnsignedShort()
        val storageStart = font.readUnsignedShort()
        if (storageStart < 6 + recordCount * 12 || storageStart > table.size) return null
        val candidates = mutableMapOf<Int, String>()

        repeat(recordCount) {
            val platform = font.readUnsignedShort()
            val encoding = font.readUnsignedShort()
            val language = font.readUnsignedShort()
            val id = font.readUnsignedShort()
            val length = font.readUnsignedShort()
            val start = storageStart + font.readUnsignedShort()
            val priority = familyPriority(platform, encoding, language, id)
            if (priority != null && priority !in candidates && length > 0 && length % 2 == 0 && start + length <= table.size) {
                val nextRecord = font.filePointer
                font.seek(table.offset + start)
                val bytes = ByteArray(length)
                font.readFully(bytes)
                font.seek(nextRecord)
                val label = bytes.toString(Charsets.UTF_16BE).trim()
                if (label.isNotEmpty() && label.none(Char::isISOControl)) candidates[priority] = label
            }
        }
        return candidates.minByOrNull { it.key }?.value
    }

    /** Prioritizes English Windows names, then Unicode names, then other Windows names. */
    private fun familyPriority(platform: Int, encoding: Int, language: Int, id: Int): Int? {
        val family = when (id) {
            16 -> 0
            1 -> 3
            else -> return null
        }
        return when {
            platform == 3 && encoding in setOf(1, 10) -> family + if (language == 0x0409) 0 else 2
            platform == 0 -> family + 1
            else -> null
        }
    }

    /**
     * Location of the `name` table inside a font file.
     */
    private data class NameTable(val offset: Long, val size: Long)
}
