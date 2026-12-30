package alanna.compose.parser.values

import alanna.compose.parser.TransformContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * Reads values that are written in the code without running it, e.g. `false` in
 * `ResultRow(showDivider = false)`, a local `val`, a file constant or an enum constant. They are used to
 * choose an `if` or `when` branch whose condition is known. An absent result means the value is unknown,
 * while [JsonNull] means a proven null.
 */
internal object StaticValues {
    private const val MAX_DEPTH = 24
    private val integer = Regex("-?(0|[1-9][0-9]*)")

    /** Resolves immutable literals, bound arguments, constants and supported predicates. */
    fun resolve(expression: KtExpression?, context: TransformContext): JsonElement? =
        resolve(expression, context, 0)

    /** Resolves a Boolean condition, preserving unknown conditions. */
    fun resolveCondition(expression: KtExpression?, context: TransformContext): Boolean? =
        resolve(expression, context).asBoolean()

    /**
     * Selects the `when` entry that runs, when the code proves it. Each entry is checked in order, so
     * an entry is only selected when every condition before it is known to be false, e.g.
     * `when (mode) { Mode.Edit -> ...; else -> ... }` after `mode = Mode.Edit`.
     *
     * @param expression The `when` expression.
     * @param context Context holding the values known in the code.
     * @return The entry that runs, or `null` when a condition before it is not known.
     */
    fun selectWhenEntry(expression: KtWhenExpression, context: TransformContext): KtWhenEntry? {
        val subjectExpression = expression.subjectExpression
        val subject = if (subjectExpression == null) null
            else resolve(subjectExpression, context) ?: return null
        for (entry in expression.entries) {
            if (entry.isElse) return entry
            for (condition in entry.conditions) {
                val value = (condition as? KtWhenConditionWithExpression)?.expression ?: return null
                val matches = if (subject == null) resolveCondition(value, context)
                    else resolve(value, context)?.let { it == subject }
                if (matches == null) return null
                if (matches) return entry
            }
        }
        return null
    }

    /** Resolves a value while bounding recursive initializer chains. */
    private fun resolve(expression: KtExpression?, context: TransformContext, depth: Int): JsonElement? {
        if (depth >= MAX_DEPTH) return null
        val node = expression?.let(KtPsiUtil::deparenthesize) ?: return null
        fun next(value: KtExpression?) = resolve(value, context, depth + 1)
        return when (node) {
            is KtConstantExpression -> parseConstant(node.text)
            is KtLambdaExpression, is KtCallableReferenceExpression -> JsonObject(emptyMap())
            is KtStringTemplateExpression -> if (node.hasInterpolation()) null
                else JsonPrimitive(node.entries.joinToString("") { it.text })
            is KtNameReferenceExpression -> {
                val name = node.getReferencedName()
                val local = context.localDeclarations[name]
                if (local != null) next(local)
                else context.boundValues[name] ?: next(context.effectiveDeclarations[name])
            }
            is KtDotQualifiedExpression -> resolveProperty(next(node.receiverExpression), node.selectorExpression)
                ?: resolveEnumConstant(node, context)
            is KtSafeQualifiedExpression -> {
                val receiver = next(node.receiverExpression)
                if (receiver == JsonNull) JsonNull else resolveProperty(receiver, node.selectorExpression)
            }
            is KtPrefixExpression -> if (node.operationReference.text == "!")
                next(node.baseExpression).asBoolean()?.not()?.let(::JsonPrimitive)
                else parseConstant(node.text)
            is KtBinaryExpression -> evaluateBinary(node.operationReference.text, next(node.left)) { next(node.right) }
            is KtIfExpression -> when (next(node.condition).asBoolean()) {
                true -> next(node.then)
                false -> next(node.`else`)
                null -> null
            }
            else -> null
        }
    }

