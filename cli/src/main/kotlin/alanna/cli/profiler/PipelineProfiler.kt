package alanna.cli.profiler

import alanna.figma.api.FigmaIngestionMetrics
import alanna.figma.api.FigmaIngestionSource

/**
 * Distinct execution phases tracked by [PipelineProfiler] when `--profile` is enabled (FR-18).
 *
 * @property label Human-readable phase name displayed in benchmark output.
 */
enum class PipelinePhase(val label: String) {
    /** Kotlin PSI parsing and target composable resolution. */
    PSI_PARSE("PSI parse & composable resolution"),

    /** Theme file discovery, AST parsing, and typography extraction. */
    COMPOSE_THEME("Compose theme discovery & parsing"),

    /** Compose AST-to-IR transformation and multi-file inlining. */
    COMPOSE_IR("Compose IR mapping & inlining"),

    /** Compose IR normalization passes and pre-diff warning collection. */
    COMPOSE_PASSES("Compose IR normalization passes"),

    /** Figma cache lookup, local file read, or REST payload parsing & caching. */
    FIGMA_INGESTION("Figma ingestion"),

    /** Figma AST-to-IR transformation and normalization passes. */
    FIGMA_IR("Figma IR mapping & passes"),

    /** Synchronous conformance traversal and rule evaluation (`:diff`). */
    DIFFING("Conformance diffing"),

    /** Diagnostic formatting via `ReporterFactory` or `--dump-ir` rendering. */
    REPORTING("Diagnostic reporting")
}

/**
 * Immutable local timing measurement for a single [PipelinePhase] (FR-18).
 *
 * @property phase Measured pipeline phase.
 * @property durationNanos Elapsed local CPU/I/O duration in nanoseconds.
 * @property detail Optional sub-label (for example `"cache hit"` or `"remote API, local"`).
 */
data class PhaseTiming(
    val phase: PipelinePhase,
    val durationNanos: Long,
    val detail: String? = null
) {
    init {
        require(durationNanos >= 0L) {
            "Phase duration must be non-negative, but was $durationNanos ns."
        }
    }

    /** Elapsed duration converted to milliseconds. */
    val durationMillis: Double
        get() = durationNanos / NANOS_PER_MILLISECOND

    /** Formatted label combining [PipelinePhase.label] with optional [detail]. */
    val displayLabel: String
        get() = if (detail.isNullOrBlank()) phase.label else "${phase.label} ($detail)"

    private companion object {
        const val NANOS_PER_MILLISECOND: Double = 1_000_000.0
    }
}

/**
 * Immutable per-phase latency snapshot produced for `--profile` invocations (FR-18, NFR-01, NFR-02).
 *
 * Separates local CPU/I/O duration ([localTotalMillis]) from external network latency
 * ([externalNetworkMillis]) so both cached and cold-API runs can be evaluated accurately.
 *
 * @property phases Ordered list of measured local pipeline phases.
 * @property ingestionSource Origin of the Figma design payload, if Figma ingestion executed.
 * @property externalNetworkNanos External HTTPS request duration in nanoseconds (`0` unless remote API was called).
 */
data class PipelineProfile(
    val phases: List<PhaseTiming>,
    val ingestionSource: FigmaIngestionSource? = null,
    val externalNetworkNanos: Long = 0L
) {
    init {
        require(externalNetworkNanos >= 0L) {
            "External network duration must be non-negative, but was $externalNetworkNanos ns."
        }
    }

    /** Sum of all local phase durations in nanoseconds. */
    val localTotalNanos: Long
        get() = phases.sumOf { it.durationNanos }

    /** Sum of all local phase durations in milliseconds. */
    val localTotalMillis: Double
        get() = localTotalNanos / NANOS_PER_MILLISECOND

    /** External Figma REST API network duration in milliseconds. */
    val externalNetworkMillis: Double
        get() = externalNetworkNanos / NANOS_PER_MILLISECOND

    /** Combined local plus external network duration in nanoseconds. */
    val wallClockTotalNanos: Long
        get() = localTotalNanos + externalNetworkNanos

    /** Combined local plus external network duration in milliseconds. */
    val wallClockTotalMillis: Double
        get() = wallClockTotalNanos / NANOS_PER_MILLISECOND

    /**
     * Returns an immutable copy with [timing] appended at the end of [phases].
     *
     * @param timing Additional phase timing (typically [PipelinePhase.REPORTING]).
     * @return Updated [PipelineProfile] including [timing].
     */
    fun withPhase(timing: PhaseTiming): PipelineProfile = copy(phases = phases + timing)

    private companion object {
        const val NANOS_PER_MILLISECOND: Double = 1_000_000.0
    }
}

/**
 * Mutable per-run stopwatch accumulating [PhaseTiming] entries across pipeline phases (FR-18).
 *
 * @property nanoTimeProvider High-resolution monotonic clock provider (`System::nanoTime` by default).
 */
class PipelineProfiler(
    private val nanoTimeProvider: () -> Long = System::nanoTime
) {

    private val phases: MutableList<PhaseTiming> = mutableListOf()
    private var ingestionSource: FigmaIngestionSource? = null
    private var externalNetworkNanos: Long = 0L

    /**
     * Reads the active monotonic clock timestamp in nanoseconds.
     */
    @PublishedApi
    internal fun currentNanoTime(): Long = nanoTimeProvider()

    /**
     * Executes [block] and records its elapsed duration under [phase] on normal completion.
     *
     * @param phase Pipeline phase being measured.
     * @param detail Optional sub-label for display.
     * @param block Operation whose execution time is measured.
     * @return Result returned by [block].
     */
    inline fun <T> measure(
        phase: PipelinePhase,
        detail: String? = null,
        block: () -> T
    ): T {
        val start = currentNanoTime()
        val result = block()
        val elapsed = (currentNanoTime() - start).coerceAtLeast(0L)
        record(phase, elapsed, detail)
        return result
    }

    /**
     * Records a pre-measured [durationNanos] for [phase].
     *
     * @param phase Measured pipeline phase.
     * @param durationNanos Non-negative elapsed duration in nanoseconds.
     * @param detail Optional sub-label for display.
     */
    fun record(
        phase: PipelinePhase,
        durationNanos: Long,
        detail: String? = null
    ) {
        phases.add(
            PhaseTiming(
                phase = phase,
                durationNanos = durationNanos.coerceAtLeast(0L),
                detail = detail
            )
        )
    }

    /**
     * Records split Figma ingestion metrics from `FigmaIngestionService`, placing local
     * cache/parsing time into [PipelinePhase.FIGMA_INGESTION] and keeping external HTTPS
     * latency isolated in [PipelineProfile.externalNetworkNanos].
     *
     * @param metrics Ingestion metrics returned by `fetchParsedDocument`.
     */
    fun recordFigmaIngestion(metrics: FigmaIngestionMetrics) {
        ingestionSource = metrics.source
        externalNetworkNanos = metrics.networkDurationNanos.coerceAtLeast(0L)
        record(
            phase = PipelinePhase.FIGMA_INGESTION,
            durationNanos = metrics.localDurationNanos,
            detail = metrics.source.displayLabel
        )
    }

    /**
     * Builds an immutable [PipelineProfile] snapshot of all recorded phases.
     *
     * @return Immutable [PipelineProfile] ready for formatting.
     */
    fun build(): PipelineProfile = PipelineProfile(
        phases = phases.toList(),
        ingestionSource = ingestionSource,
        externalNetworkNanos = externalNetworkNanos
    )
}
