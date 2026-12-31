package alanna.compose.parser

import alanna.compose.parser.ComposableInliner.extractCallContentNodes
import alanna.compose.parser.ComposableInliner.extractFileDeclarations
import alanna.compose.parser.ComposableInliner.extractNodesFromFunctionBody
import alanna.compose.parser.ComposableInliner.handleNonPrimitiveCall
import alanna.compose.parser.ControlFlowParser.extractNodesFromBlock
import alanna.compose.parser.ControlFlowParser.parseForLoop
import alanna.compose.parser.ControlFlowParser.parseIf
import alanna.compose.parser.ControlFlowParser.parseLazyItemCall
import alanna.compose.parser.ControlFlowParser.parseLoopCall
import alanna.compose.parser.ControlFlowParser.parseSafeCall
import alanna.compose.parser.ControlFlowParser.parseWhen
import alanna.compose.parser.handlers.ComposableHandlerRegistry
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.modifiers.CallSiteModifierApplier.applyModifierToNodes
import alanna.compose.parser.modifiers.CallSiteModifierApplier.unwrapTransparentWrapper
import alanna.compose.parser.modifiers.ComposeModifierParser
import alanna.compose.parser.resources.AndroidDrawableResources
import alanna.compose.parser.resources.AndroidFontResources
import alanna.compose.parser.resources.StringResourceLoader
import alanna.compose.parser.theme.ComposeThemeParser
import alanna.compose.parser.theme.ThemeFinder
import alanna.compose.parser.theme.ThemeTokenFolding.foldThemeTokens
import alanna.compose.parser.theme.ThemeTokenLoader
import alanna.compose.parser.theme.parseThemeTypography
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.TargetComposableResolution
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import java.nio.file.Path

/**
 * Transforms a resolved Jetpack Compose AST ([TargetComposableResolution]) into a canonical
 * heterogeneous IR tree ([LayoutNode]) representing layout hierarchy, arrangement, alignment,
 * styling, and precise source locations (FR-01, NFR-03).
 *
 * Uses a [ComposableHandlerRegistry] to dispatch known UI primitives to modular [alanna.compose.parser.handlers.ComposableCallHandler]
 * strategies, satisfying the Open-Closed Principle (OCP), and performs constant folding for theme tokens (FR-15, Rule 3).
 * [ControlFlowParser] reads blocks, branches and loops, and [ComposableInliner] reads calls to the project's own composables.
 */
