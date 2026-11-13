package alanna.compose.parser

import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.TargetComposableResolution
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.nio.file.Path

/**
 * Transforms a resolved Jetpack Compose AST ([TargetComposableResolution]) into a canonical
 * heterogeneous IR tree ([LayoutNode]) representing layout hierarchy, arrangement, alignment,
 * and precise source locations (FR-01, NFR-03).
 */
class ComposeIrTransformer {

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
            inliningStack = mutableSetOf(resolution.target.name.orEmpty())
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
        // In Compose, UI elements are declared through function calls (KtCallExpression)
        if (expr is KtCallExpression) {
            return parseCallExpression(expr, context)
        }
        // Non-call expressions (e.g. variable assignments, loop headers) do not produce layout nodes
        return emptyList()
    }

    private fun parseCallExpression(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        // calleeExpression is the function identifier AST node being invoked (e.g. "Column", "Text")
        val calleeName = call.calleeExpression?.text ?: return emptyList()
        // Extract 1-based source code location (line, column) for precise diagnostics
        val location = extractSourceLocation(call, context.filePath, context.document)

        //TODO this might be code smell when we add many more options
        return when (calleeName) {
            "Column" -> listOf(parseColumn(call, location, context))
            "Row" -> listOf(parseRow(call, location, context))
            "Box" -> listOf(parseBox(call, location, context))
            "Text" -> listOf(parseText(call, location))
            "Spacer" -> listOf(parseSpacer(location))
            else -> handleNonPrimitiveCall(calleeName, call, location, context)
        }
    }

    private fun parseColumn(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val arrangement = ComposeArrangementParser.parse(call, "verticalArrangement")
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "horizontalAlignment")
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = extractChildren(call, context)

        return ContainerNode(
            direction = LayoutDirection.VERTICAL,
            spacing = arrangement.spacing,
            alignment = alignment,
            children = children,
            sourceLocation = location
        )
    }

    private fun parseRow(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val arrangement = ComposeArrangementParser.parse(call, "horizontalArrangement")
        val counterAlignment = ComposeAlignmentParser.parseCounterAlignment(call, "verticalAlignment")
        val alignment = Alignment(primary = arrangement.alignment, counter = counterAlignment)
        val children = extractChildren(call, context)

        return ContainerNode(
            direction = LayoutDirection.HORIZONTAL,
            spacing = arrangement.spacing,
            alignment = alignment,
            children = children,
            sourceLocation = location
        )
    }

    private fun parseBox(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): ContainerNode {
        val alignment = ComposeAlignmentParser.parseBoxContentAlignment(call)
        val children = extractChildren(call, context)

        return ContainerNode(
            direction = LayoutDirection.STACK,
            alignment = alignment,
            children = children,
            sourceLocation = location
        )
    }

    private fun parseText(
        call: KtCallExpression,
        location: SourceLocation
    ): TextNode {
        // Resolve text argument by named parameter ("text = ...") or positional first argument ("...")
        val textArg = call.valueArguments.find { arg ->
            arg.getArgumentName()?.asName?.asString() == "text"
        } ?: call.valueArguments.firstOrNull()

        // Extract literal string value from the argument expression, stripping enclosing quotes
        val rawText = textArg?.getArgumentExpression()?.text?.removeSurrounding("\"").orEmpty()

        return TextNode(
            text = rawText,
            fontSizeSp = 14f, //TODO temp hardcoded until later task
            sourceLocation = location
        )
    }

    private fun parseSpacer(location: SourceLocation): LeafNode {
        return LeafNode(
            kind = LeafKind.SPACER,
            name = "Spacer",
            sourceLocation = location
        )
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

    private fun extractChildren(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        // Resolve lambda either from trailing lambda syntax 'Column { ... }' or named argument 'Column(content = { ... })'
        val lambda = call.lambdaArguments.firstOrNull()?.getLambdaExpression()
            ?: call.valueArguments.firstNotNullOfOrNull { it.getArgumentExpression() as? KtLambdaExpression }

        // In PSI AST, the lambda body is a KtBlockExpression containing declarative child statements
        val block = lambda?.bodyExpression ?: return emptyList()
        return extractNodesFromBlock(block, context)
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

    private data class TransformContext(
        val filePath: Path,
        val document: Document?,
        val intraFileComposables: Map<String, KtNamedFunction>,
        val inliningStack: MutableSet<String>
    )
}
