package alanna.compose.parser

import alanna.compose.parser.ProjectSourceLocator.IGNORED_DISCOVERY_DIRS
import alanna.compose.parser.theme.ThemeFinder
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Centralized locator for Android and Kotlin project roots and standard source root directories.
 *
 * Serves as the single source of truth shared by [ThemeFinder] and [ExternalComposableResolver]
 * to resolve package-qualified paths across single- and multi-module projects without deep
 * recursive filesystem scanning.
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
        for (moduleDir in candidateModuleDirs(projectRoot)) {
            // Preserve standard project-root and `app` java/kotlin roots even before directories exist on disk.
            if (moduleDir == projectRoot || moduleDir == projectRoot.resolve("app")) {
                addUnconditionalModuleSourceRoots(moduleDir, roots)
            } else {
                addExistingModuleSourceRoots(moduleDir, roots)
            }
        }
        return roots.toList()
    }

    /**
     * Collects existing default-locale XML files in `src/main/res/values` across the calling file's module,
     * the `app` module, and declared/discovered workspace modules.
     *
     * Orders the calling module's resource files first so feature-local overrides win on key lookup.
     *
     * @param filePath Path to the calling Kotlin source file.
     * @param projectRoot Optional explicit workspace/project root override.
     * @return Deduplicated ordered list of existing resource XML files.
     */
    fun candidateStringResourceFiles(
        filePath: Path,
        projectRoot: Path? = null
    ): List<Path> {
        val files = linkedSetOf<Path>()
        val normalizedFile = filePath.toAbsolutePath().normalize()
        // Probe the caller's own module first so feature resources take precedence over workspace/core defaults.
        val callingModuleDir = inferEnclosingModuleDir(normalizedFile)
        if (callingModuleDir != null) {
            addExistingStringResourceFiles(callingModuleDir, files)
        }

        val effectiveRoot = projectRoot?.toAbsolutePath()?.normalize() ?: inferProjectRoot(normalizedFile)
        if (effectiveRoot != null) {
            for (moduleDir in candidateModuleDirs(effectiveRoot)) {
                addExistingStringResourceFiles(moduleDir.toAbsolutePath().normalize(), files)
            }
        }
        return files.toList()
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

    /**
     * Parses `include(...)` and bare `include` declarations from `settings.gradle(.kts)` under
     * [projectRoot] into resolved existing module directories, honoring `project(...).projectDir` overrides.
     *
     * @param projectRoot Root directory of the Gradle workspace.
     * @return Ordered list of existing included module directories, or empty if no static includes were found.
     */
    private fun parseIncludedModuleDirs(projectRoot: Path): List<Path> {
        val settingsFile = listOf("settings.gradle.kts", "settings.gradle")
            .map { projectRoot.resolve(it) }
            .firstOrNull { Files.isRegularFile(it) }
            ?: return emptyList()

        val rawContent = runCatching { Files.readString(settingsFile) }.getOrNull() ?: return emptyList()
        // Strip single-line comments before regex matching so commented-out modules are ignored.
        val content = stripLineComments(rawContent)
        val projectDirOverrides = parseProjectDirOverrides(projectRoot, content)
        val moduleDirs = linkedSetOf<Path>()

        collectIncludedModules(INCLUDE_CALL_REGEX.findAll(content), projectRoot, projectDirOverrides, moduleDirs)
        collectIncludedModules(INCLUDE_BARE_REGEX.findAll(content), projectRoot, projectDirOverrides, moduleDirs)
        return moduleDirs.toList()
    }

    /**
     * Removes full-line `//` comments from Gradle build/settings script text prior to regex matching.
     *
     * @param content Raw Gradle script file content.
     * @return Script text without commented-out lines.
     */
    private fun stripLineComments(content: String): String =
        content.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")

    /**
     * Extracts custom `project(":module").projectDir = file("...")` mappings from Gradle settings [content].
     *
     * @param projectRoot Workspace root directory used to resolve relative `projectDir` paths.
     * @param content Comment-stripped `settings.gradle(.kts)` content.
     * @return Map from Gradle module path (e.g. `:design`) to its normalized custom directory.
     */
    private fun parseProjectDirOverrides(projectRoot: Path, content: String): Map<String, Path> {
        val overrides = HashMap<String, Path>()
        for (match in PROJECT_DIR_OVERRIDE_REGEX.findAll(content)) {
            val moduleName = match.groupValues[1].trim()
            val customPath = match.groupValues[2].trim()
            overrides[moduleName] = projectRoot.resolve(customPath).normalize()
        }
        return overrides
    }

    /**
     * Collects existing filesystem directories referenced inside Gradle `include` regex [matches].
     *
     * @param matches Regex match results whose capture group 1 holds the quoted module arguments.
     * @param projectRoot Workspace root directory for default colon-to-path mapping.
     * @param overrides Explicit `projectDir` overrides keyed by module path.
     * @param target Mutable set receiving each verified existing module directory.
     */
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
                // Prefer explicit project(...).projectDir overrides before standard Gradle colon-segment mapping.
                val dir = overrides[moduleName] ?: resolveDefaultModuleDir(projectRoot, moduleName)
                if (Files.isDirectory(dir)) {
                    target.add(dir)
                }
            }
        }
    }

    /**
     * Maps a standard Gradle module path (e.g. `:feature:detail`) under [projectRoot] into its
     * nested filesystem directory path (`<projectRoot>/feature/detail`).
     *
     * @param projectRoot Root directory of the Gradle workspace.
     * @param moduleName Colon-delimited Gradle project path.
     * @return Resolved filesystem directory path for the module.
     */
    private fun resolveDefaultModuleDir(projectRoot: Path, moduleName: String): Path {
        val segments = moduleName.trimStart(':').split(':').filter { it.isNotBlank() }
        var current = projectRoot
        for (segment in segments) {
            current = current.resolve(segment)
        }
        return current
    }

    /**
     * Returns candidate module directories under [projectRoot], ordering `app` and the root first,
     * followed by modules parsed from `settings.gradle(.kts)` or a bounded 2-level directory fallback.
     *
     * @param projectRoot Workspace or single-module root directory.
     * @return Deduplicated ordered list of candidate module directories.
     */
    private fun candidateModuleDirs(projectRoot: Path): List<Path> {
        val modules = linkedSetOf<Path>()
        modules.add(projectRoot.resolve("app"))
        modules.add(projectRoot)

        val includedModuleDirs = parseIncludedModuleDirs(projectRoot)
        if (includedModuleDirs.isNotEmpty()) {
            modules.addAll(includedModuleDirs)
        } else {
            // Fall back to shallow directory discovery when settings uses dynamic includes or is absent.
            discoverModuleDirs(projectRoot, modules)
        }
        return modules.toList()
    }

    /**
     * Walks upwards from [filePath]'s parent directory to locate the nearest enclosing Android/Kotlin
     * module directory (identified by `src/main`, a module build file, or a workspace root marker).
     *
     * @param filePath Normalized path of the calling Kotlin source file.
     * @return Enclosing module directory, or `null` if none is found along ancestor paths.
     */
    internal fun inferEnclosingModuleDir(filePath: Path): Path? {
        var current: Path? = filePath.parent
        while (current != null) {
            // Stop at the innermost directory containing `src/main` or a module build script.
            if (Files.isDirectory(current.resolve("src").resolve("main")) ||
                MODULE_ROOT_MARKERS.any { Files.exists(current.resolve(it)) }
            ) {
                return current
            }
            // Do not walk past the top-level repository/Gradle workspace boundary.
            if (WORKSPACE_ROOT_MARKERS.any { Files.exists(current.resolve(it)) }) {
                return current
            }
            current = current.parent
        }
        return null
    }

    /**
     * Scans up to 2 directory levels under [projectRoot] (skipping ignored build/toolchain folders)
     * and adds potential sub-module directories to [modules].
     *
     * @param projectRoot Workspace root directory to scan shallowly.
     * @param modules Mutable set accumulating candidate sub-module directories.
     */
    private fun discoverModuleDirs(projectRoot: Path, modules: MutableSet<Path>) {
        if (!Files.isDirectory(projectRoot)) return
        val levelOneDirs = listChildDirectories(projectRoot)
        for (dir in levelOneDirs) {
            modules.add(dir)
            // Support nested multi-module layouts such as `:core:ui` or `:feature:detail`.
            modules.addAll(listChildDirectories(dir))
        }
    }

    /**
     * Appends the default Android value resources in `values/` in deterministic filename order, with
     * `strings.xml` first. Strings split over several files, e.g. `strings_quiz.xml`, are read as well.
     *
     * @param moduleDir Candidate module directory to probe.
     * @param target Mutable set collecting normalized resource XML paths in lookup order.
     */
    private fun addExistingStringResourceFiles(moduleDir: Path, target: MutableSet<Path>) {
        val directory = moduleDir.resolve("src/main/res/values").toAbsolutePath().normalize()
        if (!Files.isDirectory(directory)) return
        Files.list(directory).use { files ->
            files.filter { Files.isRegularFile(it) && it.name.endsWith(".xml") }
                .sorted(compareBy<Path> { it.name != "strings.xml" }.thenBy { it.name })
                .forEach { target.add(it) }
        }
    }

    /**
     * Lists sorted direct child directories of [parent], excluding [IGNORED_DISCOVERY_DIRS].
     *
     * @param parent Directory whose immediate subdirectories should be listed.
     * @return Sorted list of qualifying child directories, or empty on I/O errors.
     */
    private fun listChildDirectories(parent: Path): List<Path> = runCatching {
        Files.list(parent).use { stream ->
            stream.filter { Files.isDirectory(it) && it.name !in IGNORED_DISCOVERY_DIRS }
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    /**
     * Unconditionally appends `<moduleDir>/src/main/java` and `<moduleDir>/src/main/kotlin` to [roots].
     *
     * @param moduleDir Base root or `app` module directory.
     * @param roots Mutable set receiving standard JVM/Android source roots.
     */
    private fun addUnconditionalModuleSourceRoots(moduleDir: Path, roots: MutableSet<Path>) {
        val mainDir = moduleDir.resolve("src").resolve("main")
        roots.add(mainDir.resolve("java"))
        roots.add(mainDir.resolve("kotlin"))
    }

    /**
     * Appends `<moduleDir>/src/main/java` and `<moduleDir>/src/main/kotlin` to [roots] when they exist on disk.
     *
     * @param moduleDir Discovered or included sub-module directory.
     * @param roots Mutable set receiving existing source roots.
     */
    private fun addExistingModuleSourceRoots(moduleDir: Path, roots: MutableSet<Path>) {
        val mainDir = moduleDir.resolve("src").resolve("main")
        val javaDir = mainDir.resolve("java")
        val kotlinDir = mainDir.resolve("kotlin")
        if (Files.isDirectory(javaDir)) roots.add(javaDir)
        if (Files.isDirectory(kotlinDir)) roots.add(kotlinDir)
    }
}
