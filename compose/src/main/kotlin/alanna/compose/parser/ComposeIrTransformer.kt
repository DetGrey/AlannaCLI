package alanna.compose.parser

import alanna.compose.parser.handlers.ComposableHandlerRegistry
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.TargetComposableResolution
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SourceLocation
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtWhenExpression
import java.nio.file.Path

/**
 * Transforms a resolved Jetpack Compose AST ([TargetComposableResolution]) into a canonical
 * heterogeneous IR tree ([LayoutNode]) representing layout hierarchy, arrangement, alignment,
 * styling, and precise source locations (FR-01, NFR-03).
 *
 * Uses a [ComposableHandlerRegistry] to dispatch known UI primitives to modular [alanna.compose.parser.handlers.ComposableCallHandler]
 * strategies, satisfying the Open-Closed Principle (OCP), and performs constant folding for theme tokens (FR-15, Rule 3).
 */
class ComposeIrTransformer(
    private val handlerRegistry: ComposableHandlerRegistry = ComposableHandlerRegistry(),
    private val themeFinder: ThemeFinder? = null,
    private val themeParser: ComposeThemeParser = ComposeThemeParser()
) {

    companion object {
        private val LOOP_CALLEE_NAMES: Set<String> = setOf("forEach", "forEachIndexed", "repeat")
        private val TWO_LAYER_COMPONENTS: Set<String> = setOf(
            "Button",
            "ElevatedButton",
            "FilledTonalButton",
            "OutlinedButton",
            "TextButton",
            "FloatingActionButton",
            "SmallFloatingActionButton",
            "LargeFloatingActionButton",
            "ExtendedFloatingActionButton",
            "AssistChip",
            "FilterChip",
            "InputChip",
            "SuggestionChip"
        )
    }

    /**
     * Transforms the target Composable from [parsedFile] into a canonical [LayoutNode] hierarchy.
     *
     * @param parsedFile The parsed source file containing the AST and filesystem path.
     * @param resolution The resolution containing the primary target and intra-file function lookup table.
     * @param themeTokens Optional pre-parsed [ThemeTokensMap]. If omitted and [themeFinder] is present,
     *                    theme tokens are automatically discovered and parsed.
     * @param projectRoot Optional root directory for theme discovery scanning.
     * @return The root [LayoutNode] of the extracted layout tree.
     */
    fun transform(
        parsedFile: ParsedKotlinFile,
        resolution: TargetComposableResolution,
        themeTokens: ThemeTokensMap? = null,
        projectRoot: Path? = null
    ): LayoutNode {
        val effectiveTokens = themeTokens ?: themeFinder?.let { finder ->
            val themeFiles = finder.findThemeFiles(parsedFile, projectRoot)
            themeParser.parse(themeFiles)
        } ?: ThemeTokensMap()

        // Retrieve the IntelliJ Document to enable character offset to line/column translation
        val document = parsedFile.ktFile.viewProvider.document
        // Build transformation context containing file path, document, intra-file lookup table, recursion guard, and theme tokens
        val context = TransformContext(
            filePath = parsedFile.filePath,
            document = document,
            intraFileComposables = resolution.intraFileComposables,
            inliningStack = mutableSetOf(resolution.target.name.orEmpty()),
            extractNodesFromBlock = ::extractNodesFromBlock,
            parseExpression = ::parseExpression,
            extractSourceLocation = { elem, ctx -> extractSourceLocation(elem, ctx.filePath, ctx.document) },
            themeTokens = effectiveTokens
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
                direction = LayoutDirection.VERTICAL,
                children = bodyNodes,
                name = targetFunction.name,
                sourceLocation = rootLocation
            )
        }

        // Apply constant folding pass for theme tokens (FR-15, Rule 3)
        return if (effectiveTokens.light.isNotEmpty() || effectiveTokens.dark.isNotEmpty()) {
            foldThemeTokens(rootNode, effectiveTokens)
        } else {
            rootNode
        }
    }

    private fun extractNodesFromFunctionBody(
        function: KtNamedFunction,
        context: TransformContext
    ): List<LayoutNode> {
        // Case 1: Standard block body with curly braces: fun MyScreen() { Column { ... } }
        val block = function.bodyBlockExpression
        if (block != null) {
            return extractNodesFromBlock(block, context)
        }

        // Case 2: Expression body with assignment: fun MyScreen() = Column { ... }
        val expressionBody = function.bodyExpression
        if (expressionBody != null) {
            return parseExpression(expressionBody, context)
        }

        return emptyList()
    }

    private fun extractNodesFromBlock(
        block: KtBlockExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val blockDeclarations = block.statements.filterIsInstance<KtProperty>().mapNotNull { prop ->
            val name = prop.name ?: return@mapNotNull null
            val init = prop.initializer ?: return@mapNotNull null
            name to init
        }.toMap()

        val activeContext = if (blockDeclarations.isNotEmpty()) {
            context.copy(localDeclarations = context.localDeclarations + blockDeclarations)
        } else {
            context
        }

        val nodes = mutableListOf<LayoutNode>()
        // In PSI AST, statements inside a block are child KtExpression nodes (e.g. calls, assignments)
        for (statement in block.statements) {
            nodes.addAll(parseExpression(statement, activeContext))
        }
        return nodes
    }

    private fun parseExpression(
        expr: KtExpression,
        context: TransformContext
    ): List<LayoutNode> {
        // Case 1: For-in collection loop (Single Template Extraction jf. FR-01)
        if (expr is KtForExpression) {
            return when (val body = expr.body) {
                is KtBlockExpression -> extractNodesFromBlock(body, context)
                is KtExpression -> parseExpression(body, context)
                else -> emptyList()
            }
        }

        // Case 2: Conditional branching via if expression (A.21 Regel 5)
        if (expr is KtIfExpression) {
            val thenNodes = expr.then?.let { parseBranchExpression(it, context) }.orEmpty()
            val elseExpr = expr.`else`
            val location = extractSourceLocation(expr, context.filePath, context.document)

            // Subcase 2A: Single if without else -> elements are conditionally present (isOptional = true)
            if (elseExpr == null) {
                return thenNodes.map { it.asOptional() }
            }

            // Subcase 2B: Binary if-else branching -> mutually exclusive states represented via ChoiceNode
            val elseNodes = parseBranchExpression(elseExpr, context)
            val thenBranch = wrapBranchNodes(thenNodes, location)
            val elseBranch = wrapBranchNodes(elseNodes, location)
            val branches = listOfNotNull(thenBranch, elseBranch)

            return if (branches.isNotEmpty()) {
                listOf(
                    ChoiceNode(
                        branches = branches,
                        isOptional = false,
                        sourceLocation = location
                    )
                )
            } else {
                emptyList()
            }
        }

        // Case 3: Conditional branching via when expression (ChoiceNode mapping)
        if (expr is KtWhenExpression) {
            val branches = mutableListOf<LayoutNode>()
            for (entry in expr.entries) {
                val entryExpr = entry.expression ?: continue
                val entryNodes = parseBranchExpression(entryExpr, context)
                val entryLocation = extractSourceLocation(entry, context.filePath, context.document)
                wrapBranchNodes(entryNodes, entryLocation)?.let { branches.add(it) }
            }
            if (branches.isEmpty()) return emptyList()

            val location = extractSourceLocation(expr, context.filePath, context.document)
            val hasElse = expr.elseExpression != null
            return listOf(
                ChoiceNode(
                    branches = branches,
                    isOptional = !hasElse,
                    sourceLocation = location
                )
            )
        }

        // Case 4: Composable function calls (direct or dot-qualified)
        val call = PsiExpressionUtils.unpackCall(expr)
        if (call != null) {
            return parseCallExpression(call, context)
        }

        // Non-call expressions (e.g. variable assignments) do not produce layout nodes
        return emptyList()
    }

    private fun parseCallExpression(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()

        // Single Template Extraction for standard Kotlin iteration loops (FR-01)
        if (calleeName in LOOP_CALLEE_NAMES) {
            val lambda = PsiExpressionUtils.findLambda(call)
            val body = lambda?.bodyExpression
            return if (body != null) {
                extractNodesFromBlock(body, context)
            } else {
                emptyList()
            }
        }

        // Extract 1-based source code location (line, column) for precise diagnostics
        val location = extractSourceLocation(call, context.filePath, context.document)

        // Dispatch registered composable handlers via O(1) registry lookup (OCP)
        val handler = handlerRegistry.get(calleeName)
        if (handler != null) {
            val nodes = handler.handle(call, location, context)
            val modifierValues = ComposeModifierParser.parse(call, context.localDeclarations)
            return applyModifierToNodes(nodes, modifierValues, location)
        }

        return handleNonPrimitiveCall(calleeName, call, location, context)
    }

    private fun handleNonPrimitiveCall(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        // 1. Check if the call matches a local Composable function in the same source file
        val helperFunction = context.intraFileComposables[calleeName]
        if (helperFunction != null) {
            // Guard against infinite recursion when a Composable references itself
            if (context.inliningStack.contains(calleeName)) {
                return listOf(
                    LeafNode(
                        kind = LeafKind.GENERIC,
                        name = "$calleeName (recursive)",
                        sourceLocation = location
                    )
                )
            }

            // Push callee name onto the inlining stack, extract child nodes, then pop
            context.inliningStack.add(calleeName)
            val inlinedNodes = try {
                extractNodesFromFunctionBody(helperFunction, context)
            } finally {
                context.inliningStack.remove(calleeName)
            }

            val modifierValues = ComposeModifierParser.parse(call, context.localDeclarations)
            return applyModifierToNodes(inlinedNodes, modifierValues, location)
        }

        // 2. PascalCase call outside intra-file map
        if (calleeName.firstOrNull()?.isUpperCase() == true) {
            val lambda = PsiExpressionUtils.findLambda(call)
            if (lambda != null) {
                val body = lambda.bodyExpression
                val children = if (body != null) {
                    extractNodesFromBlock(body, context)
                } else {
                    emptyList()
                }

                val modifierValues = ComposeModifierParser.parse(call, context.localDeclarations)
                val hasVisualStyling = modifierValues.background != null ||
                    modifierValues.border != null ||
                    modifierValues.cornerRadius != null
                val hasPadding = modifierValues.hasPadding

                // If wrapper has visual styles or padding, emit ContainerNode(STACK).
                // If it is a logical/animation wrapper without styling (e.g. AnimatedLoadingContent), unwrap children transparently.
                return if (hasVisualStyling || hasPadding) {
                    val container = ContainerNode(
                        direction = LayoutDirection.STACK,
                        name = calleeName,
                        children = children,
                        sourceLocation = location
                    )
                    applyModifierToNodes(listOf(container), modifierValues, location)
                } else {
                    children
                }
            }

            val leaf = LeafNode(
                kind = LeafKind.GENERIC,
                name = calleeName,
                sourceLocation = location
            )
            val modifierValues = ComposeModifierParser.parse(call, context.localDeclarations)
            return applyModifierToNodes(listOf(leaf), modifierValues, location)
        }

        // 3. Lowercase non-UI function call (e.g. println, remember, Log.d) -> ignore
        return emptyList()
    }

    private fun applyModifierToNodes(
        nodes: List<LayoutNode>,
        modifierValues: ModifierValues,
        callLocation: SourceLocation
    ): List<LayoutNode> {
        if (nodes.isEmpty() || modifierValues.isEmpty) return nodes

        val first = nodes.first()
        val rest = nodes.drop(1)

        // Case 1: Two-Layer Hierarchy for Buttons and Chips with internal padding and outer Modifier.padding
        if (first is ContainerNode && first.name in TWO_LAYER_COMPONENTS && !first.padding.isZero && modifierValues.hasPadding) {
            val styledButton = modifierValues.copy(padding = PaddingValues()).applyTo(first)
            val outerWrapper = ContainerNode(
                direction = LayoutDirection.STACK,
                padding = modifierValues.padding,
                children = listOf(styledButton),
                sourceLocation = callLocation,
                isOptional = first.isOptional
            )
            return listOf(outerWrapper) + rest
        }

        // Case 2: Option 1A - Synthetic Container Wrapping for LeafNode and TextNode with Modifier.padding
        if ((first is LeafNode || first is TextNode) && modifierValues.hasPadding) {
            val styledLeaf = modifierValues.copy(padding = PaddingValues()).applyTo(first)
            val wrapper = ContainerNode(
                direction = LayoutDirection.STACK,
                padding = modifierValues.padding,
                children = listOf(styledLeaf),
                sourceLocation = callLocation,
                isOptional = first.isOptional
            )
            return listOf(wrapper) + rest
        }

        return listOf(modifierValues.applyTo(first)) + rest
    }

    private fun parseBranchExpression(
        branchExpr: KtExpression,
        context: TransformContext
    ): List<LayoutNode> {
        return when (branchExpr) {
            is KtBlockExpression -> extractNodesFromBlock(branchExpr, context)
            else -> parseExpression(branchExpr, context)
        }
    }

    private fun wrapBranchNodes(nodes: List<LayoutNode>, location: SourceLocation?): LayoutNode? {
        return when (nodes.size) {
            0 -> null
            1 -> nodes.first()
            else -> ContainerNode(
                direction = LayoutDirection.STACK,
                children = nodes,
                sourceLocation = location
            )
        }
    }

    private fun LayoutNode.asOptional(): LayoutNode = when (this) {
        is ContainerNode -> copy(isOptional = true)
        is LeafNode -> copy(isOptional = true)
        is TextNode -> copy(isOptional = true)
        is ChoiceNode -> copy(isOptional = true)
    }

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

    private fun foldThemeTokens(node: LayoutNode, themeTokens: ThemeTokensMap): LayoutNode {
        return when (node) {
            is ContainerNode -> {
                val resolvedStyle = foldStyle(node.style, themeTokens)
                val resolvedChildren = node.children.map { foldThemeTokens(it, themeTokens) }
                node.copy(style = resolvedStyle, children = resolvedChildren)
            }
            is TextNode -> {
                val resolvedColor = themeTokens.resolveColor(node.color)
                val resolvedStyle = foldStyle(node.style, themeTokens)
                node.copy(color = resolvedColor, style = resolvedStyle)
            }
            is LeafNode -> {
                val resolvedStyle = foldStyle(node.style, themeTokens)
                node.copy(style = resolvedStyle)
            }
            is ChoiceNode -> {
                val resolvedStyle = foldStyle(node.style, themeTokens)
                val resolvedBranches = node.branches.map { foldThemeTokens(it, themeTokens) }
                node.copy(style = resolvedStyle, branches = resolvedBranches)
            }
        }
    }

    private fun foldStyle(style: StyleProperties, themeTokens: ThemeTokensMap): StyleProperties {
        val resolvedBg = when (val bg = style.background) {
            is BackgroundStyle.Solid -> bg.copy(color = themeTokens.resolveColor(bg.color))
            is BackgroundStyle.Unverified -> bg
            is BackgroundStyle.Gradient -> {
                val resolvedColors = bg.colors.map { themeTokens.resolveColor(it) ?: it }
                bg.copy(colors = resolvedColors)
            }
        }

        val resolvedBorder = style.border?.let { border ->
            border.copy(color = themeTokens.resolveColor(border.color) ?: border.color)
        }

        return style.copy(background = resolvedBg, border = resolvedBorder)
    }
}
