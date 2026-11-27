package alanna.orchestrator

import java.io.Closeable
import java.nio.file.Path

/**
 * High-level coordinator contract for the UI validation pipeline (A.19 §4.3).
 *
 * Separates full conformance validation ([validate]) from pure IR extraction/inspection ([dumpIr])
 * while sharing underlying parser/client resource lifecycles.
 */
interface PipelineOrchestrator : Closeable {

    /**
     * Executes full Compose/Figma extraction, normalization, and conformance diffing for [request].
     *
     * @param request Validated request with required source path, Figma target, and tolerance.
     * @return [ValidationResult.Success] with diagnostics or a Fail-Fast [PipelineFailure].
     */
    fun validate(request: ValidateRequest): ValidationResult

    /**
     * Extracts and normalizes the requested canonical IR tree(s) for [request] without running diffing.
     *
     * @param request Selective IR dump request.
     * @return [DumpIrResult.Success] with extracted IR trees or a Fail-Fast [PipelineFailure].
     */
    fun dumpIr(request: DumpIrRequest): DumpIrResult

    /**
     * Evicts any in-memory cached AST entry for [path] when running in persistent watch mode (FR-14).
     *
     * @param path Source file path whose cached entry should be invalidated.
     */
    fun invalidateSourceCache(path: Path) {}
}
