package alanna.compose.parser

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
        for ((index, parameter) in target.valueParameters.withIndex()) {
            val name = parameter.name ?: continue
            if (name == "modifier") continue
            val argument = PsiExpressionUtils.findArgumentExpression(call, name, index) ?: continue
            StaticValues.resolve(argument, caller)?.let { put(name, it) }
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
        val parameters = targetFunction.valueParameters
        val bound = LinkedHashMap<String, KtExpression>()
        val callerDeclarations = callerContext.effectiveDeclarations

        // Seed parameter defaults first so explicit call-site arguments override them cleanly.
        for (param in parameters) {
            val paramName = param.name ?: continue
            if (paramName == "modifier" || isFunctionOrSlotParameter(param)) continue
            val defaultExpr = param.defaultValue ?: continue
            bound[paramName] = KtPsiUtil.deparenthesize(defaultExpr) ?: defaultExpr
        }

        val paramsByName = parameters.mapNotNull { param -> param.name?.let { it to param } }.toMap()
        // Bind positional (unnamed) value arguments by parameter declaration order.
        for ((index, arg) in call.valueArgumentList?.arguments.orEmpty().withIndex()) {
            if (PsiExpressionUtils.extractArgumentName(arg) != null) continue
            val param = parameters.getOrNull(index) ?: continue
            val paramName = param.name ?: continue
            if (paramName == "modifier" || isFunctionOrSlotParameter(param)) continue
            val argExpr = arg.getArgumentExpression() ?: continue
            bound[paramName] = resolveBoundArgumentExpression(argExpr, callerDeclarations)
        }

        // Bind named value arguments (excluding modifiers and callback/content lambdas).
        for (arg in call.valueArguments) {
            val argName = PsiExpressionUtils.extractArgumentName(arg) ?: continue
            if (argName == "modifier") continue
            val targetParam = paramsByName[argName] ?: continue
            if (isFunctionOrSlotParameter(targetParam)) continue
            val argExpr = arg.getArgumentExpression() ?: continue
            bound[argName] = resolveBoundArgumentExpression(argExpr, callerDeclarations)
        }

        // Forward unshadowed MaterialTheme.colorScheme aliases so passed expressions like `colors.primary` stay resolvable.
        val parameterNames = paramsByName.keys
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
     * Resolves a call-site argument identifier one hop through [callerDeclarations] or a same-file
     * immutable local `val`, preserving arbitrary expressions as deparenthesized AST nodes.
     *
     * @param expr Argument expression passed at the call site.
     * @param callerDeclarations Effective declarations in the enclosing caller scope.
     * @return Deparenthesized resolved expression, or the deparenthesized original expression.
     */
    internal fun resolveBoundArgumentExpression(
        expr: KtExpression,
        callerDeclarations: Map<String, KtExpression>
    ): KtExpression {
        val unwrapped = KtPsiUtil.deparenthesize(expr) ?: expr
        if (unwrapped !is KtNameReferenceExpression) return unwrapped
        val resolved = callerDeclarations[unwrapped.getReferencedName()]
            ?: PsiExpressionUtils.resolveLocalValInitializer(unwrapped)
            ?: return unwrapped
        return KtPsiUtil.deparenthesize(resolved) ?: resolved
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
        val parameters = calleeFunction.valueParameters
        val paramsByName = parameters.mapNotNull { param -> param.name?.let { it to param } }.toMap()

        // 1. Named `@Composable` lambda arguments (e.g. `loadingContent = { ... }`) and forwarded slots
        for (arg in call.valueArguments) {
            val paramName = PsiExpressionUtils.extractArgumentName(arg) ?: continue
            val targetParam = paramsByName[paramName]
            if (targetParam != null && !isComposableSlotParameter(targetParam)) continue
            val slot = resolveArgumentLambdaSlot(arg.getArgumentExpression(), callerContext) ?: continue
            slots[paramName] = slot
        }

        // 2. Positional (unnamed) `@Composable` lambda arguments aligned with parameter declaration order
        val argumentList = call.valueArgumentList?.arguments.orEmpty()
        for ((index, arg) in argumentList.withIndex()) {
            if (PsiExpressionUtils.extractArgumentName(arg) != null) continue
            val param = parameters.getOrNull(index) ?: continue
            if (!isComposableSlotParameter(param)) continue
            val paramName = param.name ?: continue
            if (paramName in slots) continue
            val slot = resolveArgumentLambdaSlot(arg.getArgumentExpression(), callerContext) ?: continue
            slots[paramName] = slot
        }

        // 3. Trailing lambda argument binds only when the final callee parameter accepts `@Composable` content
        var trailingSlot: LambdaSlot? = null
        val trailingBody = call.lambdaArguments.firstOrNull()?.getLambdaExpression()?.bodyExpression
        if (trailingBody != null) {
            val lastParam = parameters.lastOrNull()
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
