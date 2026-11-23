package alanna.compose.parser

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Centralized locator for Android and Kotlin project roots and standard source root directories.
 *
 * Serves as the single source of truth shared by [ThemeFinder] and [ExternalComposableResolver]
 * to resolve package-qualified paths in O(1) without recursive filesystem scanning (A.22 §5.3).
 */
internal object ProjectSourceLocator {

    private val PROJECT_ROOT_MARKERS: List<String> = listOf(
        "build.gradle.kts",
        "build.gradle",
        "settings.gradle.kts",
        ".git"
    )

    /**
     * Infers the enclosing project root directory by walking upwards from [startPath]
     * until a Gradle build script or Git repository root is found.
     *
     * Falls back to the immediate parent directory when no standard root marker is present.
     *
     * @param startPath File path inside the project.
     * @return The inferred project root directory, or null if [startPath] has no parent.
     */
    fun inferProjectRoot(startPath: Path): Path? {
        var current: Path? = startPath.parent
        while (current != null) {
            if (PROJECT_ROOT_MARKERS.any { Files.exists(current.resolve(it)) }) {
                return current
            }
            current = current.parent
        }
        return startPath.parent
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
     * Returns standard Kotlin and Android candidate source root directories under [projectRoot].
     *
     * @param projectRoot Root directory of the target project.
     * @return Ordered list of candidate source roots to probe directly.
     */
    fun candidateSourceRoots(projectRoot: Path): List<Path> = listOf(
        projectRoot,
        projectRoot.resolve("app").resolve("src").resolve("main").resolve("java"),
        projectRoot.resolve("app").resolve("src").resolve("main").resolve("kotlin"),
        projectRoot.resolve("src").resolve("main").resolve("java"),
        projectRoot.resolve("src").resolve("main").resolve("kotlin")
    )

    /**
     * Collects deduplicated candidate source roots for resolving imports from [filePath].
     *
     * Places the source root inferred from the file's own package declaration first,
     * followed by the standard source roots under [projectRoot] (or the inferred project root).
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
     * Finds the first existing directory matching [packageName] under [projectRoot]'s standard source roots.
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
}
