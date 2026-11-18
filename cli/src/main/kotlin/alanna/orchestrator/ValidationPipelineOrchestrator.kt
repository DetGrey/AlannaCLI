package alanna.orchestrator

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.psi.ComposableResolutionException
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.LayoutNode
import alanna.core.ir.transform.desugarSpacers
import alanna.core.ir.transform.flattenRedundantBoxes
import alanna.figma.api.FigmaApiException
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.transform.FigmaIrTransformer
import kotlinx.coroutines.runBlocking
import java.nio.file.Files

/**
 * Coordinates the sequential, Fail-Fast UI validation pipeline (A.19 Component 3).
 *
 * Execution order:
 * 1. Verifies that the Kotlin source file exists.
 * 2. Parses Kotlin AST syntactically via [KotlinFileParser] (fails fast on syntax errors).
 * 3. Resolves the target Composable via [TargetComposableResolver].
 * 4. Transforms Compose AST to canonical IR ([ComposeIrTransformer]) and executes [desugarSpacers] & [flattenRedundantBoxes].
 * 5. Ingests Figma design specification via [FigmaIngestionService] (only if source is valid).
 * 6. Transforms Figma AST to canonical IR ([FigmaIrTransformer]) and executes [flattenRedundantBoxes].
 * 7. Returns [PipelineResult.Success] containing both normalized IR trees.
 */
open class ValidationPipelineOrchestrator(
    private val environmentManager: PsiEnvironmentManager = PsiEnvironmentManager(),
    private val kotlinFileParser: KotlinFileParser = KotlinFileParser(environmentManager),
    private val composableResolver: TargetComposableResolver = TargetComposableResolver(),
    private val composeTransformer: ComposeIrTransformer = ComposeIrTransformer(),
    private val figmaIngestionService: FigmaIngestionService = FigmaIngestionService(FigmaRestClient.create()),
    private val figmaTransformer: FigmaIrTransformer = FigmaIrTransformer
) : PipelineOrchestrator {

    /**
     * Executes the validation pipeline with the specified [config].
     *
     * @param config The validation configuration.
     * @return [PipelineResult] representing success or Fail-Fast errors.
     */
    override fun execute(config: ValidationConfig): PipelineResult {
        val composeIr = when (val result = extractComposeIr(config)) {
            is IrResult.Failure -> return result.error
            is IrResult.Success -> result.ir
        }

        val figmaIr = when (val result = extractFigmaIr(config)) {
            is IrResult.Failure -> return result.error
            is IrResult.Success -> result.ir
        }

        return PipelineResult.Success(
            composeIr = composeIr,
            figmaIr = figmaIr
        )
    }

    private fun extractComposeIr(config: ValidationConfig): IrResult {
        // Step 1: Verify source file existence
        if (!Files.exists(config.sourcePath) || !Files.isRegularFile(config.sourcePath)) {
            return IrResult.Failure(
                PipelineResult.ConfigurationError(
                    "Kotlin source file not found at '${config.sourcePath}'."
                )
            )
        }

        // Step 2: Parse Kotlin source file (Fail-Fast on syntax errors)
        val parsedFile = try {
            kotlinFileParser.parseFile(config.sourcePath)
        } catch (e: KotlinSyntaxException) {
            val firstError = e.errors.firstOrNull()
            val location = firstError?.location
            return IrResult.Failure(
                PipelineResult.SourceError(
                    message = "Kotlin syntax error in '${config.sourcePath.fileName}':\n${e.formatCompilerErrors()}",
                    location = location
                )
            )
        } catch (e: Exception) {
            return IrResult.Failure(
                PipelineResult.SourceError(
                    message = "Failed to parse Kotlin source file '${config.sourcePath}': ${e.message}"
                )
            )
        }

        // Step 3: Resolve target Composable function
        val resolution = try {
            composableResolver.resolve(parsedFile, config.composableName)
        } catch (e: ComposableResolutionException) {
            return IrResult.Failure(
                PipelineResult.SourceError(
                    message = "Failed to resolve target Composable in '${config.sourcePath.fileName}': ${e.message}"
                )
            )
        } catch (e: Exception) {
            return IrResult.Failure(
                PipelineResult.SourceError(
                    message = "Unexpected error resolving Composable: ${e.message}"
                )
            )
        }

        // Step 4: Transform Compose AST to Canonical IR with desugaring passes
        return try {
            val rawIr = composeTransformer.transform(
                parsedFile = parsedFile,
                resolution = resolution,
                projectRoot = config.sourcePath.parent
            )
            IrResult.Success(rawIr.desugarSpacers().flattenRedundantBoxes())
        } catch (e: Exception) {
            IrResult.Failure(
                PipelineResult.SourceError(
                    message = "Failed to transform Compose AST to IR: ${e.message}"
                )
            )
        }
    }

    private fun extractFigmaIr(config: ValidationConfig): IrResult {
        // Step 5: Ingest Figma document (Fail-Fast: only triggered if Kotlin code is syntactically valid)
        val figmaRoot = try {
            runBlocking {
                figmaIngestionService.fetchParsedDocument(
                    target = config.target,
                    refresh = config.refresh,
                    noCache = config.noCache,
                    token = config.token
                )
            }
        } catch (e: FigmaApiException) {
            return IrResult.Failure(
                PipelineResult.FigmaError(
                    message = "Figma API error: ${e.message}"
                )
            )
        } catch (e: IllegalArgumentException) {
            return IrResult.Failure(
                PipelineResult.FigmaError(
                    message = "Figma ingestion error: ${e.message}"
                )
            )
        } catch (e: Exception) {
            return IrResult.Failure(
                PipelineResult.FigmaError(
                    message = "Failed to ingest Figma design '${config.target}': ${e.message}"
                )
            )
        }

        // Step 6: Transform Figma AST to Canonical IR with box flattening pass
        return try {
            val rawIr = figmaTransformer.transform(figmaRoot)
            IrResult.Success(rawIr.flattenRedundantBoxes())
        } catch (e: Exception) {
            IrResult.Failure(
                PipelineResult.FigmaError(
                    message = "Failed to transform Figma AST to canonical IR: ${e.message}"
                )
            )
        }
    }

    private sealed interface IrResult {
        data class Success(val ir: LayoutNode) : IrResult
        data class Failure(val error: PipelineResult) : IrResult
    }

    override fun close() {
        figmaIngestionService.close()
        environmentManager.close()
    }
}
