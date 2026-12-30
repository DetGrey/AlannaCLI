package alanna.cli.profiler

import java.util.Locale

/**
 * Formats a [PipelineProfile] as an ASCII terminal benchmark table (FR-18).
 *
 * Uses [Locale.ROOT] decimal formatting and pure ASCII separators for cross-platform
 * terminal compatibility (including Windows cp1252).
 */
object ProfileTableFormatter {

    private const val MIN_PHASE_WIDTH: Int = 36
    private const val DURATION_WIDTH: Int = 12
    private const val SHARE_WIDTH: Int = 9
    private const val COLUMN_GAP: String = "  "

    private const val HEADER_TITLE: String = "Pipeline Profile"
    private const val COL_PHASE: String = "Phase"
    private const val COL_DURATION: String = "Duration"
    private const val COL_SHARE: String = "Share"

    private const val LABEL_TOTAL_LOCAL: String = "Total (local)"
    private const val LABEL_EXTERNAL_NETWORK: String = "External design API network"
    private const val LABEL_TOTAL_WALL_CLOCK: String = "Total (wall-clock)"

    /**
     * Appends the final [PipelinePhase.REPORTING] phase timing and renders the completed benchmark table.
     *
     * @param profile Collected pipeline profile prior to reporting completion.
     * @param reportingNanos Elapsed reporting duration in nanoseconds.
     * @return Formatted ASCII benchmark table including the reporting phase.
     */
    fun formatWithReporting(profile: PipelineProfile, reportingNanos: Long): String =
        format(profile.withPhase(PhaseTiming(phase = PipelinePhase.REPORTING, durationNanos = reportingNanos)))

    /**
     * Renders [profile] into a multi-line ASCII table without a trailing newline.
     *
     * @param profile Completed pipeline profile containing local phase timings and optional network time.
     * @return Formatted ASCII benchmark table.
     */
    fun format(profile: PipelineProfile): String {
        val phaseWidth = resolvePhaseColumnWidth(profile)
        val divider = "-".repeat(phaseWidth + COLUMN_GAP.length + DURATION_WIDTH + COLUMN_GAP.length + SHARE_WIDTH)

        return buildString {
            appendLine(HEADER_TITLE)
            appendLine(divider)
            appendLine(formatHeaderRow(phaseWidth))
            appendLine(divider)

            val localTotalNanos = profile.localTotalNanos
            for (phase in profile.phases) {
                val sharePercent = if (localTotalNanos == 0L) {
                    0.0
                } else {
                    (phase.durationNanos * 100.0) / localTotalNanos
                }
                appendLine(
                    formatRow(
                        label = phase.displayLabel,
                        durationMillis = phase.durationMillis,
                        sharePercent = sharePercent,
                        phaseWidth = phaseWidth
                    )
                )
            }

            appendLine(divider)
            val totalShare = if (localTotalNanos > 0L) 100.0 else 0.0
            append(
                formatRow(
                    label = LABEL_TOTAL_LOCAL,
                    durationMillis = profile.localTotalMillis,
                    sharePercent = totalShare,
                    phaseWidth = phaseWidth
                )
            )

            if (profile.externalNetworkNanos > 0L) {
                appendLine()
                appendLine(
                    formatRow(
                        label = LABEL_EXTERNAL_NETWORK,
                        durationMillis = profile.externalNetworkMillis,
                        sharePercent = null,
                        phaseWidth = phaseWidth
                    )
                )
                append(
                    formatRow(
                        label = LABEL_TOTAL_WALL_CLOCK,
                        durationMillis = profile.wallClockTotalMillis,
                        sharePercent = null,
                        phaseWidth = phaseWidth
                    )
                )
            }
        }
    }

    private fun resolvePhaseColumnWidth(profile: PipelineProfile): Int {
        var maxLabel = maxOf(MIN_PHASE_WIDTH, COL_PHASE.length, LABEL_TOTAL_LOCAL.length)
        for (phase in profile.phases) {
            maxLabel = maxOf(maxLabel, phase.displayLabel.length)
        }
        if (profile.externalNetworkNanos > 0L) {
            maxLabel = maxOf(maxLabel, LABEL_EXTERNAL_NETWORK.length, LABEL_TOTAL_WALL_CLOCK.length)
        }
        return maxLabel
    }

    private fun formatHeaderRow(phaseWidth: Int): String =
        COL_PHASE.padEnd(phaseWidth) +
            COLUMN_GAP +
            COL_DURATION.padStart(DURATION_WIDTH) +
            COLUMN_GAP +
            COL_SHARE.padStart(SHARE_WIDTH)

    /**
     * Formats one table row with the phase label, duration and, when given, its share in percent.
     */
    private fun formatRow(
        label: String,
        durationMillis: Double,
        sharePercent: Double?,
        phaseWidth: Int
    ): String {
        val durationText = String.format(Locale.ROOT, "%.2f ms", durationMillis).padStart(DURATION_WIDTH)
        val base = label.padEnd(phaseWidth) + COLUMN_GAP + durationText
        if (sharePercent == null) {
            return base
        }
        val shareText = String.format(Locale.ROOT, "%.1f%%", sharePercent).padStart(SHARE_WIDTH)
        return base + COLUMN_GAP + shareText
    }
}
