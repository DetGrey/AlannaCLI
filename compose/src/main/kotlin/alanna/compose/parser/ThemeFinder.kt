package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.ParsedKotlinFile
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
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
 */
class ThemeFinder(
    private val fileParser: KotlinFileParser // Reusable PSI parser for converting discovered paths into KtFile ASTs
) {

    /**
     * Finds and parses theme definition files relevant to the given [targetFile].
     *
     * @param targetFile The parsed source file containing the target Composable.
     * @param projectRoot Optional search root. Inferred from directory ancestry if omitted.
     * @return List of parsed [KtFile] ASTs representing discovered theme and color definitions.
     */
    fun findThemeFiles(
        targetFile: ParsedKotlinFile,
        projectRoot: Path? = null
    ): List<KtFile> {
        // Resolve project root from argument or infer by walking up directory tree
        val root = projectRoot ?: inferProjectRoot(targetFile.filePath)
        // Store discovered file paths in insertion order while preventing duplicates
        val candidatePaths = linkedSetOf<Path>()

        // Strategy 1: Find theme directories explicitly referenced by import directives (fastest)
        findThemePathsFromImports(targetFile, root, candidatePaths)

        // Strategy 2: If imports found nothing, check local directory and ancestor theme folders
        if (candidatePaths.isEmpty()) {
            findLocalThemePaths(targetFile.filePath, root, candidatePaths)
        }

        // Strategy 3: Fallback scan of project root if target file has no imports and no local theme folder
        if (candidatePaths.isEmpty() && root != null && Files.exists(root)) {
            scanDirectoryForThemeFiles(root, candidatePaths)
        }

        // Parse all discovered candidate paths into KtFile ASTs
        val discoveredFiles = mutableListOf<KtFile>()
        for (path in candidatePaths) {
            // Skip the target Composable file to prevent duplicate parsing
            if (path == targetFile.filePath) continue
            // Safely parse each file without failing if unrelated files contain syntax errors
            runCatching {
                fileParser.parseFile(path).ktFile
            }.onSuccess { ktFile ->
                discoveredFiles.add(ktFile)
            }
        }

        // Always include target file in case theme or palette values are co-located in it
        discoveredFiles.add(targetFile.ktFile)

        return discoveredFiles
    }

    private fun findThemePathsFromImports(
        targetFile: ParsedKotlinFile,
        root: Path?,
        candidatePaths: MutableSet<Path>
    ) {
        // Skip import-based search if project root is unavailable
        if (root == null || !Files.exists(root)) return

        // Iterate through all import statements in the target Composable file
        for (importDirective in targetFile.ktFile.importDirectives) {
            val importPath = importDirective.importPath?.pathStr ?: continue

            // Identify exact package path segment matching theme or color (e.g. com.example.ui.theme.*)
            val segments = importPath.split('.')
            val themeIndex = segments.indexOfFirst {
                it.equals("theme", ignoreCase = true) || it.equals("color", ignoreCase = true)
            }
            if (themeIndex == -1) continue

            // Extract the package directory prefix up to the theme/color segment
            val matchedPackage = segments.subList(0, themeIndex + 1).joinToString(".")

            // Convert package dot-notation to relative filesystem directory segments
            val relativeDir = matchedPackage.split('.').joinToString(File.separator)

            // Check standard source root directories first for direct O(1) resolution
            val candidateSourceDirs = listOf(
                root.resolve(relativeDir),
                root.resolve("app").resolve("src").resolve("main").resolve("java").resolve(relativeDir),
                root.resolve("app").resolve("src").resolve("main").resolve("kotlin").resolve(relativeDir),
                root.resolve("src").resolve("main").resolve("java").resolve(relativeDir),
                root.resolve("src").resolve("main").resolve("kotlin").resolve(relativeDir)
            )
            val matchedDir = candidateSourceDirs.firstOrNull { Files.isDirectory(it) }
            if (matchedDir != null) {
                collectAllKotlinFiles(matchedDir, candidatePaths)
            } else {
                // Fallback: search for directory matching the imported package under the project root, skipping ignored paths
                runCatching {
                    Files.walk(root, 12).asSequence()
                        .filter { !isIgnoredPath(it) && Files.isDirectory(it) && it.toString().endsWith(relativeDir) }
                        .forEach { dir ->
                            collectAllKotlinFiles(dir, candidatePaths)
                        }
                }
            }
        }
    }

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

    private fun scanDirectoryForThemeFiles(
        root: Path,
        candidatePaths: MutableSet<Path>
    ) {
        // Walk project directory up to depth 12 to find candidate theme files in nested Android structures
        runCatching {
            Files.walk(root, 12).asSequence()
                .filter { it.isRegularFile() && it.extension == "kt" } // Only consider Kotlin source files
                .filter { !isIgnoredPath(it) } // Skip build caches, Gradle folders, and VCS internals
                .filter { isThemeCandidateFile(it) } // Match by naming pattern or content inspection
                .forEach { candidatePaths.add(it) }
        }
    }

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
            Files.list(dir).asSequence()
                .filter { it.isRegularFile() && it.extension == "kt" }
                .filter { matchesThemeFileNameConvention(it) }
                .forEach { candidatePaths.add(it) }
        }
    }

    // Include Type.kt and Shape.kt because apps often define typography and shape tokens there.
    private fun matchesThemeFileNameConvention(path: Path): Boolean =
        path.name.equals("Type.kt", ignoreCase = true) ||
            path.name.equals("Shape.kt", ignoreCase = true) ||
            listOf("Theme", "Color", "Typography", "Shape").any { path.name.contains(it, ignoreCase = true) }

    private fun collectAllKotlinFiles(dir: Path, candidatePaths: MutableSet<Path>) {
        if (!Files.isDirectory(dir)) return
        // Collect all .kt files inside confirmed theme directories
        runCatching {
            Files.list(dir).asSequence()
                .filter { it.isRegularFile() && it.extension == "kt" }
                .forEach { candidatePaths.add(it) }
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

    private fun inferProjectRoot(startPath: Path): Path? {
        var current: Path? = startPath.parent
        // Traverse upwards until project root indicators are found
        while (current != null) {
            if (Files.exists(current.resolve("build.gradle.kts")) ||
                Files.exists(current.resolve("build.gradle")) ||
                Files.exists(current.resolve("settings.gradle.kts")) ||
                Files.exists(current.resolve(".git"))
            ) {
                return current
            }
            current = current.parent
        }
        // Fallback to immediate parent directory if no project markers are detected
        return startPath.parent
    }
}
