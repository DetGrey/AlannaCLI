package alanna.compose.parser

import alanna.compose.parser.ComposableArgumentBinder.bindKnownArguments
import alanna.compose.parser.ComposableArgumentBinder.bindLambdaSlots
import alanna.compose.parser.ComposableArgumentBinder.bindParameterArguments
import alanna.compose.parser.ComposableInliner.MAX_CROSS_FILE_INLINING_DEPTH
import alanna.compose.parser.handlers.HandlerExtractionUtils
import alanna.compose.parser.modifiers.CallSiteModifierApplier.applyModifierToNodes
import alanna.compose.parser.modifiers.CallSiteModifierApplier.hasVisualStyling
import alanna.compose.parser.modifiers.ComposeModifierParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.psi.ParsedKotlinFile
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import java.nio.file.Path

/**
 * Replaces a call to a project composable with the UI its body draws, e.g. `ProductCard(item)` with the
 * `Card { ... }` inside it. A call whose body cannot be read keeps its content, or becomes a generic leaf.
 */
internal object ComposableInliner {

    /**
     * Maximum cross-file hop depth allowed during Bounded Feature-Level AST inlining (FR-12).
     * Depth 0 is the target screen file; up to 3 external file hops (d <= 3) are expanded.
     */
    internal const val MAX_CROSS_FILE_INLINING_DEPTH: Int = 3

    /**
     * A project composable that is inlined at its call site, with the file it is declared in.
     */
    private data class InlineTarget(
        val calleeName: String,
        val functionKey: String,
        val function: KtNamedFunction,
        val parsedFile: ParsedKotlinFile?,
        val filePath: Path,
        val document: Document?,
        val intraFileComposables: Map<String, KtNamedFunction>,
        val crossFileDepth: Int
    )

    /**
     * Expands a same-file or bounded external composable (see [MAX_CROSS_FILE_INLINING_DEPTH]) with cycle
     * protection and lambda-slot substitution.
     * Falls back to content unwrapping or a generic leaf placeholder when unresolved or beyond the depth limit.
     */
    internal fun handleNonPrimitiveCall(
        calleeName: String,
        receiverName: String?,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        // 1. Direct call matching a local Composable or lazy-scope extension in the same source file
        if (receiverName == null) {
            resolveLocalInlineTarget(calleeName, context)?.let { target ->
                return inlineComposable(target, call, location, context)
            }
        }

        // 2. External or object-scoped composable within Bounded Feature-Level Scope (FR-12)
        val externalResolution = resolveExternalComposable(calleeName, receiverName, call, context)
        if (externalResolution != null) {
            val targetPath = externalResolution.parsedFile.filePath
            val isSameFile = targetPath.toAbsolutePath().normalize() == context.filePath.toAbsolutePath().normalize()
            val nextDepth = if (isSameFile) context.crossFileDepth else context.crossFileDepth + 1
            val resolvedName = externalResolution.function.name ?: calleeName
            val functionKey = if (receiverName != null) "$receiverName.$resolvedName" else resolvedName

            if (nextDepth <= MAX_CROSS_FILE_INLINING_DEPTH) {
                val target = InlineTarget(
                    calleeName = calleeName,
                    functionKey = functionKey,
                    function = externalResolution.function,
                    parsedFile = externalResolution.parsedFile,
                    filePath = targetPath,
                    document = externalResolution.parsedFile.ktFile.viewProvider.document,
                    intraFileComposables = externalResolution.intraFileComposables,
                    crossFileDepth = nextDepth
                )
                return inlineComposable(target, call, location, context)
            }
        }

        // 3. Fallback for unresolved, 3rd-party, or depth-exceeded calls
        return fallbackNonPrimitiveCall(calleeName, call, location, context)
    }

    /**
     * Resolves an external or object-scoped composable through the active [ExternalComposableLookupSession].
     * Skips disk lookups completely when a direct call has already reached [MAX_CROSS_FILE_INLINING_DEPTH].
     */
    private fun resolveExternalComposable(
        calleeName: String,
        receiverName: String?,
        call: KtCallExpression,
        context: TransformContext
    ): ExternalComposableResolution? {
        val lookupSession = context.externalLookupSession ?: return null
        val callingFile = context.parsedFile ?: return null
        if (receiverName == null && context.crossFileDepth >= MAX_CROSS_FILE_INLINING_DEPTH) return null

        val namedArguments = call.valueArguments.mapNotNullTo(HashSet()) { PsiExpressionUtils.extractArgumentName(it) }
        return lookupSession.resolve(
            calleeName = calleeName,
            callingFile = callingFile,
            receiverName = receiverName,
            namedArguments = namedArguments
        ) ?: if (receiverName == null && context.inLazyListScope) {
            lookupSession.resolveLazyScopeExtension(calleeName, callingFile)
        } else null
    }

