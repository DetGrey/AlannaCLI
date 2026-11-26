package alanna.diff.engine

import alanna.core.ir.SourceLocation
import alanna.core.ir.dump.SourceLocationFormatter

/**
 * Deterministic accumulator for [LayoutDiagnostic] findings emitted during a single diff run
 * (A.19 §4.4.6, NFR-06).
 *
 * Preserves insertion order and supports scoped deduplication so repeated template nodes
 * inside a [alanna.core.ir.RepeatNode] do not spam duplicate errors for the same source line.
 */
class DiagnosticCollector {

    private val collected: MutableList<LayoutDiagnostic> = mutableListOf()

    /** True when no diagnostics have been recorded. */
    val isEmpty: Boolean
        get() = collected.isEmpty()

    /** Total number of recorded diagnostics. */
    val size: Int
        get() = collected.size

    /** True when at least one [DiagnosticSeverity.ERROR] diagnostic has been recorded. */
    val hasErrors: Boolean
        get() = collected.any { it.severity == DiagnosticSeverity.ERROR }

    /** True when at least one [DiagnosticSeverity.WARNING] diagnostic has been recorded. */
    val hasWarnings: Boolean
        get() = collected.any { it.severity == DiagnosticSeverity.WARNING }

    /**
     * Appends a single [diagnostic] in deterministic encounter order.
     *
     * @param diagnostic Finding to record.
     */
    fun add(diagnostic: LayoutDiagnostic) {
        collected.add(diagnostic)
    }

    /**
     * Appends all [diagnostics] in their existing iteration order.
     *
     * @param diagnostics Ordered collection of findings to record.
     */
    fun addAll(diagnostics: Collection<LayoutDiagnostic>) {
        if (diagnostics.isNotEmpty()) {
            collected.addAll(diagnostics)
        }
    }

    /**
     * Merges [diagnostics] into the collected list in a single pass, inserting each located finding
     * immediately before the earliest already-collected finding in the same normalized file at a
     * strictly later `(line, column)` position while preserving multi-file traversal order and
     * relative order for identical positions.
     *
     * Normalized display paths are cached once per unique file string, and diagnostics without a
     * `sourceLocation` are appended at the end.
     *
     * @param diagnostics Out-of-order findings (such as pre-diff warnings) to interleave.
     */
    fun addAllInterleaved(diagnostics: Collection<LayoutDiagnostic>) {
        if (diagnostics.isEmpty()) {
            return
        }

        val pathCache = HashMap<String, String>()
        val unlocated = ArrayList<LayoutDiagnostic>()
        val pendingByPath = groupPendingByPath(diagnostics, pathCache, unlocated)

        val merged = ArrayList<LayoutDiagnostic>(collected.size + diagnostics.size)
        for (existing in collected) {
            val existingLocation = existing.sourceLocation
            if (existingLocation != null) {
                val queue = pendingByPath[normalizePath(existingLocation.file, pathCache)]
                while (!queue.isNullOrEmpty() && isAfter(existingLocation, queue.first().location)) {
                    merged.add(queue.removeFirst().diagnostic)
                }
            }
            merged.add(existing)
        }

        for (remaining in pendingByPath.values) {
            while (remaining.isNotEmpty()) {
                merged.add(remaining.removeFirst().diagnostic)
            }
        }
        merged.addAll(unlocated)

        collected.clear()
        collected.addAll(merged)
    }

    /**
     * Groups located [diagnostics] by normalized display path into queues stably sorted by
     * `(line, column)`, routing findings without a `sourceLocation` into [unlocated].
     */
    private fun groupPendingByPath(
        diagnostics: Collection<LayoutDiagnostic>,
        pathCache: MutableMap<String, String>,
        unlocated: MutableList<LayoutDiagnostic>
    ): LinkedHashMap<String, ArrayDeque<PendingDiagnostic>> {
        val grouped = LinkedHashMap<String, MutableList<PendingDiagnostic>>()
        for (diagnostic in diagnostics) {
            val location = diagnostic.sourceLocation
            if (location == null) {
                unlocated.add(diagnostic)
                continue
            }
            val path = normalizePath(location.file, pathCache)
            grouped.getOrPut(path) { ArrayList() }.add(PendingDiagnostic(diagnostic, location))
        }

        val sortedQueues = LinkedHashMap<String, ArrayDeque<PendingDiagnostic>>(grouped.size)
        for ((path, entries) in grouped) {
            if (entries.size > 1) {
                entries.sortWith(compareBy({ it.location.line }, { it.location.column }))
            }
            sortedQueues[path] = ArrayDeque(entries)
        }
        return sortedQueues
    }

    private fun normalizePath(file: String, pathCache: MutableMap<String, String>): String =
        pathCache.getOrPut(file) { SourceLocationFormatter.formatDisplayPath(file) }

    private fun isAfter(candidate: SourceLocation, target: SourceLocation): Boolean =
        candidate.line > target.line ||
            (candidate.line == target.line && candidate.column > target.column)

    private data class PendingDiagnostic(
        val diagnostic: LayoutDiagnostic,
        val location: SourceLocation
    )

    /**
     * Appends [diagnostics] while skipping entries whose deduplication key has already been seen
     * in [seenKeys], preventing duplicate reports across repeated [alanna.core.ir.RepeatNode] iterations.
     *
     * @param diagnostics Findings emitted during a repeat iteration.
     * @param seenKeys Mutable set tracking unique keys already emitted within the active repeat scope.
     */
    fun addAllDeduplicated(
        diagnostics: Collection<LayoutDiagnostic>,
        seenKeys: MutableSet<DiagnosticKey>
    ) {
        for (diagnostic in diagnostics) {
            val key = DiagnosticKey.from(diagnostic)
            if (seenKeys.add(key)) {
                collected.add(diagnostic)
            }
        }
    }

    /**
     * Returns an immutable snapshot of all collected diagnostics in insertion order.
     */
    fun diagnostics(): List<LayoutDiagnostic> = collected.toList()

    /**
     * Scoped deduplication key identifying semantically identical diagnostics for the same
     * Compose source location across repeated template evaluations.
     */
    data class DiagnosticKey(
        val ruleId: String,
        val severity: DiagnosticSeverity,
        val sourceLocation: SourceLocation?,
        val expected: String?,
        val actual: String?
    ) {
        companion object {
            /**
             * Builds a deduplication key from [diagnostic].
             */
            fun from(diagnostic: LayoutDiagnostic): DiagnosticKey = DiagnosticKey(
                ruleId = diagnostic.ruleId,
                severity = diagnostic.severity,
                sourceLocation = diagnostic.sourceLocation,
                expected = diagnostic.expected,
                actual = diagnostic.actual
            )
        }
    }
}
