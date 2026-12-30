package alanna.penpot.api

import alanna.design.DesignIngestionMetrics
import alanna.design.DesignIngestionSource
import alanna.penpot.model.PenpotJsonParser
import alanna.penpot.model.PenpotNode
import alanna.penpot.target.PenpotTarget
import java.io.Closeable
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Combined result pairing a parsed [PenpotNode] root with its [DesignIngestionMetrics].
 *
 * @property document Reconstructed root [PenpotNode].
 * @property metrics Local timing breakdown for the ingestion step.
 */
data class PenpotIngestionResult(
    val document: PenpotNode,
    val metrics: DesignIngestionMetrics
)

/**
 * Ingests local exported Penpot JSON files into reconstructed [PenpotNode] trees with timing metrics.
 *
 * @property nanoTimeProvider High-resolution monotonic clock provider used for `--profile` metrics.
 */
class PenpotIngestionService(
    private val nanoTimeProvider: () -> Long = System::nanoTime
) : Closeable {

    /**
     * Reads and parses [target] into a [PenpotIngestionResult].
     *
     * @param target Local Penpot JSON file target.
     * @return Parsed [PenpotNode] paired with [DesignIngestionMetrics].
     */
    fun fetchParsedDocument(target: PenpotTarget): PenpotIngestionResult = when (target) {
        is PenpotTarget.LocalFile -> ingestLocalFile(target)
    }

    private fun ingestLocalFile(target: PenpotTarget.LocalFile): PenpotIngestionResult {
        val start = nanoTimeProvider()
        val json = Files.readString(target.jsonPath, StandardCharsets.UTF_8)
        val document = PenpotJsonParser.extractDocument(
            json = json,
            pageId = target.pageId,
            boardId = target.boardId
        )
        val localNanos = (nanoTimeProvider() - start).coerceAtLeast(0L)
        return PenpotIngestionResult(
            document = document,
            metrics = DesignIngestionMetrics(
                source = DesignIngestionSource.LOCAL_FILE,
                localDurationNanos = localNanos,
                networkDurationNanos = 0L
            )
        )
    }

    override fun close() = Unit
}
