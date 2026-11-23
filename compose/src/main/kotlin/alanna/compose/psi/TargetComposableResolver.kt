package alanna.compose.psi

import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * Resolves the primary target `@Composable` function and establishes an intra-file lookup map
 * for sub-composable functions defined in the same file.
 *
 * Adheres to the following resolution rules:
 * 1. Automatically filters out preview functions (e.g. `@Preview`, `@ThemePreviews`, `@DevicePreview`).
 * 2. If `overrideTargetName` is provided (e.g. via `--composable <name>`), selects the matching composable
 *    or throws [TargetComposableNotFoundException].
 * 3. Otherwise, attempts convention matching where the function name equals the `.kt` filename.
 * 4. Falls back to selecting the single candidate if exactly one non-preview composable exists in the file.
 * 5. Throws [AmbiguousComposableException] when multiple candidates exist without a filename match and no override.
 * 6. Throws [NoComposableFoundException] when no valid `@Composable` functions exist in the file.
 */
class TargetComposableResolver {

    /**
     * Resolves the target `@Composable` from a parsed Kotlin file.
     *
     * @param parsedFile The parsed Kotlin file containing the AST and source path.
     * @param overrideTargetName Optional explicit composable name to override convention matching.
     * @return [TargetComposableResolution] containing the resolved target function and intra-file lookup map.
     * @throws NoComposableFoundException If no non-preview `@Composable` functions exist in the file.
     * @throws TargetComposableNotFoundException If [overrideTargetName] is specified but not found.
     * @throws AmbiguousComposableException If multiple candidate composables exist and none match the filename.
     */
    fun resolve(
        parsedFile: ParsedKotlinFile,
        overrideTargetName: String? = null
    ): TargetComposableResolution {
        val topLevelFunctions = parsedFile.ktFile.declarations.filterIsInstance<KtNamedFunction>()

        val candidates = topLevelFunctions.filter { function ->
            isComposable(function) && !isPreview(function)
        }

        if (candidates.isEmpty()) {
            throw NoComposableFoundException(parsedFile.filePath)
        }

        val candidateNames = candidates.mapNotNull { it.name }
        val intraFileComposables = candidates.mapNotNull { fn ->
            val name = fn.name ?: return@mapNotNull null
            name to fn
        }.toMap()

        if (overrideTargetName != null) {
            val matchedTarget = candidates.find { it.name == overrideTargetName }
                ?: throw TargetComposableNotFoundException(
                    targetName = overrideTargetName,
                    filePath = parsedFile.filePath,
                    availableCandidates = candidateNames
                )

            return TargetComposableResolution(
                target = matchedTarget,
                intraFileComposables = intraFileComposables,
                allCandidates = candidates
            )
        }

        val fileName = parsedFile.filePath.fileName.toString()
        val conventionName = fileName.removeSuffix(".kt")

        val conventionTarget = candidates.find { it.name == conventionName }
        if (conventionTarget != null) {
            return TargetComposableResolution(
                target = conventionTarget,
                intraFileComposables = intraFileComposables,
                allCandidates = candidates
            )
        }

        if (candidates.size == 1) {
            return TargetComposableResolution(
                target = candidates.first(),
                intraFileComposables = intraFileComposables,
                allCandidates = candidates
            )
        }

        throw AmbiguousComposableException(
            filePath = parsedFile.filePath,
            candidates = candidateNames
        )
    }

    companion object {
        /**
         * Returns true if [function] carries a `@Composable` annotation.
         */
        internal fun isComposable(function: KtNamedFunction): Boolean {
            return function.annotationEntries.any { entry ->
                entry.shortName?.asString() == "Composable"
            }
        }

        /**
         * Returns true if [function] carries a preview annotation (`@Preview`, `@ThemePreviews`, etc.).
         */
        internal fun isPreview(function: KtNamedFunction): Boolean {
            return function.annotationEntries.any { entry ->
                val shortName = entry.shortName?.asString() ?: return@any false
                shortName.endsWith("Preview") || shortName.endsWith("Previews")
            }
        }

        /**
         * Extracts a lookup map of all top-level non-preview `@Composable` functions declared in [ktFile].
         */
        internal fun extractIntraFileComposables(ktFile: KtFile): Map<String, KtNamedFunction> =
            ktFile.declarations
                .filterIsInstance<KtNamedFunction>()
                .mapNotNull { fn ->
                    val name = fn.name ?: return@mapNotNull null
                    if (isComposable(fn) && !isPreview(fn)) name to fn else null
                }
                .toMap()
    }
}
