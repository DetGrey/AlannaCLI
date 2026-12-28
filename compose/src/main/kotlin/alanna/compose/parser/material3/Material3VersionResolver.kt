package alanna.compose.parser.material3

import alanna.compose.parser.ProjectSourceLocator
import java.nio.file.Files
import java.nio.file.Path

/**
 * Where Alanna found the Material 3 version of a run.
 */
enum class Material3VersionSource {
    /** The `--material3` flag. */
    FLAG,

    /** The project's Gradle files, e.g. `gradle/libs.versions.toml`. */
    GRADLE,

    /** No version was found, so the values of 1.4 are used (`Material3Defaults.forVersion(null)`). */
    DEFAULT
}

/**
 * The Material 3 version of a run and the default values Alanna uses for it.
 *
 * @property found The version given with `--material3` or read from Gradle, e.g. `1.3.2`, or `null`
 * when none was found. A Compose BOM gives only the minor version, e.g. `1.3`.
 * @property source Where [found] came from.
 * @property defaults The default values used, from [Material3Defaults.forVersion].
 */
data class Material3Selection(
    val found: Material3Version?,
    val source: Material3VersionSource,
    val defaults: Material3Defaults
) {
    /** The minor version whose default values are used, e.g. `1.3` for a found `1.3.2`. */
    val used: Material3Version
        get() = defaults.version

    /**
     * Whether the used values belong to the found version. `false` when no version was found, or
     * when it is not supported and the nearest supported version is used, e.g. `1.3` for `1.2.1`.
     */
    val matchesFound: Boolean
        get() = found?.minorVersion == used
}

/**
 * Decides the Material 3 version of a run: the `--material3` flag first, then the project's Gradle
 * files, and otherwise the values of 1.4 (`Material3Defaults.forVersion(null)`).
 */
object Material3VersionResolver {

    /**
     * Returns the Material 3 version and default values for the project that contains [sourcePath].
     *
     * @param sourcePath The Kotlin file being checked, used to find the project's Gradle files.
     * @param flagVersion The version given with `--material3`, or `null`.
     * @return The selection with the found version, where it came from and the values to use.
     */
    fun resolve(sourcePath: Path?, flagVersion: Material3Version?): Material3Selection {
        if (flagVersion != null) {
            return Material3Selection(flagVersion, Material3VersionSource.FLAG, Material3Defaults.forVersion(flagVersion))
        }
        val gradleVersion = sourcePath?.let(GradleMaterial3VersionReader::read)
            ?: return Material3Selection(null, Material3VersionSource.DEFAULT, Material3Defaults.forVersion(null))
        return Material3Selection(gradleVersion, Material3VersionSource.GRADLE, Material3Defaults.forVersion(gradleVersion))
    }
}

/**
 * Reads the Material 3 version of a project from its Gradle files without running Gradle.
 *
 * It looks in the build file of the module that contains the checked file, the root build file and
 * the version catalogs in `gradle/`. A version given for `androidx.compose.material3:material3`
 * wins over a Compose BOM, as it does in Gradle:
 *
 * ```toml
 * [versions]
 * composeBom = "2024.09.00"   # BOM: Material 3 1.3
 * material3 = "1.3.2"         # direct version: wins
 * [libraries]
 * androidx-material3 = { group = "androidx.compose.material3", name = "material3", version.ref = "material3" }
 * ```
 *
 * The `compose-bom-alpha` and `compose-bom-beta` BOMs have the same dates as `compose-bom` but
 * newer Material 3 versions, so each has its own table. A version set in `buildSrc` or a
 * convention plugin is not read.
 */
internal object GradleMaterial3VersionReader {

    private const val MATERIAL3_MODULE = "androidx.compose.material3:material3"

    private val BUILD_FILE_NAMES: List<String> = listOf("build.gradle.kts", "build.gradle")

    // `"androidx.compose.material3:material3:1.3.2"` in a build script or catalog.
    private val MATERIAL3_COORDINATE_REGEX = Regex("""androidx\.compose\.material3:material3:([0-9][0-9A-Za-z.\-]*)""")

    // `"androidx.compose:compose-bom:2024.09.00"`, also from the `-alpha` and `-beta` BOMs.
    private val BOM_COORDINATE_REGEX = Regex("""androidx\.compose:(compose-bom(?:-alpha|-beta)?):(\d{4}\.\d{2}\.\d{2})""")

    // The BOM artifact named in a catalog entry, e.g. `compose-bom-alpha`.
    private val BOM_ARTIFACT_REGEX = Regex("""compose-bom(?:-alpha|-beta)?(?=")""")

