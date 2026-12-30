package alanna.compose.parser.modifiers

import alanna.compose.parser.ComposableArgumentBinder
import alanna.compose.parser.ComposableInliner
import alanna.compose.parser.ModifierExtension
import alanna.compose.parser.TransformContext
import alanna.compose.parser.modifiers.ModifierChain.Companion.MAX_VARIANTS
import alanna.compose.parser.values.ComposeValueParser
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.parser.values.StaticValues
import alanna.core.ir.SourceLocation
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * One modifier call that sets a value, e.g. `padding(8.dp)`.
 *
 * @property call The call as written.
 * @property name Name of the modifier.
 * @property locals Named values visible where the call is written.
 * @property context Context of the file the call is written in, or `null` when a chain is read on its own.
 * @property location Line in the file being read. A call inside a project function, such as `clip(...)` in
 *   `Modifier.card()`, has the line of the `card()` call.
 */
internal data class ModifierCall(
    val call: KtCallExpression,
    val name: String,
    val locals: Map<String, KtExpression>,
    val context: TransformContext?,
    val location: SourceLocation?
)

/**
 * The calls of a modifier chain, from left to right. A chain with an `if` or `when` whose condition is not
 * known has one variant for each way it can run, e.g. `[size, background]` and `size` for
 * `Modifier.size(50.dp).then(if (active) Modifier.background(Color.Red) else Modifier)`.
 *
 * @property variants The different lists of calls. Never empty.
 * @property isFullyRead `false` when a part of the chain could not be read.
 */
internal class ModifierChain(val variants: List<List<ModifierCall>>, val isFullyRead: Boolean) {

    /** Appends [next]. When that gives more than [MAX_VARIANTS] variants, [next] is left out as unread. */
    operator fun plus(next: ModifierChain): ModifierChain {
        if (variants.size * next.variants.size > MAX_VARIANTS) return ModifierChain(variants, isFullyRead = false)
        val combined = variants.flatMap { first -> next.variants.map { second -> first + second } }
        return ModifierChain(combined, isFullyRead && next.isFullyRead)
    }

    companion object {
        /** Highest number of variants that are read, e.g. five independent `if` expressions in one chain. */
        private const val MAX_VARIANTS = 32

        /** A chain without calls that set a value, e.g. `Modifier`. */
        val EMPTY = ModifierChain(listOf(emptyList()), isFullyRead = true)

        /** A chain that could not be read. */
        val UNREADABLE = ModifierChain(listOf(emptyList()), isFullyRead = false)

        /** Joins the chains of the branches of one `if` or `when`. Branches with the same calls count once. */
        fun ofBranches(branches: List<ModifierChain>): ModifierChain =
            ModifierChain(branches.flatMap { it.variants }.distinct(), branches.all { it.isFullyRead })
    }
}

/**
 * Reads a modifier chain into the calls that set a value.
 *
 * It follows local values, parameters, `then(...)`, both branches of an `if` or `when`, and the project's own
 * functions such as `fun Modifier.card() = clip(CardShape).padding(16.dp)`. A call that is neither a known
 * Compose modifier nor a project function that can be read makes the chain unread.
 */
internal object ModifierChainReader {

    /**
     * What the names in an expression are read with.
     *
     * @property locals Named values visible in the expression.
     * @property context Context of the file the expression is written in, or `null`.
     * @property callSite Location of the project function's call while its body is read, else `null`.
     * @property isExtensionBody `true` where a call without receiver, e.g. `padding(8.dp)`, is a modifier.
     * @property active Values and functions being read, used to stop when one refers to itself.
     */
    private data class Scope(
        val locals: Map<String, KtExpression>,
        val context: TransformContext?,
        val callSite: SourceLocation? = null,
        val isExtensionBody: Boolean = false,
        val active: Set<KtElement> = emptySet()
    ) {
        /** Adds the immutable `val`s of [block] to the visible names. */
        fun withValuesOf(block: KtBlockExpression): Scope {
            val values = PsiExpressionUtils.collectFixedValues(block)
            return copy(
                locals = locals + values,
                context = context?.let { it.copy(localDeclarations = it.localDeclarations + values) }
            )
        }
    }

