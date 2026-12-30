package alanna.design

/**
 * Origin of a design document retrieved by a design ingestion service (FR-18, NFR-01, NFR-02).
 *
 * @property displayLabel Human-readable label shown in pipeline profiling tables.
 */
enum class DesignIngestionSource(val displayLabel: String) {
    /** Returned from local disk or ephemeral in-memory cache without network I/O. */
    CACHE_HIT("cache hit"),

    /** Loaded directly from a local JSON file target. */
    LOCAL_FILE("local file"),

    /** Fetched live over HTTPS from a remote design API, parsed, and cached locally. */
    REMOTE_API("remote API, local")
}

/**
 * Split timing metrics for a design ingestion operation separating local CPU/disk work
 * from external network transport time (FR-18, NFR-01, NFR-02).
 *
 * @property source Origin of the ingested payload.
 * @property localDurationNanos Local CPU/I/O duration in nanoseconds (cache lookup/store, local file read, JSON parse).
 * @property networkDurationNanos External HTTPS request duration in nanoseconds (`0` for cache hits and local files).
 */
data class DesignIngestionMetrics(
    val source: DesignIngestionSource,
    val localDurationNanos: Long,
    val networkDurationNanos: Long = 0L
)
