package alanna.compose.psi

import alanna.core.ir.SourceLocation

/**
 * Represents a single syntactic error discovered as a PSI error node during AST parsing.
 *
 * @property location 1-based source code location (`file`, `line`, `column`).
 * @property description Human-readable syntax error description reported by JetBrains PSI.
 */
data class KotlinSyntaxError(
    val location: SourceLocation,
    val description: String
) {
    /**
     * Formats the syntax error in standard UNIX compiler syntax (`file:line:column: `SyntaxError` message`)
     * so IDEs such as Android Studio can turn it into a clickable terminal hyperlink (FR-10).
     */
    fun formatCompilerError(): String =
        "${location.file}:${location.line}:${location.column}: [SyntaxError] $description"
}

/**
 * Fail-Fast domain exception thrown when a Kotlin source file contains one or more
 * `PsiErrorElement` nodes in its parsed AST.
 *
 * Short-circuits downstream IR transformation and Figma ingestion before any remote calls occur.
 *
 * @property errors Ordered list of syntax errors discovered in the parsed source file.
 */
class KotlinSyntaxException(
    val errors: List<KotlinSyntaxError>
) : RuntimeException(formatCompilerErrors(errors)) {

    init {
        require(errors.isNotEmpty()) { "KotlinSyntaxException requires at least one syntax error." }
    }

    /**
     * Returns all syntax errors formatted as newline-separated UNIX compiler error lines.
     */
    fun formatCompilerErrors(): String = formatCompilerErrors(errors)

    private companion object {
        /**
         * Joins the syntax errors into one message with one compiler-style line per error.
         */
        fun formatCompilerErrors(errors: List<KotlinSyntaxError>): String =
            errors.joinToString(separator = "\n") { it.formatCompilerError() }
    }
}