    private fun resolveLocalInlineTarget(calleeName: String, context: TransformContext): InlineTarget? {
        val helperFunction = context.intraFileComposables[calleeName]
            ?: findLocalLazyScopeExtension(calleeName, context)
            ?: return null
        return InlineTarget(
            calleeName = calleeName,
            functionKey = calleeName,
            function = helperFunction,
            parsedFile = context.parsedFile,
            filePath = context.filePath,
            document = context.document,
            intraFileComposables = context.intraFileComposables,
            crossFileDepth = context.crossFileDepth
        )
    }

    private fun findLocalLazyScopeExtension(calleeName: String, context: TransformContext): KtNamedFunction? {
        if (!context.inLazyListScope) return null
        val ktFile = context.parsedFile?.ktFile ?: return null
        return ktFile.declarations.filterIsInstance<KtNamedFunction>()
            .singleOrNull { it.name == calleeName && isLazyScopeReceiver(it) }
    }

    /** Returns `true` when [function] is an extension on `LazyListScope`, `LazyGridScope`, or `LazyStaggeredGridScope`. */
    internal fun isLazyScopeReceiver(function: KtNamedFunction): Boolean {
        val receiver = function.receiverTypeReference?.text?.substringAfterLast('.') ?: return false
        return receiver in LAZY_SCOPE_RECEIVERS
    }

    private val LAZY_SCOPE_RECEIVERS: Set<String> = setOf(
        "LazyListScope",
        "LazyGridScope",
        "LazyStaggeredGridScope"
    )

    /**
     * Inlines [target] into the IR tree with cycle protection, lambda-slot substitution,
     * and call-site modifier merging.
     */
    private fun inlineComposable(
        target: InlineTarget,
        call: KtCallExpression,
        location: SourceLocation,
        callerContext: TransformContext
    ): List<LayoutNode> {
        val key = InliningKey(
            filePath = target.filePath.toAbsolutePath().normalize(),
            functionKey = target.functionKey
        )
        // Guard against direct or cross-file mutual recursion cycles
        if (callerContext.inliningStack.contains(key)) {
            return listOf(
                LeafNode(
                    kind = LeafKind.GENERIC,
                    name = "${target.calleeName} (recursive)",
                    sourceLocation = location
                )
            )
        }

        val boundSlots = bindLambdaSlots(call, target.function, callerContext)
        val childContext = createCalleeContext(target, call, boundSlots.slots, callerContext)

        callerContext.inliningStack.add(key)
        val inlinedNodes = try {
            extractNodesFromFunctionBody(target.function, childContext)
        } finally {
            callerContext.inliningStack.remove(key)
        }

        // Safety net: preserve caller's trailing lambda children if the wrapper never invoked its slot
        val trailingSlot = boundSlots.trailingSlot
        if (trailingSlot != null && !trailingSlot.isConsumed) {
            return fallbackNonPrimitiveCall(target.calleeName, call, location, callerContext)
        }

        val modifierValues = ComposeModifierParser.parse(call, callerContext)
        val nodes = applyModifierToNodes(inlinedNodes, modifierValues, location)
        val role = NavigationRegion.fromLabel(target.calleeName)
        if (role != null && nodes.size == 1) callerContext.matchHints?.markNavigationRegion(nodes.single(), role)
        return nodes
    }

    /**
     * Creates the context for reading the body of [target]: its own file, declarations and the arguments of [call].
     *
     * @param slots Composable lambdas passed by [call], by parameter name.
     */
    private fun createCalleeContext(
        target: InlineTarget,
        call: KtCallExpression,
        slots: Map<String, LambdaSlot>,
        callerContext: TransformContext
    ): TransformContext {
        val isLazyExtension = isLazyScopeReceiver(target.function)
        return callerContext.copy(
            filePath = target.filePath,
            document = target.document,
            intraFileComposables = target.intraFileComposables,
            localDeclarations = emptyMap(),
            fileDeclarations = extractFileDeclarations(target.function, target.parsedFile, callerContext.externalLookupSession),
            inLazyListScope = callerContext.inLazyListScope && isLazyExtension,
            parsedFile = target.parsedFile,
            crossFileDepth = target.crossFileDepth,
            lambdaSlots = slots,
            boundParameters = bindParameterArguments(call, target.function, callerContext),
            boundValues = bindKnownArguments(call, target.function, callerContext)
        )
    }

