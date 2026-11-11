package alanna.compose.psi

import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KotlinFileParserTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `parses valid Jetpack Compose file into KtFile AST with preserved path`() {
        val sourceFile = tempDir.resolve("LoginScreen.kt")
        val sourceCode = """
            package com.example.app.ui

            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun LoginScreen(title: String) {
                Column(modifier = Modifier.padding(all = 16.dp)) {
                    Text(text = title)
                }
            }
        """.trimIndent()
        Files.writeString(sourceFile, sourceCode, StandardCharsets.UTF_8)

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)
            val parsed = parser.parseFile(sourceFile)

            assertEquals(sourceFile, parsed.filePath)
            assertEquals("LoginScreen.kt", parsed.ktFile.name)
            assertEquals("com.example.app.ui", parsed.ktFile.packageFqName.asString())
            assertFalse(PsiTreeUtil.hasErrorElements(parsed.ktFile))

            val functions = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>()
            assertEquals(listOf("LoginScreen"), functions.map { it.name })
        }
    }

    @Test
    fun `parses empty Kotlin file with zero declarations`() {
        val emptyFile = tempDir.resolve("Empty.kt")
        Files.writeString(emptyFile, "", StandardCharsets.UTF_8)

        PsiEnvironmentManager().use { manager ->
            val parsed = KotlinFileParser(manager).parseFile(emptyFile)
            assertTrue(parsed.ktFile.declarations.isEmpty())
            assertFalse(PsiTreeUtil.hasErrorElements(parsed.ktFile))
        }
    }

    @ParameterizedTest(name = "parses UTF-8 file using {0} line separators")
    @MethodSource("lineSeparatorCases")
    fun `parses UTF-8 content consistently across line separator formats`(
        @Suppress("UNUSED_PARAMETER") label: String,
        separator: String
    ) {
        val utf8File = tempDir.resolve("Greeting.kt")
        val content = listOf(
            "package ui",
            "",
            "// Dansk kommentar: æøå ÆØÅ",
            "fun greet() = \"Påsketur i Århus\""
        ).joinToString(separator = separator, postfix = separator)
        Files.writeString(utf8File, content, StandardCharsets.UTF_8)

        PsiEnvironmentManager().use { manager ->
            val parsed = KotlinFileParser(manager).parseFile(utf8File)
            val functions = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>()
            assertEquals(listOf("greet"), functions.map { it.name })
            assertFalse(PsiTreeUtil.hasErrorElements(parsed.ktFile))
        }
    }

    @ParameterizedTest(name = "fails fast on {0}")
    @MethodSource("syntaxErrorCases")
    fun `fails fast with KotlinSyntaxException and 1-based file-line-column formatting`(
        @Suppress("UNUSED_PARAMETER") caseName: String,
        sourceCode: String,
        expectedLine: Int,
        expectedColumnRange: IntRange
    ) {
        val brokenFile = tempDir.resolve("BrokenScreen.kt")
        Files.writeString(brokenFile, sourceCode, StandardCharsets.UTF_8)

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)
            val exception = assertThrows<KotlinSyntaxException> {
                parser.parseFile(brokenFile)
            }

            assertTrue(exception.errors.isNotEmpty())
            val firstError = exception.errors.first()
            assertEquals(brokenFile.toString(), firstError.location.file)
            assertEquals(expectedLine, firstError.location.line)
            assertTrue(
                firstError.location.column in expectedColumnRange,
                "Expected error column in $expectedColumnRange, got ${firstError.location.column}"
            )

            val expectedPrefix = "${brokenFile}:${firstError.location.line}:${firstError.location.column}: [SyntaxError] "
            assertTrue(
                firstError.formatCompilerError().startsWith(expectedPrefix),
                "Expected formatted error to start with '$expectedPrefix', got '${firstError.formatCompilerError()}'"
            )
            assertTrue(exception.message.orEmpty().contains(expectedPrefix))
        }
    }

    @Test
    fun `collects multiple PsiErrorElements ordered by offset in a single file`() {
        val multiErrorFile = tempDir.resolve("MultiError.kt")
        val sourceCode = """
            package ui

            fun firstBroken( = 1

            fun secondBroken( = 2
        """.trimIndent()
        Files.writeString(multiErrorFile, sourceCode, StandardCharsets.UTF_8)

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)
            val exception = assertThrows<KotlinSyntaxException> {
                parser.parseFile(multiErrorFile)
            }

            assertTrue(
                exception.errors.size >= 2,
                "Expected at least 2 syntax errors, got ${exception.errors.size}: ${exception.message}"
            )
            val lines = exception.errors.map { it.location.line }
            assertEquals(lines.sorted(), lines, "Errors must be sorted by source position.")
            assertEquals(3, lines.first())
            assertEquals(5, lines.last())
            assertEquals(exception.errors.size, exception.formatCompilerErrors().lines().size)
        }
    }

    @Test
    fun `reuses environment after syntax failure and reads fresh file updates from disk`() {
        val screenFile = tempDir.resolve("EditableScreen.kt")

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)

            Files.writeString(screenFile, "fun Broken( {", StandardCharsets.UTF_8)
            assertThrows<KotlinSyntaxException> {
                parser.parseFile(screenFile)
            }

            Files.writeString(screenFile, "fun FixedScreen() {}", StandardCharsets.UTF_8)
            val parsed = parser.parseFile(screenFile)

            val functions = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>()
            assertEquals(listOf("FixedScreen"), functions.map { it.name })
        }
    }

    @Test
    fun `throws NoSuchFileException when source file does not exist`() {
        val missingFile = tempDir.resolve("DoesNotExist.kt")

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)
            assertThrows<NoSuchFileException> {
                parser.parseFile(missingFile)
            }
        }
    }

    @Test
    fun `throws IllegalArgumentException when target path is a directory`() {
        val directoryPath = Files.createDirectory(tempDir.resolve("subdir"))

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)
            assertThrows<IllegalArgumentException> {
                parser.parseFile(directoryPath)
            }
        }
    }

    @ParameterizedTest(name = "rejects non-kt file: {0}")
    @ValueSource(strings = ["Notes.txt", "MainActivity.java", "build.gradle.kts", "Makefile"])
    fun `throws IllegalArgumentException for non-kt file extensions`(fileName: String) {
        val nonKtFile = tempDir.resolve(fileName)
        Files.writeString(nonKtFile, "content", StandardCharsets.UTF_8)

        PsiEnvironmentManager().use { manager ->
            val parser = KotlinFileParser(manager)
            assertThrows<IllegalArgumentException> {
                parser.parseFile(nonKtFile)
            }
        }
    }

    @Test
    fun `throws IllegalStateException when parsing with closed PsiEnvironmentManager`() {
        val validFile = tempDir.resolve("Valid.kt")
        Files.writeString(validFile, "fun ok() {}", StandardCharsets.UTF_8)

        val manager = PsiEnvironmentManager()
        val parser = KotlinFileParser(manager)
        manager.close()

        assertThrows<IllegalStateException> {
            parser.parseFile(validFile)
        }
    }

    companion object {
        @JvmStatic
        fun lineSeparatorCases(): List<Arguments> = listOf(
            Arguments.of("LF (macOS/Linux)", "\n"),
            Arguments.of("CRLF (Windows)", "\r\n"),
            Arguments.of("CR (classic)", "\r")
        )

        @JvmStatic
        fun syntaxErrorCases(): List<Arguments> = listOf(
            Arguments.of(
                "unclosed parenthesis with LF",
                listOf(
                    "package ui",
                    "",
                    "fun BrokenScreen() {",
                    "    val x = (",
                    "}"
                ).joinToString("\n"),
                4,
                13..14
            ),
            Arguments.of(
                "unclosed parenthesis with Windows CRLF",
                listOf(
                    "package ui",
                    "",
                    "fun BrokenScreen() {",
                    "    val x = (",
                    "}"
                ).joinToString("\r\n"),
                4,
                13..14
            ),
            Arguments.of(
                "missing closing brace at EOF",
                "fun unclosed() {\n    val a = 1",
                2,
                1..14
            )
        )
    }
}
