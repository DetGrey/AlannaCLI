package alanna.cli.orchestrator

import alanna.cli.profiler.PipelinePhase
import alanna.cli.profiler.PipelineProfiler
import alanna.core.ir.LayoutMatchHints
import alanna.core.ir.transform.flattenRedundantBoxes
import alanna.core.ir.transform.pruneSystemUiNodes
import alanna.design.DesignExtractionResult
import alanna.design.DesignProviderId
import alanna.design.DesignTarget
import alanna.figma.api.FigmaApiException
import alanna.figma.api.FigmaIngestionResult
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.target.FigmaTarget
import alanna.figma.transform.FigmaDesignHintsCollector
import alanna.figma.transform.FigmaIrTransformer
import alanna.figma.transform.InvalidRootNodeException
import alanna.figma.transform.MissingAutoLayoutException
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException

/**
 * Outcome of extracting and normalizing a design tree through a [DesignSourceAdapter].
 */
sealed interface DesignExtractionOutcome {
    /** Extraction succeeded and produced [result]. */
    data class Success(val result: DesignExtractionResult) : DesignExtractionOutcome

    /** Extraction stopped with [error]. */
    data class Failure(val error: PipelineFailure) : DesignExtractionOutcome
}

/**
 * Provider-neutral adapter invoked by [ValidationPipelineOrchestrator] to ingest a [DesignTarget]
 * and transform it into canonical IR with matching hints and bounds.
 */
interface DesignSourceAdapter : Closeable {
    /** Provider handled by this adapter. */
    val provider: DesignProviderId

    /**
     * Ingests [target] and transforms it into a normalized [DesignExtractionResult].
     *
     * @param target Target belonging to [provider].
     * @param options Shared ingestion options (refresh, noCache, token).
     * @param profiler Optional phase profiler receiving ingestion and IR timings.
     * @param comparison Whether system UI pruning should run before flattening.
     * @return [DesignExtractionOutcome.Success] or [DesignExtractionOutcome.Failure].
     */
    fun extract(
        target: DesignTarget,
        options: IngestionOptions,
        profiler: PipelineProfiler?,
        comparison: Boolean
    ): DesignExtractionOutcome
}

/**
 * [DesignSourceAdapter] backed by `:figma` ingestion, IR transformation, and design hints collection.
 *
 * @property ingestionService Figma API/file ingestion and caching service.
 * @property transformer Figma AST-to-IR transformer.
 */
class FigmaDesignAdapter(
    private val ingestionService: FigmaIngestionService = FigmaIngestionService(FigmaRestClient.create()),
    private val transformer: FigmaIrTransformer = FigmaIrTransformer
) : DesignSourceAdapter {

    override val provider: DesignProviderId = DesignProviderId.FIGMA

    override fun extract(
        target: DesignTarget,
        options: IngestionOptions,
        profiler: PipelineProfiler?,
        comparison: Boolean
    ): DesignExtractionOutcome {
        val figmaTarget = target as? FigmaTarget ?: return DesignExtractionOutcome.Failure(
            PipelineFailure.ConfigurationError(
                "Expected a Figma target for Figma adapter, received '${target.provider.cliName}'."
            )
        )
        val ingestion = when (val outcome = ingestDocument(figmaTarget, options)) {
            is IngestionOutcome.Failure -> return DesignExtractionOutcome.Failure(outcome.error)
            is IngestionOutcome.Success -> outcome.result
        }
        profiler?.recordDesignIngestion(ingestion.metrics)
        return transformDocument(ingestion, profiler, comparison)
    }

    /**
     * Fetches and parses the raw Figma document for [target], mapping known API and I/O failures
     * into [PipelineFailure.FigmaError] and unexpected errors into [PipelineFailure.InternalError].
     */
    private fun ingestDocument(target: FigmaTarget, options: IngestionOptions): IngestionOutcome = try {
        val result = runBlocking {
            ingestionService.fetchParsedDocument(
                target = target,
                refresh = options.refresh,
                noCache = options.noCache,
                token = options.token
            )
        }
        IngestionOutcome.Success(result)
    } catch (e: FigmaApiException) {
        IngestionOutcome.Failure(PipelineFailure.FigmaError.fromApiError(e))
    } catch (e: IllegalArgumentException) {
        IngestionOutcome.Failure(PipelineFailure.FigmaError.fromUnreadableResponse(e))
    } catch (e: IOException) {
        IngestionOutcome.Failure(
            PipelineFailure.FigmaError("Failed to ingest Figma design '$target': ${e.message}")
        )
    } catch (e: Exception) {
        IngestionOutcome.Failure(PipelineFailure.InternalError(READING_FIGMA_DESIGN, e))
    }

    /**
     * Transforms an ingested Figma document into canonical IR, collecting design hints and bounds.
     */
    private fun transformDocument(
        ingestion: FigmaIngestionResult,
        profiler: PipelineProfiler?,
        comparison: Boolean
    ): DesignExtractionOutcome = try {
        val extraction = measureIrPhase(profiler) {
            val rawIr = transformer.transform(ingestion.document)
            val designHints = FigmaDesignHintsCollector.collectDesignSectionHints(ingestion.document)
            val designBounds = FigmaDesignHintsCollector.collectDesignBounds(ingestion.document)
            val ir = if (comparison) rawIr.pruneSystemUiNodes(matchHints = LayoutMatchHints(designHints)) else rawIr
            DesignExtractionResult(
                ir = ir.flattenRedundantBoxes().node,
                designHints = designHints,
                designBounds = designBounds,
                metrics = ingestion.metrics
            )
        }
        DesignExtractionOutcome.Success(extraction)
    } catch (e: Exception) {
        DesignExtractionOutcome.Failure(mapTransformError(e))
    }

    /** Internal outcome of the raw Figma document ingestion sub-step. */
    private sealed interface IngestionOutcome {
        /** Raw Figma document ingestion succeeded with [result]. */
        data class Success(val result: FigmaIngestionResult) : IngestionOutcome

        /** Raw Figma document ingestion stopped with [error]. */
        data class Failure(val error: PipelineFailure) : IngestionOutcome
    }

    private fun mapTransformError(error: Exception): PipelineFailure = when (error) {
        is MissingAutoLayoutException, is InvalidRootNodeException ->
            PipelineFailure.FigmaError("Failed to transform Figma AST to canonical IR: ${error.message}")
        else -> PipelineFailure.InternalError(READING_FIGMA_DESIGN, error)
    }

    private inline fun <T> measureIrPhase(profiler: PipelineProfiler?, block: () -> T): T =
        if (profiler == null) block() else profiler.measure(PipelinePhase.DESIGN_IR, block = block)

    override fun close() {
        ingestionService.close()
    }

    private companion object {
        const val READING_FIGMA_DESIGN: String = "reading the Figma design"
    }
}