class ComposeIrTransformer(
    private val handlerRegistry: ComposableHandlerRegistry = ComposableHandlerRegistry(),
    private val themeFinder: ThemeFinder? = null,
    themeParser: ComposeThemeParser = ComposeThemeParser(),
    private val externalComposableResolver: ExternalComposableResolver? = null
) {

    companion object {
        private val LOOP_CALLEE_NAMES: Set<String> = ControlFlowParser.COLLECTION_LOOP_CALLEE_NAMES + "repeat"
        private val LAZY_ITEM_CALLEE_NAMES: Set<String> =
            ControlFlowParser.SINGLE_LAZY_ITEM_CALLEE_NAMES + setOf("items", "itemsIndexed")
        private val TRANSPARENT_RUNTIME_WRAPPERS: Set<String> = setOf("key")
        private val TRANSPARENT_ANIMATION_WRAPPERS: Set<String> = setOf("AnimatedContent", "Crossfade", "AnimatedVisibility")
    }

    private val themeTokenLoader = ThemeTokenLoader(themeParser)

    private val stringResourceLoader = StringResourceLoader()

    /**
     * Transforms the target Composable from [parsedFile] into a canonical [LayoutNode] hierarchy.
     *
     * @param parsedFile The parsed source file containing the AST and filesystem path.
     * @param resolution The resolution containing the primary target and intra-file function lookup table.
     * @param themeTokens Optional pre-parsed [ThemeTokensMap]. If omitted and [themeFinder] is present,
     *                    theme tokens are automatically discovered and parsed.
     * @param projectRoot Optional root directory for theme discovery scanning.
     * @param nanoTimeProvider High-resolution clock provider used when [onThemeResolved] is set.
     * @param onThemeResolved Optional callback receiving elapsed nanoseconds spent on theme discovery and parsing.
     * @param matchHints Optional collector for information used to match the extracted layout.
     * @param material3 Material 3 default values of the project's version, from
     * [Material3Defaults.forVersion]. Handlers read them from [TransformContext.material3].
     * @return The root [LayoutNode] of the extracted layout tree.
     */
    fun transform(
        parsedFile: ParsedKotlinFile,
        resolution: TargetComposableResolution,
        themeTokens: ThemeTokensMap? = null,
        projectRoot: Path? = null,
        nanoTimeProvider: () -> Long = System::nanoTime,
        onThemeResolved: ((Long) -> Unit)? = null,
        matchHints: ComposeMatchHintsBuilder? = null,
        onResourceRead: ((Path) -> Unit)? = null,
        material3: Material3Defaults
    ): LayoutNode {
        // Look for colors and text styles in discovered theme files, memoized by KtFile identity.
        val themeStart = if (onThemeResolved != null) nanoTimeProvider() else 0L
        val themeFiles = themeFinder?.findThemeFiles(parsedFile, projectRoot) ?: listOf(parsedFile.ktFile)
        val (effectiveTokens, effectiveTypography) = if (themeTokens != null) {
            themeTokens to parseThemeTypography(themeFiles, themeTokens, material3)
        } else if (themeFinder != null) {
            themeTokenLoader.load(themeFiles, material3)
        } else {
            ThemeTokensMap() to emptyMap()
        }
        if (onThemeResolved != null) {
            onThemeResolved((nanoTimeProvider() - themeStart).coerceAtLeast(0L))
        }

        // Retrieve the IntelliJ Document to enable character offset to line/column translation
        val document = parsedFile.ktFile.viewProvider.document
        val externalLookupSession = externalComposableResolver?.openSession(projectRoot)
        val rootInliningKey = InliningKey(
            filePath = parsedFile.filePath.toAbsolutePath().normalize(),
            functionKey = resolution.target.name.orEmpty()
        )
        val stringResources = stringResourceLoader.load(parsedFile.filePath, projectRoot, onResourceRead)
        // Build transformation context containing file path, document, intra-file lookup table, recursion guard, and theme tokens
        val context = TransformContext(
            filePath = parsedFile.filePath,
            document = document,
            intraFileComposables = resolution.intraFileComposables,
            inliningStack = mutableSetOf(rootInliningKey),
            extractNodesFromBlock = ::extractNodesFromBlock,
            parseExpression = ::parseExpression,
            extractSourceLocation = { elem, ctx -> extractSourceLocation(elem, ctx.filePath, ctx.document) },
            themeTokens = effectiveTokens,
            typographyStyles = effectiveTypography,
            parsedFile = parsedFile,
            crossFileDepth = 0,
            externalLookupSession = externalLookupSession,
            stringResources = stringResources,
            matchHints = matchHints,
            themeFiles = themeFiles,
            fontResources = AndroidFontResources(parsedFile.filePath),
            drawableResources = AndroidDrawableResources(parsedFile.filePath),
            material3 = material3,
            fileDeclarations = extractFileDeclarations(resolution.target, parsedFile, externalLookupSession),
        )

        val targetFunction = resolution.target
        // Extract all UI layout nodes declared directly inside the target Composable's body
        val bodyNodes = extractNodesFromFunctionBody(targetFunction, context)

        // If target function directly contains a single container/node, treat it as the root.
        // Otherwise, wrap multiple top-level declarations in a synthetic vertical ContainerNode.
        val rootNode = if (bodyNodes.size == 1) {
            bodyNodes.first()
        } else {
            val rootLocation = extractSourceLocation(targetFunction, context.filePath, context.document)
            ContainerNode(
                direction = IrValue.Known(LayoutDirection.VERTICAL),
                children = bodyNodes,
                name = targetFunction.name,
                sourceLocation = rootLocation
            )
        }

        // Apply constant folding pass for theme color and dimension tokens (FR-15, Rule 3)
        return if (effectiveTokens.light.isNotEmpty() ||
            effectiveTokens.dark.isNotEmpty() ||
            effectiveTokens.palette.isNotEmpty() ||
            effectiveTokens.dimensions.isNotEmpty()
        ) {
            foldThemeTokens(rootNode, effectiveTokens, matchHints)
        } else {
            rootNode
        }
    }

    /**
     * Turns an expression into the UI nodes it can emit.
     * Handles calls, loops, conditional branches, and safe calls that use `let`.
     */
    private fun parseExpression(
        expr: KtExpression,
        context: TransformContext
    ): List<LayoutNode> = when (expr) {
        // Unwrap annotations on composable calls (e.g. `@Suppress("DEPRECATION") TabRow(...)`).
        is KtAnnotatedExpression -> expr.baseExpression?.let { parseExpression(it, context) }.orEmpty()
        is KtForExpression -> parseForLoop(expr, context)
        is KtIfExpression -> parseIf(expr, context)
        is KtWhenExpression -> parseWhen(expr, context)
        is KtSafeQualifiedExpression -> parseSafeCall(expr, context)
        // Composable function calls (direct or dot-qualified). Non-call expressions (e.g. variable
        // assignments) do not produce layout nodes.
        else -> PsiExpressionUtils.extractCallExpression(expr)?.let { parseCallExpression(it, context) }.orEmpty()
    }

    /**
     * Reads a loop template or dispatches a composable call to its handler, then applies the call's modifiers.
     */
    private fun parseCallExpression(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: return emptyList()
        val receiverName = extractReceiverName(call)

        // Evaluate bound composable lambda slots passed into an inlined wrapper (e.g. `content()` or `content.invoke()`)
        val boundSlot = resolveInvokedLambdaSlot(calleeName, receiverName, context)
        if (boundSlot != null) {
            return boundSlot.evaluate(context.inLazyListScope)
        }

        // Single Template Extraction for LazyListScope DSL declarations (item, stickyHeader, items, itemsIndexed)
        if (context.inLazyListScope && calleeName in LAZY_ITEM_CALLEE_NAMES) {
            return parseLazyItemCall(calleeName, call, context)
        }

        // Single Template Extraction for standard Kotlin iteration loops (FR-01)
        if (calleeName in LOOP_CALLEE_NAMES) return parseLoopCall(calleeName, call, context)

        // Runtime wrappers such as `key(item.id) { ... }` do not introduce a layout node.
        if (calleeName in TRANSPARENT_RUNTIME_WRAPPERS) {
            return extractCallContentNodes(call, context).orEmpty()
        }

        // Extract 1-based source code location (line, column) for precise diagnostics
        val location = extractSourceLocation(call, context.filePath, context.document)

        if (calleeName in TRANSPARENT_ANIMATION_WRAPPERS) {
            return parseAnimationWrapper(calleeName, call, location, context)
        }

        // Dispatch registered composable handlers via O(1) registry lookup (OCP)
        // A name with its receiver, e.g. `ExposedDropdownMenuDefaults.TrailingIcon`, goes before the plain name.
        val qualifiedHandler = if (receiverName != null) handlerRegistry["$receiverName.$calleeName"] else null
        val plainHandler = if (isProjectLabelCall(calleeName, call, context)) null else handlerRegistry[calleeName]
        val handler = qualifiedHandler ?: plainHandler
        if (handler != null) {
            val nodes = handler.handle(call, location, context)
            val modifierValues = ComposeModifierParser.parse(call, context)
            return applyModifierToNodes(nodes, modifierValues, location)
        }

        return handleNonPrimitiveCall(calleeName, receiverName, call, location, context)
    }

    /**
     * Returns `true` when a `Label(...)` call looks like a project-defined composable rather than
     * Material 3's `Label(label = { ... }) { content }`, so the inliner can resolve it normally.
     */
    private fun isProjectLabelCall(
        calleeName: String,
        call: KtCallExpression,
        context: TransformContext
    ): Boolean {
        if (calleeName != "Label") return false
        if (context.intraFileComposables.containsKey("Label")) return true
        val labelArg = PsiExpressionUtils.findArgumentExpression(call, "label") ?: return true
        return PsiExpressionUtils.unwrapLambda(labelArg) == null
    }

    /**
     * Extracts animation content once, retaining an empty alternative for dynamic visibility. A call without
     * content gives no nodes.
     */
    private fun parseAnimationWrapper(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val visibility = if (calleeName == "AnimatedVisibility") resolveAnimationVisibility(call, context) else true
        if (visibility == false) return emptyList()
        val children = extractCallContentNodes(call, context) ?: return emptyList()
        val modifierValues = ComposeModifierParser.parse(call, context)
        val visibleNodes = unwrapTransparentWrapper(calleeName, children, modifierValues, location)
        if (visibility != null || visibleNodes.isEmpty()) return visibleNodes
        return listOf(
            ChoiceNode(
                branches = listOf(ChoiceBranch(visibleNodes), ChoiceBranch(emptyList())),
                sourceLocation = location
            )
        )
    }

    /** Reads a fixed Boolean for AnimatedVisibility; runtime values leave both states possible. */
    private fun resolveAnimationVisibility(call: KtCallExpression, context: TransformContext): Boolean? {
        val visible = PsiExpressionUtils.findArgumentExpression(call, "visible", positionalIndex = 0) ?: return null
        return ComposeValueParser.resolveBoolean(visible, context.effectiveDeclarations)
    }

    /**
     * Extracts the simple identifier receiver name when [call] is the selector of a dot-qualified expression
     * such as `Skeletons.SectionDetail(...)` or `content.invoke()`.
     */
    private fun extractReceiverName(call: KtCallExpression): String? {
        val qualified = call.parent as? KtDotQualifiedExpression ?: return null
        if (qualified.selectorExpression !== call) return null
        return (qualified.receiverExpression as? KtNameReferenceExpression)?.getReferencedName()
    }

    /**
     * Resolves a bound [LambdaSlot] invoked either directly (`content()`) or explicitly (`content.invoke()`).
     */
    private fun resolveInvokedLambdaSlot(
        calleeName: String,
        receiverName: String?,
        context: TransformContext
    ): LambdaSlot? {
        if (context.lambdaSlots.isEmpty()) return null
        if (receiverName == null) {
            return context.lambdaSlots[calleeName]
        }
        if (calleeName == "invoke") {
            return context.lambdaSlots[receiverName]
        }
        return null
    }

    /**
     * Converts the start offset of [element] to a 1-based line and column in [filePath].
     */
    private fun extractSourceLocation(
        element: PsiElement,
        filePath: Path,
        document: Document?
    ): SourceLocation {
        // textRange.startOffset gives the 0-based character offset of the AST element in the file
        val startOffset = element.textRange.startOffset
        // PsiDiagnosticUtils translates character offset to 1-based line and column via the Document
        val lineAndCol = PsiDiagnosticUtils.offsetToLineAndColumn(document, startOffset)
        return SourceLocation(
            file = filePath.toString(),
            line = lineAndCol.line,
            column = lineAndCol.column
        )
    }
}
