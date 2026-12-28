package alanna.compose.parser

import alanna.compose.parser.modifiers.ComposeModifierParser
import alanna.compose.parser.values.ComposeColorParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.parser.values.StaticValues
import kotlinx.serialization.json.JsonObject
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil

/**
 * Binds the arguments of a project composable call to the parameters of its declaration before
 * the declaration is inlined: known values, forwarded parameters and composable lambda slots
 * (FR-12).
 */
internal object ComposableArgumentBinder {

    /**
     * Lambda arguments of an inlined call bound to the callee's slot parameters.
     */
    internal data class BoundLambdaSlots(
        val slots: Map<String, LambdaSlot>,
        val trailingSlot: LambdaSlot?
    )

    /**
     * One parameter of a called composable with the argument it gets.
     *
     * @property argument Argument without outer parentheses, or `null` when the call leaves it out.
     */
    private data class ParameterArgument(
        val name: String,
        val parameter: KtParameter,
        val argument: KtExpression?
    )

    /**
     * Pairs the parameters of [target] with the arguments inside the parentheses of [call], by name or by
     * position. A lambda after the parentheses is left out, and so is `modifier`, which
     * [ComposeModifierParser] reads.
     */
    private fun pairArguments(call: KtCallExpression, target: KtNamedFunction): List<ParameterArgument> =
        target.valueParameters.mapIndexedNotNull { index, parameter ->
            val name = parameter.name?.takeIf { it != "modifier" } ?: return@mapIndexedNotNull null
            ParameterArgument(name, parameter, PsiExpressionUtils.findArgumentExpression(call, name, index))
        }

    /**
     * Reads the arguments of [call] whose values are known from the code, before changing to the callee's
     * scope. An expression such as `shown = !hidden` is read here, where `hidden` is visible, e.g. after
     * `Summary(hidden = false)`. Inside the callee, `when { shown -> ... }` then selects one branch.
     *
     * @param call Call of the inlined composable.
     * @param target Declaration of the called composable.
     * @param caller Context at the call site, where the argument expressions are read.
     * @return Known values by parameter name. Arguments with unknown values are left out.
     */
    internal fun bindKnownArguments(
        call: KtCallExpression,
        target: KtNamedFunction,
        caller: TransformContext
    ): JsonObject = JsonObject(buildMap {
        for ((name, _, argument) in pairArguments(call, target)) {
            argument?.let { StaticValues.resolve(it, caller) }?.let { put(name, it) }
        }
    })

    /**
     * Binds value arguments passed at [call] and parameter defaults on [targetFunction] into a
     * parameter lookup map for the inlined callee scope.
     *
     * Resolves identifier arguments one hop in [callerContext] so local `val` bindings (such as
     * `stringResource(...)`, color aliases, or dp literals) propagate across composable boundaries,
     * and forwards unshadowed `MaterialTheme.colorScheme` aliases so passed color tokens stay valid.
     *
     * @param call Invocation expression at the call site.
     * @param targetFunction Target `@Composable` declaration being inlined.
     * @param callerContext Active transformation context in the caller scope.
     * @return Map from callee parameter or color-scheme alias names to resolved PSI expressions.
     */
    internal fun bindParameterArguments(
        call: KtCallExpression,
        targetFunction: KtNamedFunction,
        callerContext: TransformContext
    ): Map<String, KtExpression> {
        val bound = LinkedHashMap<String, KtExpression>()
        val callerDeclarations = callerContext.effectiveDeclarations

        for ((name, parameter, argument) in pairArguments(call, targetFunction)) {
            if (isFunctionOrSlotParameter(parameter)) continue
            // An argument is read in the caller's scope. A default belongs to the callee and is kept as written.
            val value = argument?.let { PsiExpressionUtils.resolveValue(it, callerDeclarations) }
                ?: parameter.defaultValue?.let { KtPsiUtil.deparenthesize(it) ?: it }
                ?: continue
            bound[name] = value
        }

        // Forward unshadowed MaterialTheme.colorScheme aliases so passed expressions like `colors.primary` stay resolvable.
        val parameterNames = targetFunction.valueParameters.mapNotNull { it.name }.toSet()
        for ((aliasName, expr) in callerDeclarations) {
            if (aliasName in parameterNames || aliasName in bound) continue
            val unwrapped = KtPsiUtil.deparenthesize(expr) ?: expr
            if (unwrapped.text in ComposeColorParser.MATERIAL_COLOR_SCHEME_RECEIVERS) {
                bound[aliasName] = unwrapped
            }
        }

        return bound
    }