    /**
     * Reads the chain in [expression].
     *
     * @param locals Named values visible at the composable call.
     * @param context Context of the file being read, or `null` to read without project lookups.
     */
    fun read(expression: KtExpression, locals: Map<String, KtExpression>, context: TransformContext?): ModifierChain =
        read(expression, Scope(locals, context))

    private fun read(expression: KtExpression?, scope: Scope): ModifierChain {
        val value = unwrapBranchExpression(expression) ?: return ModifierChain.UNREADABLE
        return when {
            isBaseModifierReference(value) || value is KtThisExpression -> ModifierChain.EMPTY
            value is KtDotQualifiedExpression -> {
                val call = PsiExpressionUtils.extractCallExpression(value.selectorExpression)
                    ?: return ModifierChain.UNREADABLE
                read(value.receiverExpression, scope) + readCall(call, scope)
            }
            value is KtCallExpression && scope.isExtensionBody -> readCall(value, scope)
            value is KtIfExpression -> readIf(value, scope)
            value is KtWhenExpression -> readWhen(value, scope)
            value is KtNameReferenceExpression -> readName(value, scope)
            else -> ModifierChain.UNREADABLE
        }
    }

    /**
     * Reads the value behind a name, e.g. `background` after `val background = Modifier.background(Color.Red)`.
     * A modifier parameter without a known argument sets nothing here, because the caller's chain is applied
     * where the composable is called. Inside a project function nothing else applies it, so it is unread there.
     */
    private fun readName(reference: KtNameReferenceExpression, scope: Scope): ModifierChain {
        val value = PsiExpressionUtils.findValue(reference, scope.locals)
        if (value == null) {
            val declaration = PsiExpressionUtils.resolveSameFileDeclaration(reference)
            val isIncoming = declaration is KtParameter && ModifierExpressionFinder.isModifierParameter(declaration)
            return if (isIncoming && !scope.isExtensionBody) ModifierChain.EMPTY else ModifierChain.UNREADABLE
        }
        if (value in scope.active) return ModifierChain.UNREADABLE
        return read(value, scope.copy(active = scope.active + value))
    }

    /** Reads the branch that runs when the condition is known, else both. An `if` without `else` is unread. */
    private fun readIf(expression: KtIfExpression, scope: Scope): ModifierChain {
        val condition = if (scope.context != null) StaticValues.resolveCondition(expression.condition, scope.context)
            else ComposeValueParser.resolveBoolean(expression.condition, scope.locals)
        return when (condition) {
            true -> read(expression.then, scope)
            false -> read(expression.`else`, scope)
            null -> ModifierChain.ofBranches(listOf(read(expression.then, scope), read(expression.`else`, scope)))
        }
    }

    /** Reads the entry that runs when the subject and conditions are known, else every entry. */
    private fun readWhen(expression: KtWhenExpression, scope: Scope): ModifierChain {
        val selected = scope.context?.let { StaticValues.selectWhenEntry(expression, it) }
        if (selected != null) return read(selected.expression, scope)
        if (expression.entries.isEmpty()) return ModifierChain.UNREADABLE
        return ModifierChain.ofBranches(expression.entries.map { read(it.expression, scope) })
    }

    private fun readCall(call: KtCallExpression, scope: Scope): ModifierChain {
        val name = PsiExpressionUtils.extractIdentifierName(call) ?: return ModifierChain.UNREADABLE
        return when (name) {
            "then" -> read(PsiExpressionUtils.findArgumentExpression(call, "other", 0), scope)
            "composed" -> readComposed(call, scope)
            in ModifierExpressionFinder.VALUE_MODIFIERS -> {
                val location = scope.callSite ?: scope.context?.locateInFile(call)
                ModifierChain(listOf(listOf(ModifierCall(call, name, scope.locals, scope.context, location))), isFullyRead = true)
            }
            in ModifierExpressionFinder.KNOWN_MODIFIER_METHODS -> ModifierChain.EMPTY
            else -> readExtension(call, name, scope)
        }
    }

