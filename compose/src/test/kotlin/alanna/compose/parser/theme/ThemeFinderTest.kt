package alanna.compose.parser.theme

import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [ThemeFinder], verifying hybrid discovery of theme definition files (FR-15, Rule 3).
 */
@ExtendWith(PsiTestExtension::class)
class ThemeFinderTest {

    /**
     * Verifies that theme definition files are discovered via wildcard, explicit class, and property import styles.
     */
    @ParameterizedTest(name = "finds theme via import: {0}")
    @ValueSource(strings = [
        "import com.example.ui.theme.*",
        "import com.example.ui.theme.LifeTogetherTheme",
        "import com.example.ui.theme.Purple40"
    ])
    fun `finds theme files via various import styles`(
        importStatement: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Theme.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            val LightColors = lightColorScheme()
            """.trimIndent()
        )

        val screenDir = tempDir.resolve("ui").resolve("screens")
        Files.createDirectories(screenDir)
        val screenFile = screenDir.resolve("HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.screens
            $importStatement
            import androidx.compose.runtime.Composable
            @Composable
            fun HomeScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val fileNames = discovered.map { it.name }
        assertTrue(fileNames.contains("Theme.kt"))
        assertTrue(fileNames.contains("HomeScreen.kt"))
    }

    /**
     * Verifies that a wildcard import of a theme package in a standard source root finds the theme files.
     * The `*` must never become a directory name, which Windows paths reject.
     */
    @Test
    fun `finds theme files via wildcard import in a standard source root`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val sourceRoot = tempDir.resolve("src").resolve("main").resolve("kotlin")
        val themeDir = sourceRoot.resolve("com/example/ui/theme")
        Files.createDirectories(themeDir)
        Files.writeString(themeDir.resolve("Theme.kt"), "package com.example.ui.theme\nval Purple40 = 0")
        val screenDir = sourceRoot.resolve("com/example/ui/screens")
        Files.createDirectories(screenDir)
        val screenFile = screenDir.resolve("HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.screens
            import com.example.ui.theme.*
            import androidx.compose.runtime.Composable
            @Composable
            fun HomeScreen() {}
            """.trimIndent()
        )

        val discovered = ThemeFinder(psi.parser).findThemeFiles(psi.parser.parseFile(screenFile), tempDir)

