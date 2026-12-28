package alanna.compose.psi

import java.nio.file.Path
import java.nio.file.attribute.FileTime

/**
 * Thread-safe bounded in-memory Least Recently Used (LRU) cache for syntactically parsed [ParsedKotlinFile] ASTs
 * keyed by normalized filesystem path and validated against file modification metadata
 * (`lastModifiedTime` and byte size) (FR-14).
 *
 * Designed for `--watch` daemon sessions reusing a single [PsiEnvironmentManager] so unchanged
 * theme and imported component files bypass disk reads and re-parsing while modified files are
 * automatically evicted and refreshed.
 *
 * @property maxEntries Maximum number of parsed files retained before least-recently-used eviction.
 */
class PsiAstCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {

    init {
        require(maxEntries > 0) { "maxEntries must be positive, but was $maxEntries." }
    }

    /**
     * A parsed file together with the timestamp and size it was parsed at.
     */
    private data class CacheEntry(
        val lastModifiedTime: FileTime,
        val fileSize: Long,
        val parsedFile: ParsedKotlinFile
    )

    private val lock = Any()

    // Access-ordered LinkedHashMap evicting oldest entries once size exceeds maxEntries.
    private val entries: LinkedHashMap<Path, CacheEntry> = object : LinkedHashMap<Path, CacheEntry>(
        maxEntries + 1,
        0.75f,
        true
    ) {
        /**
         * Evicts the least recently used entry when the cache grows past its limit.
         */
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Path, CacheEntry>): Boolean =
            size > maxEntries
    }

    /**
     * Number of currently cached [ParsedKotlinFile] entries.
     */
    val size: Int
        get() = synchronized(lock) { entries.size }

    /**
     * Finds the cached [ParsedKotlinFile] for [path] if and only if both [lastModifiedTime]
     * and [fileSize] match the cached snapshot; removes any stale entry on mismatch.
     *
     * @param path Target Kotlin source file path.
     * @param lastModifiedTime Current filesystem last-modified timestamp.
     * @param fileSize Current filesystem byte size.
     * @return Fresh [ParsedKotlinFile], or `null` on cache miss or stale metadata.
     */
    fun findFreshFile(path: Path, lastModifiedTime: FileTime, fileSize: Long): ParsedKotlinFile? {
        val normalized = path.toAbsolutePath().normalize()
        return synchronized(lock) {
            val cached = entries[normalized] ?: return@synchronized null
            if (cached.lastModifiedTime == lastModifiedTime && cached.fileSize == fileSize) {
                cached.parsedFile
            } else {
                entries.remove(normalized)
                null
            }
        }
    }

    /**
     * Stores [parsedFile] in the cache along with its [lastModifiedTime] and [fileSize] snapshot.
     *
     * @param path Target Kotlin source file path.
     * @param lastModifiedTime Filesystem last-modified timestamp when [parsedFile] was read.
     * @param fileSize Filesystem byte size when [parsedFile] was read.
     * @param parsedFile Validated syntactic AST to cache.
     */
    fun put(path: Path, lastModifiedTime: FileTime, fileSize: Long, parsedFile: ParsedKotlinFile) {
        val normalized = path.toAbsolutePath().normalize()
        synchronized(lock) {
            entries[normalized] = CacheEntry(
                lastModifiedTime = lastModifiedTime,
                fileSize = fileSize,
                parsedFile = parsedFile
            )
        }
    }

    /**
     * Removes any cached AST entry associated with [path].
     *
     * @param path Source file path to evict.
     */
    fun invalidate(path: Path) {
        val normalized = path.toAbsolutePath().normalize()
        synchronized(lock) {
            entries.remove(normalized)
        }
    }

    companion object {
        /** Default bounded LRU capacity matching multi-file feature and theme graphs. */
        const val DEFAULT_MAX_ENTRIES: Int = 64
    }
}
