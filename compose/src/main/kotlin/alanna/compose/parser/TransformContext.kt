package alanna.compose.parser

import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.nio.file.Path

/**
 * Carries contextual state, source file references, and dispatch callbacks
 * during Compose AST transformation into canonical IR (FR-01, NFR-03).
 */
data class TransformContext(
    val filePath: Path,
    val document: Document?,
    val intraFileComposables: Map<String, KtNamedFunction>,
    val inliningStack: MutableSet<String>,
    val extractNodesFromBlock: (KtBlockExpression, TransformContext) -> List<LayoutNode>,
    val parseExpression: (KtExpression, TransformContext) -> List<LayoutNode>,
    val extractSourceLocation: (PsiElement, TransformContext) -> SourceLocation,
    val themeTokens: ThemeTokensMap = ThemeTokensMap(),
    val localDeclarations: Map<String, KtExpression> = emptyMap(),
    val typographyStyles: Map<String, ComposeTextStyle> = emptyMap(),
    val inLazyListScope: Boolean = false
)
