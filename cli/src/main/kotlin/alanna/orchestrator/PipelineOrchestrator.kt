package alanna.orchestrator

import java.io.Closeable

/**
 * High-level coordinator contract for the UI validation pipeline (A.19 Component 3).
 *
 * Decouples the CLI runner and future watchers from the concrete pipeline implementation,
 * allowing pluggable execution engines and lightweight test doubles without heavy dependencies.
 */
interface PipelineOrchestrator : Closeable {

    /**
     * Executes the validation pipeline with the specified [config].
     *
     * @param config The validation configuration.
     * @return [PipelineResult] representing success or Fail-Fast errors.
     */
    fun execute(config: ValidationConfig): PipelineResult
}