    /**
     * Returns `true` when [parameter] accepts a `@Composable` slot or Kotlin function/callback type
     * such as `() -> Unit`, excluding it from value-parameter binding.
     *
     * @param parameter Parameter declared on an inlined `@Composable` function.
     * @return `true` when [parameter] represents a function or slot parameter.
     */
    private fun isFunctionOrSlotParameter(parameter: KtParameter): Boolean {
        if (isComposableSlotParameter(parameter)) return true
        val typeRef = parameter.typeReference ?: return false
        val innerType = (typeRef.typeElement as? KtNullableType)?.innerType ?: typeRef.typeElement
        return innerType is KtFunctionType
    }

    /**
     * Maps named, positional, and trailing `@Composable` lambda arguments at [call] to parameter
     * names of [calleeFunction], skipping non-composable event callbacks (`onClick`, `onToggle`, etc.)
     * so trailing click handlers never trigger unconsumed-slot fallback.
     */
    internal fun bindLambdaSlots(
        call: KtCallExpression,
        calleeFunction: KtNamedFunction,
        callerContext: TransformContext
    ): BoundLambdaSlots {
        val slots = LinkedHashMap<String, LambdaSlot>()
        for ((name, parameter, argument) in pairArguments(call, calleeFunction)) {
            if (!isComposableSlotParameter(parameter)) continue
            resolveArgumentLambdaSlot(argument, callerContext)?.let { slots[name] = it }
        }

        // A trailing lambda argument binds only when the final callee parameter accepts `@Composable` content
        var trailingSlot: LambdaSlot? = null
        val trailingBody = call.lambdaArguments.firstOrNull()?.getLambdaExpression()?.bodyExpression
        if (trailingBody != null) {
            val lastParam = calleeFunction.valueParameters.lastOrNull()
            val lastParamName = lastParam?.name
            if (isComposableSlotParameter(lastParam) && lastParamName != null) {
                val slot = LambdaSlot(body = trailingBody, callerContext = callerContext)
                trailingSlot = slot
                if (lastParamName !in slots) {
                    slots[lastParamName] = slot
                }
            }
        }

        return BoundLambdaSlots(slots = slots, trailingSlot = trailingSlot)
    }

    /**
     * Returns true when [parameter] declares a `@Composable` lambda type, or (when untyped) does not
     * follow standard `on<Event>` callback naming.
     */
    private fun isComposableSlotParameter(parameter: KtParameter?): Boolean {
        if (parameter == null) return false
        val typeRef = parameter.typeReference
        if (typeRef != null) {
            return typeRef.annotationEntries.any { it.shortName?.asString() == "Composable" } ||
                typeRef.text.contains("@Composable") ||
                isLazyDslScopeType(typeRef.text)
        }
        val name = parameter.name.orEmpty()
        return !(name.startsWith("on") && name.length > 2 && name[2].isUpperCase())
    }

    /**
     * Returns `true` when [typeText] declares a Compose lazy list/grid DSL receiver block
     * (`LazyListScope.() -> Unit` or `LazyGridScope.() -> Unit`), which accepts item templates
     * without requiring a `@Composable` annotation on the lambda parameter itself.
     *
     * @param typeText Rendered Kotlin parameter type text.
     * @return `true` if [typeText] represents a lazy scope builder lambda.
     */
    private fun isLazyDslScopeType(typeText: String): Boolean =
        typeText.contains("LazyListScope.") || typeText.contains("LazyGridScope.")

    /**
     * Extracts a [LambdaSlot] from an argument expression, supporting inline lambdas and forwarded slot references.
     */
    private fun resolveArgumentLambdaSlot(
        expression: KtExpression?,
        callerContext: TransformContext
    ): LambdaSlot? {
        val lambdaBody = PsiExpressionUtils.unwrapLambda(expression)?.bodyExpression
        if (lambdaBody != null) {
            return LambdaSlot(body = lambdaBody, callerContext = callerContext)
        }
        val unwrapped = expression?.let { KtPsiUtil.deparenthesize(it) }
        val refName = (unwrapped as? KtNameReferenceExpression)?.getReferencedName() ?: return null
        return callerContext.lambdaSlots[refName]
    }
}
