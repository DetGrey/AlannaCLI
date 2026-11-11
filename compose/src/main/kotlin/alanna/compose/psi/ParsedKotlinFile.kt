package alanna.compose.psi

import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Path

/**
 * Immutable result of syntactically parsing a Kotlin source file from disk.
 *
 * Keeps the original filesystem [filePath] explicitly paired with [ktFile], because
 * [org.jetbrains.kotlin.com.intellij.psi.PsiFileFactory] constructs an in-memory virtual file.
 *
 * @property filePath Path to the parsed `.kt` source file.
 * @property ktFile Syntactic JetBrains PSI AST root for the file.
 */
data class ParsedKotlinFile(
    val filePath: Path,
    val ktFile: KtFile
)
