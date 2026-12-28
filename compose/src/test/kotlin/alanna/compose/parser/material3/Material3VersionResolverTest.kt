package alanna.compose.parser.material3

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Tests finding the Material 3 version of a project from the flag and its Gradle files.
 */
class Material3VersionResolverTest {

    /**
     * Writes a project with an `app` module and returns the path of a Kotlin file in it.
     *
     * @param catalog Contents of `gradle/libs.versions.toml`, or `null` for none.
     * @param appBuild Contents of `app/build.gradle.kts`, or `null` for none.
     */
    private fun writeProject(projectDir: Path, catalog: String? = null, appBuild: String? = null): Path {
        Files.writeString(projectDir.resolve("settings.gradle.kts"), "include(\":app\")")
        if (catalog != null) {
            Files.createDirectories(projectDir.resolve("gradle"))
            Files.writeString(projectDir.resolve("gradle/libs.versions.toml"), catalog.trimIndent())
        }
        val sourceDir = Files.createDirectories(projectDir.resolve("app/src/main/java/com/example"))
        if (appBuild != null) Files.writeString(projectDir.resolve("app/build.gradle.kts"), appBuild.trimIndent())
        return Files.writeString(sourceDir.resolve("Screen.kt"), "package com.example")
    }

    /**
     * Checks that a catalog entry with `version.ref` gives the referenced version.
     */
    @Test
    fun `reads a catalog version reference`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            catalog = """
                [versions]
                material3 = "1.3.2"
                [libraries]
                androidx-material3 = { group = "androidx.compose.material3", name = "material3", version.ref = "material3" }
            """
        )

        assertEquals(Material3Version(1, 3, 2), GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that a coordinate written in the module build file is read.
     */
    @Test
    fun `reads a coordinate in the module build file`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            appBuild = """
                dependencies {
                    implementation("androidx.compose.material3:material3:1.5.0")
                }
            """
        )

        assertEquals(Material3Version(1, 5, 0), GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that `material3-adaptive` is not read as the Material 3 version.
     */
    @Test
    fun `ignores other material3 libraries`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            catalog = """
                [versions]
                adaptive = "1.1.0"
                [libraries]
                adaptive = { group = "androidx.compose.material3.adaptive", name = "adaptive", version.ref = "adaptive" }
                material3-adaptive = { module = "androidx.compose.material3:material3-adaptive", version.ref = "adaptive" }
            """
        )

        assertNull(GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that a Compose BOM in the catalog gives the Material 3 version it contains.
     */
    @Test
    fun `reads the Material 3 version of a catalog BOM`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            catalog = """
                [versions]
                composeBom = "2024.09.00"
                [libraries]
                androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
                androidx-material3 = { group = "androidx.compose.material3", name = "material3" }
            """
        )

        assertEquals(Material3Version(1, 3), GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that an alpha BOM in the catalog uses the alpha table: `2025.07.01` has 1.5.0-alpha01,
     * while the stable BOM of that date has 1.3.
     */
    @Test
    fun `reads the Material 3 version of a catalog alpha BOM`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            catalog = """
                [versions]
                composeBom = "2025.07.01"
                [libraries]
                androidx-compose-bom = { group = "androidx.compose", name = "compose-bom-alpha", version.ref = "composeBom" }
            """
        )

        assertEquals(Material3Version(1, 5), GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that a beta BOM coordinate in a build file uses the beta table.
     */
    @Test
    fun `reads the Material 3 version of a beta BOM coordinate`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            appBuild = "implementation(platform(\"androidx.compose:compose-bom-beta:2025.07.01\"))"
        )

        assertEquals(Material3Version(1, 4), GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that a version given for `material3` itself wins over the BOM, as it does in Gradle.
     */
    @Test
    fun `prefers a direct version over the BOM`(@TempDir projectDir: Path) {
        val source = writeProject(
            projectDir,
            catalog = """
                [versions]
                composeBom = "2025.10.00"
                [libraries]
                androidx-compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
            """,
            appBuild = """
                dependencies {
                    implementation(platform(libs.androidx.compose.bom))
                    implementation("androidx.compose.material3:material3:1.3.2")
                }
            """
        )

        assertEquals(Material3Version(1, 3, 2), GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks that a project without Material 3 or a Compose BOM gives no version.
     */
    @Test
    fun `gives no version when the Gradle files name none`(@TempDir projectDir: Path) {
        val source = writeProject(projectDir, appBuild = "plugins { id(\"com.android.application\") }")

        assertNull(GradleMaterial3VersionReader.read(source))
    }

    /**
     * Checks the first and last BOM of each Material 3 minor version per BOM artifact, from the BOM
     * files on Google Maven.
     */
    @ParameterizedTest(name = "maps {0}:{1} to Material 3 {2}")
    @CsvSource(
        "compose-bom, 2023.05.00, 1.0",
        "compose-bom, 2023.05.01, 1.1",
        "compose-bom, 2024.01.00, 1.1",
        "compose-bom, 2024.02.00, 1.2",
        "compose-bom, 2024.08.00, 1.2",
        "compose-bom, 2024.09.00, 1.3",
        "compose-bom, 2025.09.00, 1.3",
        "compose-bom, 2025.09.01, 1.4",
        "compose-bom, 2026.09.00, 1.4",
        "compose-bom, 2026.11.01, 1.5",
        "compose-bom, 2027.01.00, 1.5",
        "compose-bom-alpha, 2024.09.02, 1.3",
        "compose-bom-alpha, 2024.09.03, 1.4",
        "compose-bom-alpha, 2025.07.00, 1.4",
        "compose-bom-alpha, 2025.07.01, 1.5",
        "compose-bom-alpha, 2026.11.00, 1.5",
        "compose-bom-alpha, 2026.11.01, 1.6",
        "compose-bom-beta, 2024.09.02, 1.3",
        "compose-bom-beta, 2025.07.00, 1.3",
        "compose-bom-beta, 2025.07.01, 1.4",
        "compose-bom-beta, 2026.09.01, 1.4",
        "compose-bom-beta, 2026.10.00, 1.5"
    )
    fun `maps a Compose BOM to its Material 3 version`(artifact: String, bom: String, expected: String) {
        assertEquals(expected, GradleMaterial3VersionReader.material3VersionOfBom(artifact, bom).toString())
    }

    /**
     * Checks that text that is not a BOM version, a BOM older than the artifact's first BOM, or an
     * unknown artifact gives no version.
     */
    @ParameterizedTest(name = "gives no version for {0}:{1}")
    @CsvSource(
        "compose-bom, 2022.09.00",
        "compose-bom, latest",
        "compose-bom, 2024.9.0",
        "compose-bom-alpha, 2024.09.01",
        "compose-bom-beta, 2024.09.01",
        "compose-bom-rc, 2025.09.01"
    )
    fun `gives no version for an unknown BOM`(artifact: String, bom: String) {
        assertNull(GradleMaterial3VersionReader.material3VersionOfBom(artifact, bom))
    }

    /**
     * Checks that the `--material3` flag wins over the Gradle files.
     */
    @Test
    fun `prefers the flag over the Gradle files`(@TempDir projectDir: Path) {
        val source = writeProject(projectDir, appBuild = "implementation(\"androidx.compose.material3:material3:1.4.0\")")

        val selection = Material3VersionResolver.resolve(source, Material3Version(1, 3))

        assertEquals(Material3Selection(Material3Version(1, 3), Material3VersionSource.FLAG, Material3Defaults.forVersion(Material3Version(1, 3))), selection)
    }

    /**
     * Checks that a project without a version uses the default values and says so.
     */
    @Test
    fun `uses the default values when no version is found`(@TempDir projectDir: Path) {
        val source = writeProject(projectDir)

        val selection = Material3VersionResolver.resolve(source, flagVersion = null)

        assertEquals(Material3Selection(null, Material3VersionSource.DEFAULT, Material3Defaults.forVersion(null)), selection)
    }

    /**
     * Checks that an unsupported version is reported as not matching the values used.
     */
    @Test
    fun `marks an unsupported version as not matching`(@TempDir projectDir: Path) {
        val source = writeProject(projectDir, appBuild = "implementation(\"androidx.compose.material3:material3:1.2.1\")")

        val selection = Material3VersionResolver.resolve(source, flagVersion = null)

        assertFalse(selection.matchesFound)
    }
}
