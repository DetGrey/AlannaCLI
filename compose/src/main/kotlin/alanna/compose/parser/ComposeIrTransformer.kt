package alanna.compose.parser

import alanna.compose.parser.handlers.ComposableHandlerRegistry
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.TargetComposableResolution
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.nio.file.Path

/**
 * Transforms a resolved Jetpack Compose AST ([TargetComposableResolution]) into a canonical
 * heterogeneous IR tree ([LayoutNode]) representing layout hierarchy, arrangement, alignment,
 * and precise source locations (FR-01, NFR-03).
 *
 * Uses a [ComposableHandlerRegistry] to dispatch known UI primitives to modular [alanna.compose.parser.handlers.ComposableCallHandler]
 * strategies, satisfying the Open-Closed Principle (OCP).
 */
class ComposeIrTransformer(
    private val handlerRegistry: ComposableHandlerRegistry = ComposableHandlerRegistry()
) {

    /**
     * Transforms the target Composable from [parsedFile] into a canonical [LayoutNode] hierarchy.
     *
     * @param parsedFile The parsed source file containing the AST and filesystem path.
     * @param resolution The resolution containing the primary target and intra-file function lookup table.
     * @return The root [LayoutNode] of the extracted layout tree.
     */
    fun transform(
        parsedFile: ParsedKotlinFile,
        resolution: TargetComposableResolution
    ): LayoutNode {
        // Retrieve the IntelliJ Document to enable character offset to line/column translation
        val document = parsedFile.ktFile.viewProvider.document
        // Build transformation context containing file path, document, intra-file lookup table, and recursion guard
        val context = TransformContext(
            filePath = parsedFile.filePath,
            document = document,
            intraFileComposables = resolution.intraFileComposables,
            inliningStack = mutableSetOf(resolution.target.name.orEmpty()),
            extractNodesFromBlock = ::extractNodesFromBlock,
            parseExpression = ::parseExpression,
            extractSourceLocation = { elem, ctx -> extractSourceLocation(elem, ctx.filePath, ctx.document) }
        )

        val targetFunction = resolution.target
        // Extract all UI layout nodes declared directly inside the target Composable's body
        val bodyNodes = extractNodesFromFunctionBody(targetFunction, context)

        // If target function directly contains a single container/node, treat it as the root.
        // Otherwise, wrap multiple top-level declarations in a synthetic vertical ContainerNode.
        return if (bodyNodes.size == 1) {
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
        val nodes = mutableListOf<LayoutNode>()
        // In PSI AST, statements inside a block are child KtExpression nodes (e.g. calls, assignments)
        for (statement in block.statements) {
            nodes.addAll(parseExpression(statement, context))
        }
        return nodes
    }

    private fun parseExpression(
        expr: KtExpression,
        context: TransformContext
    ): List<LayoutNode> {
        // In Compose, UI elements are declared through function calls (direct or dot-qualified)
        val call = PsiExpressionUtils.unpackCall(expr)
        if (call != null) {
            return parseCallExpression(call, context)
        }
        // Non-call expressions (e.g. variable assignments, loop headers) do not produce layout nodes
        return emptyList()
    }

    private fun parseCallExpression(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val calleeName = PsiExpressionUtils.unpackName(call) ?: return emptyList()
        // Extract 1-based source code location (line, column) for precise diagnostics
        val location = extractSourceLocation(call, context.filePath, context.document)

        // Dispatch registered composable handlers via O(1) registry lookup (OCP)
        val handler = handlerRegistry.get(calleeName)
        val nodes = handler?.handle(call, location, context)
            ?: handleNonPrimitiveCall(calleeName, call, location, context)

        // Extract and merge modifiers (padding, dimensional constraints, styling) into primary layout node
        val modifierValues = ComposeModifierParser.parse(call)
        return if (modifierValues.isEmpty || nodes.isEmpty()) {
            nodes
        } else {
            listOf(modifierValues.applyTo(nodes.first())) + nodes.drop(1)
        }
    }

    private fun handleNonPrimitiveCall(
        calleeName: String,
        call: KtCallExpression, //TODO needed for later task so keep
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
            return inlinedNodes
        }

        // 2. PascalCase call outside intra-file map is treated as an external custom component (opaque leaf)
        if (calleeName.firstOrNull()?.isUpperCase() == true) {
            return listOf(
                LeafNode(
                    kind = LeafKind.GENERIC,
                    name = calleeName,
                    sourceLocation = location
                )
            )
        }

        // 3. Lowercase non-UI function call (e.g. println, remember, Log.d) -> ignore
        return emptyList()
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
}
