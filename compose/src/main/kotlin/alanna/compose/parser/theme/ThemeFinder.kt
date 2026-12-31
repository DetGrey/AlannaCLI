package alanna.compose.parser.theme

import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.parser.ProjectSourceLocator
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.psi.ParsedKotlinFile
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.streams.asSequence

/**
 * Discovers and parses Jetpack Compose theme files (`Theme.kt`, `Color.kt`, etc.)
 * using a hybrid search strategy (FR-15, Rule 3):
 * 1. Inspects import directives on the target Composable file.
 * 2. Checks local, sibling, and ancestor directory structures (`theme/`, `ui/theme/`).
 * 3. Scans the project directory tree for Kotlin files declaring `lightColorScheme` or `darkColorScheme`.
 *
 * @property fileParser Reusable PSI parser for converting discovered paths into [KtFile] ASTs.
 * @property enableCache When true, caches inferred project roots and discovered theme file paths across runs.
 */
class ThemeFinder(
    private val fileParser: KotlinFileParser,
    private val enableCache: Boolean = false
) {

    /**
     * Cache key for the theme file candidates of one target file and its imports.
     */
    private data class ThemeCandidateCacheKey(
        val targetPath: Path,
        val importPaths: List<String>
    )

    private val projectRootCache: ConcurrentHashMap<Path, Path>? =
        if (enableCache) ConcurrentHashMap() else null
    private val candidatePathsCache: ConcurrentHashMap<ThemeCandidateCacheKey, List<Path>>? =
        if (enableCache) ConcurrentHashMap() else null

    /**
     * Finds and parses theme definition files relevant to the given [targetFile].
     *
     * @param targetFile The parsed source file containing the target Composable.
     * @param projectRoot Optional search root. Inferred from directory ancestry if omitted.
     * @return List of parsed [KtFile] ASTs representing discovered theme and color definitions.
     * @throws KotlinSyntaxException if a discovered file that can hold theme values has syntax errors.
     * @throws java.io.IOException if a discovered file cannot be read.
     */
    fun findThemeFiles(
        targetFile: ParsedKotlinFile,
        projectRoot: Path? = null
    ): List<KtFile> {
        val normalizedTarget = targetFile.filePath.toAbsolutePath().normalize()
        val cachedPaths = lookupCachedThemePaths(targetFile, normalizedTarget, projectRoot)

        val resolvedPaths = if (cachedPaths != null) {
            cachedPaths
        } else {
            // Resolve project root from argument or infer by walking up directory tree
            val root = resolveEffectiveProjectRoot(normalizedTarget, projectRoot)
            // Store discovered file paths in insertion order while preventing duplicates
            val discovered = linkedSetOf<Path>()

            // Strategy 1: Find theme directories explicitly referenced by import directives (fastest)
            findThemePathsFromImports(targetFile, root, discovered)

            // Strategy 2: If imports found nothing, check local directory and ancestor theme folders
            if (discovered.isEmpty()) {
                findLocalThemePaths(targetFile.filePath, root, discovered)
            }

            // Strategy 3: Fallback scan of project root if target file has no imports and no local theme folder
            if (discovered.isEmpty() && root != null && Files.exists(root)) {
                scanDirectoryForThemeFiles(root, discovered)
            }

            val pathList = discovered.toList()
            storeCachedThemePaths(targetFile, normalizedTarget, projectRoot, pathList)
            pathList
        }

        // Parse all discovered candidate paths into KtFile ASTs (reusing PsiAstCache when enabled)
        val discoveredFiles = mutableListOf<KtFile>()
        for (path in resolvedPaths) {
            // Skip the target Composable file to prevent duplicate parsing
            if (path.toAbsolutePath().normalize() == normalizedTarget) continue
            parseThemeFile(path)?.let { discoveredFiles.add(it) }
        }

        // Always include target file in case theme or palette values are co-located in it
        discoveredFiles.add(targetFile.ktFile)

        return discoveredFiles
    }

    /**
     * Parses a discovered theme file. A file with syntax errors stops the run when it can hold theme
     * values, e.g. `Shape.kt`, because the comparison would otherwise use default values instead.
     *
     * @return The parsed file, or `null` when it has syntax errors but holds no theme values.
     */
    private fun parseThemeFile(path: Path): KtFile? = try {
        fileParser.parseFile(path).ktFile
    } catch (e: KotlinSyntaxException) {
        if (ThemeTokenLoader.canHoldThemeValues(Files.readString(path))) throw e
        null
    }

    /**
     * Returns the explicit project root, or infers it from the target file and caches it per directory.
     */
    private fun resolveEffectiveProjectRoot(
        normalizedTarget: Path,
        explicitRoot: Path?
    ): Path? {
        if (explicitRoot != null) return explicitRoot

        val cache = projectRootCache
        val parentDir = normalizedTarget.parent
        if (cache == null || parentDir == null) {
            return ProjectSourceLocator.inferProjectRoot(normalizedTarget)
        }

        val cached = cache[parentDir]
        if (cached != null) return cached

        val inferred = ProjectSourceLocator.inferProjectRoot(normalizedTarget)
        if (inferred != null) {
            cache[parentDir] = inferred
        }
        return inferred
    }

    /**
     * Returns cached theme file candidates for the target file and its imports, or null when
     * there is no usable cache entry.
     */
    private fun lookupCachedThemePaths(
        targetFile: ParsedKotlinFile,
        normalizedTarget: Path,
        explicitRoot: Path?
    ): List<Path>? {
        val cache = candidatePathsCache ?: return null
        if (explicitRoot != null) return null
        val key = ThemeCandidateCacheKey(
            targetPath = normalizedTarget,
            importPaths = targetFile.ktFile.importDirectives.mapNotNull { it.importPath?.pathStr }
        )
        val cached = cache[key] ?: return null
        if (cached.any { !Files.isRegularFile(it) }) {
            cache.remove(key)
            return null
        }
        return cached
    }

    /**
     * Caches the theme file candidates for the target file and its imports.
     * Nothing is cached when an explicit project root is used.
     */
    private fun storeCachedThemePaths(
        targetFile: ParsedKotlinFile,
        normalizedTarget: Path,
        explicitRoot: Path?,
        paths: List<Path>
    ) {
        val cache = candidatePathsCache ?: return
        if (explicitRoot != null) return
        val key = ThemeCandidateCacheKey(
            targetPath = normalizedTarget,
            importPaths = targetFile.ktFile.importDirectives.mapNotNull { it.importPath?.pathStr }
        )
        cache[key] = paths
    }

    /**
     * Adds theme files that the target file imports, e.g. `import com.app.ui.theme.AppTheme`,
     * to [candidatePaths].
     */
    private fun findThemePathsFromImports(
        targetFile: ParsedKotlinFile,
        root: Path?,
        candidatePaths: MutableSet<Path>
    ) {
        // Skip import-based search if project root is unavailable
        if (root == null || !Files.exists(root)) return

        // Iterate through all import statements in the target Composable file
        for (importDirective in targetFile.ktFile.importDirectives) {
            // Read the imported name without a wildcard: `import com.app.ui.theme.*` gives `com.app.ui.theme`.
            // A `*` segment would otherwise become a directory name, which Windows paths reject.
            val importPath = importDirective.importPath?.fqName?.asString() ?: continue
            if (ExternalComposableResolver.isIgnoredImportPrefix(importPath)) continue

            // Identify package path segments related to theme, colors, or spacing/dimension tokens
            val segments = importPath.split('.')
            val themeIndex = segments.indexOfFirst { segment ->
                THEME_PACKAGE_SEGMENTS.any { segment.equals(it, ignoreCase = true) }
            }
            val beforeCount = candidatePaths.size
            if (themeIndex != -1) {
                collectThemePackageFiles(segments, themeIndex, root, candidatePaths)
            }
            // When the import is outside a theme package or names a file/object such as `Dimens`,
            // resolve it in its parent package directory.
            if (candidatePaths.size == beforeCount && !importDirective.isAllUnder) {
                findImportedTokenFile(segments, root, candidatePaths)
            }
        }
    }

    /**
     * Collects all Kotlin files in the package directory up to [themeIndex] and any nested subpackages
     * referenced by [segments], falling back to a root walk when the standard source layout does not match.
     */
    private fun collectThemePackageFiles(
        segments: List<String>,
        themeIndex: Int,
        root: Path,
        candidatePaths: MutableSet<Path>
    ) {
        val matchedPackage = segments.subList(0, themeIndex + 1).joinToString(".")
        val matchedDir = ProjectSourceLocator.findPackageDirectory(root, matchedPackage)
        if (matchedDir != null) {
            collectAllKotlinFiles(matchedDir, candidatePaths)
            // An import of theme.brand.Palette also needs the nested brand directory.
            for (end in themeIndex + 2..segments.size) {
                val importedPackage = segments.take(end).joinToString(".")
                ProjectSourceLocator.findPackageDirectory(root, importedPackage)?.let {
                    collectAllKotlinFiles(it, candidatePaths)
                }
            }
        } else {
            val relativeDir = ProjectSourceLocator.toRelativePath(matchedPackage)
            runCatching {
                Files.walk(root, 12).use { paths ->
                    paths.asSequence()
                        .filter { !isIgnoredPath(it) && Files.isDirectory(it) && it.toString().endsWith(relativeDir) }
                        .forEach { dir -> collectAllKotlinFiles(dir, candidatePaths) }
                }
            }
        }
    }

    /**
     * Resolves an explicit import outside a theme package (for example `com.app.design.Dimens` or
     * `com.app.design.Dimens.big`) to a Kotlin file in that package when the file can hold theme or
     * token values. Only the imported package directory is checked so unrelated files are never scanned.
     */
    private fun findImportedTokenFile(
        segments: List<String>,
        root: Path,
        candidatePaths: MutableSet<Path>
    ) {
        for (splitIndex in segments.size - 1 downTo 1) {
            val packageName = segments.take(splitIndex).joinToString(".")
            val symbolName = segments[splitIndex]
            val packageDir = ProjectSourceLocator.findPackageDirectory(root, packageName) ?: continue

            val directFile = packageDir.resolve("$symbolName.kt")
            if (Files.isRegularFile(directFile)) {
                if (canHoldThemeValuesSafely(directFile)) {
                    candidatePaths.add(directFile)
                }
                return
            }

            collectSymbolTokenFiles(packageDir, symbolName, candidatePaths)
            return
        }
    }

    /**
     * Adds Kotlin files directly inside [packageDir] that declare [symbolName] and can hold theme
     * or token values (for example `object Dimens` inside `AppTokens.kt`).
     */
    private fun collectSymbolTokenFiles(
        packageDir: Path,
        symbolName: String,
        candidatePaths: MutableSet<Path>
    ) {
        val declarationRegex = Regex("""\b(?:object|val)\s+${Regex.escape(symbolName)}\b""")
        runCatching {
            Files.list(packageDir).use { stream ->
                stream.asSequence()
                    .filter { it.isRegularFile() && it.extension == "kt" }
                    .forEach { file ->
                        val text = runCatching { Files.readString(file) }.getOrNull() ?: return@forEach
                        if (declarationRegex.containsMatchIn(text) && ThemeTokenLoader.canHoldThemeValues(text)) {
                            candidatePaths.add(file)
                        }
                    }
            }
        }
    }

    private fun canHoldThemeValuesSafely(file: Path): Boolean {
        val text = runCatching { Files.readString(file) }.getOrNull() ?: return false
        return ThemeTokenLoader.canHoldThemeValues(text)
    }

    /**
     * Adds theme files found in the target file's folder and its parent folders, at most six
     * folders in all and never above the project root, to [candidatePaths].
     */
    private fun findLocalThemePaths(
        targetFilePath: Path,
        root: Path?,
        candidatePaths: MutableSet<Path>
    ) {
        var current: Path? = targetFilePath.parent
        var levelsUp = 0

        // Traverse upwards through ancestor directories (e.g. components -> feature -> ui)
        while (current != null && current != root && levelsUp < 6) {
            // Look for theme files in this folder before moving up.
            collectThemeNamedKotlinFiles(current, candidatePaths)

            // Check if an immediate theme/ subfolder exists at this level
            val directThemeDir = current.resolve("theme")
            if (Files.isDirectory(directThemeDir)) {
                collectAllKotlinFiles(directThemeDir, candidatePaths)
            }

            // Check if a standard ui/theme/ subfolder exists at this level
            val uiThemeDir = current.resolve("ui").resolve("theme")
            if (Files.isDirectory(uiThemeDir)) {
                collectAllKotlinFiles(uiThemeDir, candidatePaths)
            }

            // Stop ascending once candidate theme files have been located
            if (candidatePaths.isNotEmpty()) {
                return
            }

            current = current.parent
            levelsUp++
        }
    }

    /**
     * Walks the project, at most 12 levels deep, and adds every Kotlin file that looks like a
     * theme file to [candidatePaths].
     */
    private fun scanDirectoryForThemeFiles(
        root: Path,
        candidatePaths: MutableSet<Path>
    ) {
        // Walk project directory up to depth 12 to find candidate theme files in nested Android structures
        runCatching {
            Files.walk(root, 12).use { paths ->
                paths.asSequence()
                    .filter { it.isRegularFile() && it.extension == "kt" } // Only consider Kotlin source files
                    .filter { !isIgnoredPath(it) } // Skip build caches, Gradle folders, and VCS internals
                    .filter { isThemeCandidateFile(it) } // Match by naming pattern or content inspection
                    .forEach { candidatePaths.add(it) }
            }
        }
    }

    /**
     * Returns true when the file name follows a theme naming convention or the file text
     * contains a colour scheme call such as `lightColorScheme` or `darkColors`.
     */
    private fun isThemeCandidateFile(path: Path): Boolean {
        // Match standard Jetpack Compose theme naming conventions
        if (matchesThemeFileNameConvention(path)) {
            return true
        }

        // Fast raw content check to identify custom-named theme files without full AST parsing
        return runCatching {
            val content = Files.readString(path)
            content.contains("lightColorScheme") ||
                content.contains("darkColorScheme") ||
                content.contains("lightColors") ||
                content.contains("darkColors")
        }.getOrDefault(false)
    }

    private fun collectThemeNamedKotlinFiles(dir: Path, candidatePaths: MutableSet<Path>) {
        if (!Files.isDirectory(dir)) return
        // Collect files with names such as Theme.kt, Color.kt, and Type.kt.
        runCatching {
            Files.list(dir).use { paths ->
                paths.asSequence()
                    .filter { it.isRegularFile() && it.extension == "kt" }
                    .filter { matchesThemeFileNameConvention(it) }
                    .forEach { candidatePaths.add(it) }
            }
        }
    }

    // Include Type.kt, Shape.kt, Spacing, Dimen, and Token files used by design system tokens.
    private fun matchesThemeFileNameConvention(path: Path): Boolean =
        path.name.equals("Type.kt", ignoreCase = true) ||
            THEME_FILE_NAME_KEYWORDS.any { path.name.contains(it, ignoreCase = true) }

    private fun collectAllKotlinFiles(dir: Path, candidatePaths: MutableSet<Path>) {
        if (!Files.isDirectory(dir)) return
        // Collect all .kt files inside confirmed theme directories
        runCatching {
            Files.list(dir).use { paths ->
                paths.filter { it.isRegularFile() && it.extension == "kt" }
                    .sorted().forEach { candidatePaths.add(it) }
            }
        }
    }

    private fun isIgnoredPath(path: Path): Boolean {
        val pathStr = path.toString()
        // Ignore build directories and hidden toolchain folders to ensure fast scanning
        return pathStr.contains("${File.separator}build${File.separator}") ||
            pathStr.contains("${File.separator}.gradle${File.separator}") ||
            pathStr.contains("${File.separator}.git${File.separator}") ||
            pathStr.contains("${File.separator}.idea${File.separator}")
    }

    private companion object {
        val THEME_PACKAGE_SEGMENTS = listOf("theme", "color", "tokens", "spacing", "dimens")
        val THEME_FILE_NAME_KEYWORDS = listOf("Theme", "Color", "Typography", "Shape", "Spacing", "Dimen", "Token")
    }
}
