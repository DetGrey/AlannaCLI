package alanna.compose.psi

import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtFile
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/**
 * Syntactically parses `.kt` source files from the filesystem into [KtFile] ASTs
 * using a reusable [PsiEnvironmentManager] (FR-01, ADR-04).
 *
 * Supports an optional bounded [PsiAstCache] (`lastModifiedTime` + file size validation) for
 * sub-50 ms on-save watch cycles (FR-14) and tracks parsed file paths so background
 * watchers can dynamically monitor resolved feature and theme files. Enforces strict Fail-Fast
 * syntax checking by rejecting any AST containing [PsiErrorElement] nodes without caching errors.
 *
 * @property environmentManager Reusable lightweight PSI environment holder.
 * @property astCache Optional in-memory AST cache enabled during persistent watch sessions.
 */
class KotlinFileParser(
    private val environmentManager: PsiEnvironmentManager,
    private val astCache: PsiAstCache? = null
) {

    private val accessedFiles: MutableSet<Path> = ConcurrentHashMap.newKeySet()

    /**
     * Clears the set of file paths recorded during prior [parseFile] calls.
     */
    fun clearAccessedFiles() {
        accessedFiles.clear()
    }

    /**
     * Returns an immutable snapshot of normalized `.kt` paths parsed since the last [clearAccessedFiles].
     */
    fun snapshotAccessedFiles(): Set<Path> = accessedFiles.toSet()

    /**
     * Evicts [filePath] from the configured [PsiAstCache], if present.
     *
     * @param filePath Path whose cached AST entry should be removed.
     */
    fun invalidateCache(filePath: Path) {
        astCache?.invalidate(filePath)
    }

    /**
     * Parses the Kotlin source file at [filePath] into a validated [ParsedKotlinFile].
     *
     * @param filePath Filesystem path to an existing `.kt` file.
     * @return [ParsedKotlinFile] wrapping the path and syntactic [KtFile] AST.
     * @throws NoSuchFileException if [filePath] does not exist.
     * @throws IllegalArgumentException if [filePath] is not a regular `.kt` file.
     * @throws IllegalStateException if [environmentManager] has already been closed.
     * @throws IOException if [filePath] cannot be read or is not valid UTF-8.
     * @throws KotlinSyntaxException if the parsed AST contains any [PsiErrorElement].
     */
    fun parseFile(filePath: Path): ParsedKotlinFile {
        environmentManager.ensureOpen()
        val attributes = validateAndReadAttributes(filePath)

        val normalizedPath = filePath.toAbsolutePath().normalize()
        accessedFiles.add(normalizedPath)

        val activeCache = astCache
        if (activeCache != null) {
            val cached = activeCache.findFreshFile(
                path = normalizedPath,
                lastModifiedTime = attributes.lastModifiedTime(),
                fileSize = attributes.size()
            )
            if (cached != null) {
                return cached
            }
        }

        val rawSource = try {
            Files.readString(filePath, StandardCharsets.UTF_8)
        } catch (e: CharacterCodingException) {
            // The original message is only e.g. `Input length = 1` and does not name the file.
            throw IOException("'$filePath' is not valid UTF-8 text.", e)
        }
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
            activeCache?.invalidate(normalizedPath)
            throw KotlinSyntaxException(syntaxErrors)
        }

        val parsed = ParsedKotlinFile(filePath = filePath, ktFile = ktFile)
        activeCache?.put(
            path = normalizedPath,
            lastModifiedTime = attributes.lastModifiedTime(),
            fileSize = attributes.size(),
            parsedFile = parsed
        )
        return parsed
    }

    /**
     * Reads the file attributes and checks that [filePath] is a regular `.kt` file.
     * Drops a cached entry when the file no longer exists.
     */
    private fun validateAndReadAttributes(filePath: Path): BasicFileAttributes {
        val attributes = try {
            Files.readAttributes(filePath, BasicFileAttributes::class.java)
        } catch (e: NoSuchFileException) {
            astCache?.invalidate(filePath)
            throw e
        }
        require(attributes.isRegularFile) {
            "Expected a regular Kotlin source file, but found: $filePath"
        }
        val fileName = filePath.fileName?.toString().orEmpty()
        require(fileName.endsWith(".kt", ignoreCase = true)) {
            "Expected a '.kt' Kotlin source file, but got: $filePath"
        }
        return attributes
    }

    /**
     * Collects the PSI error elements of [ktFile] as syntax errors, sorted by position.
     */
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

    /**
     * Converts a character offset to a 1-based line and column. Without a document the
     * location falls back to line 1, column 1.
     */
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
