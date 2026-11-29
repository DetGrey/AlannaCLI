package alanna.orchestrator

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.parser.ThemeFinder
import alanna.compose.psi.ComposableResolutionException
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.psi.PsiAstCache
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.LayoutNode
import alanna.core.ir.transform.PreDiffWarning
import alanna.core.ir.transform.collectSuggestedTokenWarnings
import alanna.core.ir.transform.desugarSpacers
import alanna.core.ir.transform.flattenRedundantBoxes
import alanna.core.ir.transform.pruneSystemUiNodes
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.engine.ValidationContext
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SizingConstraintRule
import alanna.diff.rules.SpacingToleranceRule
import alanna.diff.rules.StyleTokenRule
import alanna.diff.rules.TopologyRule
import alanna.figma.api.FigmaApiException
import alanna.figma.api.FigmaIngestionMetrics
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaIngestionSource
import alanna.figma.api.FigmaRestClient
import alanna.figma.target.FigmaTarget
import alanna.figma.transform.FigmaIrTransformer
import alanna.profiler.PipelinePhase
import alanna.profiler.PipelineProfiler
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * Coordinates the sequential, Fail-Fast UI validation and IR-inspection pipelines (A.19 §4.3).
 *
 * Execution order:
 * 1. Verifies that the Kotlin source file exists.
 * 2. Parses Kotlin AST syntactically via [KotlinFileParser] (fails fast on syntax errors).
 * 3. Resolves the target Composable via [TargetComposableResolver].
 * 4. Transforms Compose AST to canonical IR ([ComposeIrTransformer]) and executes [desugarSpacers]
 *    and [flattenRedundantBoxes] while collecting [PreDiffWarning]s.
 * 5. Ingests Figma design specification via [FigmaIngestionService] (only if source is valid).
 * 6. Transforms Figma AST to canonical IR ([FigmaIrTransformer]) and executes [pruneSystemUiNodes]
 *    and [flattenRedundantBoxes].
 * 7. For [validate], executes [ConformanceDiffEngine] with [ValidationContext] (`toleranceDp` and `warnings`).
 */
