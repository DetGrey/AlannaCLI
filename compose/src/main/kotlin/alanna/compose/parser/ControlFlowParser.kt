package alanna.compose.parser

import alanna.compose.parser.LoadingConditions.classifyIfLoadingBranches
import alanna.compose.parser.LoadingConditions.isLoadingWhenCondition
import alanna.compose.parser.RepeatNodeFactory.createRepeatNode
import alanna.compose.parser.RepeatNodeFactory.extractItemsCount
import alanna.compose.parser.RepeatNodeFactory.extractRepeatCount
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.parser.values.StaticValues
import alanna.core.ir.ChoiceBranch
import alanna.core.ir.ChoiceNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutNode
import alanna.core.ir.markOptional
import kotlinx.serialization.json.JsonNull
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * Reads the statements of a composable body and the control flow between them: blocks, `if`, `when`, loops and
 * safe calls. Branches become a [ChoiceNode] and loops a repeat. Calls to composables are read through
 * [TransformContext.parseExpression].
 */
internal object ControlFlowParser {

    private val SAFE_LOOP_CALLEE_NAMES: Set<String> = setOf("forEach", "forEachIndexed")

    /**
     * Makes the block's property initializers available to its parser and reads its UI in source order.
     */
    internal fun extractNodesFromBlock(
        block: KtBlockExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val statements = block.statements
        val blockDeclarations = statements.filterIsInstance<KtProperty>().mapNotNull { prop ->
            if (!PsiExpressionUtils.hasFixedValue(prop)) return@mapNotNull null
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
            val guardExit = findGuardExit(statement, block)
            if (statement is KtIfExpression && guardExit != null) {
                // Only a proven guard can remove one of the alternatives.
                val guard = StaticValues.resolveCondition(statement.condition, context)
                if (guard == false) continue
                val exitNodes = parseBranchExpression(guardExit, context)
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

            // Append ordinary statements in source order, including UI before any guard.
            addAll(context.parseExpression(statement, context))
        }
    }

    /**
     * Returns the branch of a guard that ends [block], e.g. `return` in `if (items.isEmpty()) return` or the
     * whole block in `if (isLoading) { Spinner(); return }`. Other statements give `null`.
     */
    private fun findGuardExit(statement: KtExpression, block: KtBlockExpression): KtExpression? {
        if (statement !is KtIfExpression || statement.`else` != null) return null
        val then = statement.then ?: return null
        val lastStatement = if (then is KtBlockExpression) then.statements.lastOrNull() else then
        return then.takeIf { lastStatement is KtReturnExpression && isReturnFromBlock(lastStatement, block) }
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
     * Reads the body of `for (item in items) { ... }` as the template of a repeat (Single Template Extraction, FR-01).
     */
    internal fun parseForLoop(expr: KtForExpression, context: TransformContext): List<LayoutNode> {
        val bodyNodes = when (val body = expr.body) {
            is KtBlockExpression -> extractNodesFromBlock(body, context)
            is KtExpression -> context.parseExpression(body, context)
            else -> emptyList()
        }
        val location = context.extractSourceLocation(expr, context)
        return createRepeatNode(bodyNodes, IrValue.Unknown("Dynamic collection size"), location)
    }

    /**
     * Reads a lazy list entry: `item { ... }` as its content, and `items(list) { ... }` or
     * `itemsIndexed(list) { ... }` as the template of a repeat.
     */
    internal fun parseLazyItemCall(
        calleeName: String,
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val body = PsiExpressionUtils.findLambda(call)?.bodyExpression ?: return emptyList()
        val nodes = extractNodesFromBlock(body, context.copy(inLazyListScope = false))
        if (calleeName == "item") return nodes
        val count = extractItemsCount(call, context.effectiveDeclarations)
        return createRepeatNode(nodes, count, context.extractSourceLocation(call, context))
    }

    /**
     * Reads the body of `repeat(3) { ... }`, `items.forEach { ... }` or `items.forEachIndexed { ... }` as the
     * template of a repeat.
     */
    internal fun parseLoopCall(
        calleeName: String,
        call: KtCallExpression,
        context: TransformContext
    ): List<LayoutNode> {
        val nodes = PsiExpressionUtils.findLambda(call)?.bodyExpression?.let { extractNodesFromBlock(it, context) }.orEmpty()
        val count = if (calleeName == "repeat") {
            extractRepeatCount(call, context.effectiveDeclarations)
        } else {
            // `MyEnum.entries.forEach { ... }` repeats once per declared constant.
            val receiver = (call.parent as? KtDotQualifiedExpression)?.receiverExpression
            StaticValues.enumEntryCount(receiver, context)?.let { IrValue.Known(it) }
                ?: IrValue.Unknown("Dynamic collection size")
        }
        return createRepeatNode(nodes, count, context.extractSourceLocation(call, context))
    }

    /**
     * Reads an `if` expression as the branch that runs, when the code proves it, or as a choice between
     * its branches. Without `else`, one node is optional and several share a choice with an empty alternative.
     */
    internal fun parseIf(expr: KtIfExpression, context: TransformContext): List<LayoutNode> {
        val condition = StaticValues.resolveCondition(expr.condition, context)
        if (condition != null) {
            val branch = if (condition) expr.then else expr.`else`
            return branch?.let { parseBranchExpression(it, context) }.orEmpty()
        }
        val thenNodes = expr.then?.let { parseBranchExpression(it, context) }.orEmpty()
        val (thenIsLoading, elseIsLoading) = classifyIfLoadingBranches(expr.condition)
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

    /**
     * Reads a `when` expression as the entry that runs, when the code proves it, or as a choice with one
     * branch per entry, including entries that emit no UI.
     */
    internal fun parseWhen(expr: KtWhenExpression, context: TransformContext): List<LayoutNode> {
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

    /**
     * Reads a safe call that emits UI: `value?.let { ... }`, a nullable composable slot such as
     * `subtitle?.invoke()`, or a loop such as `items?.forEach { ... }`. Other selectors emit nothing.
     */
    internal fun parseSafeCall(expr: KtSafeQualifiedExpression, context: TransformContext): List<LayoutNode> {
        if (StaticValues.resolve(expr.receiverExpression, context) == JsonNull) return emptyList()
        val call = expr.selectorExpression as? KtCallExpression ?: return emptyList()
        val selectorName = PsiExpressionUtils.extractIdentifierName(call)
        if (selectorName == "invoke") {
            val receiverName = (expr.receiverExpression as? KtNameReferenceExpression)?.getReferencedName()
            val slot = context.lambdaSlots[receiverName] ?: return emptyList()
            return wrapInConditionalNodes(expr, slot.evaluate(), slot.callerContext)
        }
        val isLoop = selectorName in SAFE_LOOP_CALLEE_NAMES
        // Other safe-call selectors are outside the supported UI pattern.
        if (!isLoop && selectorName != "let") return emptyList()
        val body = PsiExpressionUtils.findLambda(call)?.bodyExpression ?: return emptyList()
        val nodes = extractNodesFromBlock(body, context)
        if (!isLoop) return wrapInConditionalNodes(expr, nodes, context)
        // Safe-call loops (e.g. `items?.forEach { ... }`) produce an optional RepeatNode.
        val location = context.extractSourceLocation(call, context)
        return createRepeatNode(nodes, IrValue.Unknown("Dynamic collection size"), location).map { it.markOptional() }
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

    private fun parseBranchExpression(
        branchExpr: KtExpression,
        context: TransformContext
    ): List<LayoutNode> {
        return when (branchExpr) {
            is KtBlockExpression -> extractNodesFromBlock(branchExpr, context)
            else -> context.parseExpression(branchExpr, context)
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
                sourceLocation = context.extractSourceLocation(expression, context),
                isOptional = isOptional
            )
        )
    }
}
