package alanna.compose.psi

import java.nio.file.Path

/**
 * Base exception for errors encountered while resolving target or intra-file Composable functions.
 *
 * @property filePath The path to the Kotlin source file being analyzed.
 */
sealed class ComposableResolutionException(
    message: String,
    val filePath: Path
) : RuntimeException(message)

/**
 * Thrown when no candidate `@Composable` functions (excluding `@Preview` functions) are found in the file.
 *
 * @param filePath The path to the Kotlin source file.
 */
class NoComposableFoundException(
    filePath: Path
) : ComposableResolutionException(
    message = "No @Composable functions found in '$filePath' (excluding preview functions).",
    filePath = filePath
)

/**
 * Thrown when an explicitly requested target composable name does not exist in the file.
 *
 * @param targetName The name of the composable specified by the user (e.g. via `--composable`).
 * @param filePath The path to the Kotlin source file.
 * @param availableCandidates List of valid non-preview `@Composable` function names present in the file.
 */
class TargetComposableNotFoundException(
    val targetName: String,
    filePath: Path,
    val availableCandidates: List<String>
) : ComposableResolutionException(
    message = "Target @Composable '$targetName' not found in '$filePath'. Available composables: $availableCandidates",
    filePath = filePath
)

/**
 * Thrown when multiple candidate `@Composable` functions exist in the file, none match the filename
 * convention, and no explicit target composable was specified.
 *
 * @param filePath The path to the Kotlin source file.
 * @param candidates List of candidate `@Composable` function names causing ambiguity.
 */
class AmbiguousComposableException(
    filePath: Path,
    val candidates: List<String>
) : ComposableResolutionException(
    message = "Ambiguous @Composable functions in '$filePath': $candidates. " +
        "Specify the target composable explicitly using the --composable flag.",
    filePath = filePath
)
