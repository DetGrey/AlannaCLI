package alanna.compose.parser

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Centralized locator for Android and Kotlin project roots and standard source root directories.
 *
 * Serves as the single source of truth shared by [ThemeFinder] and [ExternalComposableResolver]
 * to resolve package-qualified paths across single- and multi-module projects without deep
 * recursive filesystem scanning (A.22 §5.3).
 */
internal object ProjectSourceLocator {

    private val WORKSPACE_ROOT_MARKERS: List<String> = listOf(
        "settings.gradle.kts",
        "settings.gradle",
        ".git"
    )

    private val MODULE_ROOT_MARKERS: List<String> = listOf(
        "build.gradle.kts",
        "build.gradle"
    )

    private val IGNORED_DISCOVERY_DIRS: Set<String> = setOf(
        "build",
        ".gradle",
        ".git",
        ".idea",
        "gradle",
        "app"
    )

    private val INCLUDE_CALL_REGEX = Regex("""\binclude\s*\(([^)]*)\)""")
    private val INCLUDE_BARE_REGEX = Regex("""(?m)^\s*include\s+([^\r\n(]+)""")
    private val QUOTED_STRING_REGEX = Regex("""["']([^"']+)["']""")
    private val PROJECT_DIR_OVERRIDE_REGEX = Regex(
        """project\(\s*["']([^"']+)["']\s*\)\.projectDir\s*=\s*(?:file|File)\(\s*(?:settingsDir\s*,\s*)?["']([^"']+)["']\s*\)"""
    )

    /**
     * Infers the enclosing project root directory by walking upwards from [startPath].
     *
     * Prioritizes workspace root markers (`settings.gradle.kts`, `settings.gradle`, `.git`) so
     * multi-module builds resolve to the repository root rather than a feature module's local
     * `build.gradle.kts`. Falls back to the nearest module build file or parent directory.
     *
     * @param startPath File path inside the project.
     * @return The inferred project root directory, or null if [startPath] has no parent.
     */
    fun inferProjectRoot(startPath: Path): Path? {
        var current: Path? = startPath.parent
        var moduleFallback: Path? = null
        while (current != null) {
            if (WORKSPACE_ROOT_MARKERS.any { Files.exists(current.resolve(it)) }) {
                return current
            }
            if (moduleFallback == null && MODULE_ROOT_MARKERS.any { Files.exists(current.resolve(it)) }) {
                moduleFallback = current
            }
            current = current.parent
        }
        return moduleFallback ?: startPath.parent
    }

    /**
     * Derives the source root directory directly from [filePath] and its declared [packageName]
     * by stripping matching trailing package directory segments from the file's parent path.
     *
     * Supports arbitrary multi-module layouts (e.g. `feature-ui/src/main/kotlin/...`) in O(1)
     * without filesystem traversal.
     *
     * @param filePath Path to a Kotlin source file.
     * @param packageName Dot-separated package name declared in the file.
     * @return The inferred source root directory, or null if the path does not align with [packageName].
     */
    fun inferSourceRootFromPackage(filePath: Path, packageName: String): Path? {
        if (packageName.isBlank()) return filePath.parent
        val segments = packageName.split('.')
        var current: Path? = filePath.parent
        // Walk backwards through package segments (e.g. feature -> ui -> example -> com)
        for (index in segments.lastIndex downTo 0) {
            val dir = current ?: return null
            if (dir.fileName?.toString() != segments[index]) return null
            current = dir.parent
        }
        return current
    }

    /**
     * Returns standard and multi-module Kotlin/Android candidate source root directories under [projectRoot].
     *
     * Combines standard root and `app` paths with modules declared in `settings.gradle(.kts)`
     * `include(...)` directives, falling back to a bounded 2-level module scan when no explicit
     * `include(...)` modules are available.
     *
     * @param projectRoot Root directory of the target project.
     * @return Deduplicated ordered list of candidate source roots to probe directly.
     */
    fun candidateSourceRoots(projectRoot: Path): List<Path> {
        val roots = linkedSetOf<Path>()
        roots.add(projectRoot)
        addUnconditionalModuleSourceRoots(projectRoot.resolve("app"), roots)
        addUnconditionalModuleSourceRoots(projectRoot, roots)

        val includedModuleDirs = parseIncludedModuleDirs(projectRoot)
        if (includedModuleDirs.isNotEmpty()) {
            for (moduleDir in includedModuleDirs) {
                addExistingModuleSourceRoots(moduleDir, roots)
            }
        } else {
            discoverModuleSourceRoots(projectRoot, roots)
        }
        return roots.toList()
    }

    /**
     * Collects deduplicated candidate source roots for resolving imports from [filePath].
     *
     * Places the source root inferred from the file's own package declaration first,
     * followed by the standard and multi-module source roots under [projectRoot] (or the inferred root).
     *
     * @param filePath Path to the calling Kotlin source file.
     * @param packageName Declared package name of the calling file.
     * @param projectRoot Optional explicit project root override.
     * @return Deduplicated ordered list of candidate source root directories.
     */
    fun collectCandidateSourceRoots(
        filePath: Path,
        packageName: String,
        projectRoot: Path? = null
    ): List<Path> {
        val roots = linkedSetOf<Path>()
        val packageRoot = inferSourceRootFromPackage(filePath, packageName)
        if (packageRoot != null) {
            roots.add(packageRoot.toAbsolutePath().normalize())
        }

        val effectiveRoot = projectRoot ?: inferProjectRoot(filePath)
        if (effectiveRoot != null) {
            for (candidate in candidateSourceRoots(effectiveRoot)) {
                roots.add(candidate.toAbsolutePath().normalize())
            }
        }
        return roots.toList()
    }

