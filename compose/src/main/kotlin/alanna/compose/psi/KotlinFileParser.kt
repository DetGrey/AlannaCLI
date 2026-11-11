package alanna.compose.psi

import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtFile
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/**
 * Syntactically parses `.kt` source files from the filesystem into [KtFile] ASTs
 * using a reusable [PsiEnvironmentManager] (FR-01, ADR-04).
 *
 * Always reads fresh UTF-8 contents from disk via Java NIO to avoid IntelliJ VFS
 * cache staleness during on-save watch cycles, and enforces strict Fail-Fast
 * syntax checking by rejecting any AST containing [PsiErrorElement] nodes.
 *
 * @property environmentManager Reusable lightweight PSI environment holder.
 */
class KotlinFileParser(
    private val environmentManager: PsiEnvironmentManager
) {

    /**
     * Parses the Kotlin source file at [filePath] into a validated [ParsedKotlinFile].
     *
     * @param filePath Filesystem path to an existing `.kt` file.
     * @return [ParsedKotlinFile] wrapping the path and syntactic [KtFile] AST.
     * @throws NoSuchFileException if [filePath] does not exist.
     * @throws IllegalArgumentException if [filePath] is not a regular `.kt` file.
     * @throws IllegalStateException if [environmentManager] has already been closed.
     * @throws KotlinSyntaxException if the parsed AST contains any [PsiErrorElement].
     */
    fun parseFile(filePath: Path): ParsedKotlinFile {
        environmentManager.ensureOpen()
        validateKotlinSourcePath(filePath)

        val rawSource = Files.readString(filePath, StandardCharsets.UTF_8)
        // Normalize CRLF/CR to LF because IntelliJ PSI Document expects LF line separators internally.
        val normalizedSource = normalizeLineSeparators(rawSource)

        val psiFile = environmentManager.psiFileFactory.createFileFromText(
            filePath.fileName.toString(),
            KotlinLanguage.INSTANCE,
            normalizedSource
        )
        val ktFile = psiFile as? KtFile
            ?: throw IllegalStateException(
                "Expected KtFile when parsing '$filePath', but got ${psiFile::class.qualifiedName}."
            )

        val syntaxErrors = collectSyntaxErrors(ktFile, filePath)
        if (syntaxErrors.isNotEmpty()) {
            throw KotlinSyntaxException(syntaxErrors)
        }

        return ParsedKotlinFile(filePath = filePath, ktFile = ktFile)
    }

    private fun validateKotlinSourcePath(filePath: Path) {
        if (!Files.exists(filePath)) {
            throw NoSuchFileException(filePath.toString())
        }
        require(Files.isRegularFile(filePath)) {
            "Expected a regular Kotlin source file, but found: $filePath"
        }
        val fileName = filePath.fileName?.toString().orEmpty()
        require(fileName.endsWith(".kt", ignoreCase = true)) {
            "Expected a '.kt' Kotlin source file, but got: $filePath"
        }
    }

    private fun collectSyntaxErrors(ktFile: KtFile, filePath: Path): List<KotlinSyntaxError> {
        val errorElements = PsiTreeUtil.collectElementsOfType(ktFile, PsiErrorElement::class.java)
        if (errorElements.isEmpty()) {
            return emptyList()
        }

        val document = ktFile.viewProvider.document
        val displayPath = filePath.toString()

        return errorElements
            .sortedBy { it.textOffset }
            .map { errorElement ->
                val location = resolveSourceLocation(document, errorElement.textOffset, displayPath)
                val description = errorElement.errorDescription.ifBlank { "Syntax error" }
                KotlinSyntaxError(location = location, description = description)
            }
    }

    private fun resolveSourceLocation(document: Document?, offset: Int, file: String): SourceLocation {
        if (document == null) {
            return SourceLocation(file = file, line = 1, column = 1)
        }

        val clampedOffset = offset.coerceIn(0, document.textLength)
        val lineAndColumn = PsiDiagnosticUtils.offsetToLineAndColumn(document, clampedOffset)
        return SourceLocation(
            file = file,
            line = lineAndColumn.line.coerceAtLeast(1),
            column = lineAndColumn.column.coerceAtLeast(1)
        )
    }

    private fun normalizeLineSeparators(text: String): String =
        text.replace("\r\n", "\n").replace("\r", "\n")
}
