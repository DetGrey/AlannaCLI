package alanna.compose.parser.resources

import alanna.compose.parser.ProjectSourceLocator
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Intrinsic width and height of an Android vector drawable resource in density-independent pixels.
 *
 * @property widthDp Intrinsic width from `android:width`.
 * @property heightDp Intrinsic height from `android:height`.
 */
internal data class DrawableSize(
    val widthDp: Float,
    val heightDp: Float
)

/**
 * Resolves intrinsic vector drawable sizes (`android:width` and `android:height`) from
 * `src/main/res/drawable*` within the enclosing Android module during a transformation.
 */
class AndroidDrawableResources internal constructor(sourceFile: Path) {

    private val drawableDirs: List<Path> by lazy {
        val resDir = ProjectSourceLocator.inferEnclosingModuleDir(sourceFile.toAbsolutePath().normalize())
            ?.resolve("src/main/res")
            ?: return@lazy emptyList()
        if (!Files.isDirectory(resDir)) return@lazy emptyList()

        try {
            Files.list(resDir).use { stream ->
                stream
                    .filter { Files.isDirectory(it) }
                    .filter { dir ->
                        val name = dir.fileName.toString()
                        name == "drawable" || name.startsWith("drawable-")
                    }
                    .sorted(compareBy<Path>({ drawableDirPriority(it.fileName.toString()) }, { it.fileName.toString() }))
                    .toList()
            }
        } catch (_: IOException) {
            emptyList()
        }
    }

    private fun drawableDirPriority(name: String): Int = when {
        name == "drawable" -> 0
        name.startsWith("drawable-anydpi") -> 1
        else -> 2
    }

    private val sizes = mutableMapOf<String, DrawableSize?>()

    /**
     * Resolves the intrinsic dp size of a vector drawable named [resourceName] (e.g. `ic_back`).
     *
     * @param resourceName Drawable resource name without extension.
     * @return Intrinsic [DrawableSize] when an XML `<vector>` with dp dimensions is found, or `null`.
     */
    internal fun resolveVectorSize(resourceName: String): DrawableSize? {
        if (resourceName.isBlank()) return null
        if (sizes.containsKey(resourceName)) return sizes[resourceName]

        val resolved = readVectorSize(resourceName)
        sizes[resourceName] = resolved
        return resolved
    }

    /**
     * Searches candidate drawable folders for `<resourceName>.xml` and reads its `<vector>` size.
     */
    private fun readVectorSize(resourceName: String): DrawableSize? {
        for (dir in drawableDirs) {
            val file = dir.resolve("$resourceName.xml")
            if (!Files.isRegularFile(file)) continue
            val content = try {
                Files.readString(file)
            } catch (_: IOException) {
                continue
            }
            val parsed = parseVectorXmlSize(content)
            if (parsed != null) return parsed
        }
        return null
    }

    internal companion object {
        private val VECTOR_OPEN_TAG_REGEX = Regex("""<vector\b([^>]*)>""", RegexOption.DOT_MATCHES_ALL)
        private val ANDROID_WIDTH_REGEX = Regex("""android:width\s*=\s*"([0-9]+(?:\.[0-9]+)?)(?:dp|dip)"""")
        private val ANDROID_HEIGHT_REGEX = Regex("""android:height\s*=\s*"([0-9]+(?:\.[0-9]+)?)(?:dp|dip)"""")

        /**
         * Parses `android:width` and `android:height` in dp from the opening `<vector ...>` tag of XML content.
         *
         * @param xmlContent Raw XML text of a drawable resource file.
         * @return Positive finite [DrawableSize], or `null` if the file is not a dp-sized vector drawable.
         */
        internal fun parseVectorXmlSize(xmlContent: String): DrawableSize? {
            val attrs = VECTOR_OPEN_TAG_REGEX.find(xmlContent)?.groupValues?.get(1) ?: return null
            val width = ANDROID_WIDTH_REGEX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
            val height = ANDROID_HEIGHT_REGEX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
            if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return null
            return DrawableSize(widthDp = width, heightDp = height)
        }
    }
}