        assertTrue(discovered.any { it.name == "Theme.kt" })
    }

    /**
     * Verifies that theme files in standard theme directories are discovered across various directory nesting depths without explicit imports.
     */
    @ParameterizedTest(name = "finds theme from screen at depth: {0}")
    @ValueSource(strings = [
        "MainScreen.kt",
        "screens/DetailScreen.kt",
        "feature/groceryList/components/GroceryItem.kt"
    ])
    fun `finds theme files across various directory depths without explicit imports`(
        relativeScreenPath: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve("Theme.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            val AppColors = lightColorScheme()
            """.trimIndent()
        )

        val screenFile = tempDir.resolve("ui").resolve(relativeScreenPath)
        Files.createDirectories(screenFile.parent)
        Files.writeString(
            screenFile,
            """
            package test
            import androidx.compose.runtime.Composable
            @Composable
            fun Screen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val fileNames = discovered.map { it.name }
        assertTrue(fileNames.contains("Theme.kt"))
        assertTrue(fileNames.contains(screenFile.fileName.toString()))
    }

    /**
     * Verifies that non-standard named files defining color schemes are detected via content heuristic scanning.
     */
    @Test
    fun `finds theme file via content heuristic scan when file has nonstandard name`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val customDir = tempDir.resolve("design")
        Files.createDirectories(customDir)
        Files.writeString(
            customDir.resolve("DesignTokens.kt"),
            """
            package app.design
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.ui.graphics.Color
            val BrandScheme = lightColorScheme(primary = Color.Blue)
            """.trimIndent()
        )

        val screenFile = tempDir.resolve("SettingsScreen.kt")
        Files.writeString(
            screenFile,
            """
            package app
            import androidx.compose.runtime.Composable
            @Composable
            fun SettingsScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val fileNames = discovered.map { it.name }
        assertTrue(fileNames.contains("DesignTokens.kt"))
    }

    /**
     * Verifies that generated files inside build or .gradle directories are ignored during theme discovery.
     */
    @Test
    fun `ignores theme files located inside build or dot-gradle directories`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val buildDir = tempDir.resolve("build").resolve("generated")
        Files.createDirectories(buildDir)
        Files.writeString(
            buildDir.resolve("Theme.kt"),
            """
            package build.generated
            import androidx.compose.material3.lightColorScheme
            val GeneratedTheme = lightColorScheme()
            """.trimIndent()
        )

        val screenFile = tempDir.resolve("AppScreen.kt")
        Files.writeString(
            screenFile,
            """
            package app
            import androidx.compose.runtime.Composable
            @Composable
            fun AppScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val fileNames = discovered.map { it.name }
        assertFalse(fileNames.contains("Theme.kt"))
    }

    /**
     * Verifies that a broken theme file outside the discovered theme folder is not read.
     */
    @Test
    fun `ignores a broken theme file outside the discovered theme folder`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val validThemeDir = tempDir.resolve("ui").resolve("theme")
        Files.createDirectories(validThemeDir)
        Files.writeString(
            validThemeDir.resolve("Theme.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            val ValidTheme = lightColorScheme()
            """.trimIndent()
        )

        // A broken theme file in a folder that the screen does not use
        val brokenDir = tempDir.resolve("broken")
        Files.createDirectories(brokenDir)
        Files.writeString(
            brokenDir.resolve("CorruptedTheme.kt"),
            """
            package broken
            val Invalid {{{{ = syntax error
            """.trimIndent()
        )

        val screenFile = validThemeDir.resolve("TestScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.theme
            import androidx.compose.runtime.Composable
            @Composable
            fun TestScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val fileNames = discovered.map { it.name }
        assertTrue(fileNames.contains("Theme.kt"))
        assertFalse(fileNames.contains("CorruptedTheme.kt"))
    }

    /**
     * Verifies that a broken file in the theme folder stops the lookup when it can hold theme values.
     */
    @Test
    fun `reports syntax errors in a file with theme values`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val screen = writeScreenWithThemeFile(tempDir, "Shape.kt", "val AppShapes = Shapes(medium = (")

        val error = assertFailsWith<KotlinSyntaxException> {
            ThemeFinder(psi.parser).findThemeFiles(psi.parser.parseFile(screen), tempDir)
        }

        assertEquals("Shape.kt", Path.of(error.errors.first().location.file).fileName.toString())
    }

    /**
     * Verifies that a broken file in the theme folder is skipped when it holds no theme values.
     */
    @Test
    fun `skips a broken file without theme values`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val screen = writeScreenWithThemeFile(tempDir, "ThemeLogger.kt", "fun log( {")

        val discovered = ThemeFinder(psi.parser).findThemeFiles(psi.parser.parseFile(screen), tempDir)

        assertEquals(listOf("Screen.kt"), discovered.map { it.name })
    }

    /**
     * Writes a screen next to a `theme` folder that holds one file.
     *
     * @return Path of the screen.
     */
    private fun writeScreenWithThemeFile(root: Path, fileName: String, content: String): Path {
        val themeDir = Files.createDirectories(root.resolve("ui/theme"))
        Files.writeString(themeDir.resolve(fileName), "package com.example.ui.theme\n$content")
        return Files.writeString(root.resolve("ui/Screen.kt"), "package com.example.ui\n@Composable\nfun Screen() {}")
    }

    /**
     * Verifies that co-located theme definitions within the target screen file are included exactly once without duplication.
     */
    @Test
    fun `includes target file exactly once without duplication when theme is co-located`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val coLocatedFile = tempDir.resolve("ThemeScreen.kt")
        Files.writeString(
            coLocatedFile,
            """
            package app
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.runtime.Composable

            val LocalColors = lightColorScheme()

            @Composable
            fun ThemeScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(coLocatedFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val matchingCount = discovered.count { it.name == "ThemeScreen.kt" }
        assertEquals(1, matchingCount)
    }

    /**
     * Verifies that imports with words merely containing 'theme' or 'color' as substrings are not mistakenly matched as themes.
     */
    @Test
    fun `ignores imports containing color or theme as substring of another word`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val pickerDir = tempDir.resolve("colorpicker")
        Files.createDirectories(pickerDir)
        Files.writeString(
            pickerDir.resolve("Picker.kt"),
            """
            package com.example.colorpicker
            class Picker
            """.trimIndent()
        )

        val screenFile = tempDir.resolve("HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example
            import com.example.colorpicker.Picker
            import androidx.compose.runtime.Composable

            @Composable
            fun HomeScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val finder = ThemeFinder(psi.parser)
        val discovered = finder.findThemeFiles(parsedTarget, tempDir)

        val fileNames = discovered.map { it.name }
        assertFalse(fileNames.contains("Picker.kt"))
        assertTrue(fileNames.contains("HomeScreen.kt"))
    }

    /**
     * Verifies that a feature module screen discovers a theme defined in a sibling `:core:ui` module
     * via `settings.gradle.kts` without passing an explicit `projectRoot`.
     */
    @Test
    fun `finds theme files in sibling core module across feature module boundary`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(
            tempDir.resolve("settings.gradle.kts"),
            """include(":feature:detail", ":core:ui")"""
        )
        Files.createDirectories(tempDir.resolve("feature/detail/src/main/kotlin/com/example/detail"))
        Files.writeString(tempDir.resolve("feature/detail/build.gradle.kts"), "// feature build")

        val coreThemeDir = tempDir.resolve("core/ui/src/main/kotlin/com/example/core/ui/theme")
        Files.createDirectories(coreThemeDir)
        Files.writeString(tempDir.resolve("core/ui/build.gradle.kts"), "// core build")
        Files.writeString(
            coreThemeDir.resolve("Theme.kt"),
            """
            package com.example.core.ui.theme
            import androidx.compose.material3.lightColorScheme
            val LightColors = lightColorScheme()
            """.trimIndent()
        )

        val screenFile = tempDir.resolve("feature/detail/src/main/kotlin/com/example/detail/DetailScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.detail
            import androidx.compose.runtime.Composable
            import com.example.core.ui.theme.BikeShoppingTheme

            @Composable
            fun DetailScreen() {}
            """.trimIndent()
        )

        val parsedTarget = psi.parser.parseFile(screenFile)
        val discovered = ThemeFinder(psi.parser).findThemeFiles(parsedTarget, projectRoot = null)

        val fileNames = discovered.map { it.name }
        assertTrue(fileNames.contains("Theme.kt"))
        assertTrue(fileNames.contains("DetailScreen.kt"))
    }

    /**
     * Verifies that `Spacing.kt`, `Dimens.kt`, and `DesignTokens.kt` files are discovered via
     * filename convention and `tokens`/`spacing`/`dimens` import segments.
     */
    @ParameterizedTest(name = "discovers token file {0}")
    @ValueSource(strings = ["Spacing.kt", "AppDimens.kt", "DesignTokens.kt"])
    fun `discovers Spacing Dimen and Token theme files by convention`(
        tokenFileName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val themeDir = tempDir.resolve("ui").resolve("tokens")
        Files.createDirectories(themeDir)
        Files.writeString(
            themeDir.resolve(tokenFileName),
            """
            package com.example.ui.tokens
            import androidx.compose.ui.unit.dp
            data class AppSpacing(val medium: Dp = 16.dp)
            """.trimIndent()
        )
        val screenFile = tempDir.resolve("ui").resolve("HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import com.example.ui.tokens.AppSpacing
            import androidx.compose.runtime.Composable
            @Composable
            fun HomeScreen() {}
            """.trimIndent()
        )

        val discovered = ThemeFinder(psi.parser).findThemeFiles(psi.parser.parseFile(screenFile), tempDir)
        assertTrue(discovered.any { it.name == tokenFileName })
    }

    /**
     * Verifies that explicitly imported token objects outside a theme folder are still discovered
     * even when a theme folder is already found, while unimported broken files in that package are ignored.
     */
    @Test
    fun `discovers explicitly imported token file outside theme folder when theme folder exists`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val srcRoot = tempDir.resolve("src/main/kotlin/com/example")
        val themeDir = Files.createDirectories(srcRoot.resolve("ui/theme"))
        val designDir = Files.createDirectories(srcRoot.resolve("design"))
        Files.writeString(
            themeDir.resolve("Spacing.kt"),
            """
            package com.example.ui.theme
            import androidx.compose.ui.unit.dp
            object Spacing { val large = 24.dp }
            """.trimIndent()
        )
        Files.writeString(
            designDir.resolve("Dimens.kt"),
            """
            package com.example.design
            import androidx.compose.ui.unit.dp
            object Dimens { val big = 40.dp }
            """.trimIndent()
        )
        Files.writeString(
            designDir.resolve("BrokenUnused.kt"),
            "package com.example.design\nval Broken {{{ = 10.dp"
        )
        val screenFile = Files.writeString(
            srcRoot.resolve("Screen.kt"),
            """
            package com.example
            import com.example.ui.theme.Spacing
            import com.example.design.Dimens
            import androidx.compose.runtime.Composable
            @Composable
            fun Screen() {}
            """.trimIndent()
        )

        val discovered = ThemeFinder(psi.parser).findThemeFiles(psi.parser.parseFile(screenFile), tempDir)
        val names = discovered.map { it.name }

        assertTrue("Spacing.kt" in names)
        assertTrue("Dimens.kt" in names)
        assertFalse("BrokenUnused.kt" in names)
    }
}