    /** Resolves a member only when PSI confirms the owner and entry are Kotlin enum declarations. */
    private fun resolveEnumConstant(expression: KtDotQualifiedExpression, context: TransformContext): JsonElement? {
        val owner = expression.receiverExpression as? KtNameReferenceExpression ?: return null
        val enum = resolveEnumClass(owner, context) ?: return null
        val member = (expression.selectorExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return null
        if (enum.declarations.none { it is KtEnumEntry && it.name == member }) return null
        val qualifiedName = enum.fqName?.asString() ?: return null
        return JsonPrimitive("$qualifiedName.$member")
    }

    /**
     * Counts the constants of an enum iterated in source, e.g. `Tab.entries.forEach { ... }`.
     * Reads `X.entries` and `X.values()` when PSI finds `X` as an enum class in the same file or
     * through an explicit import. The count is fixed by the declaration, so no app data is needed.
     *
     * @param receiver The collection expression before `forEach`, or `null`.
     * @param context Transform context used to look up an imported enum.
     * @return The number of declared enum constants, or `null` for any other collection.
     */
    internal fun enumEntryCount(receiver: KtExpression?, context: TransformContext): Int? {
        val qualified = receiver as? KtDotQualifiedExpression ?: return null
        val selector = qualified.selectorExpression
        val isEntries = (selector as? KtNameReferenceExpression)?.getReferencedName() == "entries"
        val isValues = (selector as? KtCallExpression)?.let {
            PsiExpressionUtils.extractIdentifierName(it) == "values" && it.valueArguments.isEmpty()
        } == true
        if (!isEntries && !isValues) return null
        val owner = qualified.receiverExpression as? KtNameReferenceExpression ?: return null
        val enum = resolveEnumClass(owner, context) ?: return null
        return enum.declarations.count { it is KtEnumEntry }
    }

    /** Finds the enum class named by [owner], e.g. `Tab`, without loading Kotlin classes. */
    private fun resolveEnumClass(owner: KtNameReferenceExpression, context: TransformContext): KtClass? {
        val name = owner.getReferencedName()
        if (name.firstOrNull()?.isUpperCase() != true) return null
        val enum = when (val local = PsiExpressionUtils.resolveSameFileDeclaration(owner)) {
            is KtClass -> local
            null -> context.parsedFile?.let { context.externalLookupSession?.resolveImportedEnum(name, it) }
            else -> null
        } ?: return null
        return enum.takeIf { it.isEnum() }
    }

    /** Reads language literals without invoking Kotlin or running application code. */
    private fun parseConstant(source: String): JsonElement? = when (source) {
        "null" -> JsonNull
        "true" -> JsonPrimitive(true)
        "false" -> JsonPrimitive(false)
        else -> if (integer.matches(source)) source.toIntOrNull()?.let(::JsonPrimitive) else null
    }

    /**
     * Reads `isEmpty()` and `isNotEmpty()` on a known string, e.g. `""".isEmpty()` is `true`.
     *
     * @param value Known receiver value.
     * @param selector Call after the dot.
     * @return The Boolean result, or `null` for any other receiver or call.
     */
    private fun resolveProperty(value: JsonElement?, selector: KtExpression?): JsonElement? {
        if (selector !is KtCallExpression || selector.valueArguments.isNotEmpty() || selector.lambdaArguments.isNotEmpty()) return null
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return when (selector.calleeExpression?.text) {
            "isEmpty" -> JsonPrimitive(text.isEmpty())
            "isNotEmpty" -> JsonPrimitive(text.isNotEmpty())
            else -> null
        }
    }

    /** Evaluates short-circuit Boolean operations and simple, typed comparisons. */
    private fun evaluateBinary(operator: String, left: JsonElement?, readRight: () -> JsonElement?): JsonElement? {
        if (operator == "&&" && left.asBoolean() == false) return JsonPrimitive(false)
        if (operator == "||" && left.asBoolean() == true) return JsonPrimitive(true)
        if (operator == "?:") return if (left == JsonNull) readRight() else left
        val first = left ?: return null
        val second = readRight() ?: return null
        val result = when (operator) {
            "==" -> compareEquality(first, second) ?: return null
            "!=" -> compareEquality(first, second)?.not() ?: return null
            "&&" -> (first.asBoolean() ?: return null) && (second.asBoolean() ?: return null)
            "||" -> (first.asBoolean() ?: return null) || (second.asBoolean() ?: return null)
            "<", "<=", ">", ">=" -> compareIntegers(operator, first, second) ?: return null
            else -> return null
        }
        return JsonPrimitive(result)
    }

    /** A lambda is only used in null checks, so only primitives and nulls are compared for equality. */
    private fun compareEquality(first: JsonElement, second: JsonElement): Boolean? =
        if (first == JsonNull || second == JsonNull || first is JsonPrimitive && second is JsonPrimitive) first == second
        else null

    /** Compares integer state fields, such as a list index or count. */
    private fun compareIntegers(operator: String, first: JsonElement, second: JsonElement): Boolean? {
        val left = (first as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        val right = (second as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        return when (operator) {
            "<" -> left < right
            "<=" -> left <= right
            ">" -> left > right
            else -> left >= right
        }
    }

    /** Keeps JSON strings distinct from Boolean values. */
    private fun JsonElement?.asBoolean(): Boolean? =
        (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
}
