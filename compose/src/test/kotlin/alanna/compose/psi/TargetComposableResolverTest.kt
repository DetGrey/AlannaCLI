package alanna.compose.psi

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TargetComposableResolverTest {

    private lateinit var envManager: PsiEnvironmentManager
    private lateinit var parser: KotlinFileParser
    private val resolver = TargetComposableResolver()

    @BeforeAll
    fun setUp() {
        envManager = PsiEnvironmentManager()
        parser = KotlinFileParser(envManager)
    }

    @AfterAll
    fun tearDown() {
        envManager.close()
    }

    private fun createAndParse(tempDir: Path, fileName: String, content: String): ParsedKotlinFile {
        val file = tempDir.resolve(fileName)
        Files.writeString(file, content.trimIndent())
        return parser.parseFile(file)
    }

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

        val exception = assertThrows<TargetComposableNotFoundException> {
            resolver.resolve(parsed, overrideTargetName = "NonExistentComposable")
        }

        assertEquals("NonExistentComposable", exception.targetName)
        assertEquals(parsed.filePath, exception.filePath)
        assertEquals(listOf("DashboardScreen", "SpecificSection"), exception.availableCandidates)
        assertTrue(exception.message?.contains("NonExistentComposable") == true)
    }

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

        val exception = assertThrows<TargetComposableNotFoundException> {
            resolver.resolve(parsed, overrideTargetName = "LoginScreenPreview")
        }

        assertEquals("LoginScreenPreview", exception.targetName)
        assertEquals(listOf("LoginScreen"), exception.availableCandidates)
    }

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

        val exception = assertThrows<NoComposableFoundException> {
            resolver.resolve(parsed)
        }

        assertEquals(parsed.filePath, exception.filePath)
        assertTrue(exception.message?.contains("No @Composable functions found") == true)
    }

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

        val exception = assertThrows<NoComposableFoundException> {
            resolver.resolve(parsed)
        }

        assertEquals(parsed.filePath, exception.filePath)
    }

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

        val exception = assertThrows<AmbiguousComposableException> {
            resolver.resolve(parsed)
        }

        assertEquals(parsed.filePath, exception.filePath)
        assertEquals(listOf("HeaderComponent", "BodyComponent", "FooterComponent"), exception.candidates)
        assertTrue(exception.message?.contains("--composable") == true)
    }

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