    /**
     * Handles PascalCase UI calls that could not be inlined (3rd-party wrappers, unresolved external components,
     * or calls beyond [MAX_CROSS_FILE_INLINING_DEPTH]) and ignores lowercase non-UI calls.
     */
    private fun fallbackNonPrimitiveCall(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        if (calleeName.firstOrNull()?.isUpperCase() == true) {
            // A call with a content lambda or a forwarded slot is a wrapper. Without content it is a leaf, see below.
            val children = extractCallContentNodes(call, context)
            if (children != null) {
                val modifierValues = ComposeModifierParser.parse(call, context)

                // Keep unknown wrappers when they carry visual styling, weight, or concrete dp/token padding.
                // Unstyled wrappers with only unresolved runtime padding (e.g. Scaffold innerPadding) unwrap transparently.
                return if (hasVisualStyling(modifierValues) || modifierValues.hasConcretePadding || modifierValues.weight != IrValue.Absent) {
                    val container = ContainerNode(
                        direction = IrValue.Known(LayoutDirection.STACK),
                        name = calleeName,
                        children = children,
                        sourceLocation = location
                    )
                    applyModifierToNodes(listOf(container), modifierValues, location)
                } else {
                    applyModifierToNodes(children, modifierValues, location)
                }
            }

            val leaf = LeafNode(
                kind = LeafKind.GENERIC,
                name = calleeName,
                sourceLocation = location
            )
            val modifierValues = ComposeModifierParser.parse(call, context)
            return applyModifierToNodes(listOf(leaf), modifierValues, location)
        }

        // Lowercase non-UI function call (e.g. println, remember, Log.d) -> ignore
        return emptyList()
    }

    /**
     * Extracts content child nodes from an inline trailing/named lambda or a forwarded `content` slot.
     * A call without content, e.g. `Chart(data)`, gives `null`. A call with an empty lambda, e.g. `Panel { }`,
     * gives an empty list, so the caller can tell a leaf from an empty container.
     *
     * @param call Composable call expression whose content block or forwarded slot is evaluated.
     * @param context Active transformation context.
     * @return Parsed [LayoutNode] children, or `null` if neither lambda nor slot is present.
     */
    internal fun extractCallContentNodes(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode>? {
        val lambda = PsiExpressionUtils.findLambda(call)
        if (lambda != null) {
            val body = lambda.bodyExpression ?: return emptyList()
            return context.extractNodesFromBlock(body, context)
        }
        return HandlerExtractionUtils.resolveForwardedSlot(call, "content", context)?.evaluate()
    }

    /**
     * Reads the UI produced by a composable with a block body or an expression body.
     */
    internal fun extractNodesFromFunctionBody(
        function: KtNamedFunction,
        context: TransformContext
    ): List<LayoutNode> {
        // Case 1: Standard block body with curly braces: fun MyScreen() { Column { ... } }
        val block = function.bodyBlockExpression
        if (block != null) {
            return context.extractNodesFromBlock(block, context)
        }

        // Case 2: Expression body with assignment: fun MyScreen() = Column { ... }
        val expressionBody = function.bodyExpression
        if (expressionBody != null) {
            return context.parseExpression(expressionBody, context)
        }

        return emptyList()
    }

    /**
     * Collects the named values a composable can read outside its own body: immutable top-level `val`s
     * in its file, e.g. `private val ItemGap = 8.dp`, and immutable values imported from project
     * source. A parameter of [function] hides a value with the same name.
     *
     * @param function Composable whose body is read.
     * @param parsedFile Parsed file of [function], used to follow its imports.
     * @param lookup Session that finds imported values in project source, or `null`.
     * @return Value expressions by name.
     */
    internal fun extractFileDeclarations(
        function: KtNamedFunction,
        parsedFile: ParsedKotlinFile?,
        lookup: ExternalComposableLookupSession?
    ): Map<String, KtExpression> = buildMap {
        if (parsedFile != null && lookup != null) putAll(lookup.resolveImportedValues(parsedFile))
        val parameters = function.valueParameters.mapNotNull { it.name }.toSet()
        parameters.forEach(::remove)
        for (property in function.containingKtFile.declarations.filterIsInstance<KtProperty>()) {
            if (!PsiExpressionUtils.hasFixedValue(property)) continue
            val name = property.name ?: continue
            if (name in parameters) continue
            val initializer = property.initializer ?: continue
            put(name, initializer)
        }
    }
}
