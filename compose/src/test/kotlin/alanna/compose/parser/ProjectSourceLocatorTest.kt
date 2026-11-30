package alanna.compose.parser

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [ProjectSourceLocator], verifying multi-module workspace root inference,
 * `settings.gradle(.kts)` `include(...)` parsing, and bounded 2-level module discovery fallback.
 */
class ProjectSourceLocatorTest {

    /**
     * Verifies that workspace root markers (`settings.gradle.kts`, `settings.gradle`, `.git`)
     * take precedence over a feature module's local `build.gradle.kts`.
     */
    @ParameterizedTest(name = "infers workspace root via {0} over module build script")
    @CsvSource("settings.gradle.kts", "settings.gradle", ".git")
    fun `infers workspace root over feature module build file`(
        workspaceMarker: String,
        @TempDir tempDir: Path
    ) {
        Files.createDirectories(tempDir.resolve("feature/detail/src/main/kotlin/com/example"))
        if (workspaceMarker == ".git") {
            Files.createDirectory(tempDir.resolve(".git"))
        } else {
            Files.writeString(tempDir.resolve(workspaceMarker), "rootProject.name = \"App\"")
        }
        Files.writeString(tempDir.resolve("feature/detail/build.gradle.kts"), "// module build")
        val screenFile = tempDir.resolve("feature/detail/src/main/kotlin/com/example/DetailScreen.kt")
        Files.writeString(screenFile, "package com.example")

        assertEquals(tempDir, ProjectSourceLocator.inferProjectRoot(screenFile))
    }

    /**
     * Verifies that single-module projects without a workspace marker fall back to `build.gradle.kts`.
     */
    @Test
    fun `falls back to build gradle file when no workspace marker exists`(@TempDir tempDir: Path) {
        val moduleRoot = tempDir.resolve("single-app")
        val sourceFile = moduleRoot.resolve("src/main/kotlin/Main.kt")
        Files.createDirectories(sourceFile.parent)
        Files.writeString(moduleRoot.resolve("build.gradle.kts"), "// app")
        Files.writeString(sourceFile, "package com.example")

        assertEquals(moduleRoot, ProjectSourceLocator.inferProjectRoot(sourceFile))
    }

    /**
     * Verifies that modules declared via `include(...)` in `settings.gradle.kts` (including nested
     * `:core:ui` modules and `projectDir` overrides) are included in `candidateSourceRoots`.
     */
    @Test
    fun `resolves source roots from settings gradle include declarations`(@TempDir tempDir: Path) {
        val coreUiKotlin = tempDir.resolve("core/ui/src/main/kotlin")
        val customSharedJava = tempDir.resolve("shared/design/src/main/java")
        Files.createDirectories(coreUiKotlin)
        Files.createDirectories(customSharedJava)
        Files.writeString(
            tempDir.resolve("settings.gradle.kts"),
            """
            include(":feature:detail", ":core:ui")
            include(":design")
            project(":design").projectDir = file("shared/design")
            """.trimIndent()
        )

        val roots = ProjectSourceLocator.candidateSourceRoots(tempDir)
        assertTrue(roots.contains(coreUiKotlin))
        assertTrue(roots.contains(customSharedJava))
    }

    /**
     * Verifies bounded 2-level module discovery fallback when `settings.gradle(.kts)` has no
     * static `include(...)` declarations, while skipping `build` and hidden toolchain folders.
     */
    @Test
    fun `discovers sibling modules up to depth 2 when settings gradle lacks static includes`(
        @TempDir tempDir: Path
    ) {
        val coreUiKotlin = tempDir.resolve("core/ui/src/main/kotlin")
        val buildKotlin = tempDir.resolve("build/generated/src/main/kotlin")
        Files.createDirectories(coreUiKotlin)
        Files.createDirectories(buildKotlin)
        Files.writeString(tempDir.resolve("settings.gradle.kts"), "// dynamic modules")

        val roots = ProjectSourceLocator.candidateSourceRoots(tempDir)
        assertTrue(roots.contains(coreUiKotlin))
        assertTrue(roots.none { it == buildKotlin })
    }

    /**
     * Verifies that `candidateStringResourceFiles` discovers default-locale `values/strings.xml`
     * files across calling module, `app`, and workspace modules while ignoring localized `values-*` folders.
     */
    @Test
    fun `discovers default strings xml across calling module app and included modules`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("settings.gradle.kts"),
            """include(":app", ":feature:booking", ":core:ui")"""
        )
        val screenFile = tempDir.resolve("feature/booking/src/main/kotlin/com/example/BookingScreen.kt")
        val featureStrings = tempDir.resolve("feature/booking/src/main/res/values/strings.xml")
        val localizedStrings = tempDir.resolve("feature/booking/src/main/res/values-da/strings.xml")
        val appStrings = tempDir.resolve("app/src/main/res/values/strings.xml")
        val coreStrings = tempDir.resolve("core/ui/src/main/res/values/strings.xml")

        Files.createDirectories(screenFile.parent)
        Files.createDirectories(featureStrings.parent)
        Files.createDirectories(localizedStrings.parent)
        Files.createDirectories(appStrings.parent)
        Files.createDirectories(coreStrings.parent)
        Files.writeString(screenFile, "package com.example")
        Files.writeString(featureStrings, "<resources/>")
        Files.writeString(localizedStrings, "<resources/>")
        Files.writeString(appStrings, "<resources/>")
        Files.writeString(coreStrings, "<resources/>")

        val discovered = ProjectSourceLocator.candidateStringResourceFiles(screenFile, tempDir)

        assertEquals(
            listOf(
                featureStrings.toAbsolutePath().normalize(),
                appStrings.toAbsolutePath().normalize(),
                coreStrings.toAbsolutePath().normalize()
            ),
            discovered
        )
        assertTrue(localizedStrings.toAbsolutePath().normalize() !in discovered)
    }
}
