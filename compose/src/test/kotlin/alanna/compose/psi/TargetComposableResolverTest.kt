package alanna.compose.psi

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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies resolution heuristics for target `@Composable` functions,
 * including filename matching, explicit CLI overrides, and preview filtering.
 */
@ExtendWith(PsiTestExtension::class)
class TargetComposableResolverTest(private val parser: KotlinFileParser) {

    private val resolver = TargetComposableResolver()

    private fun createAndParse(tempDir: Path, fileName: String, content: String): ParsedKotlinFile {
        val file = tempDir.resolve(fileName)
        Files.writeString(file, content.trimIndent())
        return parser.parseFile(file)
    }

    /**
     * Verifies that a Composable function whose name matches the file base name is selected by convention.
     */
    @Test
    fun `resolves target composable matching filename convention`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "LoginScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun LoginScreen() {
                Header()
            }

            @Composable
            fun Header() {}
            """
        )

        val resolution = resolver.resolve(parsed)

        assertEquals("LoginScreen", resolution.target.name)
    }

    /**
     * Verifies fallback to the single candidate Composable when no function name matches the file name.
     */
    @Test
    fun `resolves single candidate fallback when filename does not match`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "UserProfile.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun CustomProfileView() {}
            """
        )

        val resolution = resolver.resolve(parsed)

        assertEquals("CustomProfileView", resolution.target.name)
    }

    /**
     * Verifies that an explicit override target name takes precedence over the filename convention.
     */
    @Test
    fun `resolves target composable using manual override flag`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "DashboardScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun DashboardScreen() {}

            @Composable
            fun SpecificSection() {}
            """
        )

        val resolution = resolver.resolve(parsed, overrideTargetName = "SpecificSection")

        assertEquals("SpecificSection", resolution.target.name)
    }

    /**
     * Verifies that requesting a non-existent override Composable throws [TargetComposableNotFoundException].
     */
    @Test
    fun `throws TargetComposableNotFoundException when explicit override target is missing`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "DashboardScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun DashboardScreen() {}

            @Composable
            fun SpecificSection() {}
            """
        )

        val exception = assertFailsWith<TargetComposableNotFoundException> {
            resolver.resolve(parsed, overrideTargetName = "NonExistentComposable")
        }

        assertEquals("NonExistentComposable", exception.targetName)
        assertEquals(parsed.filePath, exception.filePath)
        assertEquals(listOf("DashboardScreen", "SpecificSection"), exception.availableCandidates)
        assertEquals(exception.message?.contains("NonExistentComposable"), true)
    }

    /**
     * Verifies that specifying an override target that is annotated as a preview throws [TargetComposableNotFoundException].
     */
    @Test
    fun `throws TargetComposableNotFoundException when override target is a preview function`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "LoginScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun LoginScreen() {}

            @Preview
            @Composable
            fun LoginScreenPreview() {}
            """
        )

        val exception = assertFailsWith<TargetComposableNotFoundException> {
            resolver.resolve(parsed, overrideTargetName = "LoginScreenPreview")
        }

        assertEquals("LoginScreenPreview", exception.targetName)
        assertEquals(listOf("LoginScreen"), exception.availableCandidates)
    }

    /**
     * Verifies that functions annotated with various Preview annotation aliases are excluded from candidates.
     */
    @ParameterizedTest(name = "Excludes preview function with annotation @{0}")
    @ValueSource(
        strings = [
            "Preview",
            "ThemePreviews",
            "DevicePreview",
            "DarkLightPreviews",
            "ScreenPreviews",
            "androidx.compose.ui.tooling.preview.Preview"
        ]
    )
    fun `excludes preview functions with various Preview annotation patterns`(
        previewAnnotation: String,
        @TempDir tempDir: Path
    ) {
        val parsed = createAndParse(
            tempDir,
            "LoginScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun LoginScreen() {}

            @$previewAnnotation
            @Composable
            fun LoginScreenPreview() {}
            """
        )

        val resolution = resolver.resolve(parsed)

        assertEquals("LoginScreen", resolution.target.name)
        assertEquals(1, resolution.allCandidates.size)
        assertTrue(resolution.intraFileComposables.containsKey("LoginScreen"))
        assertFalse(resolution.intraFileComposables.containsKey("LoginScreenPreview"))
    }

    /**
     * Verifies that fully-qualified `@androidx.compose.runtime.Composable` annotations are correctly recognized.
     */
    @Test
    fun `recognizes fully-qualified androidx compose runtime Composable annotation`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "HomeScreen.kt",
            """
            package com.example.ui

            @androidx.compose.runtime.Composable
            fun HomeScreen() {}
            """
        )

        val resolution = resolver.resolve(parsed)

        assertEquals("HomeScreen", resolution.target.name)
        assertEquals(1, resolution.allCandidates.size)
    }

    /**
     * Verifies that non-Composable helper functions and top-level properties are excluded from resolution candidates.
     */
    @Test
    fun `ignores non-composable helper functions in same file`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "SettingsScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun SettingsScreen() {
                val padding = calculatePadding()
            }

            fun calculatePadding(): Int = 16
            val defaultThemeColor = 0xFFFFFF
            """
        )

        val resolution = resolver.resolve(parsed)

        assertEquals("SettingsScreen", resolution.target.name)
        assertEquals(listOf("SettingsScreen"), resolution.allCandidates.map { it.name })
        assertEquals(setOf("SettingsScreen"), resolution.intraFileComposables.keys)
        assertFalse(resolution.intraFileComposables.containsKey("calculatePadding"))
    }

    /**
     * Verifies that files with zero Composable functions throw [NoComposableFoundException].
     */
    @Test
    fun `throws NoComposableFoundException when file has no composables at all`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "Utils.kt",
            """
            package com.example.ui

            fun calculatePadding(): Int = 16
            val defaultColor = 0xFF00FF
            """
        )

        val exception = assertFailsWith<NoComposableFoundException> {
            resolver.resolve(parsed)
        }

        assertEquals(parsed.filePath, exception.filePath)
        assertEquals(exception.message?.contains("No @Composable functions found"), true)
    }

    /**
     * Verifies that files where all Composable functions are preview functions throw [NoComposableFoundException].
     */
    @Test
    fun `throws NoComposableFoundException when all composables in file are previews`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "PreviewsOnly.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Preview
            @Composable
            fun PreviewA() {}

            @ThemePreviews
            @Composable
            fun PreviewB() {}
            """
        )

        val exception = assertFailsWith<NoComposableFoundException> {
            resolver.resolve(parsed)
        }

        assertEquals(parsed.filePath, exception.filePath)
    }

    /**
     * Verifies that multiple candidate Composables without a filename match throw [AmbiguousComposableException].
     */
    @Test
    fun `throws AmbiguousComposableException when multiple composables exist without filename match`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "ScreenContainer.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun HeaderComponent() {}

            @Composable
            fun BodyComponent() {}

            @Composable
            fun FooterComponent() {}
            """
        )

        val exception = assertFailsWith<AmbiguousComposableException> {
            resolver.resolve(parsed)
        }

        assertEquals(parsed.filePath, exception.filePath)
        assertEquals(listOf("HeaderComponent", "BodyComponent", "FooterComponent"), exception.candidates)
        assertEquals(exception.message?.contains("--composable"), true)
    }

    /**
     * Verifies that all non-preview Composables (including private and internal) are indexed in the intra-file map.
     */
    @Test
    fun `populates intra-file lookup map with all non-preview composables including private functions`(@TempDir tempDir: Path) {
        val parsed = createAndParse(
            tempDir,
            "ComplexScreen.kt",
            """
            package com.example.ui

            import androidx.compose.runtime.Composable

            @Composable
            fun ComplexScreen() {
                PrivateHeader()
                InternalBody()
            }

            @Composable
            private fun PrivateHeader() {}

            @Composable
            internal fun InternalBody() {}

            @Preview
            @Composable
            private fun ComplexScreenPreview() {}
            """
        )

        val resolution = resolver.resolve(parsed)

        assertEquals("ComplexScreen", resolution.target.name)
        assertEquals(3, resolution.allCandidates.size)

        val intraMap = resolution.intraFileComposables
        assertEquals(3, intraMap.size)
        assertNotNull(intraMap["ComplexScreen"])
        assertNotNull(intraMap["PrivateHeader"])
        assertNotNull(intraMap["InternalBody"])
        assertFalse(intraMap.containsKey("ComplexScreenPreview"))
    }
}
