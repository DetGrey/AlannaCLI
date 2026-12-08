package alanna.cli.watch

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * In-memory trailing-edge event debouncer with single-flight coalescing (ADR-02).
 *
 * Collapses rapid burst filesystem events (such as IDE safe-write sequences or multiple saves within
 * [debounceMs]) into a single callback invocation, and guarantees that any events arriving while
 * [onTrigger] is already running result in at most one follow-up execution on the latest state.
 *
 * @property debounceMs Quiet window in milliseconds waited after the last event before firing.
 * @property onError Optional handler invoked if [onTrigger] throws a non-fatal exception.
 * @property executor Optional externally managed scheduler; when omitted, an internal daemon thread is created and owned.
 * @property onTrigger Action executed after the debounce window settles.
 */
class EventDebouncer(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onError: (Throwable) -> Unit = {},
    executor: ScheduledExecutorService? = null,
    private val onTrigger: () -> Unit
) : Closeable {

    init {
        require(debounceMs >= 0L) { "debounceMs must be non-negative, but was $debounceMs." }
    }

    private val ownsScheduler: Boolean = executor == null
    private val scheduler: ScheduledExecutorService = executor ?: createDaemonScheduler()
    private val lock = Any()

    private var pendingTask: ScheduledFuture<*>? = null
    private var running: Boolean = false
    private var dirty: Boolean = false
    private var closed: Boolean = false

    /**
     * Records an incoming change event and schedules [onTrigger] after [debounceMs] of quiet time.
     *
     * If a trigger execution is already in progress, marks the state dirty so a single trailing run
     * is scheduled immediately once the active run finishes.
     */
    fun schedule() {
        synchronized(lock) {
            if (closed) {
                return
            }
            dirty = true
            if (running) {
                return
            }
            pendingTask?.cancel(false)
            pendingTask = scheduler.schedule(::executeTrigger, debounceMs, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Runs the callback once the debounce window has passed. Changes that arrive while it runs
     * schedule one more run afterwards.
     */
    private fun executeTrigger() {
        synchronized(lock) {
            pendingTask = null
            if (closed) {
                return
            }
            dirty = false
            running = true
        }

        try {
            onTrigger()
        } catch (t: Throwable) {
            if (t is Error && t !is AssertionError) {
                throw t
            }
            onError(t)
        } finally {
            synchronized(lock) {
                running = false
                if (!closed && dirty) {
                    pendingTask = scheduler.schedule(::executeTrigger, debounceMs, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    /**
     * Stops the debouncer, cancels a pending callback and shuts down the scheduler when it owns it.
     * Calling it more than once has no further effect.
     */
    override fun close() {
        synchronized(lock) {
            if (closed) {
                return
            }
            closed = true
            dirty = false
            pendingTask?.cancel(false)
            pendingTask = null
        }
        if (ownsScheduler) {
            scheduler.shutdownNow()
        }
    }

    companion object {
        /** Default 150 ms debouncing window coalescing OS save bursts (ADR-02). */
        const val DEFAULT_DEBOUNCE_MS: Long = 150L

        private fun createDaemonScheduler(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "AlannaWatchDebouncer").apply {
                    isDaemon = true
                }
            }
    }
}
