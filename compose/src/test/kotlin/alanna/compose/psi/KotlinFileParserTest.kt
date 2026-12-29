package alanna.compose.psi

import alanna.compose.testutils.PsiTestExtension
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies parsing of Kotlin source files into AST ([org.jetbrains.kotlin.psi.KtFile]) structures,
 * syntax error collection, line endings, and file validation.
 */
@ExtendWith(PsiTestExtension::class)
class KotlinFileParserTest(private val parser: KotlinFileParser) {

    @TempDir
    lateinit var tempDir: Path

    /**
     * Verifies that a valid Jetpack Compose Kotlin file is parsed into a syntax-tree KtFile
     * without syntax errors, preserving declaration names and package structure.
     */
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

        val parsed = parser.parseFile(sourceFile)

        assertEquals(sourceFile, parsed.filePath)
        assertEquals("LoginScreen.kt", parsed.ktFile.name)
        assertEquals("com.example.app.ui", parsed.ktFile.packageFqName.asString())
        assertFalse(PsiTreeUtil.hasErrorElements(parsed.ktFile))

        val functions = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>()
        assertEquals(listOf("LoginScreen"), functions.map { it.name })
    }

    /**
     * Verifies that an empty Kotlin source file produces a valid KtFile AST with zero declarations.
     */
    @Test
    fun `parses empty Kotlin file with zero declarations`() {
        val emptyFile = tempDir.resolve("Empty.kt")
        Files.writeString(emptyFile, "", StandardCharsets.UTF_8)

        val parsed = parser.parseFile(emptyFile)
        assertTrue(parsed.ktFile.declarations.isEmpty())
        assertFalse(PsiTreeUtil.hasErrorElements(parsed.ktFile))
    }

    /**
     * Verifies consistent parsing across different OS line separators (LF and CRLF) with UTF-8 encoding.
     */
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

        val parsed = parser.parseFile(utf8File)
        val functions = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>()
        assertEquals(listOf("greet"), functions.map { it.name })
        assertFalse(PsiTreeUtil.hasErrorElements(parsed.ktFile))
    }

    /**
     * Verifies that syntax errors fail fast by throwing [KotlinSyntaxException] with 1-based line and column locations.
     */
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

        val exception = assertFailsWith<KotlinSyntaxException> {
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

    /**
     * Verifies that the error for a file that is not UTF-8 names the file.
     */
    @Test
    fun `names the file that is not valid UTF-8`(@TempDir tempDir: Path) {
        val file = Files.write(tempDir.resolve("Latin.kt"), "val name = \"\u00E6\"".toByteArray(Charsets.ISO_8859_1))

        val error = assertFailsWith<IOException> { parser.parseFile(file) }

        assertEquals("'$file' is not valid UTF-8 text.", error.message)
    }

    /**
     * Verifies that multiple syntax errors within a single file are collected and sorted by source offset.
     */
    @Test
    fun `collects multiple PsiErrorElements ordered by offset in a single file`() {
        val multiErrorFile = tempDir.resolve("MultiError.kt")
        val sourceCode = """
            package ui

            fun firstBroken( = 1

            fun secondBroken( = 2
        """.trimIndent()
        Files.writeString(multiErrorFile, sourceCode, StandardCharsets.UTF_8)

        val exception = assertFailsWith<KotlinSyntaxException> {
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

    /**
     * Verifies that the parser environment remains reusable after encountering a syntax error,
     * correctly parsing subsequent fixed code.
     */
    @Test
    fun `reuses environment after syntax failure and reads fresh file updates from disk`() {
        val screenFile = tempDir.resolve("EditableScreen.kt")

        Files.writeString(screenFile, "fun Broken( {", StandardCharsets.UTF_8)
        assertFailsWith<KotlinSyntaxException> {
            parser.parseFile(screenFile)
        }

        Files.writeString(screenFile, "fun FixedScreen() {}", StandardCharsets.UTF_8)
        val parsed = parser.parseFile(screenFile)

        val functions = parsed.ktFile.declarations.filterIsInstance<KtNamedFunction>()
        assertEquals(listOf("FixedScreen"), functions.map { it.name })
    }

    /**
     * Verifies that attempting to parse a non-existent file path throws [NoSuchFileException].
     */
    @Test
    fun `throws NoSuchFileException when source file does not exist`() {
        val missingFile = tempDir.resolve("DoesNotExist.kt")

        assertFailsWith<NoSuchFileException> {
            parser.parseFile(missingFile)
        }
    }

    /**
     * Verifies that attempting to parse a directory path throws [IllegalArgumentException].
     */
    @Test
    fun `throws IllegalArgumentException when target path is a directory`() {
        val directoryPath = Files.createDirectory(tempDir.resolve("subdir"))

        assertFailsWith<IllegalArgumentException> {
            parser.parseFile(directoryPath)
        }
    }

    /**
     * Verifies that non-Kotlin file extensions are rejected with [IllegalArgumentException].
     */
    @ParameterizedTest(name = "rejects non-kt file: {0}")
    @ValueSource(strings = ["Notes.txt", "MainActivity.java", "build.gradle.kts", "Makefile"])
    fun `throws IllegalArgumentException for non-kt file extensions`(fileName: String) {
        val nonKtFile = tempDir.resolve(fileName)
        Files.writeString(nonKtFile, "content", StandardCharsets.UTF_8)

        assertFailsWith<IllegalArgumentException> {
            parser.parseFile(nonKtFile)
        }
    }

    companion object {
        /**
         * Supplies the cases for `parses UTF-8 content consistently across line separator formats`.
         */
        @JvmStatic
        fun lineSeparatorCases(): List<Arguments> = listOf(
            Arguments.of("LF (\\n)", "\n"),
            Arguments.of("CRLF (\\r\\n)", "\r\n")
        )

        /**
         * Supplies the cases for `fails fast with KotlinSyntaxException and 1-based file-line-column formatting`.
         */
        @JvmStatic
        fun syntaxErrorCases(): List<Arguments> = listOf(
            Arguments.of(
                "unclosed parenthesis",
                """
                package ui
                fun broken( {
                }
                """.trimIndent(),
                2,
                12..15
            ),
            Arguments.of(
                "unclosed string literal",
                """
                package ui
                fun broken() {
                    val s = "unclosed
                }
                """.trimIndent(),
                3,
                13..23
            ),
            Arguments.of(
                "illegal token in expression",
                """
                package ui
                fun broken() {
                    val x = @#$
                }
                """.trimIndent(),
                3,
                13..16
            ),
            Arguments.of(
                "broken modifier chain syntax",
                """
                package ui
                import androidx.compose.ui.Modifier
                fun broken() {
                    val m = Modifier.
                }
                """.trimIndent(),
                4,
                22..24
            )
        )
    }
}
