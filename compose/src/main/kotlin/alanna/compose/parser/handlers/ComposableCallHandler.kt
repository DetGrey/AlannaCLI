package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.core.ir.LayoutNode
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * Strategy interface for transforming specific Compose composable calls into canonical [LayoutNode]s.
 * Adheres to the Open-Closed Principle (OCP) by decoupling individual composable syntax
 * from the central [alanna.compose.parser.ComposeIrTransformer].
 */
interface ComposableCallHandler {

    /**
     * Set of composable callee names handled by this strategy (e.g. `Column`, `LazyColumn`, `Text`).
     */
    val supportedCallees: Set<String>

    /**
     * Transforms a matching Compose AST call expression into one or more canonical IR nodes.
     *
     * @param call The call expression AST node representing the composable invocation.
     * @param location Precise 1-based source location of the call.
     * @param context Active transformation context.
     * @return List of resulting canonical [LayoutNode] instances.
     */
    fun handle(
        call: KtCallExpression,
        location: SourceLocation,
        context: TransformContext
    ): List<LayoutNode>
}
