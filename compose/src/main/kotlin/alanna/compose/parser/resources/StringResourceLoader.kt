package alanna.compose.parser.resources

import alanna.compose.parser.ProjectSourceLocator
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the `strings.xml` files of a project. A parsed file is kept until its last modification time
 * changes, so repeated runs in `--watch` stay fast.
 */
internal class StringResourceLoader {

    /**
     * Parsed entries of one `strings.xml` file with its last modification time.
     */
    private data class CachedStringResourceFile(
        val lastModified: FileTime?,
        val entries: Map<String, String>
    )

    private val stringResourceCache = ConcurrentHashMap<Path, CachedStringResourceFile>()

    /**
     * Locates and parses default Android resource XML files relevant to [sourceFilePath], caching
     * individual parsed files by last-modified timestamp so warm `--watch` cycles stay fast.
     */
    fun load(
        sourceFilePath: Path,
        projectRoot: Path?,
        onResourceRead: ((Path) -> Unit)?
    ): Map<String, String> {
        val resourceFiles = ProjectSourceLocator.candidateStringResourceFiles(sourceFilePath, projectRoot)
        if (resourceFiles.isEmpty()) return emptyMap()

        val merged = LinkedHashMap<String, String>()
        for (resourceFile in resourceFiles) {
            onResourceRead?.invoke(resourceFile)
            val entries = readCachedStringResourceFile(resourceFile)
            for ((key, value) in entries) {
                merged.putIfAbsent(key, value)
            }
        }
        return merged
    }

    /**
     * Returns parsed entries for [resourceFile], reusing the cached map while the file timestamp matches.
     */
    private fun readCachedStringResourceFile(resourceFile: Path): Map<String, String> {
        val modified = runCatching { Files.getLastModifiedTime(resourceFile) }.getOrNull()
        val cached = stringResourceCache[resourceFile]
        if (cached != null && cached.lastModified == modified) {
            return cached.entries
        }
        val parsed = AndroidStringResourceParser.parseFile(resourceFile)
        stringResourceCache[resourceFile] = CachedStringResourceFile(lastModified = modified, entries = parsed)
        return parsed
    }
}