open class ValidationPipelineOrchestrator(
    private val environmentManager: PsiEnvironmentManager = PsiEnvironmentManager(),
    private val enableInMemoryCache: Boolean = false,
    private val kotlinFileParser: KotlinFileParser = KotlinFileParser(
        environmentManager = environmentManager,
        astCache = if (enableInMemoryCache) PsiAstCache() else null
    ),
    private val composableResolver: TargetComposableResolver = TargetComposableResolver(),
    private val composeTransformer: ComposeIrTransformer = ComposeIrTransformer(
        themeFinder = ThemeFinder(kotlinFileParser, enableCache = enableInMemoryCache),
        externalComposableResolver = ExternalComposableResolver(kotlinFileParser, enableCache = enableInMemoryCache)
    ),
    private val figmaIngestionService: FigmaIngestionService = FigmaIngestionService(FigmaRestClient.create()),
    private val figmaTransformer: FigmaIrTransformer = FigmaIrTransformer,
    private val diffEngine: ConformanceDiffEngine = createDefaultDiffEngine(),
    private val nanoTimeProvider: () -> Long = System::nanoTime
) : PipelineOrchestrator {

    private data class CachedFigmaIr(
        val target: FigmaTarget,
        val ir: LayoutNode,
        val localFileModifiedTime: FileTime? = null,
        val localFileSize: Long? = null
    )

    private val figmaCacheLock = Any()
    private var cachedFigmaIr: CachedFigmaIr? = null

    /**
     * Executes Compose extraction, Figma ingestion, and `:diff` conformance checking for [request].
     *
     * @param request Validation parameters including required source, Figma target, and dp tolerance.
     * @return [ValidationResult.Success] containing diff diagnostics, IR trees, and optional profile, or [PipelineFailure].
     */
    override fun validate(request: ValidateRequest): ValidationResult {
        val profiler = if (request.options.profile) PipelineProfiler(nanoTimeProvider) else null
        kotlinFileParser.clearAccessedFiles()

        val composeResult = when (val result = extractComposeIr(request.sourcePath, request.options, profiler)) {
            is IrResult.Failure -> return result.error
            is IrResult.Success -> result
        }
        val watchedSourceFiles = kotlinFileParser.snapshotAccessedFiles()

        val figmaResult = when (val result = extractFigmaIr(request.target, request.options, profiler)) {
            is IrResult.Failure -> return result.error
            is IrResult.Success -> result
        }

        val context = ValidationContext(
            toleranceDp = request.toleranceDp,
            preDiffWarnings = composeResult.warnings
        )
        val diagnostics = measurePhase(profiler, PipelinePhase.DIFFING) {
            diffEngine.diff(
                figmaTree = figmaResult.ir,
                composeTree = composeResult.ir,
                context = context
            )
        }

        return ValidationResult.Success(
            diagnostics = diagnostics,
            composeIr = composeResult.ir,
            figmaIr = figmaResult.ir,
            warnings = composeResult.warnings,
            profile = profiler?.build(),
            watchedSourceFiles = watchedSourceFiles
        )
    }

    override fun invalidateSourceCache(path: Path) {
        kotlinFileParser.invalidateCache(path)
    }

    /**
     * Extracts and normalizes the requested IR tree(s) for [request] without invoking `:diff` (FR-19).
     *
     * @param request Selective IR dump request.
     * @return [DumpIrResult.Success] containing the requested IR trees and optional profile, or [PipelineFailure].
     */
    override fun dumpIr(request: DumpIrRequest): DumpIrResult {
        val profiler = if (request.options.profile) PipelineProfiler(nanoTimeProvider) else null
        var composeIr: LayoutNode? = null
        var figmaIr: LayoutNode? = null
        var warnings: List<PreDiffWarning> = emptyList()

        if (request.dumpTarget.includesCompose) {
            val sourcePath = request.sourcePath ?: return PipelineFailure.ConfigurationError(
                "Missing Kotlin source file path for Compose IR dump."
            )
            when (val result = extractComposeIr(sourcePath, request.options, profiler)) {
                is IrResult.Failure -> return result.error
                is IrResult.Success -> {
                    composeIr = result.ir
                    warnings = result.warnings
                }
            }
        }

        if (request.dumpTarget.includesFigma) {
            val target = request.target ?: return PipelineFailure.ConfigurationError(
                "Missing Figma design target for Figma IR dump."
            )
            figmaIr = when (val result = extractFigmaIr(target, request.options, profiler)) {
                is IrResult.Failure -> return result.error
                is IrResult.Success -> result.ir
            }
        }

        return DumpIrResult.Success(
            target = request.dumpTarget,
            composeIr = composeIr,
            figmaIr = figmaIr,
            warnings = warnings,
            profile = profiler?.build()
        )
    }

    /**
     * Parses, resolves, transforms, and normalizes Compose source code into canonical IR and pre-diff warnings.
     */
    private fun extractComposeIr(
        sourcePath: Path,
        options: IngestionOptions,
        profiler: PipelineProfiler?
    ): IrResult {
        if (!Files.exists(sourcePath) || !Files.isRegularFile(sourcePath)) {
            return IrResult.Failure(
                PipelineFailure.ConfigurationError(
                    "Kotlin source file not found at '$sourcePath'."
                )
            )
        }

        val psiStart = if (profiler != null) nanoTimeProvider() else 0L
        val parsedFile = try {
            kotlinFileParser.parseFile(sourcePath)
        } catch (e: KotlinSyntaxException) {
            val firstError = e.errors.firstOrNull()
            return IrResult.Failure(
                PipelineFailure.SourceError(
                    message = "Kotlin syntax error in '${sourcePath.fileName}':\n${e.formatCompilerErrors()}",
                    location = firstError?.location
                )
            )
        } catch (e: Exception) {
            return IrResult.Failure(
                PipelineFailure.SourceError(
                    message = "Failed to parse Kotlin source file '$sourcePath': ${e.message}"
                )
            )
        }

        val resolution = try {
            composableResolver.resolve(parsedFile, options.composableName)
        } catch (e: ComposableResolutionException) {
            return IrResult.Failure(
                PipelineFailure.SourceError(
                    message = "Failed to resolve target Composable in '${sourcePath.fileName}': ${e.message}"
                )
            )
        } catch (e: Exception) {
            return IrResult.Failure(
                PipelineFailure.SourceError(
                    message = "Unexpected error resolving Composable: ${e.message}"
                )
            )
        }
        profiler?.record(PipelinePhase.PSI_PARSE, nanoTimeProvider() - psiStart)

        return try {
            val (ir, warnings) = if (profiler == null) {
                val rawIr = composeTransformer.transform(
                    parsedFile = parsedFile,
                    resolution = resolution
                )
                val flattened = rawIr.desugarSpacers().flattenRedundantBoxes()
                val collectedWarnings = flattened.warnings + flattened.node.collectSuggestedTokenWarnings()
                flattened.node to collectedWarnings
            } else {
                val transformStart = nanoTimeProvider()
                var themeDurationNanos = 0L
                val rawIr = composeTransformer.transform(
                    parsedFile = parsedFile,
                    resolution = resolution,
                    nanoTimeProvider = nanoTimeProvider,
                    onThemeResolved = { themeDurationNanos = it }
                )
                val totalTransformNanos = (nanoTimeProvider() - transformStart).coerceAtLeast(0L)
                val boundedThemeNanos = themeDurationNanos.coerceIn(0L, totalTransformNanos)
                profiler.record(PipelinePhase.COMPOSE_THEME, boundedThemeNanos)
                profiler.record(PipelinePhase.COMPOSE_IR, (totalTransformNanos - boundedThemeNanos).coerceAtLeast(0L))

                measurePhase(profiler, PipelinePhase.COMPOSE_PASSES) {
                    val flattened = rawIr.desugarSpacers().flattenRedundantBoxes()
                    val collectedWarnings = flattened.warnings + flattened.node.collectSuggestedTokenWarnings()
                    flattened.node to collectedWarnings
                }
            }
            IrResult.Success(ir = ir, warnings = warnings)
        } catch (e: Exception) {
            IrResult.Failure(
                PipelineFailure.SourceError(
                    message = "Failed to transform Compose AST to IR: ${e.message}"
                )
            )
        }
    }

    /**
     * Ingests a Figma design node and transforms it into canonical IR.
     */
    private fun extractFigmaIr(
        target: FigmaTarget,
        options: IngestionOptions,
        profiler: PipelineProfiler?
    ): IrResult {
        if (enableInMemoryCache && !options.refresh) {
            val cachedHit = lookupFreshFigmaIr(target, profiler)
            if (cachedHit != null) {
                return IrResult.Success(cachedHit)
            }
        }

        val ingestion = try {
            runBlocking {
                figmaIngestionService.fetchParsedDocument(
                    target = target,
                    refresh = options.refresh,
                    noCache = options.noCache,
                    token = options.token
                )
            }
        } catch (e: FigmaApiException) {
            return IrResult.Failure(
                PipelineFailure.FigmaError(
                    message = "Figma API error: ${e.message}"
                )
            )
        } catch (e: IllegalArgumentException) {
            return IrResult.Failure(
                PipelineFailure.FigmaError(
                    message = "Figma ingestion error: ${e.message}"
                )
            )
        } catch (e: Exception) {
            return IrResult.Failure(
                PipelineFailure.FigmaError(
                    message = "Failed to ingest Figma design '$target': ${e.message}"
                )
            )
        }
        profiler?.recordFigmaIngestion(ingestion.metrics)

        return try {
            val ir = measurePhase(profiler, PipelinePhase.FIGMA_IR) {
                val rawIr = figmaTransformer.transform(ingestion.document)
                rawIr.pruneSystemUiNodes().flattenRedundantBoxes().node
            }
            if (enableInMemoryCache) {
                storeFigmaIrInCache(target, ir)
            }
            IrResult.Success(ir)
        } catch (e: Exception) {
            IrResult.Failure(
                PipelineFailure.FigmaError(
                    message = "Failed to transform Figma AST to canonical IR: ${e.message}"
                )
            )
        }
    }

    private fun lookupFreshFigmaIr(target: FigmaTarget, profiler: PipelineProfiler?): LayoutNode? {
        val lookupStart = if (profiler != null) nanoTimeProvider() else 0L
        val cached = synchronized(figmaCacheLock) { cachedFigmaIr } ?: return null
        if (cached.target != target) {
            return null
        }

        if (target is FigmaTarget.LocalFile) {
            if (!Files.isRegularFile(target.jsonPath)) {
                synchronized(figmaCacheLock) { cachedFigmaIr = null }
                return null
            }
            val attrs = Files.readAttributes(target.jsonPath, BasicFileAttributes::class.java)
            if (cached.localFileModifiedTime != attrs.lastModifiedTime() || cached.localFileSize != attrs.size()) {
                synchronized(figmaCacheLock) { cachedFigmaIr = null }
                return null
            }
        }

        if (profiler != null) {
            val lookupNanos = (nanoTimeProvider() - lookupStart).coerceAtLeast(0L)
            profiler.recordFigmaIngestion(
                FigmaIngestionMetrics(
                    source = FigmaIngestionSource.CACHE_HIT,
                    localDurationNanos = lookupNanos,
                    networkDurationNanos = 0L
                )
            )
            profiler.record(PipelinePhase.FIGMA_IR, 0L)
        }
        return cached.ir
    }

    private fun storeFigmaIrInCache(target: FigmaTarget, ir: LayoutNode) {
        val entry = when (target) {
            is FigmaTarget.LocalFile -> {
                if (!Files.isRegularFile(target.jsonPath)) {
                    CachedFigmaIr(target = target, ir = ir)
                } else {
                    val attrs = Files.readAttributes(target.jsonPath, BasicFileAttributes::class.java)
                    CachedFigmaIr(
                        target = target,
                        ir = ir,
                        localFileModifiedTime = attrs.lastModifiedTime(),
                        localFileSize = attrs.size()
                    )
                }
            }
            is FigmaTarget.Remote -> CachedFigmaIr(target = target, ir = ir)
        }
        synchronized(figmaCacheLock) {
            cachedFigmaIr = entry
        }
    }

    private inline fun <T> measurePhase(
        profiler: PipelineProfiler?,
        phase: PipelinePhase,
        block: () -> T
    ): T {
        if (profiler == null) {
            return block()
        }
        return profiler.measure(phase, block = block)
    }

    private sealed interface IrResult {
        data class Success(
            val ir: LayoutNode,
            val warnings: List<PreDiffWarning> = emptyList()
        ) : IrResult

        data class Failure(val error: PipelineFailure) : IrResult
    }

    override fun close() {
        figmaIngestionService.close()
        environmentManager.close()
    }

    companion object {
        /**
         * Creates the default [ConformanceDiffEngine] configured with all four canonical validation
         * rules (`TopologyRule`, `SpacingToleranceRule`, `SizingConstraintRule`, `StyleTokenRule`).
         *
         * @return Ready-to-use [ConformanceDiffEngine] instance.
         */
        fun createDefaultDiffEngine(): ConformanceDiffEngine {
            val ruleEngine = CompositeRuleEngine(
                TopologyRule(),
                SpacingToleranceRule(),
                SizingConstraintRule(),
                StyleTokenRule()
            )
            return ConformanceDiffEngine(nodePairEvaluator = ruleEngine)
        }
    }
}