    /**
     * Converts a dot-separated Kotlin package or qualified symbol name into a relative OS path string.
     *
     * @param fqName Dot-separated package or symbol name (e.g. `com.example.ui.theme`).
     * @return Relative path string using the platform file separator.
     */
    fun toRelativePath(fqName: String): String =
        fqName.replace('.', File.separatorChar)

    /**
     * Finds the first existing directory matching [packageName] under [projectRoot]'s candidate source roots.
     *
     * @param projectRoot Root directory of the target project.
     * @param packageName Dot-separated Kotlin package name.
     * @return The first existing package directory, or null if none exist.
     */
    fun findPackageDirectory(projectRoot: Path, packageName: String): Path? {
        val relativeDir = toRelativePath(packageName)
        return candidateSourceRoots(projectRoot)
            .map { it.resolve(relativeDir) }
            .firstOrNull { Files.isDirectory(it) }
    }

    private fun parseIncludedModuleDirs(projectRoot: Path): List<Path> {
        val settingsFile = listOf("settings.gradle.kts", "settings.gradle")
            .map { projectRoot.resolve(it) }
            .firstOrNull { Files.isRegularFile(it) }
            ?: return emptyList()

        val rawContent = runCatching { Files.readString(settingsFile) }.getOrNull() ?: return emptyList()
        val content = stripLineComments(rawContent)
        val projectDirOverrides = parseProjectDirOverrides(projectRoot, content)
        val moduleDirs = linkedSetOf<Path>()

        collectIncludedModules(INCLUDE_CALL_REGEX.findAll(content), projectRoot, projectDirOverrides, moduleDirs)
        collectIncludedModules(INCLUDE_BARE_REGEX.findAll(content), projectRoot, projectDirOverrides, moduleDirs)
        return moduleDirs.toList()
    }

    private fun stripLineComments(content: String): String =
        content.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")

    private fun parseProjectDirOverrides(projectRoot: Path, content: String): Map<String, Path> {
        val overrides = HashMap<String, Path>()
        for (match in PROJECT_DIR_OVERRIDE_REGEX.findAll(content)) {
            val moduleName = match.groupValues[1].trim()
            val customPath = match.groupValues[2].trim()
            overrides[moduleName] = projectRoot.resolve(customPath).normalize()
        }
        return overrides
    }

    private fun collectIncludedModules(
        matches: Sequence<MatchResult>,
        projectRoot: Path,
        overrides: Map<String, Path>,
        target: MutableSet<Path>
    ) {
        for (match in matches) {
            val args = match.groupValues[1]
            for (quoted in QUOTED_STRING_REGEX.findAll(args)) {
                val moduleName = quoted.groupValues[1].trim()
                if (moduleName.isEmpty()) continue
                val dir = overrides[moduleName] ?: resolveDefaultModuleDir(projectRoot, moduleName)
                if (Files.isDirectory(dir)) {
                    target.add(dir)
                }
            }
        }
    }

    private fun resolveDefaultModuleDir(projectRoot: Path, moduleName: String): Path {
        val segments = moduleName.trimStart(':').split(':').filter { it.isNotBlank() }
        var current = projectRoot
        for (segment in segments) {
            current = current.resolve(segment)
        }
        return current
    }

    private fun discoverModuleSourceRoots(projectRoot: Path, roots: MutableSet<Path>) {
        if (!Files.isDirectory(projectRoot)) return
        val levelOneDirs = listChildDirectories(projectRoot)
        for (dir in levelOneDirs) {
            addExistingModuleSourceRoots(dir, roots)
            for (nestedDir in listChildDirectories(dir)) {
                addExistingModuleSourceRoots(nestedDir, roots)
            }
        }
    }

    private fun listChildDirectories(parent: Path): List<Path> = runCatching {
        Files.list(parent).use { stream ->
            stream.filter { Files.isDirectory(it) && it.name !in IGNORED_DISCOVERY_DIRS }
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    private fun addUnconditionalModuleSourceRoots(moduleDir: Path, roots: MutableSet<Path>) {
        val mainDir = moduleDir.resolve("src").resolve("main")
        roots.add(mainDir.resolve("java"))
        roots.add(mainDir.resolve("kotlin"))
    }

    private fun addExistingModuleSourceRoots(moduleDir: Path, roots: MutableSet<Path>) {
        val mainDir = moduleDir.resolve("src").resolve("main")
        val javaDir = mainDir.resolve("java")
        val kotlinDir = mainDir.resolve("kotlin")
        if (Files.isDirectory(javaDir)) roots.add(javaDir)
        if (Files.isDirectory(kotlinDir)) roots.add(kotlinDir)
    }
}
