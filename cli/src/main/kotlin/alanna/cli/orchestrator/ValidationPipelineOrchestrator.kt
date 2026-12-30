package alanna.cli.orchestrator

import alanna.cli.profiler.PipelinePhase
import alanna.cli.profiler.PipelineProfiler
import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.material3.Material3Selection
import alanna.compose.parser.material3.Material3VersionResolver
import alanna.compose.parser.theme.ThemeFinder
import alanna.compose.psi.ComposableResolutionException
import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.psi.ParsedKotlinFile
import alanna.compose.psi.PsiAstCache
import alanna.compose.psi.PsiEnvironmentManager
import alanna.compose.psi.TargetComposableResolution
import alanna.compose.psi.TargetComposableResolver
import alanna.core.ir.ComposeMatchHints
import alanna.core.ir.ComposeMatchHintsBuilder
import alanna.core.ir.DesignBounds
import alanna.core.ir.DesignSectionHints
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.LayoutNode
import alanna.core.ir.transform.PreDiffWarning
import alanna.core.ir.transform.collectSuggestedTokenWarnings
import alanna.core.ir.transform.desugarSpacers
import alanna.core.ir.transform.flattenRedundantBoxes
import alanna.design.DesignIngestionMetrics
import alanna.design.DesignIngestionSource
import alanna.design.DesignProviderId
import alanna.design.DesignTarget
import alanna.diff.engine.ConformanceDiffEngine
import alanna.diff.rules.CompositeRuleEngine
import alanna.diff.rules.SizingConstraintRule
import alanna.diff.rules.SpacingToleranceRule
import alanna.diff.rules.StyleTokenRule
import alanna.diff.rules.TopologyRule
import alanna.diff.shared.RunScope
import alanna.diff.shared.ValidationContext
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.transform.FigmaIrTransformer
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * Coordinates the sequential, Fail-Fast UI validation and IR-inspection pipelines.
 *
 * Execution order:
 * 1. Verifies that the Kotlin source file exists.
 * 2. Parses Kotlin AST syntactically via [KotlinFileParser] (fails fast on syntax errors).
 * 3. Resolves the target Composable via [TargetComposableResolver].
 * 4. Transforms Compose AST to canonical IR ([ComposeIrTransformer]) and executes [desugarSpacers]
 *    and [flattenRedundantBoxes] while collecting [PreDiffWarning]s.
 * 5. Ingests Figma design specification via [FigmaIngestionService] (only if source is valid).
 * 6. Transforms Figma AST to canonical IR ([FigmaIrTransformer]) and executes `pruneSystemUiNodes`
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
    private val nanoTimeProvider: () -> Long = System::nanoTime,
    private val designAdapters: Map<DesignProviderId, DesignSourceAdapter> = mapOf(
        DesignProviderId.FIGMA to FigmaDesignAdapter(figmaIngestionService, figmaTransformer),
        DesignProviderId.PENPOT to PenpotDesignAdapter()
    )
) : PipelineOrchestrator {

    /**
     * Design IR kept in memory between watch runs, with the local file's timestamp and size
     * so a changed design file is read again.
     */
    private data class CachedDesignIr(
        val target: DesignTarget,
        val comparison: Boolean,
        val result: IrResult.Success,
        val localFileModifiedTime: FileTime? = null,
        val localFileSize: Long? = null
    )

    private val designCacheLock = Any()
    private var cachedDesignIr: CachedDesignIr? = null

    /**
     * Executes Compose extraction, Figma ingestion, and `:diff` conformance checking for [request].
     *
     * @param request Validation parameters including required source, Figma target, and dp tolerance.
     * @return [ValidationResult.Success] containing diff diagnostics, IR trees, and optional profile, or [PipelineFailure].
     */
    override fun validate(request: ValidateRequest): ValidationResult {
        try {
            val profiler = if (request.options.profile) PipelineProfiler(nanoTimeProvider) else null
            kotlinFileParser.clearAccessedFiles()

            val composeResult = when (val result = extractComposeIr(
                sourcePath = request.sourcePath,
                options = request.options,
                profiler = profiler,
                includeSuggestedTokenWarnings = false,
                collectMatchHints = true
            )) {
                is IrResult.Failure -> return withWatchedFiles(result.error)
                is IrResult.Success -> result
            }
            val watchedSourceFiles = kotlinFileParser.snapshotAccessedFiles() + composeResult.resourceFiles

            val designResult = when (val result = extractDesignIr(request.target, request.options, profiler, comparison = true)) {
                is IrResult.Failure -> return result.error
                is IrResult.Success -> result
            }

            val context = ValidationContext(
                run = RunScope(
                    toleranceDp = request.toleranceDp,
                    preDiffWarnings = composeResult.warnings,
                    matchHints = LayoutMatchHints(designResult.designHints, composeResult.composeHints, designResult.designBounds)
                )
            )
            val report = try {
                measurePhase(profiler, PipelinePhase.DIFFING) {
                    diffEngine.check(figmaTree = designResult.ir, composeTree = composeResult.ir, context = context)
                }
            } catch (e: Exception) {
                return PipelineFailure.InternalError("comparing the code with the design", e, watchedSourceFiles)
            }

            return ValidationResult.Success(
                diagnostics = report.diagnostics,
                composeIr = composeResult.ir,
                figmaIr = designResult.ir,
                warnings = composeResult.warnings,
                profile = profiler?.build(),
                watchedSourceFiles = watchedSourceFiles,
                notCompared = report.notCompared,
                material3 = composeResult.material3,
                provider = request.target.provider
            )
        } catch (e: StackOverflowError) {
            return deepNestingError(e)
        }
    }

    /**
     * Builds the error for code or a design that is nested so deeply that Java runs out of stack space, e.g.
     * thousands of parentheses. A [StackOverflowError] is not an [Exception], so the steps do not catch it.
     */
    private fun deepNestingError(error: StackOverflowError): PipelineFailure.InternalError =
        PipelineFailure.InternalError("following deeply nested code or layers", error, kotlinFileParser.snapshotAccessedFiles())

    /**
     * Adds the Kotlin files read so far to an error from reading the Compose code, so `--watch` also
     * follows a broken file that is not the screen itself, e.g. `Shape.kt`.
     */
    private fun withWatchedFiles(error: PipelineFailure): PipelineFailure = when (error) {
        is PipelineFailure.SourceError -> error.copy(watchedSourceFiles = kotlinFileParser.snapshotAccessedFiles())
        is PipelineFailure.InternalError -> error.copy(watchedSourceFiles = kotlinFileParser.snapshotAccessedFiles())
        else -> error
    }

    /**
     * Drops the cached Kotlin syntax tree for [path], so the next run parses the file again.
     *
     * @param path Kotlin source file that changed on disk.
     */
    override fun invalidateSourceCache(path: Path) {
        kotlinFileParser.invalidateCache(path)
    }

    /**
     * Extracts and normalizes the requested IR tree(s) for [request] without invoking `:diff` (FR-19).
     *
     * @param request Selective IR dump request.
     * @return [DumpIrResult.Success] containing the requested IR trees and optional profile, or [PipelineFailure].
     */
    override fun dumpIr(request: DumpIrRequest): DumpIrResult =
        try {
            extractRequestedIr(request)
        } catch (e: StackOverflowError) {
            deepNestingError(e)
        }

    /** Extracts the side or sides that [request] asks for, and stops at the first failure. */
    private fun extractRequestedIr(request: DumpIrRequest): DumpIrResult {
        val profiler = if (request.options.profile) PipelineProfiler(nanoTimeProvider) else null
        var composeIr: LayoutNode? = null
        var figmaIr: LayoutNode? = null
        var warnings: List<PreDiffWarning> = emptyList()

        if (request.dumpTarget.includesCompose) {
            val sourcePath = request.sourcePath ?: return PipelineFailure.ConfigurationError(
                "Missing Kotlin source file path for Compose IR dump."
            )
            when (val result = extractComposeIr(
                sourcePath = sourcePath,
                options = request.options,
                profiler = profiler,
                includeSuggestedTokenWarnings = true
            )) {
                is IrResult.Failure -> return result.error
                is IrResult.Success -> {
                    composeIr = result.ir
                    warnings = result.warnings
                }
            }
        }

        if (request.dumpTarget.includesDesign) {
            val target = request.target ?: return PipelineFailure.ConfigurationError(
                "Missing design target for design IR dump."
            )
            figmaIr = when (val result = extractDesignIr(target, request.options, profiler)) {
                is IrResult.Failure -> return result.error
                is IrResult.Success -> result.ir
            }
        }

        return DumpIrResult.Success(
            target = request.dumpTarget,
            composeIr = composeIr,
            figmaIr = figmaIr,
            warnings = warnings,
            profile = profiler?.build(),
            provider = request.target?.provider
        )
    }

    /**
     * Parses, resolves, transforms, and normalizes Compose source code into canonical IR and pre-diff warnings.
     *
     * @param sourcePath Filesystem path to the target Kotlin source file.
     * @param options Ingestion options specifying optional target Composable selection.
     * @param profiler Optional phase profiler; when null, timing instrumentation is skipped.
     * @param includeSuggestedTokenWarnings Whether to include tree-wide suggested token warnings in the result.
     * @param collectMatchHints Whether to retain extra information for the comparison.
     * @return [IrResult.Success] containing normalized IR and warnings, or [IrResult.Failure] on the first error.
     */
    private fun extractComposeIr(
        sourcePath: Path,
        options: IngestionOptions,
        profiler: PipelineProfiler?,
        includeSuggestedTokenWarnings: Boolean = true,
        collectMatchHints: Boolean = false
    ): IrResult {
        if (!Files.exists(sourcePath) || !Files.isRegularFile(sourcePath)) {
            return IrResult.Failure(
                PipelineFailure.ConfigurationError(
                    "Kotlin source file not found at '$sourcePath'."
                )
            )
        }

        val (parsedFile, resolution) = when (
            val parsed = parseAndResolveComposable(sourcePath, options.composableName, profiler)
        ) {
            is StepResult.Failure -> return IrResult.Failure(parsed.error)
            is StepResult.Success -> parsed.value
        }

        return try {
            // Read on every run, so `--watch` picks up a changed version in the Gradle files.
            val material3 = Material3VersionResolver.resolve(sourcePath, options.material3Version)
            val hints = if (collectMatchHints) ComposeMatchHintsBuilder() else null
            val resourceFiles = linkedSetOf<Path>()
            val rawIr = transformComposeAst(parsedFile, resolution, profiler, hints, resourceFiles, material3.defaults)
            val (ir, warnings) = measurePhase(profiler, PipelinePhase.COMPOSE_PASSES) {
                normalizeComposeIr(rawIr, includeSuggestedTokenWarnings, hints?.let { it::replaceNode })
            }
            IrResult.Success(
                ir = ir,
                warnings = warnings,
                composeHints = hints?.build() ?: ComposeMatchHints.EMPTY,
                resourceFiles = resourceFiles,
                material3 = material3
            )
        } catch (e: Exception) {
            IrResult.Failure(extractionError(e))
        }
    }

    /**
     * Builds the error for an extraction that stopped, e.g. at a syntax error in a theme file or in a
     * file with a composable that the screen uses. An exception that is not about the user's files is
     * an internal error.
     */
    private fun extractionError(error: Exception): PipelineFailure = when (error) {
        is KotlinSyntaxException -> syntaxError(error)
        // Java wraps a folder that cannot be read while its files are listed in UncheckedIOException.
        is IOException, is UncheckedIOException ->
            PipelineFailure.SourceError("Failed to read a file that the screen uses: ${error.message}")
        else -> PipelineFailure.InternalError(READING_COMPOSE, error)
    }

    /**
     * Parses [sourcePath] into a PSI file, resolves the target Composable, and records `PSI_PARSE` timing.
     *
     * @param sourcePath Filesystem path to the Kotlin source file.
     * @param composableName Optional explicit Composable function name override.
     * @param profiler Optional phase profiler used to record combined parsing and resolution duration.
     * @return [StepResult.Success] with the parsed file and resolution, or [StepResult.Failure] if either fails.
     */
    private fun parseAndResolveComposable(
        sourcePath: Path,
        composableName: String?,
        profiler: PipelineProfiler?
    ): StepResult<Pair<ParsedKotlinFile, TargetComposableResolution>> {
        val psiStart = if (profiler != null) nanoTimeProvider() else 0L
        val parsedFile = when (val parseResult = parseKotlinSource(sourcePath)) {
            is StepResult.Failure -> return parseResult
            is StepResult.Success -> parseResult.value
        }
        val resolution = when (val resolveResult = resolveTargetComposable(parsedFile, sourcePath, composableName)) {
            is StepResult.Failure -> return resolveResult
            is StepResult.Success -> resolveResult.value
        }

        // Only record PSI_PARSE after both syntactic parsing and target Composable resolution succeed.
        profiler?.record(PipelinePhase.PSI_PARSE, nanoTimeProvider() - psiStart)
        return StepResult.Success(parsedFile to resolution)
    }

    /**
     * Parses a Kotlin source file via [kotlinFileParser] and maps syntax or I/O errors to
     * [PipelineFailure.SourceError], and other exceptions to [PipelineFailure.InternalError].
     *
     * @param sourcePath Filesystem path to the Kotlin source file.
     * @return [StepResult.Success] wrapping [ParsedKotlinFile], or [StepResult.Failure] on parse failure.
     */
    private fun parseKotlinSource(sourcePath: Path): StepResult<ParsedKotlinFile> =
        try {
            StepResult.Success(kotlinFileParser.parseFile(sourcePath))
        } catch (e: KotlinSyntaxException) {
            StepResult.Failure(syntaxError(e))
        } catch (e: IOException) {
            StepResult.Failure(unreadableSource(sourcePath, e))
        } catch (e: IllegalArgumentException) {
            // KotlinFileParser reports a file that is not a `.kt` file with IllegalArgumentException.
            StepResult.Failure(unreadableSource(sourcePath, e))
        } catch (e: Exception) {
            StepResult.Failure(PipelineFailure.InternalError(READING_COMPOSE, e))
        }

    private fun unreadableSource(sourcePath: Path, error: Exception): PipelineFailure.SourceError =
        PipelineFailure.SourceError("Failed to parse Kotlin source file '$sourcePath': ${error.message}")

    /**
     * Builds the error for a Kotlin file with syntax errors. It names the file and lists every error.
     */
    private fun syntaxError(error: KotlinSyntaxException): PipelineFailure.SourceError {
        val location = error.errors.first().location
        return PipelineFailure.SourceError(
            message = "Kotlin syntax error in '${Path.of(location.file).fileName}':\n${error.formatCompilerErrors()}",
            location = location
        )
    }

    /**
     * Resolves the target `@Composable` inside [parsedFile] and maps resolution failures to [PipelineFailure.SourceError].
     *
     * @param parsedFile Parsed PSI representation of the Kotlin source file.
     * @param sourcePath Original filesystem path used in user-facing diagnostic messages.
     * @param composableName Optional explicit Composable name to select instead of convention matching.
     * @return [StepResult.Success] wrapping [TargetComposableResolution], or [StepResult.Failure] if resolution fails.
     */
    private fun resolveTargetComposable(
        parsedFile: ParsedKotlinFile,
        sourcePath: Path,
        composableName: String?
    ): StepResult<TargetComposableResolution> =
        try {
            StepResult.Success(composableResolver.resolve(parsedFile, composableName))
        } catch (e: ComposableResolutionException) {
            StepResult.Failure(
                PipelineFailure.SourceError(
                    message = "Failed to resolve target Composable in '${sourcePath.fileName}': ${e.message}"
                )
            )
        } catch (e: Exception) {
            StepResult.Failure(PipelineFailure.InternalError("choosing the composable", e))
        }

    /**
     * Transforms [parsedFile] and [resolution] into raw canonical IR while optionally splitting theme and IR timings.
     *
     * @param parsedFile Parsed PSI representation of the Kotlin source file.
     * @param resolution Target Composable resolution and intra-file function map.
     * @param profiler Optional phase profiler capturing `COMPOSE_THEME` and `COMPOSE_IR` durations separately.
     * @param matchHints Collector for information used to match the extracted layout.
     * @param resourceFiles Receives each resource file read during extraction, e.g. `res/values/strings.xml`,
     * so `--watch` reruns when it changes.
     * @param material3 Material 3 default values of the project's version.
     * @return Unnormalized [LayoutNode] root produced by [composeTransformer].
     */
    private fun transformComposeAst(
        parsedFile: ParsedKotlinFile,
        resolution: TargetComposableResolution,
        profiler: PipelineProfiler?,
        matchHints: ComposeMatchHintsBuilder?,
        resourceFiles: MutableSet<Path>,
        material3: Material3Defaults
    ): LayoutNode {
        if (profiler == null) {
            return composeTransformer.transform(
                parsedFile = parsedFile,
                resolution = resolution,
                matchHints = matchHints,
                onResourceRead = { resourceFiles.add(it) },
                material3 = material3
            )
        }

        val transformStart = nanoTimeProvider()
        var themeDurationNanos = 0L
        val rawIr = composeTransformer.transform(
            parsedFile = parsedFile,
            resolution = resolution,
            nanoTimeProvider = nanoTimeProvider,
            onThemeResolved = { themeDurationNanos = it },
            matchHints = matchHints,
            onResourceRead = { resourceFiles.add(it) },
            material3 = material3
        )
        val totalTransformNanos = (nanoTimeProvider() - transformStart).coerceAtLeast(0L)
        // Clamp theme lookup time to the total transform duration to avoid negative COMPOSE_IR remainder on clock jitter.
        val boundedThemeNanos = themeDurationNanos.coerceIn(0L, totalTransformNanos)
        profiler.record(PipelinePhase.COMPOSE_THEME, boundedThemeNanos)
        profiler.record(PipelinePhase.COMPOSE_IR, (totalTransformNanos - boundedThemeNanos).coerceAtLeast(0L))
        return rawIr
    }

    /**
     * Applies canonical Compose normalization passes and collects pre-diff warnings from [rawIr].
     *
     * @param rawIr Unnormalized root [LayoutNode] emitted by [composeTransformer].
     * @param includeSuggestedTokenWarnings Whether to append tree-wide suggested dimension token warnings.
     * @param onNodeReplaced Optional observer for nodes replaced while normalizing the layout.
     * @return Pair of the normalized [LayoutNode] tree and collected [PreDiffWarning] list.
     */
    private fun normalizeComposeIr(
        rawIr: LayoutNode,
        includeSuggestedTokenWarnings: Boolean,
        onNodeReplaced: ((LayoutNode, LayoutNode) -> Unit)?
    ): Pair<LayoutNode, List<PreDiffWarning>> {
        val flattened = rawIr.desugarSpacers(onNodeReplaced).flattenRedundantBoxes(onNodeReplaced)
        val warnings = if (includeSuggestedTokenWarnings) {
            flattened.warnings + flattened.node.collectSuggestedTokenWarnings()
        } else {
            flattened.warnings
        }
        return flattened.node to warnings
    }

    /**
     * Ingests a design target through its registered [DesignSourceAdapter] and transforms it into canonical IR.
     *
     * @param comparison Whether to remove system chrome before comparing against Compose.
     */
    private fun extractDesignIr(
        target: DesignTarget,
        options: IngestionOptions,
        profiler: PipelineProfiler?,
        comparison: Boolean = false
    ): IrResult {
        if (enableInMemoryCache && !options.refresh) {
            val cachedHit = lookupFreshDesignIr(target, profiler, comparison)
            if (cachedHit != null) {
                return cachedHit
            }
        }

        val adapter = designAdapters[target.provider] ?: return IrResult.Failure(
            PipelineFailure.ConfigurationError(
                "Design provider '${target.provider.cliName}' is not registered in this orchestrator."
            )
        )

        return when (val outcome = adapter.extract(target, options, profiler, comparison)) {
            is DesignExtractionOutcome.Failure -> IrResult.Failure(outcome.error)
            is DesignExtractionOutcome.Success -> {
                val result = IrResult.Success(
                    ir = outcome.result.ir,
                    designHints = outcome.result.designHints,
                    designBounds = outcome.result.designBounds
                )
                if (enableInMemoryCache) {
                    storeDesignIrInCache(target, result, comparison)
                }
                result
            }
        }
    }

    /**
     * Returns the cached design IR when it was built for the same target and mode, and a local
     * design file has not changed since. A stale or missing file clears the cache.
     */
    private fun lookupFreshDesignIr(target: DesignTarget, profiler: PipelineProfiler?, comparison: Boolean): IrResult.Success? {
        val lookupStart = if (profiler != null) nanoTimeProvider() else 0L
        val cached = synchronized(designCacheLock) { cachedDesignIr } ?: return null
        if (cached.target != target || cached.comparison != comparison) {
            return null
        }

        val localFile = target.localPath
        if (localFile != null) {
            if (!Files.isRegularFile(localFile)) {
                synchronized(designCacheLock) { cachedDesignIr = null }
                return null
            }
            val attrs = Files.readAttributes(localFile, BasicFileAttributes::class.java)
            if (cached.localFileModifiedTime != attrs.lastModifiedTime() || cached.localFileSize != attrs.size()) {
                synchronized(designCacheLock) { cachedDesignIr = null }
                return null
            }
        }

        if (profiler != null) {
            val lookupNanos = (nanoTimeProvider() - lookupStart).coerceAtLeast(0L)
            profiler.recordDesignIngestion(
                DesignIngestionMetrics(
                    source = DesignIngestionSource.CACHE_HIT,
                    localDurationNanos = lookupNanos,
                    networkDurationNanos = 0L
                )
            )
            profiler.record(PipelinePhase.DESIGN_IR, 0L)
        }
        return cached.result
    }

    /**
     * Caches the design IR, with the timestamp and size of a local design file when applicable.
     */
    private fun storeDesignIrInCache(target: DesignTarget, result: IrResult.Success, comparison: Boolean) {
        val localFile = target.localPath
        val entry = if (localFile != null && Files.isRegularFile(localFile)) {
            val attrs = Files.readAttributes(localFile, BasicFileAttributes::class.java)
            CachedDesignIr(
                target = target,
                comparison = comparison,
                result = result,
                localFileModifiedTime = attrs.lastModifiedTime(),
                localFileSize = attrs.size()
            )
        } else {
            CachedDesignIr(target = target, comparison = comparison, result = result)
        }
        synchronized(designCacheLock) {
            cachedDesignIr = entry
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

    /**
     * Outcome wrapper for intermediate pipeline sub-steps returning either a typed `value` or a [PipelineFailure].
     */
    private sealed interface StepResult<out T> {
        /**
         * A pipeline step that produced [value].
         */
        data class Success<out T>(val value: T) : StepResult<T>
        /**
         * A pipeline step that stopped the run with [error].
         */
        data class Failure(val error: PipelineFailure) : StepResult<Nothing>
    }

    /**
     * Result of extracting one side (Compose or Figma) into normalized IR.
     */
    private sealed interface IrResult {
        /**
         * Normalized IR with the warnings, matching hints and resource files collected on the way.
         */
        data class Success(
            val ir: LayoutNode,
            val warnings: List<PreDiffWarning> = emptyList(),
            val composeHints: ComposeMatchHints = ComposeMatchHints.EMPTY,
            val designHints: Map<String, DesignSectionHints> = emptyMap(),
            val designBounds: Map<String, DesignBounds> = emptyMap(),
            val resourceFiles: Set<Path> = emptySet(),
            val material3: Material3Selection? = null
        ) : IrResult

        /**
         * Extraction stopped with [error].
         */
        data class Failure(val error: PipelineFailure) : IrResult
    }

    /**
     * Closes the registered design adapters and the PSI environment owned by this orchestrator.
     */
    override fun close() {
        designAdapters.values.forEach { it.close() }
        environmentManager.close()
    }

    companion object {
        // What Alanna was doing, as written in the message of an internal error.
        private const val READING_COMPOSE = "reading the Compose code"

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
