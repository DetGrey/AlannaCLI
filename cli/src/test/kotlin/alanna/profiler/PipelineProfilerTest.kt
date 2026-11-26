package alanna.profiler

import alanna.figma.api.FigmaIngestionMetrics
import alanna.figma.api.FigmaIngestionSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Deterministic unit tests for [PipelineProfiler], [PipelineProfile], [PhaseTiming],
 * and [ProfileTableFormatter] (FR-18).
 */
class PipelineProfilerTest {

    /**
     * Verifies that PipelineProfiler measures phases in order using the injected clock
     * and computes accurate local, network, and wall-clock totals.
     */
    @Test
    fun `PipelineProfiler records phase durations and Figma ingestion split metrics deterministically`() {
        val clock = AtomicLong(0L)
        val profiler = PipelineProfiler(nanoTimeProvider = { clock.get() })

        val value = profiler.measure(PipelinePhase.PSI_PARSE) {
            clock.addAndGet(10_000_000L) // 10.00 ms
            "parsed"
        }
        profiler.recordFigmaIngestion(
            FigmaIngestionMetrics(
                source = FigmaIngestionSource.REMOTE_API,
                localDurationNanos = 5_000_000L,
                networkDurationNanos = 120_000_000L
            )
        )
        val finalProfile = profiler.build().withPhase(
            PhaseTiming(PipelinePhase.REPORTING, 5_000_000L)
        )

        assertEquals("parsed", value)
        assertEquals(3, finalProfile.phases.size)
        assertEquals(FigmaIngestionSource.REMOTE_API, finalProfile.ingestionSource)
        assertEquals(20_000_000L, finalProfile.localTotalNanos)
        assertEquals(20.0, finalProfile.localTotalMillis)
        assertEquals(120.0, finalProfile.externalNetworkMillis)
        assertEquals(140.0, finalProfile.wallClockTotalMillis)
    }

    /**
     * Verifies that ProfileTableFormatter renders an aligned ASCII benchmark table for cached runs
     * without external network rows or NFR target pass/fail banners.
     */
    @Test
    fun `ProfileTableFormatter formats cached profile table with Locale ROOT decimals and shares`() {
        val profile = PipelineProfile(
            phases = listOf(
                PhaseTiming(PipelinePhase.PSI_PARSE, 25_000_000L),
                PhaseTiming(PipelinePhase.COMPOSE_IR, 50_000_000L),
                PhaseTiming(PipelinePhase.FIGMA_INGESTION, 5_000_000L, detail = "cache hit"),
                PhaseTiming(PipelinePhase.DIFFING, 15_000_000L),
                PhaseTiming(PipelinePhase.REPORTING, 5_000_000L)
            ),
            ingestionSource = FigmaIngestionSource.CACHE_HIT,
            externalNetworkNanos = 0L
        )

        val formatted = ProfileTableFormatter.format(profile)

        assertEquals(
            """
            Pipeline Profile
            --------------------------------------------------------------
            Phase                                      Duration      Share
            --------------------------------------------------------------
            PSI parse & composable resolution          25.00 ms      25.0%
            Compose IR mapping, inlining & passes      50.00 ms      50.0%
            Figma ingestion (cache hit)                 5.00 ms       5.0%
            Conformance diffing                        15.00 ms      15.0%
            Diagnostic reporting                        5.00 ms       5.0%
            --------------------------------------------------------------
            Total (local)                             100.00 ms     100.0%
            """.trimIndent(),
            formatted
        )
        assertFalse(formatted.contains("External Figma API network"))
        assertFalse(formatted.contains("PASS"))
    }

    /**
     * Verifies that ProfileTableFormatter appends external network and wall-clock totals
     * below Total (local) when a cold remote Figma API call occurred.
     */
    @Test
    fun `ProfileTableFormatter separates external network latency from local overhead on remote API runs`() {
        val profile = PipelineProfile(
            phases = listOf(
                PhaseTiming(PipelinePhase.PSI_PARSE, 20_000_000L),
                PhaseTiming(PipelinePhase.FIGMA_INGESTION, 30_000_000L, detail = "remote API, local")
            ),
            ingestionSource = FigmaIngestionSource.REMOTE_API,
            externalNetworkNanos = 150_000_000L
        )

        val formatted = ProfileTableFormatter.format(profile)

        assertEquals(
            """
            Pipeline Profile
            -------------------------------------------------------------
            Phase                                     Duration      Share
            -------------------------------------------------------------
            PSI parse & composable resolution         20.00 ms      40.0%
            Figma ingestion (remote API, local)       30.00 ms      60.0%
            -------------------------------------------------------------
            Total (local)                             50.00 ms     100.0%
            External Figma API network               150.00 ms
            Total (wall-clock)                       200.00 ms
            """.trimIndent(),
            formatted
        )
        assertFalse(formatted.contains("PASS"))
    }

    /**
     * Verifies that zero total local duration formats cleanly as 0.0% without NaN.
     */
    @Test
    fun `ProfileTableFormatter handles zero total duration without NaN`() {
        val profile = PipelineProfile(
            phases = listOf(PhaseTiming(PipelinePhase.PSI_PARSE, 0L))
        )

        val formatted = ProfileTableFormatter.format(profile)

        assertTrue(formatted.contains("0.00 ms       0.0%"))
        assertFalse(formatted.contains("NaN"))
    }

    /**
     * Verifies that negative durations are rejected by PhaseTiming and PipelineProfile.
     */
    @ParameterizedTest(name = "rejects negative duration {0}")
    @ValueSource(longs = [-1L, -100_000L])
    fun `PhaseTiming and PipelineProfile reject negative durations`(negativeNanos: Long) {
        assertFailsWith<IllegalArgumentException> {
            PhaseTiming(PipelinePhase.PSI_PARSE, negativeNanos)
        }
        assertFailsWith<IllegalArgumentException> {
            PipelineProfile(phases = emptyList(), externalNetworkNanos = negativeNanos)
        }
    }
}
