package alanna.compose.parser

import alanna.compose.parser.CallSiteModifierApplier.applyModifierToNodes
import alanna.compose.parser.CallSiteModifierApplier.hasVisualStyling
import alanna.compose.parser.CallSiteModifierApplier.unwrapTransparentWrapper
import alanna.compose.parser.ComposableArgumentBinder.bindKnownArguments
import alanna.compose.parser.ComposableArgumentBinder.bindLambdaSlots
import alanna.compose.parser.ComposableArgumentBinder.bindParameterArguments
import alanna.compose.parser.ComposableArgumentBinder.resolveBoundArgumentExpression
import alanna.compose.parser.ComposeIrTransformer.Companion.MAX_CROSS_FILE_INLINING_DEPTH
import alanna.compose.parser.RepeatNodeFactory.createRepeatNode
import alanna.compose.parser.RepeatNodeFactory.extractItemsCount
import alanna.compose.parser.RepeatNodeFactory.extractRepeatCount
import alanna.compose.parser.ThemeTokenFolding.foldThemeTokens
import alanna.compose.parser.handlers.ComposableHandlerRegistry
import alanna.compose.parser.handlers.HandlerExtractionUtils
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.TargetComposableResolution
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.NavigationRegion
import alanna.core.ir.SourceLocation
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.markOptional
import kotlinx.serialization.json.JsonNull
import org.jetbrains.kotlin.com.intellij.openapi.editor.Document
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.diagnostics.PsiDiagnosticUtils
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenCondition
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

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
    private val themeParser: ComposeThemeParser = ComposeThemeParser(),
    private val externalComposableResolver: ExternalComposableResolver? = null
) {

    companion object {
        /**
         * Maximum cross-file hop depth allowed during Bounded Feature-Level AST inlining (FR-12).
         * Depth 0 is the target screen file; up to 3 external file hops (d <= 3) are expanded.
         */
        internal const val MAX_CROSS_FILE_INLINING_DEPTH: Int = 3

        private val LOOP_CALLEE_NAMES: Set<String> = setOf("forEach", "forEachIndexed", "repeat")
        private val LAZY_ITEM_CALLEE_NAMES: Set<String> = setOf("item", "items", "itemsIndexed")
        private val SAFE_LOOP_CALLEE_NAMES: Set<String> = setOf("forEach", "forEachIndexed")
        private val TRANSPARENT_RUNTIME_WRAPPERS: Set<String> = setOf("key")
        private val TRANSPARENT_ANIMATION_WRAPPERS: Set<String> = setOf("AnimatedContent", "Crossfade", "AnimatedVisibility")
        // Standard Kotlin loading flag names such as `isLoading`, `uiState.isRecipesLoading`, or `loading`.
        private val LOADING_CONDITION_REGEX: Regex = Regex("""(?i)(?:[A-Za-z0-9_?.]+\.)?(?:is[A-Za-z0-9_]*Loading|loading)""")
    }

    /**
     * Theme tokens and text styles read from the theme files of the previous run.
     */
    private data class CachedThemeSnapshot(
        val relevantFiles: List<KtFile>,
        val material3: Material3Defaults,
        val themeTokens: ThemeTokensMap,
        val typographyStyles: Map<String, ComposeTextStyle>
    )

    /**
     * Parsed entries of one `strings.xml` file with its last modification time.
     */
    private data class CachedStringResourceFile(
        val lastModified: FileTime?,
        val entries: Map<String, String>
    )

    @Volatile
    private var lastThemeSnapshot: CachedThemeSnapshot? = null

    private val stringResourceCache = ConcurrentHashMap<Path, CachedStringResourceFile>()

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
            resolveThemeAndTypography(themeFiles, material3)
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
        val stringResources = resolveStringResources(parsedFile.filePath, projectRoot, onResourceRead)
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
     * Collects the named values a composable can read outside its own body: immutable top-level `val`s
     * in its file, e.g. `private val ItemGap = 8.dp`, and immutable values imported from project
     * source. A parameter of [function] hides a value with the same name.
     *
     * @param function Composable whose body is read.
     * @param parsedFile Parsed file of [function], used to follow its imports.
     * @param lookup Session that finds imported values in project source, or `null`.
     * @return Value expressions by name.
     */
    private fun extractFileDeclarations(
        function: KtNamedFunction,
        parsedFile: ParsedKotlinFile?,
        lookup: ExternalComposableLookupSession?
    ): Map<String, KtExpression> = buildMap {
        if (parsedFile != null && lookup != null) putAll(lookup.resolveImportedValues(parsedFile))
        val parameters = function.valueParameters.mapNotNull { it.name }.toSet()
        parameters.forEach(::remove)
        for (property in function.containingKtFile.declarations.filterIsInstance<KtProperty>()) {
            if (property.isVar || property.getter != null) continue
            val name = property.name ?: continue
            if (name in parameters) continue
            val initializer = property.initializer ?: continue
            put(name, initializer)
        }
    }

    /**
     * Reads the UI produced by a composable with a block body or an expression body.
     */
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

    /**
     * Makes the block's property initializers available to its parser and reads its UI in source order.
     */
    private fun extractNodesFromBlock(
        block: KtBlockExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val statements = block.statements
        val blockDeclarations = statements.filterIsInstance<KtProperty>().mapNotNull { prop ->
            if (prop.isVar || prop.getter != null) return@mapNotNull null
            val name = prop.name ?: return@mapNotNull null
            val init = prop.initializer ?: return@mapNotNull null
            name to init
        }.toMap()

        val activeContext = if (blockDeclarations.isNotEmpty()) {
            context.copy(localDeclarations = context.localDeclarations + blockDeclarations)
        } else {
            context
        }

        return extractStatements(block, statements, 0, activeContext)
    }

    /**
     * Reads statements starting at `startIndex` until control leaves the block.
     * A guard that returns creates a choice between the guard branch and the remaining statements.
     */
    private fun extractStatements(
        block: KtBlockExpression,
        statements: List<KtExpression>,
        startIndex: Int,
        context: TransformContext
    ): List<LayoutNode> = buildList {
        for (index in startIndex until statements.size) {
            val statement = statements[index]
            // An unconditional return makes the rest of this block unreachable.
            if (statement is KtReturnExpression && isReturnFromBlock(statement, block)) break

            // Handle guards that end the current block before parsing ordinary conditionals.
            if (statement is KtIfExpression && statement.`else` == null) {
                val then = statement.then
                val lastStatement = if (then is KtBlockExpression) then.statements.lastOrNull() else then
                if (then != null && lastStatement is KtReturnExpression && isReturnFromBlock(lastStatement, block)) {
                    // Only a proven guard can remove one of the alternatives.
                    val guard = StaticValues.resolveCondition(statement.condition, context)
                    if (guard == false) continue
                    val exitNodes = parseBranchExpression(then, context)
                    if (guard == true) {
                        addAll(exitNodes)
                        break
                    }
                    val continuation = extractStatements(block, statements, index + 1, context)
                    val (thenIsLoading, elseIsLoading) = classifyIfLoadingBranches(statement.condition)
                    addAll(
                        createChoiceFromBranches(
                            statement,
                            listOf(
                                ChoiceBranch(exitNodes, isLoading = thenIsLoading),
                                ChoiceBranch(continuation, isLoading = elseIsLoading)
                            ),
                            context
                        )
                    )
                    break
                }
            }

            // Append ordinary statements in source order, including UI before any guard.
            addAll(parseExpression(statement, context))
        }
    }

    /**
     * Checks whether a return exits this function or lambda body.
     * For a lambda, checks the explicit label or the enclosing call's implicit label.
     */
    private fun isReturnFromBlock(returnExpr: KtReturnExpression, block: KtBlockExpression): Boolean {
        val label = returnExpr.getLabelName()
        val owner = block.parent
        // An unlabeled return exits a function body.
        if (owner is KtNamedFunction) return label == null
        // A local return from a lambda must target a label.
        if (owner !is KtFunctionLiteral || label == null) return false

        var lambda: KtExpression = owner.parent as? KtLambdaExpression ?: return false
        // Skip syntax wrappers to find the lambda's label or argument.
        while (lambda.parent is KtParenthesizedExpression || lambda.parent is KtAnnotatedExpression) {
            lambda = lambda.parent as KtExpression
        }
        // An explicit lambda label controls which return matches this block.
        val explicitLabel = lambda.parent as? KtLabeledExpression
        if (explicitLabel != null) return explicitLabel.name == label

        // A lambda argument can use its directly enclosing call name as an implicit return label.
        val argument = lambda.parent as? KtValueArgument ?: return false
        val parent = argument.parent
        val call = (if (parent is KtValueArgumentList) parent.parent else parent) as? KtCallExpression
        return PsiExpressionUtils.extractIdentifierName(call) == label
    }

    /**
     * Turns an expression into the UI nodes it can emit.
     * Handles calls, loops, conditional branches, and safe calls that use `let`.
     */
    private fun parseExpression(
        expr: KtExpression,
        context: TransformContext
    ): List<LayoutNode> {
        // Unwrap annotations on composable calls (e.g. `@Suppress("DEPRECATION") TabRow(...)`).
        if (expr is KtAnnotatedExpression) {
            return expr.baseExpression?.let { parseExpression(it, context) }.orEmpty()
        }

        // Case 1: For-in collection loop (Single Template Extraction jf. FR-01)
        if (expr is KtForExpression) {
            val bodyNodes = when (val body = expr.body) {
                is KtBlockExpression -> extractNodesFromBlock(body, context)
                is KtExpression -> parseExpression(body, context)
                else -> emptyList()
            }
            val location = extractSourceLocation(expr, context.filePath, context.document)
            return createRepeatNode(bodyNodes, IrValue.Unknown("Dynamic collection size"), location)
        }

        // Case 2: Conditional branching via an if expression.
        if (expr is KtIfExpression) {
            val condition = StaticValues.resolveCondition(expr.condition, context)
            if (condition != null) {
                val branch = if (condition) expr.then else expr.`else`
                return branch?.let { parseBranchExpression(it, context) }.orEmpty()
            }
            val thenNodes = expr.then?.let { parseBranchExpression(it, context) }.orEmpty()
            val (thenIsLoading, elseIsLoading) = classifyIfLoadingBranches(expr.condition)
            // Without else, one node is optional and multiple nodes share a choice with an empty alternative.
            val elseExpr = expr.`else` ?: return wrapInConditionalNodes(expr, thenNodes, context, isLoading = thenIsLoading)
            // With else, preserve both mutually exclusive alternatives, including an empty branch.
            return createChoiceFromBranches(
                expr,
                listOf(
                    ChoiceBranch(thenNodes, isLoading = thenIsLoading),
                    ChoiceBranch(parseBranchExpression(elseExpr, context), isLoading = elseIsLoading)
                ),
                context
            )
        }

        // Case 3: Preserve each when entry as a separate choice branch, including entries that emit no UI.
        if (expr is KtWhenExpression) {
            val selected = selectKnownWhenEntry(expr, context)
            if (selected != null) return selected.expression?.let { parseBranchExpression(it, context) }.orEmpty()
            val branches = expr.entries.map { entry ->
                ChoiceBranch(
                    nodes = entry.expression?.let { parseBranchExpression(it, context) }.orEmpty(),
                    isLoading = entry.conditions.any(::isLoadingWhenCondition)
                )
            }
            // Without else, the choice may be absent when no entry matches.
            return createChoiceFromBranches(expr, branches, context, isOptional = expr.elseExpression == null)
        }

        // Case 4: Safe-call `let` or nullable composable slot invocation (e.g. `subtitle?.invoke()`).
        if (expr is KtSafeQualifiedExpression) {
            if (StaticValues.resolve(expr.receiverExpression, context) == JsonNull) return emptyList()
            val call = expr.selectorExpression as? KtCallExpression ?: return emptyList()
            val selectorName = PsiExpressionUtils.extractIdentifierName(call)
            if (selectorName == "invoke") {
                val receiverName = (expr.receiverExpression as? KtNameReferenceExpression)?.getReferencedName()
                val slot = if (receiverName != null) context.lambdaSlots[receiverName] else null
                if (slot != null) {
                    return wrapInConditionalNodes(expr, evaluateLambdaSlot(slot), slot.callerContext)
                }
                return emptyList()
            }
            // Safe-call loops (e.g. `items?.forEach { ... }`) produce an optional RepeatNode.
            if (selectorName in SAFE_LOOP_CALLEE_NAMES) {
                val body = PsiExpressionUtils.findLambda(call)?.bodyExpression ?: return emptyList()
                val location = extractSourceLocation(call, context.filePath, context.document)
                return createRepeatNode(
                    nodes = extractNodesFromBlock(body, context),
                    count = IrValue.Unknown("Dynamic collection size"),
                    location = location
                ).map { it.markOptional() }
            }
            // Other safe-call selectors are outside the supported UI pattern.
            if (selectorName != "let") return emptyList()
            val body = PsiExpressionUtils.findLambda(call)?.bodyExpression ?: return emptyList()
            return wrapInConditionalNodes(expr, extractNodesFromBlock(body, context), context)
        }

        // Case 5: Composable function calls (direct or dot-qualified)
        val call = PsiExpressionUtils.extractCallExpression(expr)
        if (call != null) {
            return parseCallExpression(call, context)
        }

        // Non-call expressions (e.g. variable assignments) do not produce layout nodes
        return emptyList()
    }

    /**
     * Selects the `when` entry that runs, when the code proves it. Each entry is checked in order, so
     * an entry is only selected when every condition before it is known to be false, e.g.
     * `when (mode) { Mode.Edit -> ...; else -> ... }` after `mode = Mode.Edit`.
     *
     * @param expression The `when` expression.
     * @param context Context holding the values known in the code.
     * @return The entry that runs, or `null` when a condition before it is not known.
     */
    private fun selectKnownWhenEntry(
        expression: KtWhenExpression,
        context: TransformContext
    ): KtWhenEntry? {
        val subjectExpression = expression.subjectExpression
        val subject = if (subjectExpression == null) null
            else StaticValues.resolve(subjectExpression, context) ?: return null
        for (entry in expression.entries) {
            if (entry.isElse) return entry
            for (condition in entry.conditions) {
                val value = (condition as? KtWhenConditionWithExpression)?.expression ?: return null
                val matches = if (subject == null) StaticValues.resolveCondition(value, context)
                    else StaticValues.resolve(value, context)?.let { it == subject }
                if (matches == null) return null
                if (matches) return entry
            }
        }
        return null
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
            return evaluateLambdaSlot(boundSlot)
        }

        // Single Template Extraction for LazyListScope DSL declarations (item, items, itemsIndexed)
        if (context.inLazyListScope && calleeName in LAZY_ITEM_CALLEE_NAMES) {
            val lambda = PsiExpressionUtils.findLambda(call)
            val body = lambda?.bodyExpression ?: return emptyList()
            val itemContext = context.copy(inLazyListScope = false)
            if (calleeName == "item") return extractNodesFromBlock(body, itemContext)
            val nodes = extractNodesFromBlock(body, itemContext)
            val location = extractSourceLocation(call, context.filePath, context.document)
            val count = extractItemsCount(call, context.effectiveDeclarations)
            return createRepeatNode(nodes, count, location)
        }

        // Single Template Extraction for standard Kotlin iteration loops (FR-01)
        if (calleeName in LOOP_CALLEE_NAMES) {
            val lambda = PsiExpressionUtils.findLambda(call)
            val body = lambda?.bodyExpression
            val receiver = (call.parent as? KtDotQualifiedExpression)?.receiverExpression
            val nodes = if (body != null) {
                extractNodesFromBlock(body, context)
            } else {
                emptyList()
            }
            val location = extractSourceLocation(call, context.filePath, context.document)
            val count = if (calleeName == "repeat") {
                extractRepeatCount(call, context.effectiveDeclarations)
            } else {
                // `MyEnum.entries.forEach { ... }` repeats once per declared constant.
                StaticValues.enumEntryCount(receiver, context)?.let { IrValue.Known(it) }
                    ?: IrValue.Unknown("Dynamic collection size")
            }
            return createRepeatNode(nodes, count, location)
        }

        // Runtime wrappers such as `key(item.id) { ... }` do not introduce a layout node.
        if (calleeName in TRANSPARENT_RUNTIME_WRAPPERS) {
            return extractCallContentNodes(call, context)
        }

        // Extract 1-based source code location (line, column) for precise diagnostics
        val location = extractSourceLocation(call, context.filePath, context.document)

        if (calleeName in TRANSPARENT_ANIMATION_WRAPPERS) {
            return parseAnimationWrapper(calleeName, call, location, context)
        }

        // Dispatch registered composable handlers via O(1) registry lookup (OCP)
        // A name with its receiver, e.g. `ExposedDropdownMenuDefaults.TrailingIcon`, goes before the plain name.
        val qualifiedHandler = if (receiverName != null) handlerRegistry["$receiverName.$calleeName"] else null
        val handler = qualifiedHandler ?: handlerRegistry[calleeName]
        if (handler != null) {
            val nodes = handler.handle(call, location, context)
            val modifierValues = ComposeModifierParser.parse(call, context)
            return applyModifierToNodes(nodes, modifierValues, location)
        }

        return handleNonPrimitiveCall(calleeName, receiverName, call, location, context)
    }

    /** Extracts animation content once, retaining an empty alternative for dynamic visibility. */
    private fun parseAnimationWrapper(
        calleeName: String,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        val visibility = if (calleeName == "AnimatedVisibility") resolveAnimationVisibility(call, context) else true
        if (visibility == false) return emptyList()
        val children = extractCallContentNodes(call, context)
        if (children.isEmpty() && PsiExpressionUtils.findLambda(call) == null &&
            HandlerExtractionUtils.resolveForwardedSlot(call, "content", context) == null
        ) {
            return emptyList()
        }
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
        val resolved = resolveBoundArgumentExpression(visible, context.effectiveDeclarations) as? KtConstantExpression
        return resolved?.text?.toBooleanStrictOrNull()
    }

    /**
     * Expands a same-file or bounded external composable (d <= 2) with cycle protection and lambda-slot substitution.
     * Falls back to content unwrapping or a generic leaf placeholder when unresolved or beyond the depth limit.
     */
    private fun handleNonPrimitiveCall(
        calleeName: String,
        receiverName: String?,
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode> {
        // 1. Direct call matching a local Composable function in the same source file (does not consume cross-file depth)
        if (receiverName == null) {
            val helperFunction = context.intraFileComposables[calleeName]
            if (helperFunction != null) {
                val target = InlineTarget(
                    calleeName = calleeName,
                    functionKey = calleeName,
                    function = helperFunction,
                    parsedFile = context.parsedFile,
                    filePath = context.filePath,
                    document = context.document,
                    intraFileComposables = context.intraFileComposables,
                    crossFileDepth = context.crossFileDepth
                )
                return inlineComposable(target, call, location, context)
            }
        }

        // 2. External or object-scoped composable within Bounded Feature-Level Scope (d <= 2, FR-12)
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
        )
    }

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
        val boundParams = bindParameterArguments(call, target.function, callerContext)
        val isLazyExtension = target.function.receiverTypeReference?.text?.contains("LazyListScope") == true
        val childContext = callerContext.copy(
            filePath = target.filePath,
            document = target.document,
            intraFileComposables = target.intraFileComposables,
            localDeclarations = emptyMap(),
            fileDeclarations = extractFileDeclarations(target.function, target.parsedFile, callerContext.externalLookupSession),
            inLazyListScope = callerContext.inLazyListScope && isLazyExtension,
            parsedFile = target.parsedFile,
            crossFileDepth = target.crossFileDepth,
            lambdaSlots = boundSlots.slots,
            boundParameters = boundParams,
            boundValues = bindKnownArguments(call, target.function, callerContext)
        )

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
            val lambda = PsiExpressionUtils.findLambda(call)
            val forwardedSlot = if (lambda == null) {
                HandlerExtractionUtils.resolveForwardedSlot(call, "content", context)
            } else {
                null
            }
            if (lambda != null || forwardedSlot != null) {
                val children = if (lambda != null) {
                    val body = lambda.bodyExpression
                    if (body != null) extractNodesFromBlock(body, context) else emptyList()
                } else {
                    forwardedSlot!!.markConsumed()
                    extractNodesFromBlock(forwardedSlot.body, forwardedSlot.callerContext)
                }

                val modifierValues = ComposeModifierParser.parse(call, context)

                // Keep unknown wrappers when they carry visual styling, weight, or concrete dp/token padding.
                // Unstyled wrappers with only unresolved runtime padding (e.g. Scaffold innerPadding) unwrap transparently.
                return if (hasVisualStyling(modifierValues) || modifierValues.hasConcretePadding || modifierValues.weight != null) {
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
     *
     * @param call Composable call expression whose content block or forwarded slot is evaluated.
     * @param context Active transformation context.
     * @return Parsed [LayoutNode] children, or an empty list if neither lambda nor slot is present.
     */
    private fun extractCallContentNodes(
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val inlineBody = PsiExpressionUtils.findLambda(call)?.bodyExpression
        if (inlineBody != null) {
            return extractNodesFromBlock(inlineBody, context)
        }
        val slot = HandlerExtractionUtils.resolveForwardedSlot(call, "content", context) ?: return emptyList()
        slot.markConsumed()
        return extractNodesFromBlock(slot.body, slot.callerContext)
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
     * Evaluates a bound [LambdaSlot] inside its original caller context and marks it as consumed.
     */
    private fun evaluateLambdaSlot(slot: LambdaSlot): List<LayoutNode> {
        slot.markConsumed()
        return extractNodesFromBlock(slot.body, slot.callerContext)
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

    private fun wrapInConditionalNodes(
        expression: KtExpression,
        nodes: List<LayoutNode>,
        context: TransformContext,
        isLoading: Boolean = false
    ): List<LayoutNode> = when (nodes.size) {
        0 -> emptyList()
        1 -> {
            val node = nodes.single()
            // The optional copy keeps the roles marked on the node, e.g. the bottom bar in
            // `if (showBar) CatalogBottomBar()`, which is matched with a design "Tab Bar".
            listOf(node.markOptional().also { context.matchHints?.replaceNode(node, it) })
        }
        else -> createChoiceFromBranches(
            expression,
            listOf(ChoiceBranch(nodes, isLoading = isLoading), ChoiceBranch(emptyList())),
            context
        )
    }

    /**
     * Creates a [ChoiceNode] from pre-built [ChoiceBranch] entries, preserving branch metadata such
     * as `isLoading`. Returns empty when every branch emits no UI nodes.
     */
    private fun createChoiceFromBranches(
        expression: KtExpression,
        branches: List<ChoiceBranch>,
        context: TransformContext,
        isOptional: Boolean = false
    ): List<LayoutNode> {
        if (branches.all { it.nodes.isEmpty() }) return emptyList()
        return listOf(
            ChoiceNode(
                branches = branches,
                sourceLocation = extractSourceLocation(expression, context.filePath, context.document),
                isOptional = isOptional
            )
        )
    }

    /**
     * Classifies whether the `then` or `else` branch of an `if` represents a loading state based on
     * standard Kotlin naming (e.g. `if (uiState.isLoading)` or `if (!isLoading)`).
     */
    private fun classifyIfLoadingBranches(condition: KtExpression?): Pair<Boolean, Boolean> {
        val unwrapped = condition?.let(KtPsiUtil::deparenthesize) ?: return false to false
        if (unwrapped is KtPrefixExpression && unwrapped.operationReference.text == "!") {
            return false to isPositiveLoadingCondition(unwrapped.baseExpression)
        }
        return isPositiveLoadingCondition(unwrapped) to false
    }

    /** Checks whether a `when` branch condition matches a loading state (e.g. `is UiState.Loading`). */
    private fun isLoadingWhenCondition(condition: KtWhenCondition): Boolean = when (condition) {
        is KtWhenConditionIsPattern -> !condition.isNegated && matchesLoadingTypeName(condition.typeReference?.text)
        is KtWhenConditionWithExpression -> isPositiveLoadingCondition(condition.expression)
        else -> false
    }

    private fun isPositiveLoadingCondition(expr: KtExpression?): Boolean {
        val unwrapped = expr?.let(KtPsiUtil::deparenthesize) ?: return false
        if (unwrapped is KtIsExpression) {
            return !unwrapped.isNegated && matchesLoadingTypeName(unwrapped.typeReference?.text)
        }
        return LOADING_CONDITION_REGEX.matches(unwrapped.text.trim())
    }

    private fun matchesLoadingTypeName(typeText: String?): Boolean {
        if (typeText.isNullOrBlank()) return false
        val simpleName = typeText.substringBefore('<').substringAfterLast('.').trim()
        return simpleName.endsWith("Loading")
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

    /**
     * Locates and parses default Android resource XML files relevant to [sourceFilePath], caching
     * individual parsed files by last-modified timestamp so warm `--watch` cycles stay fast.
     */
    private fun resolveStringResources(
        sourceFilePath: Path,
        projectRoot: Path?,
        onResourceRead: ((Path) -> Unit)?
    ): Map<String, String> {
        val resourceFiles = ProjectSourceLocator.candidateStringResourceFiles(sourceFilePath, projectRoot)
        if (resourceFiles.isEmpty()) return emptyMap()

        val merged = LinkedHashMap<String, String>()
        for (resourceFile in resourceFiles) {
            onResourceRead?.invoke(resourceFile)
            val entries = readCachedStringResourceFile(resourceFile)
            for ((key, value) in entries) {
                merged.putIfAbsent(key, value)
            }
        }
        return merged
    }

    /**
     * Returns parsed entries for [resourceFile], reusing the cached map while the file timestamp matches.
     */
    private fun readCachedStringResourceFile(resourceFile: Path): Map<String, String> {
        val modified = runCatching { Files.getLastModifiedTime(resourceFile) }.getOrNull()
        val cached = stringResourceCache[resourceFile]
        if (cached != null && cached.lastModified == modified) {
            return cached.entries
        }
        val parsed = AndroidStringResourceParser.parseFile(resourceFile)
        stringResourceCache[resourceFile] = CachedStringResourceFile(lastModified = modified, entries = parsed)
        return parsed
    }

    /**
     * Reads theme tokens and text styles from the theme files that can hold them, with the default
     * shapes and type scale of [material3] for what the theme does not define. Reuses the previous
     * result when the same files and Material 3 version are passed again.
     */
    private fun resolveThemeAndTypography(
        themeFiles: List<KtFile>,
        material3: Material3Defaults
    ): Pair<ThemeTokensMap, Map<String, ComposeTextStyle>> {
        val relevantFiles = themeFiles.filter { ktFile ->
            val contents = ktFile.viewProvider.contents
            ComposeThemeParser.shouldInspectThemeFile(contents) ||
                contents.contains("FontFamily") ||
                (contents.contains("MaterialTheme") && contents.contains("typography"))
        }
        val cached = lastThemeSnapshot
        if (cached != null && cached.material3 == material3 && matchesByIdentity(cached.relevantFiles, relevantFiles)) {
            return cached.themeTokens to cached.typographyStyles
        }

        val parsedTokens = themeParser.parse(relevantFiles, material3)
        val parsedTypography = parseThemeTypography(themeFiles, parsedTokens, material3)
        lastThemeSnapshot = CachedThemeSnapshot(
            relevantFiles = relevantFiles,
            material3 = material3,
            themeTokens = parsedTokens,
            typographyStyles = parsedTypography
        )
        return parsedTokens to parsedTypography
    }

    private fun matchesByIdentity(first: List<KtFile>, second: List<KtFile>): Boolean {
        if (first.size != second.size) return false
        for (index in first.indices) {
            if (first[index] !== second[index]) return false
        }
        return true
    }
}
