package alanna.compose.parser

import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.resources.AndroidDrawableResources
import alanna.compose.parser.resources.AndroidFontResources
import alanna.compose.parser.theme.ComposeTextStyle
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.psi.ParsedKotlinFile
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.CornerRadius
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import kotlinx.serialization.json.JsonObject
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.nio.file.Path

/**
 * Uniquely identifies a composable declaration for cycle protection across both
 * intra-file and multi-file inlining.
 *
 * @property filePath Normalized path of the declaring Kotlin source file.
 * @property functionKey Simple function name, or `ObjectName.FunctionName` for object-scoped composables.
 */
data class InliningKey(
    val filePath: Path,
    val functionKey: String
)

/**
 * Captures a composable lambda argument passed at a call site together with the caller's
 * [TransformContext] so the lambda can be evaluated inside an inlined callee body while
 * preserving the caller's source locations, imports, and local bindings.
 *
 * @property body The block expression of the passed lambda argument.
 * @property callerContext The transformation context active at the call site.
 */
class LambdaSlot(
    val body: KtBlockExpression,
    val callerContext: TransformContext
) {
    /**
     * Tracks whether this slot has been invoked during inlining of the receiving composable.
     */
    var isConsumed: Boolean = false
        private set

    /**
     * Marks this slot as consumed when evaluated inside an inlined body.
     */
    fun markConsumed() {
        isConsumed = true
    }

    /**
     * Reads the UI of the lambda in the caller's context and marks the slot as consumed.
     *
     * A lambda called directly inside a lazy list declares list items, e.g. `LazyColumn { content() }` with
     * `content: LazyListScope.() -> Unit`. Calls such as `item { ... }` in the lambda are then read as items,
     * although the caller wrote them outside the list.
     *
     * @param inLazyListScope Whether the slot is called directly inside a lazy list or grid.
     * @return Layout nodes the lambda emits.
     */
    internal fun evaluate(inLazyListScope: Boolean = false): List<LayoutNode> {
        markConsumed()
        val context = if (inLazyListScope) callerContext.copy(inLazyListScope = true) else callerContext
        return callerContext.extractNodesFromBlock(body, context)
    }
}

/**
 * Carries contextual state, source file references, and dispatch callbacks
 * during Compose AST transformation into canonical IR (FR-01, FR-12, NFR-03).
 */
data class TransformContext(
    val filePath: Path,
    val document: Document?,
    val intraFileComposables: Map<String, KtNamedFunction>,
    val inliningStack: MutableSet<InliningKey>,
    val extractNodesFromBlock: (KtBlockExpression, TransformContext) -> List<LayoutNode>,
    val parseExpression: (KtExpression, TransformContext) -> List<LayoutNode>,
    val extractSourceLocation: (PsiElement, TransformContext) -> SourceLocation,
    val themeTokens: ThemeTokensMap = ThemeTokensMap(),
    val localDeclarations: Map<String, KtExpression> = emptyMap(),
    val typographyStyles: Map<String, ComposeTextStyle> = emptyMap(),
    val inLazyListScope: Boolean = false,
    val parsedFile: ParsedKotlinFile? = null,
    val crossFileDepth: Int = 0,
    val lambdaSlots: Map<String, LambdaSlot> = emptyMap(),
    val externalLookupSession: ExternalComposableLookupSession? = null,
    val stringResources: Map<String, String> = emptyMap(),
    val boundParameters: Map<String, KtExpression> = emptyMap(),
    val matchHints: ComposeMatchHintsBuilder? = null,
    val themeFiles: List<KtFile> = emptyList(),
    internal val fontResources: AndroidFontResources? = null,
    internal val drawableResources: AndroidDrawableResources? = null,
    internal val fileDeclarations: Map<String, KtExpression> = emptyMap(),
    internal val boundValues: JsonObject = JsonObject(emptyMap()),
    /** Material 3 default values of the project's version, e.g. the `outline` border colour of 1.3. */
    val material3: Material3Defaults
) {
    /**
     * Combined declaration map visible inside the current scope, merging inlined call-site
     * [boundParameters] with inner [localDeclarations] (where local `val`s shadow parameters).
     */
    val effectiveDeclarations: Map<String, KtExpression>
        get() = if (boundParameters.isEmpty() && localDeclarations.isEmpty()) fileDeclarations
        else fileDeclarations + boundParameters + localDeclarations

    /**
     * Returns the corner radius of the theme shape a component uses by default, e.g. `medium` for a `Card`.
     *
     * @param name Shape token name, e.g. `medium` from `MaterialTheme.shapes.medium`.
     * @return The project's own value, else the Material 3 default, or `null` when the theme sets the shape to a
     *   value that could not be read.
     */
    internal fun findThemeShape(name: String): CornerRadius? = ComposeValueParser.findThemeShape(name, themeTokens, material3.shapes)

    /**
     * Returns the line and column of [element], e.g. a `.padding(16.dp)` call on its own line, when
     * it is in the file being read. An element written in another file, such as a caller's `modifier`
     * argument, has no line in this file and gives `null`.
     */
    fun locateInFile(element: PsiElement): SourceLocation? {
        val elementDocument = element.containingFile?.viewProvider?.document
        if (document == null || elementDocument !== document) return null
        return extractSourceLocation(element, this)
    }
}
