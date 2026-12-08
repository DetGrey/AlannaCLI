package alanna.cli.watch

import java.io.Closeable
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dynamic Java NIO [WatchService] monitor tracking the primary Kotlin target file together with
 * actively resolved feature/theme dependencies (FR-12, FR-14, FR-15).
 *
 * Registers only the specific parent directories of files actually accessed during validation
 * (typically 1-4 directories) while ignoring IDE temporary/swap artifacts and build directories,
 * avoiding O(N) directory tree walks on Windows and OS watch-limit exhaustion.
 *
 * @param primarySourceFile Primary Kotlin Compose screen file targeted by `--watch`.
 * @param watchedLocalFigmaFile Optional local Figma JSON file when watching a local design target.
 * @property watchService Underlying Java NIO watch service.
 * @property pollTimeoutMs Poll interval used so [stop] exits deterministically without blocking indefinitely.
 */
class FileSystemWatcher(
    primarySourceFile: Path,
    watchedLocalFigmaFile: Path? = null,
    private val watchService: WatchService = FileSystems.getDefault().newWatchService(),
    private val pollTimeoutMs: Long = DEFAULT_POLL_TIMEOUT_MS
) : Closeable {

    init {
        require(pollTimeoutMs > 0L) { "pollTimeoutMs must be positive, but was $pollTimeoutMs." }
    }

    private val normalizedPrimaryFile: Path = primarySourceFile.toAbsolutePath().normalize()
    private val normalizedFigmaFile: Path? = watchedLocalFigmaFile?.toAbsolutePath()?.normalize()

    private val lock = Any()
    private var trackedSourceFiles: Set<Path> = setOf(normalizedPrimaryFile)
    private val registeredKeys: MutableMap<Path, WatchKey> = LinkedHashMap()
    private val active = AtomicBoolean(true)

    /**
     * Synchronizes OS directory watch registrations to cover [sourceFiles], always keeping
     * [normalizedPrimaryFile] and [normalizedFigmaFile] covered even when files are temporarily deleted.
     *
     * @param sourceFiles Kotlin source files accessed in the latest validation run.
     */
    fun updateWatchedFiles(sourceFiles: Set<Path>) {
        val nextTracked = buildSet {
            add(normalizedPrimaryFile)
            for (file in sourceFiles) {
                add(file.toAbsolutePath().normalize())
            }
        }
        val desiredDirectories = resolveDesiredDirectories(nextTracked)

        synchronized(lock) {
            if (!active.get()) {
                return
            }
            trackedSourceFiles = nextTracked
            syncDirectoryRegistrations(desiredDirectories)
        }
    }

    /**
     * Blocks polling [watchService] until [stop] or [close] is invoked, invoking [onRelevantChange]
     * whenever a tracked Kotlin/Figma file or sibling `.kt` file in the primary directory changes.
     *
     * @param onRelevantChange Callback receiving the changed normalized [Path], or `null` on OS event overflow.
     */
    fun watchLoop(onRelevantChange: (Path?) -> Unit) {
        while (active.get()) {
            val key = try {
                watchService.poll(pollTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (_: ClosedWatchServiceException) {
                break
            } ?: continue

            processWatchKey(key, onRelevantChange)
        }
    }

    /**
     * Signals [watchLoop] to terminate cleanly.
     */
    fun stop() {
        active.set(false)
    }

    /**
     * Stops the watch loop, cancels every registered directory key and closes the watch service.
     */
    override fun close() {
        active.set(false)
        synchronized(lock) {
            for (key in registeredKeys.values) {
                key.cancel()
            }
            registeredKeys.clear()
        }
        runCatching { watchService.close() }
    }

    /**
     * Decides whether a change at [path] should start a new validation run.
     * Relevant paths are the screen file, the Figma file, every tracked source file, a new `.xml` file in a
     * tracked `values*` resource folder, and a new `.kt` file next to the screen file.
     *
     * @param path Changed file reported by the watch service.
     * @return `true` when the change can alter the validation result.
     */
    internal fun isRelevantPath(path: Path): Boolean {
        val normalized = path.toAbsolutePath().normalize()
        if (normalized == normalizedPrimaryFile) {
            return true
        }
        if (normalizedFigmaFile != null && normalized == normalizedFigmaFile) {
            return true
        }
        val currentTracked = synchronized(lock) { trackedSourceFiles }
        if (normalized in currentTracked) {
            return true
        }
        val primaryParent = normalizedPrimaryFile.parent
        val fileName = normalized.fileName?.toString().orEmpty()
        // A new resource file in a folder that already holds a tracked one, e.g. `res/values/strings_extra.xml`
        // next to a tracked `res/values/strings.xml`, may define a string the screen reads.
        val isXml = fileName.endsWith(".xml", ignoreCase = true)
        val inValuesFolder = normalized.parent?.fileName?.toString()?.startsWith("values") == true
        if (isXml && inValuesFolder && currentTracked.any {
                it.parent == normalized.parent && it.fileName.toString().endsWith(".xml", ignoreCase = true)
            }
        ) return true
        // New intra-package sibling `.kt` files alongside the entry screen may introduce new composables.
        return primaryParent != null &&
            normalized.parent == primaryParent &&
            fileName.endsWith(".kt", ignoreCase = true)
    }

    /**
     * Returns the folders to watch: the parent folder of every tracked file and of the Figma file.
     */
    private fun resolveDesiredDirectories(trackedFiles: Set<Path>): Set<Path> = buildSet {
        for (file in trackedFiles) {
            val parent = file.parent ?: continue
            if (isWatchableDirectory(parent)) {
                add(parent)
            }
        }
        val figmaParent = normalizedFigmaFile?.parent
        if (figmaParent != null && isWatchableDirectory(figmaParent)) {
            add(figmaParent)
        }
    }

    /**
     * Cancels watch keys for folders no longer needed and registers the new ones.
     */
    private fun syncDirectoryRegistrations(desiredDirectories: Set<Path>) {
        // Cancel stale directory keys no longer needed by the active screen graph.
        val staleDirs = registeredKeys.keys.filter { it !in desiredDirectories }
        for (staleDir in staleDirs) {
            registeredKeys.remove(staleDir)?.cancel()
        }

        // Register newly discovered dependency directories.
        for (dir in desiredDirectories) {
            val existing = registeredKeys[dir]
            if (existing != null && existing.isValid) {
                continue
            }
            registeredKeys.remove(dir)?.cancel()
            try {
                val newKey = dir.register(
                    watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE
                )
                registeredKeys[dir] = newKey
            } catch (_: ClosedWatchServiceException) {
                return
            } catch (_: IOException) {
                // Directory may disappear concurrently between discovery and OS registration.
            }
        }
    }

    /**
     * Reports each relevant change in the key's events. An overflow event is reported with a null path.
     */
    private fun processWatchKey(key: WatchKey, onRelevantChange: (Path?) -> Unit) {
        val dir = key.watchable() as? Path
        for (event in key.pollEvents()) {
            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                onRelevantChange(null)
                continue
            }
            val relativePath = event.context() as? Path ?: continue
            if (dir == null) {
                continue
            }
            val resolvedPath = dir.resolve(relativePath).toAbsolutePath().normalize()
            val fileName = resolvedPath.fileName?.toString().orEmpty()
            if (isIgnoredTempFile(fileName)) {
                continue
            }
            if (isRelevantPath(resolvedPath)) {
                onRelevantChange(resolvedPath)
            }
        }

        if (!key.reset()) {
            removeInvalidKey(dir, key)
        }
    }

    private fun removeInvalidKey(dir: Path?, key: WatchKey) {
        if (dir == null) {
            return
        }
        synchronized(lock) {
            if (registeredKeys[dir] === key) {
                registeredKeys.remove(dir)
            }
        }
    }

    private fun isWatchableDirectory(dir: Path): Boolean {
        if (!Files.isDirectory(dir)) {
            return false
        }
        val dirName = dir.fileName?.toString().orEmpty()
        return dirName !in EXCLUDED_DIRECTORY_NAMES
    }

    companion object {
        /** Default poll interval for cooperative watcher shutdown checks. */
        const val DEFAULT_POLL_TIMEOUT_MS: Long = 100L

        private val EXCLUDED_DIRECTORY_NAMES: Set<String> = setOf(".git", ".gradle", "build", ".idea")
        private val IGNORED_TEMP_SUFFIXES: List<String> = listOf("~", ".tmp", ".swp", ".swx", ".bak")
        private val IGNORED_TEMP_MARKERS: List<String> = listOf("___jb_tmp___", "___jb_old___")

        /**
         * Returns `true` for common IDE safe-write temporary/backup filenames that should be ignored.
         */
        internal fun isIgnoredTempFile(fileName: String): Boolean =
            IGNORED_TEMP_SUFFIXES.any { fileName.endsWith(it, ignoreCase = true) } ||
                IGNORED_TEMP_MARKERS.any { fileName.contains(it) }
    }
}