    /**
     * Reads the last expression in `composed { ... }`, e.g. `clip(shape)` in
     * `composed { val color = primary(); clip(shape) }`. A `return@composed` inside it is not followed.
     */
    private fun readComposed(call: KtCallExpression, scope: Scope): ModifierChain {
        val body = PsiExpressionUtils.findLambda(call, "factory")?.bodyExpression ?: return ModifierChain.UNREADABLE
        val returnsEarly = PsiTreeUtil.findChildrenOfType(body, KtReturnExpression::class.java)
            .any { it.getLabelName() == "composed" }
        if (returnsEarly) return ModifierChain.UNREADABLE
        return read(body, scope.withValuesOf(body).copy(isExtensionBody = true))
    }

    /**
     * Reads the chain a project function returns in place of its call, with the parameters bound to the
     * arguments of the call, e.g. `card(padded = false)` for `fun Modifier.card(padded: Boolean): Modifier`.
     * A function that calls itself, or that cannot be found exactly once, is unread.
     */
    private fun readExtension(call: KtCallExpression, name: String, scope: Scope): ModifierChain {
        val context = scope.context ?: return ModifierChain.UNREADABLE
        val extension = findModifierExtension(call, name, context) ?: return ModifierChain.UNREADABLE
        val function = extension.function
        if (function in scope.active) return ModifierChain.UNREADABLE
        val result = findReturnedExpression(function) ?: return ModifierChain.UNREADABLE

        val bodyContext = createBodyContext(call, extension, context)
        val bodyScope = Scope(
            locals = bodyContext.effectiveDeclarations,
            context = bodyContext,
            callSite = scope.callSite ?: context.locateInFile(call),
            isExtensionBody = true,
            active = scope.active + function
        )
        return read(result, function.bodyBlockExpression?.let(bodyScope::withValuesOf) ?: bodyScope)
    }

    /** Creates the context for reading the body of [extension]: its own file and the arguments of [call]. */
    private fun createBodyContext(
        call: KtCallExpression,
        extension: ModifierExtension,
        caller: TransformContext
    ): TransformContext {
        val (function, file) = extension
        return caller.copy(
            filePath = file.filePath,
            document = file.ktFile.viewProvider.document,
            parsedFile = file,
            localDeclarations = emptyMap(),
            fileDeclarations = ComposableInliner.extractFileDeclarations(function, file, caller.externalLookupSession),
            boundParameters = ComposableArgumentBinder.bindParameterArguments(call, function, caller),
            boundValues = ComposableArgumentBinder.bindKnownArguments(call, function, caller)
        )
    }

    /** Finds the project function behind [call] and checks that its receiver is Compose's `Modifier`. */
    private fun findModifierExtension(call: KtCallExpression, name: String, context: TransformContext): ModifierExtension? {
        val caller = context.parsedFile ?: return null
        // An argument written in another file is looked up with that file's imports, which are not known here.
        if (call.containingKtFile !== caller.ktFile) return null
        val extension = context.externalLookupSession?.resolveModifierExtension(name, caller) ?: return null
        val receiver = extension.function.receiverTypeReference?.text
        val isModifierReceiver = receiver == QUALIFIED_MODIFIER ||
            (receiver == "Modifier" && extension.parsedFile.ktFile.importDirectives.any {
                it.importedFqName?.asString() == QUALIFIED_MODIFIER
            })
        return if (isModifierReceiver) extension else null
    }

    /**
     * Returns the expression body of [function], or the value of its only `return`. A function with several
     * `return`s gives `null`.
     */
    private fun findReturnedExpression(function: KtNamedFunction): KtExpression? {
        val block = function.bodyBlockExpression ?: return function.bodyExpression
        return PsiTreeUtil.findChildrenOfType(block, KtReturnExpression::class.java)
            .filter { it.getLabelName() == null }
            .singleOrNull()?.returnedExpression
    }

    /** Removes parentheses and takes the last expression of a block, which is the value of an `if` branch. */
    private fun unwrapBranchExpression(expression: KtExpression?): KtExpression? {
        val value = expression?.let(KtPsiUtil::deparenthesize) ?: return null
        return if (value is KtBlockExpression) unwrapBranchExpression(value.statements.lastOrNull()) else value
    }

    private fun isBaseModifierReference(expression: KtExpression): Boolean =
        (expression is KtNameReferenceExpression && expression.getReferencedName() == "Modifier") ||
            (expression is KtDotQualifiedExpression && expression.text == QUALIFIED_MODIFIER)

    private const val QUALIFIED_MODIFIER = "androidx.compose.ui.Modifier"
}