    // A `key = "value"` entry in the `[versions]` table, e.g. `composeBom = "2024.09.00"`.
    private val CATALOG_VERSION_REGEX = Regex("""^\s*([A-Za-z0-9_.\-]+)\s*=\s*"([^"]+)"""")

    // `version.ref = "material3"` or `version = "1.3.2"` inside a library entry.
    private val VERSION_REF_REGEX = Regex("""version\.ref\s*=\s*"([^"]+)"""")
    private val VERSION_VALUE_REGEX = Regex("""version\s*=\s*"([^"]+)"""")

    // `name = "material3"` in a catalog entry with `group = "androidx.compose.material3"`.
    private val MATERIAL3_NAME_REGEX = Regex("""name\s*=\s*"material3"""")

    // `module = "androidx.compose:compose-bom"` or `name = "compose-bom"` in a catalog entry.
    private val BOM_MODULE_REGEX = Regex("""module\s*=\s*"androidx\.compose:compose-bom(?:-alpha|-beta)?"""")
    private val BOM_NAME_REGEX = Regex("""name\s*=\s*"compose-bom(?:-alpha|-beta)?"""")

    // A Compose BOM version, e.g. `2024.09.00`.
    private val BOM_VERSION_REGEX = Regex("""\d{4}\.\d{2}\.\d{2}""")

    /**
     * The first BOM of each Material 3 minor version, newest first, per BOM artifact, read from the
     * BOM files on Google Maven (see `docs/material3-defaults.md`). A BOM newer than the first entry
     * gets that entry's version, e.g. `compose-bom:2026.12.00` gets 1.5.
     */
    private val BOM_MATERIAL3_VERSIONS: Map<String, List<Pair<String, Material3Version>>> = mapOf(
        "compose-bom" to listOf(
            "2026.11.01" to Material3Version(major = 1, minor = 5),
            "2025.09.01" to Material3Version(major = 1, minor = 4),
            "2024.09.00" to Material3Version(major = 1, minor = 3),
            "2024.02.00" to Material3Version(major = 1, minor = 2),
            "2023.05.01" to Material3Version(major = 1, minor = 1),
            "2022.10.00" to Material3Version(major = 1, minor = 0)
        ),
        // `compose-bom-alpha:2025.07.01` has 1.5.0-alpha01, and `2026.11.01` has 1.6.0-alpha01.
        "compose-bom-alpha" to listOf(
            "2026.11.01" to Material3Version(major = 1, minor = 6),
            "2025.07.01" to Material3Version(major = 1, minor = 5),
            "2024.09.03" to Material3Version(major = 1, minor = 4),
            "2024.09.02" to Material3Version(major = 1, minor = 3)
        ),
        // `compose-bom-beta:2025.07.01` has 1.4.0-beta01, and `2026.10.00` has 1.5.0-beta01.
        "compose-bom-beta" to listOf(
            "2026.10.00" to Material3Version(major = 1, minor = 5),
            "2025.07.01" to Material3Version(major = 1, minor = 4),
            "2024.09.02" to Material3Version(major = 1, minor = 3)
        )
    )

    /**
     * Reads the Material 3 version of the project that contains [sourcePath].
     *
     * @param sourcePath A Kotlin file in the project.
     * @return The direct Material 3 version, else the version of the Compose BOM, or `null` when the
     * Gradle files name neither.
     */
    fun read(sourcePath: Path): Material3Version? {
        val texts = gradleFiles(sourcePath).mapNotNull(::readText)
        return texts.firstNotNullOfOrNull(::directVersion)
            ?: texts.firstNotNullOfOrNull(::bomVersion)?.let { (artifact, bom) -> material3VersionOfBom(artifact, bom) }
    }

    /**
     * Returns the Material 3 minor version that a Compose BOM contains, e.g. `1.3` for
     * `compose-bom:2024.09.00` and `1.5` for `compose-bom-alpha:2025.07.01`. A BOM newer than all
     * known ones gets the newest known version.
     *
     * @param artifact BOM artifact: `compose-bom`, `compose-bom-alpha` or `compose-bom-beta`.
     * @param bom BOM version, e.g. `2024.09.00`.
     * @return The Material 3 minor version, or `null` when [bom] is older than the artifact's first
     * BOM, is not a BOM version, or [artifact] is not a known BOM.
     */
    fun material3VersionOfBom(artifact: String, bom: String): Material3Version? {
        if (!BOM_VERSION_REGEX.matches(bom)) return null
        val firstBoms = BOM_MATERIAL3_VERSIONS[artifact] ?: return null
        // BOM versions have fixed-width parts, so text order is date order.
        return firstBoms.firstOrNull { (firstBom, _) -> bom >= firstBom }?.second
    }

    /**
     * Returns the module build file of [sourcePath], the root build files and the version catalogs,
     * in that order and without duplicates.
     */
    private fun gradleFiles(sourcePath: Path): List<Path> {
        val absolute = sourcePath.toAbsolutePath().normalize()
        val moduleDir = ProjectSourceLocator.inferEnclosingModuleDir(absolute)
        val rootDir = ProjectSourceLocator.inferProjectRoot(absolute)
        val buildFiles = listOfNotNull(moduleDir, rootDir).distinct().flatMap { dir -> BUILD_FILE_NAMES.map(dir::resolve) }
        val catalogs = rootDir?.resolve("gradle")?.let(::versionCatalogs).orEmpty()
        return (buildFiles + catalogs).filter(Files::isRegularFile).distinct()
    }

    /** Lists the `*.versions.toml` files in [gradleDir], sorted by name. */
    private fun versionCatalogs(gradleDir: Path): List<Path> = runCatching {
        Files.list(gradleDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".versions.toml") }.sorted().toList()
        }
    }.getOrDefault(emptyList())

    private fun readText(path: Path): String? = runCatching { Files.readString(path) }.getOrNull()

    /**
     * Finds a version for `androidx.compose.material3:material3`, written in a coordinate such as
     * `"androidx.compose.material3:material3:1.3.2"` or in a catalog library entry.
     */
    private fun directVersion(text: String): Material3Version? {
        MATERIAL3_COORDINATE_REGEX.find(text)?.let { return Material3Version.parse(it.groupValues[1]) }
        return catalogLibraryVersion(text, ::isMaterial3Library)?.second?.let(Material3Version::parse)
    }

    /**
     * Finds the Compose BOM artifact and version, written in a coordinate such as
     * `"androidx.compose:compose-bom-alpha:2025.07.01"` or in a catalog library entry.
     *
     * @return The artifact and the version, e.g. `compose-bom-alpha` and `2025.07.01`, or `null`.
     */
    private fun bomVersion(text: String): Pair<String, String>? {
        BOM_COORDINATE_REGEX.find(text)?.let { return it.groupValues[1] to it.groupValues[2] }
        val (entry, version) = catalogLibraryVersion(text, ::isBomLibrary) ?: return null
        val artifact = BOM_ARTIFACT_REGEX.find(entry)?.value ?: return null
        return if (BOM_VERSION_REGEX.matches(version)) artifact to version else null
    }

    /**
     * Reads the version of the first catalog library entry that [isLibrary] accepts, following
     * `version.ref` to the `versions` table.
     *
     * @param text Contents of a `*.versions.toml` file, or of another Gradle file, which has no entries.
     * @param isLibrary Whether a line of the `libraries` table is the library looked for.
     * @return The library entry line and its version text, e.g. `1.3.2`, or `null` when no entry
     * with a version is found.
     */
    private fun catalogLibraryVersion(text: String, isLibrary: (String) -> Boolean): Pair<String, String>? {
        val versions = mutableMapOf<String, String>()
        var table = ""
        var found: String? = null
        for (line in text.lineSequence()) {
            val trimmed = line.substringBefore('#').trim()
            if (trimmed.startsWith("[")) {
                table = trimmed
                continue
            }
            when (table) {
                "[versions]" -> CATALOG_VERSION_REGEX.find(trimmed)?.let { versions[it.groupValues[1]] = it.groupValues[2] }
                "[libraries]" -> if (found == null && isLibrary(trimmed)) found = trimmed
            }
        }
        val entry = found ?: return null
        VERSION_REF_REGEX.find(entry)?.let { match -> return versions[match.groupValues[1]]?.let { entry to it } }
        VERSION_VALUE_REGEX.find(entry)?.let { return entry to it.groupValues[1] }
        // `androidx-material3 = "androidx.compose.material3:material3:1.3.2"` is read by the coordinate regex.
        return null
    }

    /**
     * Whether a catalog line declares `material3` itself, e.g.
     * `{ group = "androidx.compose.material3", name = "material3" }` or
     * `{ module = "androidx.compose.material3:material3" }`, and not `material3-adaptive`.
     */
    private fun isMaterial3Library(line: String): Boolean =
        line.contains("\"$MATERIAL3_MODULE\"") ||
            (line.contains("\"androidx.compose.material3\"") && MATERIAL3_NAME_REGEX.containsMatchIn(line))

    /** Whether a catalog line declares the Compose BOM, e.g. `{ module = "androidx.compose:compose-bom" }`. */
    private fun isBomLibrary(line: String): Boolean =
        BOM_MODULE_REGEX.containsMatchIn(line) ||
            (line.contains("\"androidx.compose\"") && BOM_NAME_REGEX.containsMatchIn(line))
}
